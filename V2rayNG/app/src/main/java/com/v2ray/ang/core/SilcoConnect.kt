package com.v2ray.ang.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Base64
import androidx.core.content.ContextCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.DataChangeBus
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.net.Proxy
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * SilcoNG connection lanes that live beside the normal v2rayNG flow:
 * Psiphon, WARP (real registration, ported from V2rayAG) and the
 * Silco Emergency subscription. State is shown on the main bottom bar.
 */
object SilcoConnect {

    enum class Lane { NONE, PSIPHON, WARP }

    data class Status(
        val lane: Lane = Lane.NONE,
        val connecting: Boolean = false,
        val connected: Boolean = false,
        val message: String = ""
    )

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status

    /** Default connection model chosen in the modes dialog; exactly one. */
    enum class Mode { DEFAULT, PSIPHON, WARP }

    private const val KEY_MODE = "silco_connect_mode"
    private val _mode = MutableStateFlow(
        runCatching { Mode.valueOf(MmkvManager.decodeSettingsString(KEY_MODE, Mode.DEFAULT.name) ?: Mode.DEFAULT.name) }
            .getOrDefault(Mode.DEFAULT)
    )
    val mode: StateFlow<Mode> = _mode

    fun setMode(mode: Mode) {
        _mode.value = mode
        MmkvManager.encodeSettings(KEY_MODE, mode.name)
        LogUtil.i(AppConfig.TAG, "SilcoConnect: connection mode set to $mode")
    }

    /** Back to Default; the stored choice is cleared. */
    fun resetMode() {
        _mode.value = Mode.DEFAULT
        MmkvManager.removeSettings(KEY_MODE)
    }

    /** Status text follows the app language (Auto = system), never hardcoded. */
    private fun str(context: Context, resId: Int, vararg args: Any): String =
        AppLocaleManager.localizedContext(context).getString(resId, *args)

    fun setStatus(status: Status) { _status.value = status }
    fun clear() { _status.value = Status() }

    /**
     * Synchronously claim [lane] as the selected mode and as connecting,
     * before any IO work starts. Called on the Connect tap itself (in
     * settings, before returning to main, and again in MainActivity before
     * launching the attempt) so the main screen's first frame already
     * shows Connecting with the right mode instead of a disconnected flash.
     * Idempotent: re-claiming the same lane just rewrites the same state.
     */
    fun beginConnecting(context: Context, lane: Lane) {
        val (mode, messageRes) = when (lane) {
            Lane.PSIPHON -> Mode.PSIPHON to R.string.silco_psiphon_connecting
            Lane.WARP -> Mode.WARP to R.string.silco_warp_connecting
            Lane.NONE -> return
        }
        setMode(mode)
        _status.value = Status(lane, connecting = true, message = str(context, messageRes))
    }

    // ── Psiphon ──────────────────────────────────────────────────────────

    @Volatile private var psiGeneration = 0

    private fun psiWildStrategyRes(strategy: SilcoLaneSettings.PsiWildStrategy): Int =
        when (strategy) {
            SilcoLaneSettings.PsiWildStrategy.USER_SETTINGS ->
                R.string.silco_psi_wild_strategy_user
            SilcoLaneSettings.PsiWildStrategy.ALL_INPROXY_FRAGMENT ->
                R.string.silco_psi_wild_strategy_all_inproxy
            SilcoLaneSettings.PsiWildStrategy.DIRECT_FRAGMENT ->
                R.string.silco_psi_wild_strategy_direct_fragment
            SilcoLaneSettings.PsiWildStrategy.QUIC ->
                R.string.silco_psi_wild_strategy_quic
            SilcoLaneSettings.PsiWildStrategy.SHADOWSOCKS_CONJURE ->
                R.string.silco_psi_wild_strategy_ss_conjure
            SilcoLaneSettings.PsiWildStrategy.MEEK_ALL ->
                R.string.silco_psi_wild_strategy_meek_all
            SilcoLaneSettings.PsiWildStrategy.ALL_MAX ->
                R.string.silco_psi_wild_strategy_all_max
            SilcoLaneSettings.PsiWildStrategy.NORMAL_FAMILY ->
                R.string.silco_psi_wild_strategy_normal
            SilcoLaneSettings.PsiWildStrategy.CONDUIT_FAMILY ->
                R.string.silco_psi_wild_strategy_conduit
            SilcoLaneSettings.PsiWildStrategy.CDN_FRONTING_FAMILY ->
                R.string.silco_psi_wild_strategy_cdn_fronting
        }

