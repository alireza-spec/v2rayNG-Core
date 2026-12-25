package com.v2ray.ang.core

import android.content.Context
import ca.psiphon.PsiphonTunnel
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
object PsiphonManager : PsiphonTunnel.HostService {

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
    @Volatile private var tunnel: PsiphonTunnel? = null
    @Volatile private var appContext: Context? = null
    @Volatile private var expectedExits = 0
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

    fun start(
        context: Context,
        region: String = egressRegion,
        attempt: SilcoLaneSettings.PsiWildAttempt? = null,
        attemptIndex: Int = 0,
        attemptTotal: Int = 0
    ) {
        appContext = context.applicationContext
        egressRegion = region
        executor.execute {
            try {
                // Already tunnelled for this region: keep it. Restarting a
                // working tunnel on every connect tap only drops traffic.
                // A Wild retry (attemptIndex > 1) always restarts: the live
                // tunnel is the one that just failed its traffic proof.
                if (attemptIndex <= 1 && tunnel != null && _state.value is State.Connected
                    && startedRegion == region
                    && startedFingerprint == SilcoLaneSettings.psiConfigFingerprint()
                ) {
                    return@execute
                }
                currentAttempt = attempt
                currentAttemptIndex = attemptIndex
                currentAttemptTotal = attemptTotal
                tunnel?.let { expectedExits++; runCatching { it.stop() } }
                tunnel = null
                actualSocksPort = SilcoLaneSettings.psiSocksPort()
                actualHttpPort = SilcoLaneSettings.psiHttpPort()
                startedRegion = region
                startedFingerprint = SilcoLaneSettings.psiConfigFingerprint()
                LogUtil.i(
                    AppConfig.TAG,
                    "Psiphon: tunnel starting" +
                        if (attemptTotal > 0) {
                            " (wild $attemptIndex/$attemptTotal ${attempt?.strategy})"
                        } else ""
                )
                _state.value = State.Connecting(attemptIndex, attemptTotal, attempt?.strategy)
                // CI renames Psiphon's gomobile lib to libpsiphon.so (the
                // libgojni.so name belongs to libv2ray; sharing it left
                // psi.Psi without natives). Load it explicitly first so a
                // missing/renamed lib fails here with a clear log instead
                // of poisoning PsiphonTunnel's class initializer, after
                // which every retry is NoClassDefFoundError.
                try {
                    System.loadLibrary("psiphon")
                } catch (e: Throwable) {
                    LogUtil.e(AppConfig.TAG, "Psiphon: libpsiphon.so load failed", e)
                    _state.value = State.Failed(
                        AppLocaleManager.localizedContext(context)
                            .getString(R.string.silco_psiphon_start_failed)
                    )
                    return@execute
                }
                val t = PsiphonTunnel.newPsiphonTunnel(this)
                tunnel = t
                t.startTunneling("")
            } catch (e: Throwable) {
                LogUtil.e(AppConfig.TAG, "Psiphon start failed", e)
                _state.value = State.Failed(e.message ?: AppLocaleManager.localizedContext(context)
                    .getString(R.string.silco_psiphon_start_failed))
            }
        }
    }

    fun stop() {
        executor.execute {
            // Only count an exit we actually caused; counting a stop with no
            // tunnel swallows the next real (unexpected) exit.
            if (tunnel != null) expectedExits++
            runCatching { tunnel?.stop() }
            tunnel = null
            startedRegion = null
            currentAttempt = null
            currentAttemptIndex = 0
            currentAttemptTotal = 0
            _state.value = State.Idle
        }
    }

    override fun getContext(): Context = appContext!!

    override fun getPsiphonConfig(): String {
        val dir = File(appContext!!.filesDir, "psiphon").apply { mkdirs() }
        val config = JSONObject()
            .put("PropagationChannelId", CHANNEL)
            .put("SponsorId", SPONSOR)
            .put("DataStoreDirectory", dir.absolutePath)
            .put("RemoteServerListUrl", REMOTE_URL)
            .put("RemoteServerListDownloadFilename", "server_list_compressed")
            .put("RemoteServerListSignaturePublicKey", REMOTE_KEY)
            .put("LocalSocksProxyPort", SOCKS_PORT)
            .put("LocalHttpProxyPort", HTTP_PORT)
            .put("TunnelPoolSize", 3)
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

    override fun onConnecting() {
        if (tunnel == null) return // stale callback from a stopped tunnel
        if (_state.value !is State.Connected) {
            _state.value = State.Connecting(
                currentAttemptIndex, currentAttemptTotal, currentAttempt?.strategy
            )
        }
    }

    override fun onConnected() {
        if (tunnel == null) return // stale callback; never resurrect a claim
        // Tunnel up only. Device-connected is claimed by SilcoConnect after
        // the VPN core proves traffic through this SOCKS port.
        LogUtil.i(AppConfig.TAG, "Psiphon: tunnel connected (socks=$actualSocksPort http=$actualHttpPort)")
        _state.value = State.Connected(actualSocksPort, actualHttpPort)
    }

    override fun onListeningSocksProxyPort(port: Int) {
        if (port > 0) actualSocksPort = port
        if (_state.value is State.Connected) _state.value = State.Connected(actualSocksPort, actualHttpPort)
    }

    override fun onListeningHttpProxyPort(port: Int) {
        if (port > 0) actualHttpPort = port
        if (_state.value is State.Connected) _state.value = State.Connected(actualSocksPort, actualHttpPort)
    }
    override fun onStartedWaitingForNetworkConnectivity() {}

    override fun onAvailableEgressRegions(regions: MutableList<String>) {
        _regions.value = regions.toList()
    }

    override fun onDiagnosticMessage(message: String) {
        LogUtil.i(AppConfig.TAG, "Psiphon: $message")
    }

    override fun onUpstreamProxyError(message: String) {
        LogUtil.w(AppConfig.TAG, "Psiphon: upstream proxy error: $message")
        val wasConnected = _state.value is State.Connected
        _state.value = State.Failed(message)
        if (wasConnected) SilcoConnect.onPsiphonTunnelLost(appContext)
    }

    override fun onExiting() {
        if (expectedExits > 0) {
            expectedExits--
            return
        }
        tunnel = null
        startedRegion = null
        currentAttempt = null
        LogUtil.w(AppConfig.TAG, "Psiphon: tunnel exited unexpectedly")
        if (_state.value is State.Connected || _state.value is State.Connecting) {
            _state.value = State.Idle
            // Unexpected tunnel death under a live VPN: clear the connected
            // claim and stop the TUN pointing at the dead SOCKS outbound.
            SilcoConnect.onPsiphonTunnelLost(appContext)
        }
    }

}
