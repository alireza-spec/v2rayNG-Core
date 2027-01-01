package com.v2ray.ang.core

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.extension.toast
import com.v2ray.ang.extension.toastError
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.root.RootManager
import com.v2ray.ang.service.CoreProxyOnlyService
import com.v2ray.ang.service.CoreRootService
import com.v2ray.ang.service.CoreVpnService
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils

object LauncherManager {

    /**
     * Toggle entry (widget/QS tile/shortcut/Tasker): dispatch by
     * the selected connection mode, never raw-start whatever
     * profile happens to be selected. Lane modes go through
     * MainActivity (VPN permission + connect job live there);
     * Default refuses system lane profiles instead of dialing a
     * dead local SOCKS. A tap while Connecting cancels.
     */
    fun startServiceFromToggle(context: Context): Boolean {
        if (SilcoConnect.isPersistedConnecting() ||
            SilcoConnect.status.value.connecting
        ) {
            SilcoConnect.disconnectCurrent(context)
            return true
        }
        // Persisted mode: this process's flow is stale after a
        // UI-process mode change (widget/QS live in :daemon).
        return when (SilcoConnect.currentMode()) {
            SilcoConnect.Mode.PSIPHON ->
                dispatchLane(context, SilcoConnect.Lane.PSIPHON)
            SilcoConnect.Mode.WARP ->
                dispatchLane(context, SilcoConnect.Lane.WARP)
            SilcoConnect.Mode.SMART ->
                dispatchLane(context, SilcoConnect.Lane.SMART)
            SilcoConnect.Mode.DEFAULT -> startDefault(context)
        }
    }

