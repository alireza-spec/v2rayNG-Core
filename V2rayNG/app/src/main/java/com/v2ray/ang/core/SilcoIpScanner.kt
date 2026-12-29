package com.v2ray.ang.core

import android.content.Context
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.util.JsonUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.random.Random

/**
 * IP scanner for WireGuard, MASQUE and custom ports, beside the CDN
 * clean-IP scan. Every listed address answered a real probe in that
 * scan: WireGuard/MASQUE are verified through the core with the
 * selected config of that type (real handshake + delay request, the
 * stored config is never mutated), MASQUE without a selected config
 * falls back to a real TLS handshake to the MASQUE endpoint name,
 * and custom ports use a real TCP connect. Bounded concurrency and
 * candidate counts keep a weak phone light; scans are cancellable.
 */
object SilcoIpScanner {

    enum class Kind { WIREGUARD, MASQUE, CUSTOM_PORT }

    /** Why a scan did not run; UI shows [stringRes], never a silent
     *  fallback to built-in ranges or a default port. */
    enum class ScanError(val stringRes: Int) {
        INVALID_TARGETS(R.string.silco_scan_invalid_targets),
        INVALID_PORT(R.string.silco_scan_invalid_port),
        NO_CONFIG(R.string.silco_scan_need_wg)
    }

    data class Hit(
        val ip: String,
        val ms: Long,
        val verified: Boolean,
        /** Custom-port scans carry the probed port; 0 otherwise. */
        val port: Int = 0
    ) {
        /** What a tap copies: ip:port for custom-port hits. */
        val copyText: String get() = if (port > 0) "$ip:$port" else ip
    }

    // Cloudflare WARP WireGuard endpoint blocks.
    private val WG_RANGES = listOf("162.159.192.0/22", "188.114.96.0/22")

    // Cloudflare MASQUE endpoint blocks.
    private val MASQUE_RANGES = listOf("162.159.198.0/23", "188.114.96.0/22")

    private const val MASQUE_SNI = "cloudflareaccess.com"
    private const val TCP_TIMEOUT_MS = 3_000
    private const val CORE_TIMEOUT_MS = 15_000L

    /** Explicit IPs and CIDRs from pasted text. */
    fun parseTargets(text: String): Pair<List<String>, List<String>> {
        val ips = mutableListOf<String>()
        for (raw in text.split(Regex("[\\s,;]+"))) {
            val token = raw.trim().trim('[', ']')
            if (token.isEmpty() || '/' in token) continue
            if (SilcoCdnFronting.isIpv4(token)) ips += token
        }
        return ips.distinct() to SilcoCdnFronting.parseCidrs(text)
    }

    /** Tokens that are neither a valid IPv4 nor a valid CIDR. */
    fun invalidTokens(text: String): List<String> =
        text.split(Regex("[\\s,;]+"))
            .map { it.trim().trim('[', ']') }
            .filter { it.isNotEmpty() }
            .filter { token ->
                if ('/' in token) {
                    val ip = token.substringBefore('/')
                    val prefix = token.substringAfter('/', "").toIntOrNull()
                    !(SilcoCdnFronting.isIpv4(ip) && prefix != null &&
                        prefix in 8..32)
                } else {
                    !SilcoCdnFronting.isIpv4(token)
                }
            }

    /** Null when the scan may run; the error to show otherwise. */
    fun validate(kind: Kind, port: Int, userText: String): ScanError? = when {
        kind == Kind.CUSTOM_PORT && port !in 1..65535 ->
            ScanError.INVALID_PORT
        invalidTokens(userText).isNotEmpty() ->
            ScanError.INVALID_TARGETS
        else -> null
    }

    private fun candidates(
        kind: Kind,
        userText: String,
        count: Int
    ): List<String> {
        val (explicit, userRanges) = parseTargets(userText)
        // Core-verified probes are expensive: explicit lists are
        // capped harder for WG/MASQUE than for plain TCP connects.
        val cap = when (kind) {
            Kind.CUSTOM_PORT -> 200
            else -> 64
        }
        val picked = LinkedHashSet(explicit.take(cap))
        // Explicit IPs and CIDRs are both honoured: CIDR samples
        // fill the remaining slots instead of being dropped when
        // explicit IPs are present (and vice versa).
        val ranges = userRanges.ifEmpty {
            if (explicit.isNotEmpty()) emptyList() else when (kind) {
                Kind.WIREGUARD -> WG_RANGES
                Kind.MASQUE -> MASQUE_RANGES
                Kind.CUSTOM_PORT -> SilcoCdnFronting.CF_RANGES
            }
        }
        val target = when {
            ranges.isEmpty() -> picked.size
            explicit.isEmpty() -> count
            else -> minOf(cap, maxOf(count, picked.size + count / 2))
        }
        val random = Random(System.nanoTime())
        var guard = 0
        while (picked.size < target && guard++ < target * 40) {
            picked += SilcoCdnFronting.pickWeightedIp(ranges, random)
        }
        return picked.toList()
    }

