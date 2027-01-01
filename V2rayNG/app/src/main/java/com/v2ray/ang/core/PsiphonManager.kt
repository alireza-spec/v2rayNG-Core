package com.v2ray.ang.core

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import com.v2ray.ang.service.PsiphonService
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * SilcoNG Psiphon lane, ported from V2rayAG's PsiphonBridge.
 * Psiphon itself only opens local proxies (SOCKS 10818 / HTTP 10819);
 * the app's own Xray TUN layer carries the device traffic into it.
 */
object PsiphonManager {

    sealed interface State {
        data object Idle : State
        /** [attempt]/[total] are 1-based Wild Mode counters (0 = plain). */
        data class Connecting(
            val attempt: Int = 0,
            val total: Int = 0,
            val strategy: SilcoLaneSettings.PsiWildStrategy? = null
        ) : State
        data class Connected(val socksPort: Int, val httpPort: Int) : State
        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    private val _regions = MutableStateFlow<List<String>>(emptyList())
    val regions: StateFlow<List<String>> = _regions

    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var serviceMessenger: Messenger? = null
    @Volatile private var bound = false
    @Volatile private var generation = 0
    @Volatile private var pendingStart: (() -> Unit)? = null
    @Volatile private var appContext: Context? = null
    // Same leak as the service side: a counter whose onExiting
    // never arrives swallows the next real exit. Time-boxed instead.
    @Volatile private var expectedExitUntilMs = 0L
    @Volatile var egressRegion: String = ""
    // Ports Psiphon actually bound. If 10818/10819 were taken it binds
    // elsewhere; pointing the VPN core at the constants then blackholes
    // all traffic while the tunnel itself looks healthy.
    @Volatile private var actualSocksPort = 10818 // SOCKS_PORT
    @Volatile private var actualHttpPort = 10819 // HTTP_PORT
    @Volatile private var startedRegion: String? = null
    @Volatile private var currentAttempt: SilcoLaneSettings.PsiWildAttempt? = null
    @Volatile private var currentAttemptIndex = 0
    @Volatile private var currentAttemptTotal = 0
    @Volatile private var startedFingerprint: String? = null

    const val SOCKS_PORT = 10818
    const val HTTP_PORT = 10819

    // Built-in public sample bootstrap, same as V2rayAG / tunnel-core sample.
    private const val SPONSOR = "FFFFFFFFFFFFFFFF"
    private const val CHANNEL = "FFFFFFFFFFFFFFFF"
    private const val REMOTE_URL =
        "https://s3.amazonaws.com//psiphon/web/mjr4-p23r-puwl/server_list_compressed"
    private const val REMOTE_KEY =
        "MIICIDANBgkqhkiG9w0BAQEFAAOCAg0AMIICCAKCAgEAt7Ls+/39r+T6zNW7GiVpJfzq/xvL9SBH5rIFnk0RXYEYavax3WS6HOD35eTAqn8AniOwiH+DOkvgSKF2caqk/y1dfq47Pdymtwzp9ikpB1C5OfAysXzBiwVJlCdajBKvBZDerV1cMvRzCKvKwRmvDmHgphQQ7WfXIGbRbmmk6opMBh3roE42KcotLFtqp0RRwLtcBRNtCdsrVsjiI1Lqz/lH+T61sGjSjQ3CHMuZYSQJZo/KrvzgQXpkaCTdbObxHqb6/+i1qaVOfEsvjoiyzTxJADvSytVtcTjijhPEV6XskJVHE1Zgl+7rATr/pDQkw6DPCNBS1+Y6fy7GstZALQXwEDN/qhQI9kWkHijT8ns+i1vGg00Mk/6J75arLhqcodWsdeG/M/moWgqQAnlZAGVtJI1OgeF5fsPpXu4kctOfuZlGjVZXQNW34aOzm8r8S0eVZitPlbhcPiR4gT/aSMz/wd8lZlzZYsje/Jr8u/YtlwjjreZrGRmG8KMOzukV3lLmMppXFMvl4bxv6YFEmIuTsOhbLTwFgh7KYNjodLj/LsqRVfwz31PgWQFTEPICV7GCvgVlPRxnofqKSjgTWI4mxDhBpVcATvaoBl1L/6WLbFvBsoAUBItWwctO2xalKxF5szhGm8lccoc5MZr8kfE0uxMgsxz4er68iCID+rsCAQM="

    // Psiphon's public server-entry signing key (public half only).
    private const val SERVER_ENTRY_KEY =
        "sHuUVTWaRyh5pZwy4UguSgkwmBe0EHtJJkoF5WrxmvA="