    private fun dispatchLane(context: Context, lane: SilcoConnect.Lane): Boolean {
        LogUtil.i(AppConfig.TAG, "LauncherManager: dispatching $lane via MainActivity")
        val intent = Intent(
            context,
            com.v2ray.ang.ui.mobile.main.MainActivity::class.java
        ).apply {
            putExtra(AppConfig.EXTRA_CONNECT_LANE, lane.name)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        return runCatching { context.startActivity(intent); true }
            .onFailure {
                LogUtil.e(AppConfig.TAG, "LauncherManager: lane dispatch failed", it)
            }.getOrDefault(false)
    }

    private fun startDefault(context: Context): Boolean {
        // Pre-connect winner is Default's first candidate too.
        SilcoConnect.consumePreConnectWinner()?.let { winner ->
            MmkvManager.setSelectServer(winner)
        }
        val guid = MmkvManager.getSelectServer()
        if (guid.isNullOrEmpty()) {
            context.toast(R.string.app_tile_first_use)
            return false
        }
        val profile = MmkvManager.decodeServerConfig(guid)
        if (profile?.systemProfile == true ||
            SilcoConnect.isSystemLaneRemarks(profile?.remarks)
        ) {
            LogUtil.w(
                AppConfig.TAG,
                "LauncherManager: refusing system lane profile in Default mode"
            )
            context.toast(R.string.app_tile_first_use)
            return false
        }
        if (profile != null && !SilcoConnect.isConnectableProfile(profile)) {
            context.toast(R.string.silco_plain_vless_refused)
            return false
        }
        SilcoConnect.onNormalConfigConnect(context)
        return try {
            startContextService(context)
            true
        } catch (t: Throwable) {
            LogUtil.e(AppConfig.TAG, "LauncherManager: ${t.message}", t)
            runCatching { context.toast(t.message ?: t.javaClass.simpleName) }
            false
        }
    }

    fun startService(context: Context, guid: String? = null) {
        LogUtil.i(AppConfig.TAG, "LauncherManager: startService from ${context::class.java.simpleName}")

        if (guid != null) {
            // Explicit profile (Tasker): a system lane profile is
            // never raw-started; dispatch its lane instead.
            val explicit = MmkvManager.decodeServerConfig(guid)
            val lane = SilcoConnect.laneForRemarks(explicit?.remarks)
            if (lane != SilcoConnect.Lane.NONE ||
                explicit?.systemProfile == true
            ) {
                if (lane != SilcoConnect.Lane.NONE) dispatchLane(context, lane)
                return
            }
            if (explicit != null && !SilcoConnect.isConnectableProfile(explicit)) {
                context.toast(R.string.silco_plain_vless_refused)
                return
            }
            // Explicit normal-config connect (Tasker): exits any
            // selected-config cycle, like every other normal
            // connect. Internal cycle/auto-switch starts pass no
            // guid, so their switching never triggers this.
            SilcoConnect.onNormalConfigConnect(context)
            MmkvManager.setSelectServer(guid)
        } else if (context !is android.app.Activity &&
            context !is android.app.Service &&
            !SilcoConnect.status.value.connecting &&
            !SilcoConnect.status.value.connected
        ) {
            // Boot receiver (no UI, no service): honour the mode
            // exactly like the toggle instead of raw-starting the
            // selected (possibly system lane) profile. A persisted
            // Connecting flag from before shutdown is stale here.
            SilcoConnect.persistDisconnected()
            startServiceFromToggle(context)
            return
        }

        try {
            startContextService(context)
        } catch (t: Throwable) {
            // Connect must never crash the UI process, whatever the native/MMKV layer throws.
            LogUtil.e(AppConfig.TAG, "LauncherManager: ${t.message}", t)
            runCatching { context.toast(t.message ?: t.javaClass.simpleName) }
        }
    }

    /** [manual] = the user asked to disconnect (FAB/widget/QS/
     *  shortcut/notification): always releases everything, kill
     *  switch included. Internal stops (lane switch, candidate
     *  proof, failure cleanup) pass false. */
    fun stopService(context: Context, manual: Boolean = false) {
        if (manual) {
            // Every manual surface (notification/QS/widget/
            // shortcut/Tasker/FAB) routes through the one
            // disconnect that cancels job+lane+monitors, so
            // nothing revives the connection afterwards.
            SilcoConnect.disconnectCurrent(context)
        } else {
            MessageHelper.sendMsg2Service(
                context, AppConfig.MSG_STATE_STOP, "internal"
            )
        }
    }

    /** Release kill-switch block (toggle OFF, switch to Default). */
    fun releaseKillSwitch(context: Context) {
        SilcoConnect.disconnectCurrent(context, sendStop = false)
        MessageHelper.sendMsg2Service(
            context, AppConfig.MSG_STATE_STOP, "release"
        )
    }

    /** Restarts the active daemon without starting a stopped service. */
    fun restartService(context: Context) {
        MessageHelper.sendMsg2Service(context, AppConfig.MSG_STATE_RESTART, "")
    }

    /**
     * Manual restart: always restarts, or starts via the caller's
     * permission-aware flow when stopped. The auto-retry toggle
     * gates only AUTOMATIC retries; a user's restart tap is
     * never refused by it.
     */
    fun restartServiceOrStart(context: Context, startIfStopped: () -> Unit) {
        MessageHelper.sendMsg2ServiceForResult(context, AppConfig.MSG_STATE_RESTART, "") { handled ->
            if (!handled) startIfStopped()
        }
    }

    /** Manual restart from surfaces with no start flow of their
     *  own (notification): restart the daemon, else dispatch by
     *  mode like the toggle. */
    fun restartServiceOrStartFromToggle(context: Context) {
        restartServiceOrStart(context) { startServiceFromToggle(context) }
    }

    @Throws(Exception::class)
    private fun startContextService(context: Context) {
        // Note: isRunning check is removed here to avoid loading Native libraries in the UI process.
        // The check is performed in CoreServiceManager when the service starts in the daemon process.

        val guid = MmkvManager.getSelectServer()
            ?: run {
                LogUtil.e(AppConfig.TAG, "LauncherManager: No server selected")
                error(context.getString(R.string.app_tile_first_use))
            }

        val config = MmkvManager.decodeServerConfig(guid)
            ?: run {
                LogUtil.e(AppConfig.TAG, "LauncherManager: Failed to decode server config")
                error(context.getString(R.string.toast_config_file_invalid))
            }

        if (!config.configType.isComplexType()
            && !Utils.isValidUrl(config.server)
            && !Utils.isPureIpAddress(config.server.orEmpty())
        ) {
            LogUtil.e(AppConfig.TAG, "LauncherManager: Invalid server configuration")
            error(context.getString(R.string.toast_config_file_invalid))
        }

        SettingsManager.refreshRuntimeSocksPort()

        if (config.insecure == true && config.pinnedCA256.isNullOrEmpty()) {
            context.toastError(R.string.toast_allow_insecure_deprecated)
            Utils.setClipboard(context, context.getString(R.string.toast_allow_insecure_deprecated))
        }

        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_PROXY_SHARING)) {
            context.toast(R.string.toast_warning_pref_proxysharing_short)
        } else if (SilcoConnect.status.value.lane == SilcoConnect.Lane.NONE && !SilcoConnect.status.value.connecting) {
            // A Silco lane (Psiphon/WARP) already shows its exact live
            // status on the bottom bar; a generic "Starting service"
            // toast on top of it only confuses.
            context.toast(R.string.toast_services_start)
        }

        val isRootMode = SettingsManager.isRootMode()
        if (isRootMode && !RootManager.isRootAvailable()) {
            LogUtil.e(AppConfig.TAG, "LauncherManager: root mode requires root but none available")
            error(context.getString(R.string.toast_root_required))
        }

        val intent = if (isRootMode) {
            LogUtil.i(AppConfig.TAG, "LauncherManager: Starting Root service")
            Intent(context.applicationContext, CoreRootService::class.java)
        } else if (SettingsManager.isVpnMode()) {
            LogUtil.i(AppConfig.TAG, "LauncherManager: Starting VPN service")
            Intent(context.applicationContext, CoreVpnService::class.java)
        } else {
            LogUtil.i(AppConfig.TAG, "LauncherManager: Starting Proxy service")
            Intent(context.applicationContext, CoreProxyOnlyService::class.java)
        }

        try {
            ContextCompat.startForegroundService(context, intent)
        } catch (e: SecurityException) {
            LogUtil.e(AppConfig.TAG, "LauncherManager: Missing permission to start foreground service", e)
            throw IllegalStateException(e.message ?: e.javaClass.simpleName, e)
        } catch (e: RuntimeException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e.javaClass.name == "android.app.ForegroundServiceStartNotAllowedException"
            ) {
                LogUtil.e(AppConfig.TAG, "LauncherManager: Foreground service start not allowed", e)
                throw IllegalStateException(e.message ?: e.javaClass.simpleName, e)
            }
            throw e
        }
    }
}
