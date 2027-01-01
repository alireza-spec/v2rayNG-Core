package com.v2ray.ang.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import ca.psiphon.PsiphonTunnel
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.util.LogUtil
import java.util.concurrent.Executors

/**
 * Owns the Psiphon tunnel in the :psiphon process so its Go runtime
 * never coexists with Xray's in one process (v1.0.3 instant crash).
 * Main process talks to it via Messenger; config JSON is fully
 * resolved by PsiphonManager (MMKV is not trusted cross-process).
 */
class PsiphonService : Service(), PsiphonTunnel.HostService {
    companion object {
        const val MSG_START = 1
        const val MSG_STOP = 2
        const val MSG_CONNECTING = 11
        const val MSG_CONNECTED = 12
        const val MSG_FAILED = 13
        const val MSG_EXITING = 14
        const val MSG_REGIONS = 15
        const val MSG_PORTS = 16
        const val KEY_CONFIG = "config"
        const val KEY_GENERATION = "generation"
        const val KEY_SOCKS = "socks"
        const val KEY_HTTP = "http"
        const val KEY_MESSAGE = "message"
        const val KEY_REGIONS = "regions"

        /** One candidate underlying network, reduced to what the
         *  choice needs so it can be unit-tested without Android. */
        data class UnderlyingCandidate(
            val id: Long,
            val isVpn: Boolean,
            val hasInternet: Boolean,
            val validated: Boolean,
            /** Lower is better: ethernet 0, wifi 1, cellular 2, other 3. */
            val transportRank: Int
        )

        /**
         * The network Psiphon's own sockets must use: a real
         * non-VPN internet network, validated first, then the
         * fastest transport. Never the VPN itself -- binding to it
         * would loop the tunnel into its own TUN, and the VPN
         * coming up is what killed the first tunnel on the phone.
         */
        fun chooseUnderlyingNetwork(
            candidates: List<UnderlyingCandidate>
        ): UnderlyingCandidate? = candidates
            .filter { !it.isVpn && it.hasInternet }
            .minWithOrNull(
                compareBy<UnderlyingCandidate> { if (it.validated) 0 else 1 }
                    .thenBy { it.transportRank }
                    .thenBy { it.id }
            )
    }

    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var tunnel: PsiphonTunnel? = null
    @Volatile private var configJson: String = "{}"
    @Volatile private var generation: Int = 0
    @Volatile private var replyTo: Messenger? = null
    @Volatile private var socksPort = 10818
    @Volatile private var httpPort = 10819
    @Volatile private var startRequested = false
    // Window in which an onExiting belongs to a tunnel we stopped
    // ourselves. A counter leaked forever when stop() never produced
    // onExiting (hang/kill), swallowing the next real unexpected exit.
    @Volatile private var expectedExitUntilMs = 0L
    private fun markExpectedExit() {
        expectedExitUntilMs = System.currentTimeMillis() + 20_000
    }