    /**
     * Starts Psiphon, waits for the tunnel, proves real traffic through its
     * local proxy, then points the app's own VPN layer at it via a SOCKS
     * profile. [startVpn] must request VPN permission and start the service.
     *
     * Wild Mode (default on) cycles every attempt in
     * [SilcoLaneSettings.psiWildAttempts] -- user settings, then all
     * transports/tactics with inproxy and fragment variants -- and an
     * attempt only wins when BOTH proofs pass: traffic through Psiphon's
     * proxy and traffic through the VPN core. A tunnel that comes up but
     * carries nothing, or dies under the TUN (meek), moves to the next
     * attempt instead of claiming connected. Wild off = the old single
     * attempt with the user's settings and timeout.
     */
    suspend fun connectPsiphon(context: Context, startVpn: () -> Unit): String {
        val generation = ++psiGeneration
        val wild = SilcoLaneSettings.psiWild()
        LogUtil.i(AppConfig.TAG, "SilcoConnect: Psiphon connect started (wild=$wild)")
        beginConnecting(context, Lane.PSIPHON)
        return try {
            val attempts: List<SilcoLaneSettings.PsiWildAttempt?> =
                if (wild) SilcoLaneSettings.psiWildAttempts() else listOf(null)
            var lastFailure: String? = null
            for ((index, attempt) in attempts.withIndex()) {
                if (generation != psiGeneration) {
                    // User disconnected mid-cycle; disconnect owns status.
                    return str(context, R.string.silco_psiphon_failed)
                }
                val attemptNo = index + 1
                if (wild && attempt != null) {
                    val msg = str(
                        context, R.string.silco_psi_wild_connecting,
                        attemptNo, attempts.size,
                        str(context, psiWildStrategyRes(attempt.strategy)),
                        attempt.region.ifEmpty {
                            str(context, R.string.silco_psi_wild_all_regions)
                        }
                    )
                    _status.value = Status(Lane.PSIPHON, connecting = true, message = msg)
                    LogUtil.i(
                        AppConfig.TAG,
                        "SilcoConnect: Psiphon wild attempt $attemptNo/${attempts.size} " +
                            "${attempt.strategy} region=${attempt.region.ifEmpty { "ALL" }} " +
                            "timeout=${attempt.timeoutSec}s"
                    )
                }
                PsiphonManager.start(
                    context,
                    region = attempt?.region ?: SilcoLaneSettings.psiRegion(),
                    attempt = attempt,
                    attemptIndex = if (wild) attemptNo else 0,
                    attemptTotal = if (wild) attempts.size else 0
                )
                val timeoutSec = attempt?.timeoutSec ?: SilcoLaneSettings.psiTimeoutSec()
                // Tunnel establish budget + slack for the two traffic proofs.
                val deadline = System.currentTimeMillis() + (timeoutSec + 45) * 1000L
                var sawTunnel = false
                var attemptDone = false
                var tunnelUpSince = 0L
                while (!attemptDone && System.currentTimeMillis() < deadline) {
                    if (generation != psiGeneration) {
                        return str(context, R.string.silco_psiphon_failed)
                    }
                    when (val s = PsiphonManager.state.value) {
                        is PsiphonManager.State.Connected -> {
                            sawTunnel = true
                            // Tunnel up is NOT device-connected: first prove
                            // traffic through Psiphon's own proxy, using the
                            // ports it actually bound (they differ if
                            // 10818/10819 were busy).
                            val probe = probeThroughProxy(context, s.httpPort)
                            if (probe != null) {
                                // Psiphon only, or chain [Psiphon, config]
                                // when the user chose "before config".
                                SilcoLaneSettings.selectPsiphonProfile(s.socksPort)
                                // Only claim connected after the VPN core is
                                // up AND real traffic passes core -> Psiphon
                                // SOCKS -> net.
                                val corePing = startCoreAndProve(context, startVpn)
                                if (generation != psiGeneration) {
                                    runCatching { LauncherManager.stopService(context) }
                                    runCatching { PsiphonManager.stop() }
                                    return str(context, R.string.silco_psiphon_failed)
                                }
                                if (corePing != null) {
                                    // Proven winner goes first next Wild run.
                                    if (wild && attempt != null) {
                                        SilcoLaneSettings.setPsiWildLastWin(
                                            attempt.strategy, attempt.region
                                        )
                                    }
                                    val msg = str(
                                        context, R.string.silco_psiphon_connected_msg,
                                        probe.flag, probe.country, corePing
                                    )
                                    LogUtil.i(
                                        AppConfig.TAG,
                                        "SilcoConnect: Psiphon connected, exit ${probe.country}, " +
                                            "ping ${corePing}ms" +
                                            if (wild) " (wild attempt $attemptNo/${attempts.size})" else ""
                                    )
                                    _status.value = Status(
                                        Lane.PSIPHON, connected = true, message = msg
                                    )
                                    return msg
                                }
                                // Tunnel proved, device traffic did not (e.g.
                                // meek dying under the TUN): next Wild
                                // attempt, never a connected claim.
                                LogUtil.w(
                                    AppConfig.TAG,
                                    "SilcoConnect: Psiphon tunnel ok but VPN core proof failed" +
                                        if (wild) " (wild attempt $attemptNo/${attempts.size})" else ""
                                )
                                lastFailure = null
                                attemptDone = true
                            } else {
                                // Tunnel up but carrying nothing: give the
                                // proxy proof 35s, then next Wild attempt
                                // instead of burning the whole deadline.
                                if (tunnelUpSince == 0L) {
                                    tunnelUpSince = System.currentTimeMillis()
                                } else if (System.currentTimeMillis() - tunnelUpSince > 35_000) {
                                    LogUtil.w(
                                        AppConfig.TAG,
                                        "SilcoConnect: Psiphon tunnel up, no traffic" +
                                            if (wild) " (wild $attemptNo/${attempts.size})" else ""
                                    )
                                    attemptDone = true
                                }
                                if (!attemptDone) delay(3_000)
                            }
                        }
                        is PsiphonManager.State.Failed -> {
                            if (!sawTunnel) {
                                // Stale failure from the previous attempt,
                                // not yet overwritten by this start.
                                delay(500)
                                continue
                            }
                            LogUtil.w(
                                AppConfig.TAG,
                                "SilcoConnect: Psiphon attempt failed: ${s.message}" +
                                    if (wild) " (wild $attemptNo/${attempts.size})" else ""
                            )
                            lastFailure = s.message
                            attemptDone = true
                        }
                        is PsiphonManager.State.Connecting -> {
                            sawTunnel = true
                            delay(1_000)
                        }
                        is PsiphonManager.State.Idle -> {
                            if (sawTunnel) {
                                // Tunnel exited under us; retry, don't wait
                                // out the whole deadline on a dead tunnel.
                                LogUtil.w(
                                    AppConfig.TAG,
                                    "SilcoConnect: Psiphon tunnel exited during connect" +
                                        if (wild) " (wild $attemptNo/${attempts.size})" else ""
                                )
                                attemptDone = true
                            } else {
                                delay(500)
                            }
                        }
                    }
                }
                if (!attemptDone) {
                    LogUtil.w(
                        AppConfig.TAG,
                        "SilcoConnect: Psiphon attempt timed out" +
                            if (wild) " (wild $attemptNo/${attempts.size})" else ""
                    )
                }
                // Stop this attempt's tunnel before the next strategy; the
                // final stop below also covers the single-attempt path.
                // Wait for Idle so the next attempt never reads this
                // attempt's stale Connecting/Failed state as its own.
                if (attemptNo < attempts.size) {
                    PsiphonManager.stop()
                    val stopDeadline = System.currentTimeMillis() + 10_000
                    while (PsiphonManager.state.value !is PsiphonManager.State.Idle &&
                        System.currentTimeMillis() < stopDeadline &&
                        generation == psiGeneration
                    ) {
                        delay(200)
                    }
                }
            }
            if (generation != psiGeneration) {
                return str(context, R.string.silco_psiphon_failed)
            }
            PsiphonManager.stop()
            val msg = if (lastFailure != null && !wild) {
                str(context, R.string.silco_psiphon_failed_detail, lastFailure)
            } else if (wild) {
                str(context, R.string.silco_psi_wild_failed, attempts.size)
            } else {
                str(context, R.string.silco_psiphon_failed)
            }
            _status.value = Status(Lane.PSIPHON, message = msg)
            msg
        } catch (e: CancellationException) {
            // Caller timed out / screen gone: leave no tunnel or TUN behind
            // still claiming Connecting.
            psiGeneration++
            runCatching { LauncherManager.stopService(context) }
            runCatching { PsiphonManager.stop() }
            if (_status.value.lane == Lane.PSIPHON && !_status.value.connected) clear()
            throw e
        } catch (e: Throwable) {
            // Never let a lane exception crash the app (MainActivity launches
            // this in lifecycleScope with no handler).
            LogUtil.e(AppConfig.TAG, "SilcoConnect: connectPsiphon failed", e)
            runCatching { LauncherManager.stopService(context) }
            runCatching { PsiphonManager.stop() }
            val msg = str(context, R.string.silco_psiphon_failed)
            _status.value = Status(Lane.PSIPHON, message = msg)
            msg
        }
    }

