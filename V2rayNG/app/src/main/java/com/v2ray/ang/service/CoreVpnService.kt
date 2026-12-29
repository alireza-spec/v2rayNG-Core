package com.v2ray.ang.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Network
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.StrictMode
import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.LOOPBACK
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.contracts.ServiceControl
import com.v2ray.ang.contracts.Tun2SocksControl
import com.v2ray.ang.core.CoreServiceManager
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.NotificationManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.root.RootLanSharing
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import java.lang.ref.SoftReference
import java.util.concurrent.atomic.AtomicBoolean

@SuppressLint("VpnServicePolicy")
class CoreVpnService : VpnService(), ServiceControl {
    private lateinit var mInterface: ParcelFileDescriptor
    private var isRunning = false
    private var tun2SocksService: Tun2SocksControl? = null
    private val isStartingLock = AtomicBoolean(false)
    /** Kill switch: TUN kept up with no core behind it, dropping
     *  every packet, after an unexpected/internal stop. Released
     *  only by a manual disconnect or a fresh connect. */
    @Volatile private var killSwitchBlocking = false
    /** True only while [mInterface] is an open, established TUN.
     *  A failed establish must not leave a stale closed
     *  descriptor that kill-switch logic treats as blocking. */
    @Volatile private var interfaceValid = false

    private fun killSwitchEnabled(): Boolean =
        MmkvManager.decodeSettingsBool(
            AppConfig.PREF_KILL_SWITCH_ENABLED,
            AppConfig.DEFAULT_KILL_SWITCH_ENABLED
        )

    override fun onCreate() {
        super.onCreate()
        LogUtil.i(AppConfig.TAG, "StartCore-VPN: Service created")
        val policy = StrictMode.ThreadPolicy.Builder().permitAll().build()
        StrictMode.setThreadPolicy(policy)
        CoreServiceManager.serviceControl = SoftReference(this)
    }

    override fun onRevoke() {
        LogUtil.w(AppConfig.TAG, "StartCore-VPN: Permission revoked")
        // Revoke is a manual-equivalent stop: the UI process
        // must cancel its job/monitors and stop the Psiphon /
        // Aether engines, or they keep tunnelling invisibly
        // with no TUN and a stale connected claim.
        runCatching {
            com.v2ray.ang.core.SilcoConnect.persistDisconnected()
            com.v2ray.ang.receiver.WidgetProvider.clearLive()
            com.v2ray.ang.helper.MessageHelper.sendMsg2UI(
                this, AppConfig.MSG_STATE_STOP_SUCCESS, "manual"
            )
        }
        stopAllService()
    }

//    override fun onLowMemory() {
//        stopV2Ray()
//        super.onLowMemory()
//    }

    override fun onDestroy() {
        super.onDestroy()
        LogUtil.i(AppConfig.TAG, "StartCore-VPN: Service destroyed")

        // Ensure VPN interface is properly closed when the service is destroyed without
        // going through stopAllService() (e.g. when killed unexpectedly). isRunning is
        // set to false at the start of stopAllService(), so this guard prevents a double-close.
        if (isRunning || killSwitchBlocking) {
            try {
                if (::mInterface.isInitialized && interfaceValid) {
                    interfaceValid = false
                    mInterface.close()
                    LogUtil.i(AppConfig.TAG, "StartCore-VPN: VPN interface closed in onDestroy")
                }
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "StartCore-VPN: Failed to close interface in onDestroy", e)
            }
        }

        // Destroyed without stopAllService (system kill of the
        // service, process alive): the core must not keep its
        // SOCKS proxy running with no TUN and no notification.
        if (isRunning || killSwitchBlocking) {
            runCatching { CoreServiceManager.stopCoreLoop() }
        }
        unlockStart()
        runCatching { NotificationManager.cancelNotification() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Foreground first (FGS contract), but a notification/native failure here
        // must stop this service cleanly instead of crashing the daemon process.
        val foregroundOk = try {
            NotificationManager.ensureForeground()
        } catch (t: Throwable) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: ensureForeground failed", t)
            false
        }
        if (!foregroundOk) {
            // FGS contract cannot be met: stop cleanly instead
            // of swallow-and-continue into an FGS crash.
            stopSelf(startId)
            return START_NOT_STICKY
        }
        // Always-on VPN restarts from OS deliver intent.action == SERVICE_INTERFACE or null intent.
        // Reset any stuck start lock left by a killed process to allow setupVpnService() to run.
        val isSystemVpnStart = intent == null || intent.action == SERVICE_INTERFACE
        if (isSystemVpnStart) {
            unlockStart()
        }
        if (!tryLockStart()) {
            LogUtil.w(AppConfig.TAG, "StartCore-VPN: Start already in progress")
            return START_NOT_STICKY
        }
        LogUtil.i(AppConfig.TAG, "StartCore-VPN: Service command received, systemVpnStart=$isSystemVpnStart")
        val setupOk = try {
            setupVpnService()
        } catch (t: Throwable) {
            // e.g. UnsatisfiedLinkError from a missing tun2socks/core library.
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: setup failed", t)
            false
        }
        if (!setupOk) {
            unlockStart()
            if (killSwitchEnabled() && interfaceValid) {
                // Interface exists but setup failed: hold the TUN as
                // a blackhole instead of leaking traffic direct.
                enterKillSwitchBlock("setup failed")
                return START_STICKY
            }
            // Stop service if setup fails to avoid infinite restart loops (START_STICKY)
            stopSelf()
            return START_NOT_STICKY
        }
        killSwitchBlocking = false
        try {
            startService()
        } catch (t: Throwable) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: startService failed", t)
            if (killSwitchEnabled() && interfaceValid) {
                enterKillSwitchBlock("core start failed")
                return START_STICKY
            }
            runCatching { stopAllService() }
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun getService(): Service {
        return this
    }