    // Underlying-network binding for this :psiphon process. The app
    // package is excluded from its own VPN, yet Psiphon's network
    // monitor still saw the VPN appear and the first tunnel died
    // when the TUN came up (v1.0.5 phone log). Binding the whole
    // process to the real non-VPN network before the tunnel starts
    // keeps its sockets and DNS on the physical network through
    // VPN-up, VPN-down and network switches.
    private val underlyingNetworks = mutableMapOf<Network, UnderlyingCandidate>()
    @Volatile private var boundNetwork: Network? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val messenger = Messenger(Handler(Looper.getMainLooper()) { msg ->
        when (msg.what) {
            MSG_START -> {
                startRequested = true
                replyTo = msg.replyTo
                generation = msg.data.getInt(KEY_GENERATION)
                configJson = msg.data.getString(KEY_CONFIG) ?: "{}"
                socksPort = msg.data.getInt(KEY_SOCKS, 10818)
                httpPort = msg.data.getInt(KEY_HTTP, 10819)
                startTunnel()
            }
            MSG_STOP -> {
                val gen = msg.data.getInt(KEY_GENERATION, generation)
                // A stop older than the current start is stale.
                if (gen >= generation) {
                    generation = gen
                    startRequested = false
                    stopTunnel(killAfter = true)
                }
            }
        }
        true
    })

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Every startForegroundService call must enter foreground
        // promptly, including repeats while already running:
        // re-assert it on every command, guarded. Failure stops
        // this service cleanly instead of an FGS crash.
        if (!enterForeground()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent == null && !startRequested) {
            // System restart with no tunnel and no config (the
            // config lives only in the MSG_START bundle, never
            // persisted): a sticky foreground service here would
            // show "SilcoNG Psiphon" forever with nothing behind
            // it. The manager re-starts explicitly on reconnect.
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf(startId)
            return START_NOT_STICKY
        }
        // Not sticky for the same reason: a process restart cannot
        // reconstruct config/generation/replyTo, so stickiness only
        // ever produced a tunnel-less foreground service.
        return START_NOT_STICKY
    }

    /**
     * The single Psiphon-lane notification: same id and title
     * ("SilcoNG Psiphon") as the core foreground notification,
     * with the same manual stop action, so the lane never shows
     * two notifications and the one shown is always correct-mode.
     */
    private fun enterForeground(): Boolean = runCatching {
        // Notification text in the app language, not the system
        // locale (this service has no localized base context).
        val localized = com.v2ray.ang.handler.AppLocaleManager
            .localizedContext(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(
                com.v2ray.ang.AppConfig.RAY_NG_CHANNEL_ID,
                localized.getString(R.string.notification_channel_service),
                NotificationManager.IMPORTANCE_LOW
            )
        )
        val flags = android.app.PendingIntent.FLAG_IMMUTABLE or
            android.app.PendingIntent.FLAG_UPDATE_CURRENT
        val contentIntent = android.app.PendingIntent.getActivity(
            this, 0,
            Intent(this, com.v2ray.ang.ui.mobile.main.MainActivity::class.java),
            flags
        )
        val stopIntent = Intent(
            this, com.v2ray.ang.receiver.WidgetClickReceiver::class.java
        ).apply {
            action = AppConfig.BROADCAST_ACTION_WIDGET_CLICK
            putExtra(
                com.v2ray.ang.receiver.WidgetClickReceiver.EXTRA_ACTION,
                com.v2ray.ang.receiver.WidgetClickReceiver.ACTION_STOP
            )
        }
        val notification: Notification = Notification.Builder(
            this, com.v2ray.ang.AppConfig.RAY_NG_CHANNEL_ID
        )
            .setContentTitle(com.v2ray.ang.core.SilcoConnect.PSIPHON_REMARKS)
            .setContentText(localized.getString(R.string.silco_psiphon_title))
            .setSmallIcon(R.drawable.ic_stat_name)
            .setOngoing(true)
            .setContentIntent(contentIntent)
            .addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(
                        this, R.drawable.ic_delete_24dp
                    ),
                    localized.getString(R.string.notification_action_stop_v2ray),
                    android.app.PendingIntent.getBroadcast(
                        this, 1, stopIntent, flags
                    )
                ).build()
            )
            .build()
        startForeground(AppConfig.PSIPHON_NOTIFICATION_ID, notification)
        true
    }.onFailure {
        LogUtil.e(AppConfig.TAG, "PsiphonService: startForeground failed", it)
    }.getOrDefault(false)

    override fun onCreate() {
        super.onCreate()
        if (!enterForeground()) {
            stopSelf()
            return
        }
        startUnderlyingNetworkBinding()
    }

    override fun onDestroy() {
        // Service destroyed without MSG_STOP (system / stopService
        // race): the tunnel must not keep running invisibly in a
        // cached process with no notification and no owner.
        startRequested = false
        val dying = tunnel
        tunnel = null
        if (dying != null) executor.execute { runCatching { dying.stop() } }
        executor.shutdown()
        // Never leave the Psiphon foreground notification behind for
        // another lane (WARP/Smart/config) to be mislabelled by.
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching {
            getSystemService(NotificationManager::class.java)
                ?.cancel(AppConfig.PSIPHON_NOTIFICATION_ID)
        }
        val cm = getSystemService(ConnectivityManager::class.java)
        networkCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        networkCallback = null
        runCatching { cm.bindProcessToNetwork(null) }
        boundNetwork = null
        super.onDestroy()
    }

    private fun candidateOf(network: Network, caps: NetworkCapabilities?): UnderlyingCandidate {
        val rank = when {
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> 0
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> 1
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> 2
            else -> 3
        }
        return UnderlyingCandidate(
            // hashCode, not networkHandle (API 29+; minSdk is lower).
            id = network.hashCode().toLong(),
            isVpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true ||
                caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) != true,
            hasInternet = caps?.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_INTERNET
            ) == true,
            validated = caps?.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_VALIDATED
            ) == true,
            transportRank = rank
        )
    }

    private fun startUnderlyingNetworkBinding() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        // Seed with the current networks so the bind is in place
        // before the first tunnel dial, not only after a change.
        runCatching {
            cm.allNetworks.forEach { network ->
                underlyingNetworks[network] =
                    candidateOf(network, cm.getNetworkCapabilities(network))
            }
        }
        rebindUnderlyingNetwork(cm)
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                underlyingNetworks[network] =
                    candidateOf(network, cm.getNetworkCapabilities(network))
                rebindUnderlyingNetwork(cm)
            }

            override fun onCapabilitiesChanged(
                network: Network,
                caps: NetworkCapabilities
            ) {
                underlyingNetworks[network] = candidateOf(network, caps)
                rebindUnderlyingNetwork(cm)
            }

            override fun onLost(network: Network) {
                underlyingNetworks.remove(network)
                rebindUnderlyingNetwork(cm)
            }
        }
        networkCallback = callback
        runCatching { cm.registerNetworkCallback(request, callback) }
            .onFailure {
                LogUtil.w(AppConfig.TAG, "PsiphonService: network callback failed: ${it.message}")
            }
    }

    private fun rebindUnderlyingNetwork(cm: ConnectivityManager) {
        val chosen = chooseUnderlyingNetwork(underlyingNetworks.values.toList())
        val network = underlyingNetworks.entries
            .firstOrNull { it.value.id == chosen?.id }?.key
        if (network == boundNetwork) return
        val ok = runCatching { cm.bindProcessToNetwork(network) }.getOrDefault(false)
        if (ok) {
            boundNetwork = network
            LogUtil.i(
                AppConfig.TAG,
                "PsiphonService: bound to underlying network " +
                    (chosen?.let { "rank=${it.transportRank} validated=${it.validated}" }
                        ?: "none (system default)")
            )
        } else {
            LogUtil.w(AppConfig.TAG, "PsiphonService: bindProcessToNetwork failed")
        }
    }

    private fun send(what: Int, extras: Bundle.() -> Unit = {}) {
        val m = Message.obtain(null, what)
        m.data = Bundle().apply { putInt(KEY_GENERATION, generation); extras() }
        runCatching { replyTo?.send(m) }
    }

    private fun startTunnel() {
        val gen = generation
        executor.execute {
            // Superseded by a newer start/stop while queued.
            if (gen != generation) return@execute
            try {
                tunnel?.let { markExpectedExit(); runCatching { it.stop() } }
                tunnel = null
                // Re-assert the underlying bind right before dialing:
                // a network switch since onCreate must not leave the
                // process on a dead or VPN network.
                getSystemService(ConnectivityManager::class.java)?.let {
                    rebindUnderlyingNetwork(it)
                }
                LogUtil.i(AppConfig.TAG, "PsiphonService: tunnel starting gen=$generation")
                send(MSG_CONNECTING)
                if (gen != generation) return@execute
                System.loadLibrary("psiphon")
                val t = PsiphonTunnel.newPsiphonTunnel(this)
                tunnel = t
                t.startTunneling("")
            } catch (e: Throwable) {
                LogUtil.e(AppConfig.TAG, "PsiphonService start failed", e)
                send(MSG_FAILED) { putString(KEY_MESSAGE, e.message ?: "Psiphon start failed") }
            }
        }
    }

    private fun stopTunnel(killAfter: Boolean) {
        val gen = generation
        executor.execute {
            // A newer start queued behind this stop owns the
            // tunnel now; killing the process here would kill it.
            if (gen != generation) return@execute
            if (tunnel != null) markExpectedExit()
            runCatching { tunnel?.stop() }
            tunnel = null
            send(MSG_EXITING)
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            runCatching {
                getSystemService(NotificationManager::class.java)
                    ?.cancel(AppConfig.PSIPHON_NOTIFICATION_ID)
            }
            stopSelf()
            // Psiphon stop can hang; this process exists only for the
            // tunnel, so exiting it is the reliable stop.
            if (killAfter) android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    override fun getContext(): Context = this
    override fun getPsiphonConfig(): String = configJson
    // Callbacks carry no tunnel identity: after a stop/replace, a
    // late callback from the dead tunnel must not be reported under
    // the current generation as if the new tunnel produced it.
    private fun callbackLive(): Boolean = startRequested && tunnel != null
    override fun onConnecting() { if (callbackLive()) send(MSG_CONNECTING) }
    override fun onConnected() {
        if (!callbackLive()) return
        send(MSG_CONNECTED) { putInt(KEY_SOCKS, socksPort); putInt(KEY_HTTP, httpPort) }
    }
    override fun onListeningSocksProxyPort(port: Int) {
        if (!callbackLive()) return
        if (port > 0) socksPort = port
        send(MSG_PORTS) { putInt(KEY_SOCKS, socksPort); putInt(KEY_HTTP, httpPort) }
    }
    override fun onListeningHttpProxyPort(port: Int) {
        if (!callbackLive()) return
        if (port > 0) httpPort = port
        send(MSG_PORTS) { putInt(KEY_SOCKS, socksPort); putInt(KEY_HTTP, httpPort) }
    }
    override fun onStartedWaitingForNetworkConnectivity() {}
    override fun onAvailableEgressRegions(regions: MutableList<String>) {
        if (!callbackLive()) return
        send(MSG_REGIONS) { putStringArrayList(KEY_REGIONS, ArrayList(regions)) }
    }
    override fun onDiagnosticMessage(message: String) {
        LogUtil.i(AppConfig.TAG, "Psiphon: $message")
    }
    override fun onUpstreamProxyError(message: String) {
        if (!callbackLive()) return
        send(MSG_FAILED) { putString(KEY_MESSAGE, message) }
    }
    override fun onExiting() {
        if (System.currentTimeMillis() < expectedExitUntilMs) {
            expectedExitUntilMs = 0L
            return
        }
        startRequested = false
        tunnel = null
        send(MSG_EXITING)
        // Unexpected engine exit: drop the foreground claim too,
        // or a stale "SilcoNG Psiphon" notification outlives the
        // tunnel and mislabels whatever lane runs next.
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching {
            getSystemService(NotificationManager::class.java)
                ?.cancel(AppConfig.PSIPHON_NOTIFICATION_ID)
        }
        stopSelf()
    }
}