    /** Selected profile guid when it matches [kind], else null. */
    fun selectedGuidFor(kind: Kind): String? {
        val guid = MmkvManager.getSelectServer() ?: return null
        val profile = MmkvManager.decodeServerConfig(guid) ?: return null
        val wanted = when (kind) {
            Kind.WIREGUARD -> EConfigType.WIREGUARD
            Kind.MASQUE -> EConfigType.MASQUE
            Kind.CUSTOM_PORT -> return null
        }
        return guid.takeIf { profile.configType == wanted }
    }

    /**
     * Applies [ip] as the server address of the selected config of
     * this kind (port unchanged). False when no matching config is
     * selected; the caller then copies the address instead.
     */
    fun applyToSelected(kind: Kind, ip: String): Boolean {
        val guid = selectedGuidFor(kind) ?: return false
        val profile = MmkvManager.decodeServerConfig(guid) ?: return false
        if (MmkvManager.isShareLockedProfile(profile)) return false
        profile.server = ip
        MmkvManager.encodeServerConfig(guid, profile)
        return true
    }

    suspend fun scan(
        context: Context,
        kind: Kind,
        port: Int,
        userText: String,
        onError: (ScanError) -> Unit = {},
        onProgress: (done: Int, total: Int, hits: List<Hit>) -> Unit
    ): List<Hit> {
        validate(kind, port, userText)?.let { error ->
            onError(error)
            return emptyList()
        }
        val count = when (kind) {
            Kind.WIREGUARD -> 32
            Kind.MASQUE -> 64
            Kind.CUSTOM_PORT -> 160
        }
        val targets = candidates(kind, userText, count)
        if (targets.isEmpty()) return emptyList()

        // Core-verified template for WG/MASQUE: the selected config's
        // speedtest JSON with only the endpoint address swapped per
        // candidate. The stored profile is never touched.
        val template: String? = when (kind) {
            Kind.CUSTOM_PORT -> null
            else -> selectedGuidFor(kind)?.let { guid ->
                CoreConfigManager.getV2rayConfig4Speedtest(context, guid)
                    .takeIf { it.status }?.content
            }
        }
        if (kind == Kind.WIREGUARD && template == null) {
            onError(ScanError.NO_CONFIG)
            return emptyList()
        }

        val hits = mutableListOf<Hit>()
        var done = 0
        val concurrency = when (kind) {
            Kind.WIREGUARD -> 4
            Kind.MASQUE -> if (template != null) 4 else 16
            Kind.CUSTOM_PORT -> 24
        }
        val probeCapMs = when (kind) {
            Kind.CUSTOM_PORT -> TCP_TIMEOUT_MS + 1_000L
            Kind.MASQUE -> if (template != null) CORE_TIMEOUT_MS
                else 2L * TCP_TIMEOUT_MS + 1_000L
            Kind.WIREGUARD -> CORE_TIMEOUT_MS
        }
        // Probes run detached: a native measure stuck past its cap
        // (or a scan the user cancels) must not wedge awaitAll. The
        // semaphore permit is held by the probe itself until it
        // truly returns, so abandoned probes still count against
        // concurrency; queueing for a permit is not probe time and
        // is bounded separately by the batch's waves.
        val semaphore = Semaphore(concurrency)
        val probeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val waves = (targets.size + concurrency - 1) / concurrency
        val queueWaitMs = waves.coerceAtLeast(1) * probeCapMs + probeCapMs
        try {
        coroutineScope {
            targets.map { ip ->
                async(Dispatchers.IO) {
                    currentCoroutineContext().ensureActive()
                    val started = CompletableDeferred<Unit>()
                    val probe = probeScope.async {
                        semaphore.withPermit {
                            started.complete(Unit)
                            when (kind) {
                                Kind.CUSTOM_PORT -> tcpProbe(ip, port)
                                Kind.WIREGUARD -> template?.let {
                                    coreProbe(it, kind, ip)
                                }
                                Kind.MASQUE -> template?.let {
                                    coreProbe(it, kind, ip)
                                } ?: tlsProbe(ip, 443)
                            }
                        }
                    }
                    val probeStarted = withTimeoutOrNull(queueWaitMs) {
                        started.await()
                        true
                    } ?: false
                    val hit = if (!probeStarted) {
                        probe.cancel()
                        null
                    } else {
                        withTimeoutOrNull(probeCapMs) { probe.await() }
                            ?: run {
                                probe.cancel()
                                null
                            }
                    }
                    synchronized(hits) {
                        if (hit != null) hits += hit
                        done++
                        if (done % 4 == 0 || done == targets.size) {
                            onProgress(
                                done, targets.size,
                                hits.sortedBy { it.ms }
                            )
                        }
                    }
                }
            }.awaitAll()
        }
        } finally {
            // Queued probes never start after finish/cancel; a probe
            // already inside native code ignores this and ends alone.
            probeScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
        return hits.sortedBy { it.ms }
    }

    /** Real TCP connect to ip:port; latency or null. */
    private fun tcpProbe(ip: String, port: Int): Hit? {
        if (port !in 1..65535) return null
        val started = System.currentTimeMillis()
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(ip, port), TCP_TIMEOUT_MS)
            }
            Hit(ip, System.currentTimeMillis() - started, verified = true, port = port)
        } catch (_: Exception) {
            null
        }
    }

    /** Real TLS handshake to the MASQUE endpoint name on [ip]:443. */
    private fun tlsProbe(ip: String, port: Int): Hit? {
        val started = System.currentTimeMillis()
        var socket: SSLSocket? = null
        return try {
            socket = SSLSocketFactory.getDefault().createSocket() as SSLSocket
            socket.connect(InetSocketAddress(ip, port), TCP_TIMEOUT_MS)
            socket.soTimeout = TCP_TIMEOUT_MS
            val params = socket.sslParameters
            params.serverNames = listOf(SNIHostName(MASQUE_SNI))
            // Verify the certificate is actually for the MASQUE
            // endpoint name: without endpoint identification any
            // valid cert for any name answered the probe. The hit
            // stays labelled TLS-only (verified=false): a handshake
            // is not a MASQUE session.
            params.endpointIdentificationAlgorithm = "HTTPS"
            params.applicationProtocols = arrayOf("h2", "http/1.1")
            socket.sslParameters = params
            socket.startHandshake()
            Hit(ip, System.currentTimeMillis() - started, verified = false)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { socket?.close() }
        }
    }

    /**
     * Real handshake + delay request through the core, using the
     * selected config with its endpoint address swapped to [ip].
     */
    private fun coreProbe(template: String, kind: Kind, ip: String): Hit? {
        val config = swapEndpoint(template, kind, ip) ?: return null
        // Blocking native call; the caller's detached wrapper owns
        // the timeout/abandonment, a withTimeoutOrNull here could
        // not interrupt it anyway.
        val ms = CoreNativeManager.measureOutboundDelay(
            config, SettingsManager.getDelayTestUrl()
        )
        return if (ms > 0) Hit(ip, ms, verified = true) else null
    }

    private fun swapEndpoint(template: String, kind: Kind, ip: String): String? {
        val root = JsonUtil.parseString(template)
            ?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val outbounds = root.getAsJsonArray("outbounds") ?: return null
        var swapped = false
        for (element in outbounds) {
            val outbound = element.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            // Only the exit outbound (tag "proxy") gets the candidate
            // address. Chain hops and policy-group members keep their
            // real endpoints; rewriting every WG/MASQUE outbound
            // tested a config that was never the selected one.
            if (outbound.get("tag")?.asString != AppConfig.TAG_PROXY) continue
            val protocol = outbound.get("protocol")?.asString?.lowercase()
            val settings = outbound.getAsJsonObject("settings") ?: continue
            when (kind) {
                Kind.WIREGUARD -> if (protocol == "wireguard") {
                    val peers = settings.getAsJsonArray("peers") ?: continue
                    // Several peers each keep their own endpoint;
                    // pointing them all at one candidate would test a
                    // config that is not the selected one.
                    val withEndpoint = peers.mapNotNull { peerElement ->
                        peerElement.takeIf { it.isJsonObject }?.asJsonObject
                            ?.takeIf { it.get("endpoint")?.asString?.isNotBlank() == true }
                    }
                    if (withEndpoint.size != 1) continue
                    val peer = withEndpoint.single()
                    val endpoint = peer.get("endpoint").asString
                    val port = endpoint.substringAfterLast(':', "").toIntOrNull()
                    if (port == null || port !in 1..65535) continue
                    peer.addProperty("endpoint", "$ip:$port")
                    swapped = true
                }
                Kind.MASQUE -> if (protocol == "masque") {
                    settings.addProperty("address", ip)
                    swapped = true
                }
                Kind.CUSTOM_PORT -> Unit
            }
        }
        return if (swapped) root.toString() else null
    }
}
