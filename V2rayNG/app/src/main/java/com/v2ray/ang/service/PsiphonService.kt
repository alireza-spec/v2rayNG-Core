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
    }

    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var tunnel: PsiphonTunnel? = null
    @Volatile private var configJson: String = "{}"
    @Volatile private var generation: Int = 0
    @Volatile private var replyTo: Messenger? = null
    @Volatile private var socksPort = 10818
    @Volatile private var httpPort = 10819
    @Volatile private var expectedExits = 0

    private val messenger = Messenger(Handler(Looper.getMainLooper()) { msg ->
        when (msg.what) {
            MSG_START -> {
                replyTo = msg.replyTo
                generation = msg.data.getInt(KEY_GENERATION)
                configJson = msg.data.getString(KEY_CONFIG) ?: "{}"
                socksPort = msg.data.getInt(KEY_SOCKS, 10818)
                httpPort = msg.data.getInt(KEY_HTTP, 10819)
                startTunnel()
            }
            MSG_STOP -> {
                generation = msg.data.getInt(KEY_GENERATION, generation)
                stopTunnel(killAfter = true)
            }
        }
        true
    })

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Foreground + sticky: the tunnel must survive the UI process
        // and brief system pressure instead of dying silently.
        return START_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("psiphon", getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW)
        )
        val notification: Notification = Notification.Builder(this, "psiphon")
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Psiphon")
            .setSmallIcon(R.drawable.ic_stat_name)
            .build()
        startForeground(7919, notification)
    }

    private fun send(what: Int, extras: Bundle.() -> Unit = {}) {
        val m = Message.obtain(null, what)
        m.data = Bundle().apply { putInt(KEY_GENERATION, generation); extras() }
        runCatching { replyTo?.send(m) }
    }

    private fun startTunnel() {
        executor.execute {
            try {
                tunnel?.let { expectedExits++; runCatching { it.stop() } }
                tunnel = null
                LogUtil.i(AppConfig.TAG, "PsiphonService: tunnel starting gen=$generation")
                send(MSG_CONNECTING)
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
        executor.execute {
            if (tunnel != null) expectedExits++
            runCatching { tunnel?.stop() }
            tunnel = null
            send(MSG_EXITING)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            // Psiphon stop can hang; this process exists only for the
            // tunnel, so exiting it is the reliable stop.
            if (killAfter) android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    override fun getContext(): Context = this
    override fun getPsiphonConfig(): String = configJson
    override fun onConnecting() { if (tunnel != null) send(MSG_CONNECTING) }
    override fun onConnected() {
        if (tunnel == null) return
        send(MSG_CONNECTED) { putInt(KEY_SOCKS, socksPort); putInt(KEY_HTTP, httpPort) }
    }
    override fun onListeningSocksProxyPort(port: Int) {
        if (port > 0) socksPort = port
        send(MSG_PORTS) { putInt(KEY_SOCKS, socksPort); putInt(KEY_HTTP, httpPort) }
    }
    override fun onListeningHttpProxyPort(port: Int) {
        if (port > 0) httpPort = port
        send(MSG_PORTS) { putInt(KEY_SOCKS, socksPort); putInt(KEY_HTTP, httpPort) }
    }
    override fun onStartedWaitingForNetworkConnectivity() {}
    override fun onAvailableEgressRegions(regions: MutableList<String>) {
        send(MSG_REGIONS) { putStringArrayList(KEY_REGIONS, ArrayList(regions)) }
    }
    override fun onDiagnosticMessage(message: String) {
        LogUtil.i(AppConfig.TAG, "Psiphon: $message")
    }
    override fun onUpstreamProxyError(message: String) {
        send(MSG_FAILED) { putString(KEY_MESSAGE, message) }
    }
    override fun onExiting() {
        if (expectedExits > 0) { expectedExits--; return }
        tunnel = null
        send(MSG_EXITING)
    }
}