    /** Psiphon tunnel died under a live claim: drop the claim and the TUN
     *  that now points at a dead SOCKS outbound (device blackhole). */
    fun onPsiphonTunnelLost(context: Context?) {
        if (_status.value.lane != Lane.PSIPHON) return
        // Only a proven claim is cleared here. While connecting (incl. a
        // Wild cycle) the connect loop owns the state and moves to the
        // next attempt itself; clearing here would fight it.
        if (!_status.value.connected) return
        LogUtil.w(AppConfig.TAG, "SilcoConnect: Psiphon tunnel lost, clearing claim")
        _status.value = Status(Lane.PSIPHON, message = "")
        context?.let { runCatching { LauncherManager.stopService(it) } }
    }

    fun disconnectPsiphon(context: Context) {
        // Bump the generation first so a running Wild cycle stops at its
        // next check instead of reconnecting after the user disconnected.
        psiGeneration++
        LogUtil.i(AppConfig.TAG, "SilcoConnect: Psiphon disconnect requested")
        LauncherManager.stopService(context)
        PsiphonManager.stop()
        clear()
    }

    data class Probe(val pingMs: Long, val country: String, val flag: String)

    /** Real traffic through the Psiphon local HTTP proxy: ping + exit country. */
    fun probeThroughProxy(context: Context, httpPort: Int = PsiphonManager.HTTP_PORT): Probe? {
        val client = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", httpPort)))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
        return try {
            val t0 = System.currentTimeMillis()
            client.newCall(Request.Builder().url("http://cp.cloudflare.com/generate_204").build())
                .execute().use { if (!it.isSuccessful && it.code != 204) return null }
            val ping = System.currentTimeMillis() - t0
            var country = str(context, R.string.silco_unknown)
            var flag = ""
            runCatching {
                client.newCall(Request.Builder().url("http://ip-api.com/json/?fields=country,countryCode").build())
                    .execute().use { res ->
                        val json = JSONObject(res.body?.string().orEmpty())
                        country = json.optString("country", country)
                        val code = json.optString("countryCode")
                        if (code.length == 2) {
                            flag = code.uppercase().map { c ->
                                String(Character.toChars(0x1F1E6 + (c - 'A')))
                            }.joinToString("")
                        }
                    }
            }
            Probe(ping, country, flag)
        } catch (e: Exception) {
            null
        }
    }

    // ── WARP ─────────────────────────────────────────────────────────────

    @Volatile private var warpGeneration = 0

    suspend fun connectWarp(context: Context, startVpn: () -> Unit): String {
        val generation = ++warpGeneration
        LogUtil.i(AppConfig.TAG, "SilcoConnect: WARP connect started")
        beginConnecting(context, Lane.WARP)
        return try {
            removeKeylessWarpProfiles()
            // Reuse only a complete, sane profile. A half-written one (blank
            // peer key / address, malformed reserved) makes the core reject
            // the config in the daemon; re-register instead of crashing into it.
            val existing = MmkvManager.decodeAllServerList().firstOrNull { guid ->
                val p = MmkvManager.decodeServerConfig(guid)
                p?.remarks == WARP_REMARKS && isUsableWarpProfile(p)
            }
            val guid = if (existing != null) {
                // Normalize in place so a stale endpoint/port/reserved from an
                // older build can never reach the core.
                val p = MmkvManager.decodeServerConfig(existing)!!
                p.serverPort = p.serverPort?.toIntOrNull()?.takeIf { it in 1..65535 }?.toString() ?: "2408"
                p.reserved = sanitizeReserved(p.reserved)
                p.localAddress = p.localAddress.orEmpty().split(",").map{it.trim()}.filter{it.contains(".")}.joinToString(",")
                p.mtu = (p.mtu ?: 1280).coerceIn(576,1280)
                if (p.server.orEmpty().contains(":")) p.server = "162.159.192.1"
                MmkvManager.encodeServerConfig(existing, p)
                existing
            } else {
                val account = registerWarp()
                    ?: run {
                        _status.value = Status(Lane.WARP, message = str(context, R.string.silco_warp_register_failed))
                        return _status.value.message
                    }
                val profile = ProfileItem(configType = EConfigType.WIREGUARD).apply {
                    remarks = WARP_REMARKS
                    server = account.endpointHost
                    serverPort = "2408"
                    secretKey = account.privateKey
                    publicKey = account.peerPublicKey
                    // IPv4-only: v6 local address over v4 endpoint blackholes on no-v6 networks
                    localAddress = account.addressV4.takeIf { it.isNotBlank() }?.plus("/32").orEmpty()
                    reserved = account.reserved.joinToString(",")
                    mtu = 1280
                }
                MmkvManager.encodeServerConfig("", profile)
            }
            // Endpoint/port/MTU/DNS/noise settings, then WARP only or
            // the chosen chain order around the selected config.
            SilcoLaneSettings.applyWarpSettings(guid)
            // The core starting is not WARP working: on the phone the
            // WireGuard core came up but no traffic ever passed (endpoint
            // UDP filtered). Retry real candidates -- endpoint, port,
            // MTU, DNS -- each gated by the same traffic proof, until one
            // carries traffic. The winner is remembered for next time.
            var ping = tryWarpCandidates(context, startVpn, guid, generation)
            if (ping == null && generation == warpGeneration && existing != null) {
                // Every candidate dead with a reused identity: the
                // registration itself may be stale. Register fresh once
                // and retry the strongest candidates with the new keys.
                LogUtil.w(AppConfig.TAG, "SilcoConnect: WARP all candidates failed, re-registering identity")
                val account = registerWarp()
                if (account != null && generation == warpGeneration) {
                    val p = MmkvManager.decodeServerConfig(guid)!!
                    p.secretKey = account.privateKey
                    p.publicKey = account.peerPublicKey
                    p.localAddress = account.addressV4.takeIf { it.isNotBlank() }?.plus("/32").orEmpty()
                    p.reserved = account.reserved.joinToString(",")
                    MmkvManager.encodeServerConfig(guid, p)
                    SilcoLaneSettings.applyWarpSettings(guid)
                    ping = tryWarpCandidates(context, startVpn, guid, generation, limit = 6)
                }
            }
            if (generation != warpGeneration) {
                // User disconnected mid-retry; disconnectWarp owns status.
                runCatching { LauncherManager.stopService(context) }
                return str(context, R.string.silco_warp_failed)
            }
            if (ping != null) {
                val msg = str(context, R.string.silco_warp_connected_msg, ping)
                LogUtil.i(AppConfig.TAG, "SilcoConnect: WARP connected, ping ${ping}ms")
                _status.value = Status(Lane.WARP, connected = true, message = msg)
                return msg
            }
            val msg = str(context, R.string.silco_warp_failed)
            _status.value = Status(Lane.WARP, message = msg)
            msg
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // WARP used to crash the app from MainActivity's unguarded
            // lifecycleScope launch on any exception in this lane.
            LogUtil.e(AppConfig.TAG, "SilcoConnect: connectWarp failed", e)
            runCatching { LauncherManager.stopService(context) }
            val msg = str(context, R.string.silco_warp_failed)
            _status.value = Status(Lane.WARP, message = msg)
            msg
        }
    }