    private val replyMessenger = Messenger(Handler(Looper.getMainLooper()) { msg ->
        if (msg.data.getInt(PsiphonService.KEY_GENERATION) != generation) return@Handler true
        when (msg.what) {
            PsiphonService.MSG_CONNECTING -> {
                if (_state.value is State.Connected) {
                    // Tunnel dropped and the engine is re-establishing
                    // (e.g. network change when the VPN came up). Surface
                    // it instead of claiming connected on a dead tunnel;
                    // SilcoConnect keeps the VPN and re-proves on return.
                    LogUtil.w(AppConfig.TAG, "Psiphon: tunnel reconnecting")
                    _state.value = State.Connecting(
                        currentAttemptIndex, currentAttemptTotal, currentAttempt?.strategy
                    )
                    SilcoConnect.onPsiphonReconnecting(appContext)
                } else {
                    _state.value = State.Connecting(
                        currentAttemptIndex, currentAttemptTotal, currentAttempt?.strategy
                    )
                }
            }
            PsiphonService.MSG_CONNECTED -> {
                actualSocksPort = msg.data.getInt(PsiphonService.KEY_SOCKS, actualSocksPort)
                actualHttpPort = msg.data.getInt(PsiphonService.KEY_HTTP, actualHttpPort)
                LogUtil.i(AppConfig.TAG, "Psiphon: tunnel connected (socks=$actualSocksPort http=$actualHttpPort)")
                _state.value = State.Connected(actualSocksPort, actualHttpPort)
                SilcoConnect.onPsiphonTunnelBack(appContext, actualHttpPort)
            }
            PsiphonService.MSG_PORTS -> {
                actualSocksPort = msg.data.getInt(PsiphonService.KEY_SOCKS, actualSocksPort)
                actualHttpPort = msg.data.getInt(PsiphonService.KEY_HTTP, actualHttpPort)
                if (_state.value is State.Connected) _state.value = State.Connected(actualSocksPort, actualHttpPort)
            }
            PsiphonService.MSG_REGIONS ->
                _regions.value = msg.data.getStringArrayList(PsiphonService.KEY_REGIONS)?.toList().orEmpty()
            PsiphonService.MSG_FAILED -> {
                val wasConnected = _state.value is State.Connected
                _state.value = State.Failed(msg.data.getString(PsiphonService.KEY_MESSAGE) ?: "Psiphon failed")
                if (wasConnected) SilcoConnect.onPsiphonTunnelLost(appContext)
            }
            PsiphonService.MSG_EXITING -> onServiceExited()
        }
        true
    })

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            // Bind completing after a stop (pending start cleared,
            // state Idle) must not resurrect a messenger to a
            // service that is being torn down: the next start
            // would send into a dead binder and fail the lane.
            if (pendingStart == null && _state.value is State.Idle) {
                serviceMessenger = null
                return
            }
            serviceMessenger = Messenger(binder)
            pendingStart?.invoke(); pendingStart = null
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            serviceMessenger = null; bound = false; onServiceExited()
        }
    }

    private fun onServiceExited() {
        if (System.currentTimeMillis() < expectedExitUntilMs) {
            expectedExitUntilMs = 0L
            return
        }
        startedRegion = null; currentAttempt = null
        if (_state.value is State.Connected || _state.value is State.Connecting) {
            _state.value = State.Idle
            SilcoConnect.onPsiphonTunnelLost(appContext)
        }
    }

    fun start(
        context: Context,
        region: String = egressRegion,
        attempt: SilcoLaneSettings.PsiWildAttempt? = null,
        attemptIndex: Int = 0,
        attemptTotal: Int = 0
    ) {
        appContext = context.applicationContext
        egressRegion = region
        // Bump synchronously: a stop() landing before the queued
        // start runs must win, not be overwritten by it (tunnel
        // starting after the user disconnected / switched lane).
        val gen = ++generation
        executor.execute {
            if (gen != generation) return@execute
            if (attemptIndex <= 1 && serviceMessenger != null && _state.value is State.Connected
                && startedRegion == region
                && startedFingerprint == SilcoLaneSettings.psiConfigFingerprint()) return@execute
            currentAttempt = attempt; currentAttemptIndex = attemptIndex; currentAttemptTotal = attemptTotal
            actualSocksPort = SilcoLaneSettings.psiSocksPort()
            actualHttpPort = SilcoLaneSettings.psiHttpPort()
            startedRegion = region
            startedFingerprint = SilcoLaneSettings.psiConfigFingerprint()
            _state.value = State.Connecting(attemptIndex, attemptTotal, attempt?.strategy)
            LogUtil.i(AppConfig.TAG, "Psiphon: tunnel starting via :psiphon process gen=$gen")
            val sendStart = {
                val m = Message.obtain(null, PsiphonService.MSG_START)
                m.replyTo = replyMessenger
                m.data = Bundle().apply {
                    putInt(PsiphonService.KEY_GENERATION, gen)
                    putString(PsiphonService.KEY_CONFIG, buildConfig())
                    putInt(PsiphonService.KEY_SOCKS, actualSocksPort)
                    putInt(PsiphonService.KEY_HTTP, actualHttpPort)
                }
                runCatching { serviceMessenger?.send(m) }.onFailure {
                    _state.value = State.Failed(it.message ?: "Psiphon start failed")
                }
                Unit
            }
            if (serviceMessenger != null) sendStart() else {
                pendingStart = sendStart
                val intent = Intent(context, PsiphonService::class.java)
                runCatching { context.startForegroundService(intent) }
                bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
                if (!bound) _state.value = State.Failed("Psiphon service bind failed")
            }
        }
    }

    /** Cancels the Psiphon foreground notification right now, from
     *  any process: same package, same notification id. */
    fun cancelNotification(context: Context?) {
        val ctx = context?.applicationContext ?: appContext ?: return
        runCatching {
            (ctx.getSystemService(Context.NOTIFICATION_SERVICE)
                as? android.app.NotificationManager)
                ?.cancel(AppConfig.PSIPHON_NOTIFICATION_ID)
        }
    }

    fun stop() {
        // Synchronous first: generation bump, notification cancel,
        // unbind and stopService must land before any other lane
        // (config/WARP/Smart) shows its own notification. The old
        // executor-queued stop left a stale "SilcoNG / Psiphon"
        // notification beside a normal Germany TLS connection
        // (phone screenshot 2026-12-29), because a bound service
        // ignores stopService until unbound.
        generation++
        val gen = generation
        cancelNotification(appContext)
        val messenger = serviceMessenger
        serviceMessenger = null
        pendingStart = null
        if (bound) {
            runCatching { appContext?.unbindService(connection) }
            bound = false
        }
        appContext?.let { ctx ->
            runCatching { ctx.stopService(Intent(ctx, PsiphonService::class.java)) }
        }
        startedRegion = null; currentAttempt = null
        currentAttemptIndex = 0; currentAttemptTotal = 0
        _state.value = State.Idle
        executor.execute {
            // A start issued after this stop supersedes it: its
            // MSG_START replaces the tunnel in the service, and
            // this stale MSG_STOP must not kill the new tunnel
            // (stop -> Psiphon again / Smart stage retry race).
            if (gen != generation) return@execute
            if (messenger != null) {
                expectedExitUntilMs = System.currentTimeMillis() + 20_000
                val m = Message.obtain(null, PsiphonService.MSG_STOP)
                m.data = Bundle().apply { putInt(PsiphonService.KEY_GENERATION, gen) }
                runCatching { messenger.send(m) }
            }
            appContext?.let { ctx ->
                runCatching { ctx.stopService(Intent(ctx, PsiphonService::class.java)) }
            }
            cancelNotification(appContext)
        }
    }

    fun buildConfig(): String {
        val dir = File(appContext!!.filesDir, "psiphon").apply { mkdirs() }
        val config = JSONObject()
            .put("PropagationChannelId", CHANNEL)
            .put("SponsorId", SPONSOR)
            .put("DataStoreDirectory", dir.absolutePath)
            .put("RemoteServerListUrl", REMOTE_URL)
            .put("RemoteServerListDownloadFilename", "server_list_compressed")
            .put("RemoteServerListSignaturePublicKey", REMOTE_KEY)
            .put("ServerEntrySignaturePublicKey", SERVER_ENTRY_KEY)
            .put("LocalSocksProxyPort", SOCKS_PORT)
            .put("LocalHttpProxyPort", HTTP_PORT)
            .put("TunnelPoolSize", 1)
            .put("ConnectionWorkerPoolSize", 60)
            .put("EstablishTunnelTimeoutSeconds", 120)
            .put("EmitDiagnosticNotices", true)
            // MEEK dies when the TUN layer comes up; direct transports only,
            // same rule as V2rayAG's VPN mode.
            .put(
                "LimitTunnelProtocols", JSONArray(
                    listOf(
                        "SSH", "OSSH", "TLS-OSSH", "QUIC-OSSH",
                        "SHADOWSOCKS-OSSH", "FRONTED-MEEK-OSSH"
                    )
                )
            )
        if (egressRegion.isNotBlank()) config.put("EgressRegion", egressRegion)
        // User settings (region, transport, inproxy, fragment, ports,
        // timeouts, upstream) override the defaults above; a Wild attempt
        // then overrides transport/inproxy/fragment/pool/workers/timeout.
        SilcoLaneSettings.applyPsiphonConfig(config, currentAttempt)
        return config.toString()
    }

}