    override fun startService() {
        if (!::mInterface.isInitialized || !interfaceValid) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Interface not initialized")
            return
        }
        if (!CoreServiceManager.startCoreLoop(mInterface)) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Failed to start core loop")
            // Kill switch: a core that failed to start behind a
            // live TUN must blackhole, not tear the TUN down and
            // leak traffic direct. Manual stop releases.
            if (killSwitchEnabled() && interfaceValid) {
                enterKillSwitchBlock("core loop failed to start")
            } else {
                stopAllService()
            }
            return
        }

        // Start LAN sharing if enabled in settings
        RootLanSharing.startClientSharing(this)
    }

    override fun stopService() {
        stopService(manual = false)
    }

    override fun stopService(manual: Boolean) {
        // Kill switch ON: ANY stop (tunnel drop, internal, even
        // manual disconnect) keeps the TUN blackholing traffic
        // until reconnect or the user turns the toggle OFF
        // (releaseKillSwitch). Default OFF: unchanged.
        if (killSwitchEnabled() && interfaceValid &&
            (isRunning || killSwitchBlocking)
        ) {
            enterKillSwitchBlock(if (manual) "manual stop" else "internal stop")
            return
        }
        killSwitchBlocking = false
        stopAllService(true)
    }

    override fun releaseKillSwitch() {
        killSwitchBlocking = false
        stopAllService(true)
    }

    /** Keep the TUN interface up with core/tun2socks stopped: every
     *  packet routes into the unread interface and is dropped, so
     *  the real IP never leaks. Foreground notification stays (its
     *  stop action is manual and releases). A fresh connect
     *  re-establishes over this interface. */
    private fun enterKillSwitchBlock(reason: String) {
        LogUtil.w(AppConfig.TAG, "StartCore-VPN: kill switch blocking ($reason)")
        killSwitchBlocking = true
        unlockStart()
        isRunning = false
        runCatching { tun2SocksService?.stopTun2Socks() }
        tun2SocksService = null
        runCatching { RootLanSharing.stopClientSharing(this) }
        runCatching { CoreServiceManager.stopCoreLoop() }
        // Manual stop must still reach us to release the block.
        CoreServiceManager.reregisterMessageReceiver(this)
        // Explicit kill-block notification (traffic blocked,
        // stop releases), never a connected-looking one. If even
        // that cannot go foreground, stopSelf rather than crash.
        if (!runCatching {
                NotificationManager.showKillSwitchBlockNotification()
            }.getOrDefault(false)
        ) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: kill-block foreground failed")
            stopSelf()
        }
    }

    override fun vpnProtect(socket: Int): Boolean {
        return protect(socket)
    }

    override fun setUnderlyingNetworks(networks: Array<Network>?): Boolean {
        return super<VpnService>.setUnderlyingNetworks(networks)
    }

    override fun attachBaseContext(newBase: Context?) {
        val context = newBase?.let(AppLocaleManager::localizedContext)
        super.attachBaseContext(context)
    }

    /**
     * Sets up the VPN service.
     * Prepares the VPN and configures it if preparation is successful.
     */
    private fun setupVpnService(): Boolean {
        val prepare = prepare(this)
        if (prepare != null) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Permission not granted")
            return false
        }

        if (configureVpnService() != true) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Configuration failed")
            return false
        }

        runTun2socks()
        return true
    }

    /**
     * Configures the VPN service.
     * @return True if the VPN service was configured successfully, false otherwise.
     */
    private fun configureVpnService(): Boolean {
        val builder = Builder()

        // Configure network settings (addresses, routing and DNS)
        configureNetworkSettings(builder)

        // Configure app-specific settings (session name and per-app proxy)
        configurePerAppProxy(builder)

        // Configure platform-specific features
        configurePlatformFeatures(builder)

        // Establish the new interface BEFORE closing the old one:
        // closing first opened a direct-traffic leak window on
        // every reconnect (and would defeat the kill switch).
        try {
            val old = if (::mInterface.isInitialized && interfaceValid) {
                mInterface
            } else null
            val established = builder.establish()
                ?: throw IllegalStateException("VPN establish returned null")
            mInterface = established
            interfaceValid = true
            isRunning = true
            killSwitchBlocking = false
            runCatching { old?.close() }
            return true
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to establish VPN interface", e)
            // Do NOT stopAllService here: if a previous TUN is
            // still valid, the caller enters the kill-switch
            // block on it; tearing it down first was the leak.
            // With no valid interface there is nothing to block
            // with and the caller stops the service.
            isRunning = interfaceValid
        }
        return false
    }

    /**
     * Configures the basic network settings for the VPN.
     * This includes IP addresses, routing rules, and DNS servers.
     *
     * @param builder The VPN Builder to configure
     */
    private fun configureNetworkSettings(builder: Builder) {
        val vpnConfig = SettingsManager.getCurrentVpnInterfaceAddressConfig()
        val bypassLan = SettingsManager.routingRulesetsBypassLan()

        // Configure IPv4 settings
        builder.setMtu(SettingsManager.getVpnMtu())
        builder.addAddress(vpnConfig.ipv4Client, 30)

        // Configure routing rules
        if (bypassLan) {
            AppConfig.ROUTED_IP_LIST.forEach {
                val addr = it.split('/')
                builder.addRoute(addr[0], addr[1].toInt())
            }
        } else {
            builder.addRoute("0.0.0.0", 0)
        }

        // Configure IPv6 if enabled
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_IPV6_ENABLED) == true) {
            builder.addAddress(vpnConfig.ipv6Client, 126)
            if (bypassLan) {
                builder.addRoute("2000::", 3) // Currently only 1/8 of total IPv6 is in use
                builder.addRoute("fc00::", 18) // Xray-core default FakeIPv6 Pool
            } else {
                builder.addRoute("::", 0)
            }
        }

        // Configure DNS servers
        //if (MmkvManager.decodeSettingsBool(AppConfig.PREF_LOCAL_DNS_ENABLED) == true) {
        //  builder.addDnsServer(PRIVATE_VLAN4_ROUTER)
        //} else {
        SettingsManager.getVpnDnsServers().forEach {
            if (Utils.isPureIpAddress(it)) {
                builder.addDnsServer(it)
            }
        }

        //builder.setSession(V2RayServiceManager.getRunningServerName())
    }

    /**
     * Configures platform-specific VPN features for different Android versions.
     *
     * @param builder The VPN Builder to configure
     */
    private fun configurePlatformFeatures(builder: Builder) {
        // Android Q (API 29) and above: Configure metering and HTTP proxy
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
            if (MmkvManager.decodeSettingsBool(AppConfig.PREF_APPEND_HTTP_PROXY)) {
                builder.setHttpProxy(ProxyInfo.buildDirectProxy(LOOPBACK, SettingsManager.getHttpPort()))
            }
        }
    }

    /**
     * Configures per-app proxy rules for the VPN builder.
     *
     * - If per-app proxy is not enabled, disallow the VPN service's own package.
     * - If no apps are selected, disallow the VPN service's own package.
     * - If bypass mode is enabled, disallow all selected apps (including self).
     * - If proxy mode is enabled, only allow the selected apps (excluding self).
     *
     * @param builder The VPN Builder to configure.
     */
    private fun configurePerAppProxy(builder: Builder) {
        val selfPackageName = BuildConfig.APPLICATION_ID

        // If per-app proxy is not enabled, disallow the VPN service's own package and return
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_PER_APP_PROXY) == false) {
            builder.addDisallowedApplication(selfPackageName)
            return
        }

        // If no apps are selected, disallow the VPN service's own package and return
        val apps = MmkvManager.decodeSettingsStringSet(AppConfig.PREF_PER_APP_PROXY_SET)
        if (apps.isNullOrEmpty()) {
            builder.addDisallowedApplication(selfPackageName)
            return
        }

        val bypassApps = MmkvManager.decodeSettingsBool(AppConfig.PREF_BYPASS_APPS)
        // Handle the VPN service's own package according to the mode
        if (bypassApps) apps.add(selfPackageName) else apps.remove(selfPackageName)

        var added = 0
        apps.forEach {
            try {
                if (bypassApps) {
                    // In bypass mode, disallow the selected apps
                    builder.addDisallowedApplication(it)
                } else {
                    // In proxy mode, only allow the selected apps
                    builder.addAllowedApplication(it)
                }
                added++
            } catch (e: PackageManager.NameNotFoundException) {
                LogUtil.e(AppConfig.TAG, "StartCore-VPN: Failed to configure app", e)
            }
        }
        if (!bypassApps && added == 0) {
            // Every selected app is gone. A builder with no allowed
            // applications captures ALL apps including this one
            // (VPN loop); fall back to the empty-selection behaviour.
            LogUtil.w(AppConfig.TAG, "StartCore-VPN: per-app proxy selection resolved to no installed apps")
            builder.addDisallowedApplication(selfPackageName)
        }
    }

    /**
     * Runs the tun2socks process.
     * Starts the tun2socks process with the appropriate parameters.
     */
    private fun runTun2socks() {
        if (SettingsManager.isUsingHevTun() && !TProxyService.isLibraryLoaded) {
            // Graceful degradation, never a crash: without libhev-socks5-tunnel.so
            // turn HEV off so launchCore passes the TUN fd to Xray's own TUN
            // inbound (tunFd is zeroed only while HEV is enabled).
            LogUtil.e(
                AppConfig.TAG,
                "StartCore-VPN: HEV library missing, falling back to Xray TUN",
                TProxyService.loadError ?: IllegalStateException("libhev-socks5-tunnel.so unavailable")
            )
            runCatching { MmkvManager.encodeSettings(AppConfig.PREF_USE_HEV_TUNNEL, false) }
            tun2SocksService = null
            return
        }
        if (SettingsManager.isUsingHevTun()) {
            tun2SocksService = TProxyService(
                context = applicationContext,
                vpnInterface = mInterface,
                isRunningProvider = { isRunning },
                restartCallback = { runTun2socks() }
            )
        } else {
            tun2SocksService = null
        }

        try {
            val started = tun2SocksService?.startTun2Socks() ?: true
            if (!started) {
                // HEV failed to start: launchCore zeroes the TUN
                // fd while HEV is enabled, so continuing would
                // blackhole device traffic into an unread TUN
                // while the SOCKS proof still passes (false
                // connected). Fall back to Xray's TUN inbound,
                // same as the missing-library path.
                LogUtil.e(
                    AppConfig.TAG,
                    "StartCore-VPN: tun2socks failed, falling back to Xray TUN"
                )
                runCatching {
                    MmkvManager.encodeSettings(AppConfig.PREF_USE_HEV_TUNNEL, false)
                }
                tun2SocksService = null
            }
        } catch (t: Throwable) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: tun2socks start failed", t)
            runCatching {
                MmkvManager.encodeSettings(AppConfig.PREF_USE_HEV_TUNNEL, false)
            }
            tun2SocksService = null
        }
    }

    private fun stopAllService(isForced: Boolean = true) {
//        val configName = defaultDPreference.getPrefString(PREF_CURR_CONFIG_GUID, "")
//        val emptyInfo = VpnNetworkInfo()
//        val info = loadVpnNetworkInfo(configName, emptyInfo)!! + (lastNetworkInfo ?: emptyInfo)
//        saveVpnNetworkInfo(configName, info)
        unlockStart()
        isRunning = false

        runCatching { tun2SocksService?.stopTun2Socks() }
        tun2SocksService = null

        runCatching { RootLanSharing.stopClientSharing(this) }

        runCatching { CoreServiceManager.stopCoreLoop() }
            .onFailure { LogUtil.e(AppConfig.TAG, "StartCore-VPN: stopCoreLoop failed", it) }

        if (isForced) {
            //stopSelf has to be called ahead of mInterface.close(). otherwise v2ray core cannot be stooped
            //It's strage but true.
            //This can be verified by putting stopself() behind and call stopLoop and startLoop
            //in a row for several times. You will find that later created v2ray core report port in use
            //which means the first v2ray core somehow failed to stop and release the port.
            stopSelf()

            // Add a small delay to allow the async core stop operation to complete
            // before closing the VPN interface, preventing a race condition that can
            // leave the VPN icon in the status bar after stopping the service.
            try {
                Thread.sleep(100)
            } catch (e: InterruptedException) {
                LogUtil.w(AppConfig.TAG, "StartCore-VPN: Sleep interrupted", e)
            }

            try {
                if (::mInterface.isInitialized && interfaceValid) {
                    interfaceValid = false
                    mInterface.close()
                    LogUtil.i(AppConfig.TAG, "StartCore-VPN: VPN interface closed")
                }
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "StartCore-VPN: Failed to close interface", e)
            }
        }
    }

    fun tryLockStart(): Boolean {
        LogUtil.w(AppConfig.TAG, "StartCore-VPN: tryLockStart: ${isStartingLock.get()}")
        return isStartingLock.compareAndSet(false, true)
    }

    fun unlockStart() {
        isStartingLock.set(false)
        LogUtil.w(AppConfig.TAG, "StartCore-VPN: unlockStart")
    }
}