    data class WarpCandidate(val host: String, val port: Int, val mtu: Int, val dns: String) {
        fun serialize(): String = "$host|$port|$mtu|$dns"
        companion object {
            fun parse(raw: String): WarpCandidate? {
                val parts = raw.split("|")
                if (parts.size != 4) return null
                val port = parts[1].toIntOrNull() ?: return null
                val mtu = parts[2].toIntOrNull() ?: return null
                if (parts[0].isBlank() || port !in 1..65535 || mtu !in 576..1280) return null
                return WarpCandidate(parts[0], port, mtu, parts[3])
            }
        }
    }

    /**
     * Ordered WARP retry candidates: the user's own settings first, then
     * the last proven combination, other ports on the same endpoint,
     * known Cloudflare endpoint IPs, alternate ports, then MTU and DNS
     * variants. Deduped and capped so a dead network fails in bounded
     * time instead of proving one dead endpoint for a minute.
     */
    internal fun warpCandidates(primary: WarpCandidate, lastGood: WarpCandidate?): List<WarpCandidate> {
        val endpoints = listOf(
            "162.159.192.1", "162.159.193.1", "188.114.96.1",
            "188.114.97.1", "162.159.195.1", "188.114.98.1",
            primary.host, "engage.cloudflareclient.com"
        ).filter { !it.contains(":") }.distinct()
        val ports = listOf(primary.port, 2408, 500, 1701, 4500).distinct()
        val out = mutableListOf<WarpCandidate>()
        fun add(c: WarpCandidate) { if (c !in out) out.add(c) }
        add(primary)
        lastGood?.let { add(it) }
        // Same endpoint, other published ports (UDP 2408 is filtered first).
        ports.drop(1).forEach { add(primary.copy(port = it)) }
        // Endpoint IPs skip hostname resolution inside the tunnel entirely.
        endpoints.drop(1).forEach { add(primary.copy(host = it, port = 2408)) }
        // Smaller MTU for paths that blackhole full-size WireGuard packets.
        // MTU/DNS variants come before the endpoint x port grid: with the
        // grid first they fell past the 16 cap and were never tried.
        listOf(1180, 1024).forEach { add(primary.copy(host = "162.159.192.1", port = 2408, mtu = it)) }
        // DNS variants: handshake can succeed while the chosen resolver is dead.
        listOf("8.8.8.8,8.8.4.4", "9.9.9.9,149.112.112.112").forEach {
            add(primary.copy(host = "162.159.192.1", port = 2408, dns = it))
        }
        endpoints.drop(1).take(3).forEach { host ->
            listOf(500, 1701).forEach { add(primary.copy(host = host, port = it)) }
        }
        return out.take(16)
    }

    /** Tries each candidate with a fresh core + real-traffic proof. */
    private suspend fun tryWarpCandidates(
        context: Context,
        startVpn: () -> Unit,
        guid: String,
        generation: Int,
        limit: Int = Int.MAX_VALUE
    ): Long? {
        val profile = MmkvManager.decodeServerConfig(guid) ?: return null
        val primary = WarpCandidate(
            host = profile.server.orEmpty().takeIf { it.isNotBlank() && !it.contains(":") } ?: "162.159.192.1",
            port = profile.serverPort?.toIntOrNull() ?: 2408,
            mtu = (profile.mtu ?: 1280).coerceIn(576,1280),
            dns = profile.remoteDNS.orEmpty().ifBlank { "1.1.1.1,1.0.0.1" }
        )
        val candidates = warpCandidates(
            primary, WarpCandidate.parse(SilcoLaneSettings.warpLastGood())
        ).take(limit)
        candidates.forEachIndexed { index, candidate ->
            if (generation != warpGeneration) return null
            val p = MmkvManager.decodeServerConfig(guid) ?: return null
            p.server = candidate.host
            p.serverPort = candidate.port.toString()
            p.mtu = candidate.mtu
            p.remoteDNS = candidate.dns
            MmkvManager.encodeServerConfig(guid, p)
            SilcoLaneSettings.selectWarpProfile(guid)
            _status.value = Status(
                Lane.WARP, connecting = true,
                message = str(context, R.string.silco_warp_connecting) +
                    " (${index + 1}/${candidates.size} · ${candidate.host}:${candidate.port})"
            )
            LogUtil.i(
                AppConfig.TAG,
                "SilcoConnect: WARP attempt ${index + 1}/${candidates.size} " +
                    "${candidate.host}:${candidate.port} mtu=${candidate.mtu} dns=${candidate.dns}"
            )
            // Same proof gate as Psiphon: fresh core (old one stopped
            // first) + START_SUCCESS + real traffic through the core.
            // First candidate gets longer (cold core + handshake).
            val ping = startCoreAndProve(
                context, startVpn,
                timeoutMs = if (index == 0) 15_000 else 10_000,
                probeDelayMs = 1_000
            )
            if (ping != null) {
                if (generation != warpGeneration) return null
                SilcoLaneSettings.setWarpLastGood(candidate.serialize())
                LogUtil.i(AppConfig.TAG, "SilcoConnect: WARP candidate proved ${candidate.serialize()}")
                return ping
            }
            LogUtil.w(AppConfig.TAG, "SilcoConnect: WARP candidate failed ${candidate.host}:${candidate.port}")
        }
        return null
    }

    private fun isUsableWarpProfile(p: ProfileItem): Boolean {
        if (p.configType != EConfigType.WIREGUARD) return false
        if (p.server.isNullOrBlank()) return false
        if (!isBase64Key32(p.secretKey) || !isBase64Key32(p.publicKey)) return false
        val addr = p.localAddress.orEmpty()
        if (!addr.contains("/32") || !addr.contains(".")) return false
        val r = p.reserved.orEmpty().split(",").map { it.trim().toIntOrNull() }
        if (r.size != 3 || r.any { it == null || it !in 0..255 } || r.all { it == 0 }) return false
        return true
    }

    private fun isBase64Key32(value: String?): Boolean = try {
        !value.isNullOrBlank() && Base64.decode(value, Base64.DEFAULT).size == 32
    } catch (e: Exception) {
        false
    }

    /** Core config generation parses reserved with toInt(); never feed it junk. */
    private fun sanitizeReserved(value: String?): String {
        val parts = value.orEmpty().split(",").map { it.trim().toIntOrNull() }
        return if (parts.size == 3 && parts.all { it != null && it in 0..255 }) {
            parts.joinToString(",")
        } else {
            "0,0,0"
        }
    }

    /**
     * Starts the VPN core for the currently selected profile and proves it:
     * returns the through-core ping only when (a) any previous core was
     * stopped and its SOCKS inbound really closed, (b) the daemon reported
     * START_SUCCESS (TUN established + core loop running), and (c) a real
     * HTTP request passed through the new core's SOCKS inbound and out the
     * selected outbound. Null on any failure, with the half-started service
     * stopped so the device is never left on a dead TUN.
     *
     * Why (a): CoreVpnService re-establishes the TUN on every start intent,
     * then startCoreLoop() refuses ("already running") and stopAllService()
     * kills TUN+core. Starting over a running core therefore disconnects
     * everything while the old code still claimed "connected".
     */
    suspend fun startCoreAndProve(context: Context, startVpn: () -> Unit, timeoutMs: Long = 60_000, probeDelayMs: Long = 2_000): Long? {
        // These lanes are whole-device VPN lanes; proxy-only mode would start
        // a core with no TUN and carry no device traffic at all.
        if (!SettingsManager.isVpnMode() && !SettingsManager.isRootMode()) {
            LogUtil.w(AppConfig.TAG, "SilcoConnect: forcing VPN mode for lane connect")
            MmkvManager.encodeSettings(AppConfig.PREF_MODE, AppConfig.VPN)
        }
        if (!stopExistingCore(context)) {
            LogUtil.e(AppConfig.TAG, "SilcoConnect: old core SOCKS inbound never closed; not starting over it")
            return null
        }
        val appContext = context.applicationContext
        val startResult = CompletableDeferred<String?>() // null = success, else failure text
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.getIntExtra("key", 0)) {
                    AppConfig.MSG_STATE_START_SUCCESS ->
                        if (!startResult.isCompleted) startResult.complete(null)
                    AppConfig.MSG_STATE_START_FAILURE ->
                        if (!startResult.isCompleted) {
                            startResult.complete(intent.getStringExtra("content") ?: "start failure")
                        }
                }
            }
        }
        val registered = runCatching {
            ContextCompat.registerReceiver(
                appContext, receiver,
                IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY),
                Utils.receiverFlags()
            )
        }.isSuccess
        var proven = false
        try {
            withContext(Dispatchers.Main) { startVpn() }
            val deadline = System.currentTimeMillis() + timeoutMs
            var coreUp = false
            var probesOk = 0
            while (System.currentTimeMillis() < deadline) {
                if (startResult.isCompleted) {
                    // Completed deferred: await returns immediately.
                    val err = startResult.await()
                    if (err != null) {
                        LogUtil.e(AppConfig.TAG, "SilcoConnect: core start failure: $err")
                        return null
                    }
                    coreUp = true
                }
                // Old core was verified down, so any SOCKS answer now is the
                // new core. Probe even before START_SUCCESS in case the
                // broadcast is lost, but then require two spaced proofs.
                val ping = probeThroughCoreSocks()
                if (ping != null) {
                    probesOk++
                    if (coreUp || !registered || probesOk >= 2) { proven = true; return ping }
                }
                delay(probeDelayMs)
            }
            LogUtil.e(AppConfig.TAG, "SilcoConnect: core proof timed out (coreUp=$coreUp probesOk=$probesOk)")
            return null
        } finally {
            if (registered) runCatching { appContext.unregisterReceiver(receiver) }
            // On failure leave no half-dead TUN behind; on success the
            // caller owns the running service.
            if (!proven) {
                runCatching { LauncherManager.stopService(context) }
            }
        }
    }


    /** Stops any running core and waits until its SOCKS inbound closes, so
     *  the next start is a fresh core instead of the already-running
     *  teardown path. True when nothing is listening (or never was). */
    private suspend fun stopExistingCore(context: Context): Boolean {
        val port = SettingsManager.getSocksPort()
        if (!isPortListening(port)) return true
        LauncherManager.stopService(context)
        val deadline = System.currentTimeMillis() + 12_000
        while (System.currentTimeMillis() < deadline) {
            delay(500)
            if (!isPortListening(port)) return true
        }
        return !isPortListening(port)
    }

    private fun isPortListening(port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 400) }
        true
    } catch (e: Exception) {
        false
    }

    /**
     * Waits for real traffic through the already-started core. Used to
     * gate the green "Service started successfully" toast: core-up alone
     * (WARP/Psiphon/Emergency) is not connected until traffic passes.
     */
    suspend fun awaitTrafficProof(timeoutMs: Long = 30_000): Long? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            probeThroughCoreSocks()?.let { return it }
            delay(2_000)
        }
        return null
    }

    /** Real request through the running core (SOCKS inbound) = tunnel proof. */
    private fun probeThroughCoreSocks(): Long? {
        val client = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", SettingsManager.getSocksPort())))
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .build()
        return try {
            val t0 = System.currentTimeMillis()
            client.newCall(Request.Builder().url("http://cp.cloudflare.com/generate_204").build())
                .execute().use { if (it.code != 204 && !it.isSuccessful) return null }
            System.currentTimeMillis() - t0
        } catch (e: Exception) {
            null
        }
    }

    fun disconnectWarp(context: Context) {
        warpGeneration++
        LogUtil.i(AppConfig.TAG, "SilcoConnect: WARP disconnect requested")
        LauncherManager.stopService(context)
        clear()
    }

    private data class WarpAccount(
        val privateKey: String,
        val peerPublicKey: String,
        val endpointHost: String,
        val addressV4: String,
        val addressV6: String,
        val reserved: List<Int>
    )

    private val warpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        // Whole-call cap (DNS+connect+read): per-phase timeouts alone let a
        // slow-drip response hold Emergency sync / WARP registration forever.
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    private fun warpApi(method: String, path: String, body: JSONObject?, token: String = ""): JSONObject? {
        val builder = Request.Builder()
            .url("https://api.cloudflareclient.com$path")
            .header("User-Agent", "okhttp/3.12.1")
            .header("CF-Client-Version", "a-6.10-2158")
        if (token.isNotEmpty()) builder.header("Authorization", "Bearer $token")
        val reqBody = body?.toString()?.toRequestBody("application/json".toMediaType())
        when (method) {
            "POST" -> builder.post(reqBody ?: return null)
            "PATCH" -> builder.patch(reqBody ?: return null)
            else -> builder.get()
        }
        return try {
            warpClient.newCall(builder.build()).execute().use { res ->
                if (!res.isSuccessful) { LogUtil.w(AppConfig.TAG, "WARP api $method $path HTTP ${res.code}"); return null }
                val json = JSONObject(res.body?.string().orEmpty())
                json.optJSONObject("result") ?: json
            }
        } catch (e: Exception) {
            null
        }
    }

    /** wgcf-style free WARP registration, ported from V2rayAG warp.dart. */
    private fun registerWarp(): WarpAccount? {
        val priv = ByteArray(32).also { SecureRandom().nextBytes(it) }
        priv[0] = (priv[0].toInt() and 248).toByte()
        priv[31] = ((priv[31].toInt() and 127) or 64).toByte()
        val pub = x25519PublicKey(priv)
        val created = warpApi(
            "POST", "/v0a2158/reg", JSONObject()
                .put("key", Base64.encodeToString(pub, Base64.NO_WRAP))
                .put("install_id", "")
                .put("fcm_token", "")
                .put("tos", Instant.now().toString())
                .put("model", "PC")
                .put("serial_number", UUID.randomUUID().toString())
                .put("locale", "en_US")
        ) ?: return null
        val id = created.optString("id")
        val token = created.optString("token")
        if (id.isEmpty() || token.isEmpty()) return null
        val enabled = warpApi("PATCH", "/v0a2158/reg/$id", JSONObject().put("warp_enabled", true), token)
            ?: return null
        val fin = warpApi("GET", "/v0a2158/reg/$id", null, token) ?: enabled
        if (fin.optBoolean("warp_enabled") != true && enabled.optBoolean("warp_enabled") != true) return null
        SilcoLaneSettings.onWarpRegistered(id, token)
        return try {
            val cfg = fin.getJSONObject("config")
            val peer = cfg.getJSONArray("peers").getJSONObject(0)
            val endpoint = peer.getJSONObject("endpoint")
            val addrs = cfg.getJSONObject("interface").getJSONObject("addresses")
            val reserved = try {
                val cid = Base64.decode(cfg.optString("client_id"), Base64.DEFAULT)
                if (cid.size >= 3) listOf(cid[0].toInt() and 0xff, cid[1].toInt() and 0xff, cid[2].toInt() and 0xff)
                else return null
            } catch (e: Exception) { return null }
            val host = endpoint.optString("v4").substringBefore(":").ifBlank { "162.159.192.1" }
            WarpAccount(
                privateKey = Base64.encodeToString(priv, Base64.NO_WRAP),
                peerPublicKey = peer.optString("public_key"),
                endpointHost = host,
                addressV4 = addrs.optString("v4").substringBefore("/"),
                addressV6 = addrs.optString("v6").substringBefore("/"),
                reserved = reserved
            ).takeIf { it.peerPublicKey.isNotBlank() && it.addressV4.isNotBlank() }
        } catch (e: Exception) {
            null
        }
    }

    /** RFC 7748 X25519 public key, pure Kotlin port of V2rayAG's. */
    private fun x25519PublicKey(privateKey: ByteArray): ByteArray {
        val k = privateKey.copyOf()
        k[0] = (k[0].toInt() and 248).toByte()
        k[31] = ((k[31].toInt() and 127) or 64).toByte()
        val p = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)
        val a24 = BigInteger.valueOf(121665)
        fun decode(b: ByteArray): BigInteger {
            var v = BigInteger.ZERO
            for (i in 31 downTo 0) v = v.shiftLeft(8) + BigInteger.valueOf(b[i].toLong() and 0xff)
            return v
        }
        val u = ByteArray(32).also { it[0] = 9 }
        val x1 = decode(u) and (BigInteger.ONE.shiftLeft(255) - BigInteger.ONE)
        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = x1
        var z3 = BigInteger.ONE
        var swap = 0
        val scalar = decode(k)
        for (t in 254 downTo 0) {
            val bit = if (scalar.testBit(t)) 1 else 0
            swap = swap xor bit
            if (swap == 1) {
                var tmp = x2; x2 = x3; x3 = tmp
                tmp = z2; z2 = z3; z3 = tmp
            }
            swap = bit
            val a = (x2 + z2).mod(p)
            val aa = (a * a).mod(p)
            val b = (x2 - z2).mod(p)
            val bb = (b * b).mod(p)
            val e = (aa - bb).mod(p)
            val c = (x3 + z3).mod(p)
            val d = (x3 - z3).mod(p)
            val da = (d * a).mod(p)
            val cb = (c * b).mod(p)
            x3 = ((da + cb) * (da + cb)).mod(p)
            z3 = (x1 * ((da - cb) * (da - cb)).mod(p)).mod(p)
            x2 = (aa * bb).mod(p)
            z2 = (e * ((aa + a24 * e).mod(p))).mod(p)
        }
        if (swap == 1) {
            var tmp = x2; x2 = x3; x3 = tmp
            tmp = z2; z2 = z3; z3 = tmp
        }
        var result = (x2 * z2.modPow(p - BigInteger.TWO, p)).mod(p)
        val out = ByteArray(32)
        for (i in 0 until 32) {
            out[i] = (result and BigInteger.valueOf(0xff)).toByte()
            result = result.shiftRight(8)
        }
        return out
    }

    // ── Emergency subscription ───────────────────────────────────────────

    /** Mother subscription in Alireza's sub repo; the app reads it live. */
    const val EMERGENCY_NAME = "Silco Emergency"
    const val EMERGENCY_URL =
        "https://cdn.jsdelivr.net/gh/alireza-spec/V2rayAGsub@main/sub.txt"
    const val EMERGENCY_SOURCES_URL =
        "https://cdn.jsdelivr.net/gh/alireza-spec/V2rayAGsub@main/sources.txt"
    const val EMERGENCY_REGISTRY_URL =
        "https://cdn.jsdelivr.net/gh/alireza-spec/V2rayAGsub@main/emergency-registry.txt"

    /** Superscript digits for the Emergency sub number: 1 -> ¹, 100 -> ¹⁰⁰. */
    fun superscript(number: Int): String {
        val digits = charArrayOf('⁰', '¹', '²', '³', '⁴', '⁵', '⁶', '⁷', '⁸', '⁹')
        return number.coerceAtLeast(1).toString().map { digits[it - '0'] }.joinToString("")
    }

    /**
     * Emergency config naming (Alireza's rule): keep only the initial part
     * of the server name, drop a trailing provider suffix such as
     * "-refgift_290795587_1798114098", then append the bracket with the
     * sub's permanent number, e.g. "Tun PRO 🇩🇪 (SilcoNG Emergency ¹)".
     * Nothing else in the config changes.
     */
    fun emergencyRemarks(original: String, subNumber: Int): String {
        var name = original.trim()
        // Drop an earlier bracket in any form (superscript, plain digits
        // or bare) so re-syncs never stack "(SilcoNG Emergency ¹) (… ²)".
        name = name.replace(
            Regex("""\s*\(SilcoNG Emergency(?:\s*[⁰¹²³⁴⁵⁶⁷⁸⁹0-9]+)?\)\s*$"""), ""
        ).trim()
        // Provider refgift junk in every position seen in the subs:
        // "Tun PRO 🇩🇪-refgift_290795587_1798114098|2GB|29D",
        // "Tun PRO - refgift_...", "Tun PRO_refgift...", "[refgift_...]".
        // Everything from the marker on is provider data, not the name.
        name = name.replace(
            Regex("""(?i)[\s\-_|\[(]*refgift(?=[_\d\s|\])]|$).*$"""), ""
        ).trim()
        // Everything after flag/emoji + dash is provider junk
        // ("Tun PRO 🇩🇪-something|2GB|29D" -> "Tun PRO 🇩🇪").
        name = name.replace(Regex("""(?<=[^\x00-\x7F])\s*-.*$"""), "").trim()
        name = name.replace(Regex("""-[A-Za-z]+_\d+_\d+(?:\|.*)?\s*$"""), "").trim()
        // Trailing separators left by the cuts above.
        name = name.trimEnd(' ', '-', '_', '|', '·', '•', '(', '[').trim()
        if (name.isBlank()) name = "Emergency Server"
        return "$name (SilcoNG Emergency ${superscript(subNumber)})"
    }

    /** Sub number already carried by an Emergency bracket, if any. */
    internal fun emergencyBracketNumber(remarks: String): Int? {
        val match = Regex("""\(SilcoNG Emergency\s*([⁰¹²³⁴⁵⁶⁷⁸⁹0-9]+)\)\s*$""")
            .find(remarks.trim()) ?: return null
        val superscriptDigits = "⁰¹²³⁴⁵⁶⁷⁸⁹"
        val plain = match.groupValues[1].map { ch ->
            val idx = superscriptDigits.indexOf(ch)
            if (idx >= 0) '0' + idx else ch
        }.joinToString("")
        return plain.toIntOrNull()?.takeIf { it > 0 }
    }

    /**
     * Permanent sub numbers live in emergency-registry.txt in the sub repo
     * ("<number>\t<url>" per line). A link keeps its number forever; new
     * subs continue after the highest number, never restart at 1. Links
     * missing from the registry continue after the highest known number
     * in mother-file order.
     */
    fun emergencyNumbers(links: List<String>, registryText: String?): Map<String, Int> {
        val registered = mutableMapOf<String, Int>()
        registryText?.lines()?.forEach { line ->
            val parts = line.trim().split(Regex("""\s+"""), limit = 2)
            val number = parts.getOrNull(0)?.toIntOrNull()
            val url = parts.getOrNull(1)?.trim()
            if (number != null && !url.isNullOrBlank()) registered[url] = number
        }
        var next = (registered.values.maxOrNull() ?: 0) + 1
        return links.associateWith { link -> registered[link] ?: next++ }
    }

    private fun renameEmergencyConfigs(guid: String, before: Set<String>, subNumber: Int) {
        MmkvManager.decodeServerList(guid)
            .forEach { serverGuid ->
                val profile = MmkvManager.decodeServerConfig(serverGuid) ?: return@forEach
                val isNew = serverGuid !in before
                // Legacy rows (imported before naming, or by a generic
                // subscription update) still carry refgift junk or a
                // plain-digit bracket: clean them too, keeping the sub
                // number their bracket already carries.
                val needsClean = profile.remarks.contains("refgift", ignoreCase = true) ||
                    Regex("""\(SilcoNG Emergency\s*[0-9]+\)\s*$""").containsMatchIn(profile.remarks.trim())
                if (!isNew && !needsClean) return@forEach
                val number = if (isNew) subNumber
                    else emergencyBracketNumber(profile.remarks) ?: subNumber
                val cleaned = emergencyRemarks(profile.remarks, number)
                if (cleaned != profile.remarks) {
                    profile.remarks = cleaned
                    MmkvManager.encodeServerConfig(serverGuid, profile)
                }
            }
    }

    /**
     * Creates the Emergency subscription record if missing and returns its
     * GUID, without any network work, so the UI can switch to the Emergency
     * tab immediately on tap while [syncEmergency] fetches the servers.
     */
    fun ensureEmergencySubscription(): String {
        val existing = MmkvManager.decodeSubscriptions()
            .firstOrNull { it.subscription.remarks == EMERGENCY_NAME }
        val guid = existing?.guid ?: Utils.getUuid()
        MmkvManager.encodeSubscription(
            guid,
            SubscriptionItem(
                remarks = EMERGENCY_NAME,
                url = EMERGENCY_URL,
                enabled = true,
                // syncEmergency is the only updater: a generic auto-update
                // would replace the renamed configs with the merged
                // file's raw refgift names and no superscript bracket.
                autoUpdate = false
            )
        )
        return guid
    }

    /**
     * The mother subscription contains many subscription links. Every link
     * is opened and all of its configs are collected under the single
     * "Silco Emergency" subscription (10 links x 10 configs = 100 configs).
     * The mother URL stays visible in the app's subscription settings, and
     * re-syncing re-reads the repo, so repo changes flow into the app.
     */
    fun syncEmergency(context: Context): String {
        LogUtil.i(AppConfig.TAG, "SilcoConnect: Emergency sync started")
        val guid = ensureEmergencySubscription()
        // Mother file lists the subscription links; sub.txt is the merged
        // fallback the repo workflow rebuilds every 6 hours.
        val mother = fetchText(EMERGENCY_SOURCES_URL) ?: fetchText(EMERGENCY_URL)
            ?: run {
                LogUtil.w(AppConfig.TAG, "SilcoConnect: Emergency mother subscription fetch failed")
                DataChangeBus.notify(DataChangeBus.Reason.SUBSCRIPTIONS)
                return str(context, R.string.silco_emergency_mother_failed)
            }
        val links = urlRegex.findAll(mother).map { it.value.trimEnd('.', ',', ')') }
            .filter { it != EMERGENCY_URL }.distinct().toList()
        val numbers = emergencyNumbers(links, fetchText(EMERGENCY_REGISTRY_URL))
        var total = 0
        var first = true
        // Configs written directly in the mother file, if any.
        val direct = mother.lines().filter { line ->
            listOf("vless://", "vmess://", "ss://", "trojan://", "hysteria2://", "hy2://")
                .any { line.trim().startsWith(it) }
        }
        if (direct.isNotEmpty()) {
            val before = MmkvManager.decodeServerList(guid).toSet()
            total += AngConfigManager.importBatchConfig(direct.joinToString("\n"), guid, false).first
            renameEmergencyConfigs(guid, before, numbers.values.minOrNull() ?: 1)
            first = false
        }
        val syncDeadline = System.currentTimeMillis() + 90_000
        for (link in links) {
            // Partial result beats a stuck screen: stop fetching new subs
            // after the deadline and report whatever already imported.
            if (System.currentTimeMillis() > syncDeadline) {
                LogUtil.w(AppConfig.TAG, "SilcoConnect: Emergency sync deadline hit, returning partial result")
                break
            }
            val text = fetchText(link) ?: continue
            val before = if (first) emptySet() else MmkvManager.decodeServerList(guid).toSet()
            total += AngConfigManager.importBatchConfig(text, guid, !first).first
            renameEmergencyConfigs(guid, before, numbers[link] ?: 1)
            first = false
        }
        if (first) {
            // Mother had no links and no direct configs: plain sub update.
            val cache = MmkvManager.decodeSubscriptions().firstOrNull { it.guid == guid }
            if (cache != null) AngConfigManager.updateConfigViaSub(cache)
            total = MmkvManager.decodeServerList(guid).size
        }
        val count = MmkvManager.decodeServerList(guid).size
        LogUtil.i(
            AppConfig.TAG,
            "SilcoConnect: Emergency sync finished, $count configs from ${links.size} subscriptions"
        )
        // Final explicit refresh so renamed configs show even if the last
        // storage write landed inside the collector's debounce window.
        DataChangeBus.notify(DataChangeBus.Reason.SERVERS)
        return if (count > 0) str(context, R.string.silco_emergency_ready, count, links.size)
        else str(context, R.string.silco_emergency_none)
    }

    private fun fetchText(url: String): String? = try {
        warpClient.newCall(
            Request.Builder().url(url).header("User-Agent", "SilcoNG").build()
        ).execute().use { res -> if (res.isSuccessful) res.body?.string() else null }
    } catch (e: Exception) {
        null
    }

    /** Removes the retired SilcoNG ready subscriptions; Emergency replaces them. */
    fun cleanupReadySubs() {
        // Legacy subscription names as stored by v1.0.0; data match, not UI text.
        val names = setOf("SilcoNG آماده ۱", "SilcoNG آماده ۲", "SilcoNG آماده ۳")
        val urls = setOf(
            "https://cdn.jsdelivr.net/gh/morpheusadam/free-vpn@main/best.txt",
            "https://cdn.jsdelivr.net/gh/MatinGhanbari/v2ray-configs@main/subscription/v2ray/super-sub.txt",
            "https://cdn.jsdelivr.net/gh/ebrasha/free-v2ray-public-list@main/vless_configs.txt",
            "https://raw.githubusercontent.com/morpheusadam/free-vpn/main/best.txt",
            "https://raw.githubusercontent.com/MatinGhanbari/v2ray-configs/main/subscription/v2ray/super-sub.txt",
            "https://raw.githubusercontent.com/ebrasha/free-v2ray-public-list/main/vless_configs.txt"
        )
        MmkvManager.decodeSubscriptions()
            .filter { it.subscription.remarks in names || it.subscription.url in urls }
            .forEach { MmkvManager.removeSubscription(it.guid) }
        removeKeylessWarpProfiles()
    }

    /** v1.0.0 left a keyless MASQUE "SilcoNG WARP" profile that could never
     *  connect; delete it so only the real registered WireGuard one remains. */
    fun removeKeylessWarpProfiles() {
        MmkvManager.decodeAllServerList()
            .filter { guid ->
                val profile = MmkvManager.decodeServerConfig(guid)
                profile?.remarks == WARP_REMARKS &&
                    (profile.configType != EConfigType.WIREGUARD || profile.secretKey.isNullOrBlank())
            }
            .forEach { MmkvManager.removeServer(it) }
    }

    // ── Subscription import helpers ──────────────────────────────────────

    private val urlRegex = Regex("""https?://[^\s"'<>]+""")

    /** Detects subscription links in pasted text; one sub per link. */
    fun importSubscriptionLinks(text: String): Int {
        val links = urlRegex.findAll(text).map { it.value.trimEnd('.', ',', ')') }
            .distinct().toList()
        var added = 0
        val existing = MmkvManager.decodeSubscriptions().map { it.subscription.url }.toSet()
        for (link in links) {
            if (link in existing) continue
            val name = try {
                java.net.URI(link).host ?: link
            } catch (e: Exception) { link }
            MmkvManager.encodeSubscription(
                Utils.getUuid(),
                SubscriptionItem(remarks = name, url = link, enabled = true, autoUpdate = true)
            )
            added++
        }
        LogUtil.i(AppConfig.TAG, "SilcoConnect: imported $added subscription links")
        if (added > 0) AngConfigManager.updateConfigViaSubAll()
        DataChangeBus.notify(DataChangeBus.Reason.SUBSCRIPTIONS)
        return added
    }

    fun createSubscriptionProfile(name: String, url: String): Boolean {
        if (name.isBlank() || !url.startsWith("http")) return false
        MmkvManager.encodeSubscription(
            Utils.getUuid(),
            SubscriptionItem(remarks = name.trim(), url = url.trim(), enabled = true, autoUpdate = true)
        )
        LogUtil.i(AppConfig.TAG, "SilcoConnect: subscription profile created")
        AngConfigManager.updateConfigViaSubAll()
        DataChangeBus.notify(DataChangeBus.Reason.SUBSCRIPTIONS)
        return true
    }

    private fun selectProfile(type: EConfigType, remarks: String, server: String, port: String) {
        val existing = MmkvManager.decodeAllServerList().firstOrNull {
            MmkvManager.decodeServerConfig(it)?.remarks == remarks
        }
        // Always rewrite: a stale profile from an older build (wrong port,
        // wrong type, leftover credentials) must never be reused as-is.
        val profile = (existing?.let { MmkvManager.decodeServerConfig(it) }
            ?: ProfileItem(configType = type)).apply {
            this.remarks = remarks
            this.server = server
            this.serverPort = port
            this.username = null
            this.password = null
        }
        val guid = if (existing != null && profile.configType == type) {
            MmkvManager.encodeServerConfig(existing, profile)
            existing
        } else {
            if (existing != null) MmkvManager.removeServer(existing)
            MmkvManager.encodeServerConfig("", profile.copy(configType = type))
        }
        MmkvManager.setSelectServer(guid)
    }

    const val PSIPHON_REMARKS = "SilcoNG Psiphon"
    const val WARP_REMARKS = "SilcoNG WARP"
}
