package com.v2ray.ang.ui.mobile.main

import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.core.SilcoConnect
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.enums.PermissionType
import com.v2ray.ang.extension.toast
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.helper.QRCodeScanContract
import com.v2ray.ang.ui.mobile.AboutActivity
import com.v2ray.ang.ui.mobile.BackupActivity
import com.v2ray.ang.ui.mobile.CheckUpdateActivity
import com.v2ray.ang.ui.mobile.LogcatActivity
import com.v2ray.ang.ui.mobile.PerAppProxyActivity
import com.v2ray.ang.ui.mobile.RoutingSettingActivity
import com.v2ray.ang.ui.mobile.SettingsActivity
import com.v2ray.ang.ui.mobile.SilcoExtrasActivity
import com.v2ray.ang.ui.mobile.SubSettingActivity
import com.v2ray.ang.ui.mobile.UserAssetActivity
import com.v2ray.ang.ui.mobile.base.HelperBaseComponentActivity
import com.v2ray.ang.ui.mobile.main.component.MainDestination
import com.v2ray.ang.ui.mobile.main.component.MainScreen
import com.v2ray.ang.ui.mobile.server.ProfileEditorResult
import com.v2ray.ang.ui.mobile.server.ServerCustomConfigActivity
import com.v2ray.ang.ui.mobile.server.ServerGroupActivity
import com.v2ray.ang.ui.mobile.server.ServerHttpActivity
import com.v2ray.ang.ui.mobile.server.ServerHysteria2Activity
import com.v2ray.ang.ui.mobile.server.ServerMasqueActivity
import com.v2ray.ang.ui.mobile.server.ServerProxyChainActivity
import com.v2ray.ang.ui.mobile.server.ServerShadowsocksActivity
import com.v2ray.ang.ui.mobile.server.ServerSocksActivity
import com.v2ray.ang.ui.mobile.server.ServerTrojanActivity
import com.v2ray.ang.ui.mobile.server.ServerVlessActivity
import com.v2ray.ang.ui.mobile.server.ServerVmessActivity
import com.v2ray.ang.ui.mobile.server.ServerWireguardActivity
import com.v2ray.ang.util.Base64Util
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import com.v2ray.ang.vm.MainViewModel

open class MainActivity : HelperBaseComponentActivity() {

    protected val mainViewModel: MainViewModel by viewModels {
        MainViewModel.Factory(application)
    }

    private var pendingImportDestination: String? = null
    private val qrScanner = registerForActivityResult(QRCodeScanContract()) { text ->
        if (text != null) {
            mainViewModel.onAction(
                MainAction.ImportBatchConfig(text, pendingImportDestination)
            )
        }
        pendingImportDestination = null
    }

    private val requestVpnPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == RESULT_OK) startV2Ray()
        }

    private val profileEditorLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) return@registerForActivityResult
            val data = result.data ?: return@registerForActivityResult
            val action = data.getStringExtra(ProfileEditorResult.EXTRA_ACTION)
                ?: return@registerForActivityResult
            if (action != ProfileEditorResult.ACTION_SAVED &&
                action != ProfileEditorResult.ACTION_DELETED
            ) return@registerForActivityResult
            val restartService = data.getBooleanExtra(
                ProfileEditorResult.EXTRA_RESTART_SERVICE, false
            )
            val selectedProfileSaved = action == ProfileEditorResult.ACTION_SAVED &&
                    data.getStringExtra(ProfileEditorResult.EXTRA_GUID) == mainViewModel.uiState.value.selectedGuid
            mainViewModel.onAction(MainAction.RefreshGroups)
            if (restartService || selectedProfileSaved) LauncherManager.restartService(this)
        }

    /** The one in-flight Psiphon/WARP attempt, whichever lane it is. */
    private var silcoConnectJob: Job? = null

    protected val settingsActivityLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val restartService = SettingsChangeManager.consumeRestartService()
            val refreshGroups = SettingsChangeManager.consumeSetupGroupTab()
            mainViewModel.refreshUiSettings()
            if (refreshGroups) mainViewModel.onAction(MainAction.RefreshGroups)
            if (restartService) LauncherManager.restartService(this)
            // Connect tapped in Psiphon/WARP settings: settings already
            // claimed Connecting synchronously and closed; start (or
            // dedupe) the attempt here so main shows Connecting.
            if (result.resultCode == RESULT_OK) {
                when (result.data?.getStringExtra(SilcoExtrasActivity.EXTRA_CONNECT_LANE)) {
                    SilcoConnect.Lane.PSIPHON.name -> connectPsiphon()
                    SilcoConnect.Lane.WARP.name -> connectWarp()
                }
                when (result.data?.getStringExtra(SilcoExtrasActivity.EXTRA_CONNECT_TOOL)) {
                    "auto", "last" -> startConnectTool(
                        result.data?.getStringExtra(SilcoExtrasActivity.EXTRA_CONNECT_TOOL)!!
                    )
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mainViewModel.onAction(MainAction.Initialize)

        checkAndRequestPermission(PermissionType.POST_NOTIFICATIONS) {}
        handleRefreshIntent(intent)
        handleLaneIntent(intent)
        // SilcoNG: opt-in auto-connect on open (default off), last selected server only.
        if (MmkvManager.decodeSettingsBool(SilcoExtrasActivity.KEY_AUTO_OPEN, false)
            && !MmkvManager.getSelectServer().isNullOrEmpty()
            && !mainViewModel.uiState.value.isRunning
        ) {
            requestServiceStart()
        }
    }

    override fun onResume() {
        super.onResume()
        // Pre-connect (default on): background preparation only,
        // never connects by itself.
        SilcoConnect.maybePreConnect(this)
        // Connected config is where the user lands on return:
        // jump straight to its tab and row, no hunting for it.
        if (mainViewModel.uiState.value.isRunning) {
            mainViewModel.triggerLocateSelectedServer()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleRefreshIntent(intent)
        handleLaneIntent(intent)
    }

    private fun handleLaneIntent(intent: Intent?) {
        when (intent?.getStringExtra(AppConfig.EXTRA_CONNECT_LANE)) {
            SilcoConnect.Lane.PSIPHON.name -> connectPsiphon()
            SilcoConnect.Lane.WARP.name -> connectWarp()
            SilcoConnect.Lane.SMART.name -> connectSmart()
            else -> return
        }
        intent.removeExtra(AppConfig.EXTRA_CONNECT_LANE)
    }

    private fun handleRefreshIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(AppConfig.EXTRA_REFRESH_AFTER_IMPORT, false) == true) {
            intent.removeExtra(AppConfig.EXTRA_REFRESH_AFTER_IMPORT)
            mainViewModel.onAction(MainAction.RefreshGroups)
        }
    }

    @Composable
    override fun ScreenContent() {
        BackHandler { moveTaskToBack(false) }
        MainContent(mainViewModel, ::handleMainAction, ::navigateTo)
    }

    @Composable
    protected open fun MainContent(
        mainViewModel: MainViewModel,
        onAction: (MainAction) -> Unit,
        onNavigate: (MainDestination) -> Unit
    ) {
        MainScreen(mainViewModel, onAction, onNavigate)
    }

    private fun handleMainAction(action: MainAction) {
        when (action) {
            MainAction.ToggleService -> handleFabAction()
            MainAction.ConnectPsiphon -> connectPsiphon()
            MainAction.ConnectWarp -> connectWarp()
            MainAction.ConnectSmart -> connectSmart()
            is MainAction.ChangeConnectionMode -> changeConnectionMode(action.mode)
            MainAction.DisconnectSilco -> handleFabAction()
            MainAction.TestCurrentServer -> handleLayoutTestClick()
            is MainAction.ImportQRcode -> {
                pendingImportDestination = action.destinationId
                qrScanner.launch(Unit)
            }
            is MainAction.ImportConfigLocal -> importConfigLocal(action.destinationId)
            is MainAction.ImportManually -> importManually(action.type, action.destinationId)
            MainAction.RestartService -> LauncherManager.restartServiceOrStart(this, ::requestServiceStart)
            MainAction.LocateSelectedServer -> mainViewModel.triggerLocateSelectedServer()
            MainAction.Exit -> {
                LauncherManager.stopService(this, manual = true)
                finishAndRemoveTask()
            }

            is MainAction.SelectServer -> setSelectServer(action.guid)
            is MainAction.EditServer -> editServer(action.guid, action.profile)
            else -> mainViewModel.onAction(action)
        }
    }

    private fun navigateTo(destination: MainDestination) {
        // Emergency Servers has no intermediate page: tapping the menu item
        // syncs/adds the subscription and shows its tab in the config list.
        if (destination == MainDestination.SilcoEmergency) {
            mainViewModel.onAction(MainAction.SyncEmergencyServers)
            return
        }
        val intent = when (destination) {
            MainDestination.Subscriptions -> Intent(this, SubSettingActivity::class.java)
            MainDestination.PerAppProxy -> Intent(this, PerAppProxyActivity::class.java)
            MainDestination.Routing -> Intent(this, RoutingSettingActivity::class.java)
            MainDestination.UserAssets -> Intent(this, UserAssetActivity::class.java)
            MainDestination.Settings -> Intent(this, SettingsActivity::class.java)
            MainDestination.Logcat -> Intent(this, LogcatActivity::class.java)
            MainDestination.CheckUpdate -> Intent(this, CheckUpdateActivity::class.java)
            MainDestination.BackupRestore -> Intent(this, BackupActivity::class.java)
            MainDestination.About -> Intent(this, AboutActivity::class.java)
            MainDestination.SilcoExtras -> Intent(this, SilcoExtrasActivity::class.java)
            MainDestination.SilcoWarp -> Intent(this, SilcoExtrasActivity::class.java)
                .putExtra(SilcoExtrasActivity.EXTRA_SECTION, SilcoExtrasActivity.SECTION_WARP)
            MainDestination.SilcoPsiphon -> Intent(this, SilcoExtrasActivity::class.java)
                .putExtra(SilcoExtrasActivity.EXTRA_SECTION, SilcoExtrasActivity.SECTION_PSIPHON)
            MainDestination.SilcoCdn -> Intent(this, SilcoExtrasActivity::class.java)
                .putExtra(SilcoExtrasActivity.EXTRA_SECTION, SilcoExtrasActivity.SECTION_CDN)
            // Handled above; never opens a page.
            MainDestination.SilcoEmergency -> return
        }
        settingsActivityLauncher.launch(intent)
    }

    private fun handleFabAction() {
        val silco = SilcoConnect.status.value
        if (silco.connected || silco.connecting) {
            // Cancel the attempt itself, not just its claim: a connecting
            // job left running would later re-claim connected (Psiphon)
            // or block the next connect behind the duplicate guard.
            silcoConnectJob?.cancel()
            when (silco.lane) {
                SilcoConnect.Lane.PSIPHON -> SilcoConnect.disconnectPsiphon(this)
                SilcoConnect.Lane.WARP -> SilcoConnect.disconnectWarp(this)
                SilcoConnect.Lane.SMART -> SilcoConnect.disconnectSmart(this)
                SilcoConnect.Lane.NONE -> {
                    // One-tap/Reconnect cancel: stop core, clear claim.
                    LauncherManager.stopService(this, manual = true)
                    SilcoConnect.clear()
                }
            }
        } else if (mainViewModel.uiState.value.isRunning) {
            // Manual disconnect: auto-switch monitor must not revive it.
            SilcoConnect.stopAutoSwitchMonitor()
            SilcoConnect.clear()
            LauncherManager.stopService(this, manual = true)
        } else {
            // Main button respects the selected mode.
            when (SilcoConnect.mode.value) {
                SilcoConnect.Mode.PSIPHON -> connectPsiphon()
                SilcoConnect.Mode.WARP -> connectWarp()
                SilcoConnect.Mode.SMART -> connectSmart()
                SilcoConnect.Mode.DEFAULT -> {
                    SilcoConnect.onNormalConfigConnect(this)
                    requestServiceStart()
                }
            }
        }
    }

    /**
     * Modes-dialog Save. Changing the mode while connected or
     * connecting must not leave the previous tunnel running under
     * the new label: cancel the attempt and tear the old lane/core
     * down (notification + widget cleared by disconnectCurrent).
     * Smart, WARP and Psiphon then start connecting automatically,
     * even when nothing was up before the change. Default is the
     * exception: it never auto-connects after a mode change; the
     * user connects the chosen config manually.
     */
    private fun changeConnectionMode(mode: SilcoConnect.Mode) {
        if (mode == SilcoConnect.mode.value) return
        val silco = SilcoConnect.status.value
        // An in-flight connect job counts as active even in the
        // window where its claim already cleared (failure cleanup):
        // without this the fresh lane hit the duplicate guard,
        // returned silently, and the new mode never started.
        val wasActive = silco.connected || silco.connecting ||
            silcoConnectJob?.isActive == true ||
            mainViewModel.uiState.value.isRunning
        SilcoConnect.setMode(mode)
        if (!wasActive) {
            when (mode) {
                SilcoConnect.Mode.PSIPHON -> connectPsiphon()
                SilcoConnect.Mode.WARP -> connectWarp()
                SilcoConnect.Mode.SMART -> connectSmart()
                SilcoConnect.Mode.DEFAULT -> Unit
            }
            return
        }
        val previousJob = silcoConnectJob
        silcoConnectJob = null
        previousJob?.cancel()
        // Internal (not manual) core stop: the stop-success
        // broadcast must not cancel the fresh attempt below, and
        // an enabled kill switch keeps blocking until it is up.
        SilcoConnect.disconnectCurrent(this, sendStop = false)
        if (mode == SilcoConnect.Mode.DEFAULT) {
            // Default waits for manual connect: release kill-switch
            // block now, otherwise internet stays blocked forever.
            LauncherManager.releaseKillSwitch(this)
        } else {
            LauncherManager.stopService(this)
        }
        if (mode == SilcoConnect.Mode.DEFAULT) {
            // Manual connect only: clear any stale lane claim so
            // the user's own connect starts from a clean state.
            SilcoConnect.onNormalConfigConnect(this)
            return
        }
        lifecycleScope.launch {
            previousJob?.join()
            when (mode) {
                SilcoConnect.Mode.PSIPHON -> connectPsiphon()
                SilcoConnect.Mode.WARP -> connectWarp()
                SilcoConnect.Mode.SMART -> connectSmart()
                SilcoConnect.Mode.DEFAULT -> Unit
            }
        }
    }

    private fun connectPsiphon() = startSilcoConnect(SilcoConnect.Lane.PSIPHON)

    private fun connectWarp() = startSilcoConnect(SilcoConnect.Lane.WARP)

    /** Smart Connection on the shared single connect job; FAB cancels. */
    private fun connectSmart() {
        val active = silcoConnectJob?.takeIf { it.isActive }
        if (active != null) {
            if (active.isCancelled) {
                lifecycleScope.launch { active.join(); connectSmart() }
            }
            return
        }
        val status = SilcoConnect.status.value
        if (status.connected && status.lane == SilcoConnect.Lane.SMART) {
            SilcoConnect.setMode(SilcoConnect.Mode.SMART); return
        }
        if (status.lane != SilcoConnect.Lane.NONE) {
            when (status.lane) {
                SilcoConnect.Lane.PSIPHON -> SilcoConnect.disconnectPsiphon(this)
                SilcoConnect.Lane.WARP -> SilcoConnect.disconnectWarp(this)
                SilcoConnect.Lane.SMART -> SilcoConnect.disconnectSmart(this)
                SilcoConnect.Lane.NONE -> Unit
            }
        }
        SilcoConnect.beginConnecting(this, SilcoConnect.Lane.SMART)
        silcoConnectJob = lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    SilcoConnect.connectSmart(
                        this@MainActivity, { requestServiceStart() }
                    ) { guid -> mainViewModel.locateServer(guid) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                LogUtil.e(AppConfig.TAG, "MainActivity: Smart connect failed", e)
                SilcoConnect.clear()
            }
            mainViewModel.onAction(MainAction.RefreshGroups)
        }
    }

    /**
     * Starts a Psiphon/WARP attempt on the main screen. Mode + Connecting
     * are claimed synchronously before the IO launch, so main shows
     * Connecting at once (settings already claimed it before closing;
     * claiming again is idempotent).
     *
     * Duplicate guard: an active attempt, either lane, wins — a Connect
     * tap in settings while already connecting just lands on main's
     * Connecting state. A cancelled attempt (FAB disconnect) is joined
     * and then retried, so a quick reconnect is not lost behind it.
     */
    private fun startSilcoConnect(lane: SilcoConnect.Lane) {
        val active = silcoConnectJob?.takeIf { it.isActive }
        if (active != null) {
            if (active.isCancelled) {
                lifecycleScope.launch {
                    active.join()
                    startSilcoConnect(lane)
                }
            }
            return
        }
        val status = SilcoConnect.status.value
        if (status.connected && status.lane == lane) {
            // Already up: just make it the selected mode and show it.
            SilcoConnect.setMode(
                if (lane == SilcoConnect.Lane.PSIPHON) SilcoConnect.Mode.PSIPHON
                else SilcoConnect.Mode.WARP
            )
            return
        }
        if (status.lane != SilcoConnect.Lane.NONE) {
            // Other lane up, or a stale/failure claim with no attempt
            // running (including the settings pre-claim): tear it down
            // before the fresh attempt so nothing half-dead is reused.
            when (status.lane) {
                SilcoConnect.Lane.PSIPHON -> SilcoConnect.disconnectPsiphon(this)
                SilcoConnect.Lane.WARP -> SilcoConnect.disconnectWarp(this)
                SilcoConnect.Lane.SMART -> SilcoConnect.disconnectSmart(this)
                SilcoConnect.Lane.NONE -> Unit
            }
        }
        SilcoConnect.beginConnecting(this, lane)
        silcoConnectJob = lifecycleScope.launch {
            // A lane failure must surface as status, never crash the UI process.
            try {
                withContext(Dispatchers.IO) {
                    when (lane) {
                        SilcoConnect.Lane.PSIPHON ->
                            SilcoConnect.connectPsiphon(this@MainActivity) { requestServiceStart() }
                        SilcoConnect.Lane.WARP ->
                            SilcoConnect.connectWarp(this@MainActivity, startVpn = { requestServiceStart() })
                        SilcoConnect.Lane.SMART -> connectSmart()
                        SilcoConnect.Lane.NONE -> Unit
                    }
                }
            } catch (e: CancellationException) {
                // FAB disconnect owns the status now; do not clear or log it.
                throw e
            } catch (e: Throwable) {
                LogUtil.e(AppConfig.TAG, "MainActivity: $lane connect failed", e)
                SilcoConnect.clear()
            }
            mainViewModel.onAction(MainAction.RefreshGroups)
        }
    }

    /**
     * One-tap/Reconnect on main, sharing the single connect job with the
     * Psiphon/WARP lanes so nothing runs concurrently. Each candidate
     * navigates to its subscription tab and is shown selected; the
     * bottom bar carries live status and the FAB cancels.
     */
    private fun startConnectTool(tool: String) {
        val active = silcoConnectJob?.takeIf { it.isActive }
        if (active != null) {
            if (active.isCancelled) {
                lifecycleScope.launch { active.join(); startConnectTool(tool) }
            }
            return
        }
        val status = SilcoConnect.status.value
        if (status.lane != SilcoConnect.Lane.NONE) {
            when (status.lane) {
                SilcoConnect.Lane.PSIPHON -> SilcoConnect.disconnectPsiphon(this)
                SilcoConnect.Lane.WARP -> SilcoConnect.disconnectWarp(this)
                SilcoConnect.Lane.SMART -> SilcoConnect.disconnectSmart(this)
                SilcoConnect.Lane.NONE -> Unit
            }
        }
        silcoConnectJob = lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val onCandidate: (String) -> Unit = { guid ->
                        mainViewModel.locateServer(guid)
                    }
                    if (tool == "auto") {
                        SilcoConnect.oneTapAutoConnect(
                            this@MainActivity, { requestServiceStart() }, onCandidate
                        )
                    } else {
                        SilcoConnect.reconnectLast(
                            this@MainActivity, { requestServiceStart() }, onCandidate
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                LogUtil.e(AppConfig.TAG, "MainActivity: connect tool $tool failed", e)
                SilcoConnect.clear()
            }
            mainViewModel.onAction(MainAction.RefreshGroups)
        }
    }

    private fun requestServiceStart() {
        runCatching {
            if (!SettingsManager.isVpnMode()) {
                startV2Ray()
                return
            }
            val intent = VpnService.prepare(this)
            if (intent == null) startV2Ray() else requestVpnPermission.launch(intent)
        }.onFailure { LogUtil.e(AppConfig.TAG, "MainActivity: service start request failed", it) }
    }

    private fun handleLayoutTestClick() {
        if (mainViewModel.uiState.value.isRunning) {
            mainViewModel.testCurrentServerRealPing()
        }
    }

    private fun startV2Ray() {
        // SilcoConnect lanes select their profile directly in MMKV; the
        // ViewModel copy can be stale/empty, which silently no-opped the
        // VPN start while Psiphon/WARP claimed connected. MMKV is truth.
        if (MmkvManager.getSelectServer().isNullOrEmpty()) {
            toast(R.string.title_file_chooser)
            return
        }
        // Plain VLESS toggle OFF: refuse manual connect too, but
        // never block Psiphon/WARP lane profiles (they start the
        // core through this same path with their own remarks).
        val selectedProfile = MmkvManager.getSelectServer()
            ?.let { MmkvManager.decodeServerConfig(it) }
        if (selectedProfile != null &&
            selectedProfile.remarks != SilcoConnect.PSIPHON_REMARKS &&
            selectedProfile.remarks != SilcoConnect.WARP_REMARKS &&
            !SilcoConnect.allowPlainVless() &&
            !SilcoConnect.isConnectableProfile(selectedProfile)
        ) {
            toast(R.string.silco_plain_vless_refused)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN
        ) {
            checkAndRequestPermission(PermissionType.ACCESS_LOCAL_NETWORK) {}
        }
        LauncherManager.startService(this)
    }

    private fun importManually(createConfigType: Int, destinationId: String? = null) {
        val intent = when (createConfigType) {
            EConfigType.POLICYGROUP.value -> Intent(this, ServerGroupActivity::class.java)
            EConfigType.PROXYCHAIN.value -> Intent(this, ServerProxyChainActivity::class.java)
            EConfigType.VMESS.value -> Intent(this, ServerVmessActivity::class.java)
            EConfigType.VLESS.value -> Intent(this, ServerVlessActivity::class.java)
            EConfigType.SHADOWSOCKS.value -> Intent(this, ServerShadowsocksActivity::class.java)
            EConfigType.SOCKS.value -> Intent(this, ServerSocksActivity::class.java)
            EConfigType.HTTP.value -> Intent(this, ServerHttpActivity::class.java)
            EConfigType.TROJAN.value -> Intent(this, ServerTrojanActivity::class.java)
            EConfigType.WIREGUARD.value -> Intent(this, ServerWireguardActivity::class.java)
            EConfigType.HYSTERIA2.value -> Intent(this, ServerHysteria2Activity::class.java)
            EConfigType.MASQUE.value -> Intent(this, ServerMasqueActivity::class.java)
            else -> Intent(this, ServerHttpActivity::class.java).apply {
                putExtra("createConfigType", createConfigType)
            }
        }.apply {
            putExtra("subscriptionId", destinationId ?: mainViewModel.uiState.value.selectedGroupId)
        }
        profileEditorLauncher.launch(intent)
    }

    private fun importConfigLocal(destinationId: String? = null) {
        // Same pending-destination pattern as the QR scanner: the
        // picker result handler is bound at activity creation, so
        // it cannot capture this call's destination.
        pendingImportDestination = destinationId
        launchFileChooser()
    }

    override fun onFileChooserResult(uri: Uri?) {
        val destinationId = pendingImportDestination
        pendingImportDestination = null
        if (uri == null) return
        // Reading a picked config file on the main thread froze
        // the UI for large files; read on IO, import on main.
        lifecycleScope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.bufferedReader()
                        ?.use { reader -> reader.readText() }
                }
                if (text != null) {
                    mainViewModel.onAction(
                        MainAction.ImportBatchConfig(text, destinationId)
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to read content from URI", e)
            }
        }
    }

    private fun editServer(guid: String, profile: ProfileItem) {
        if (MmkvManager.isEmergencyProfile(profile)) {
            android.widget.Toast.makeText(
                this, R.string.silco_emergency_locked, android.widget.Toast.LENGTH_SHORT
            ).show()
            return
        }
        if (MmkvManager.isSystemProfile(guid)) {
            openSystemLaneSettings(profile.remarks)
            return
        }
        val activityClass = when (profile.configType) {
            EConfigType.CUSTOM, EConfigType.CUSTOM_OUTBOUND -> ServerCustomConfigActivity::class.java
            EConfigType.POLICYGROUP -> ServerGroupActivity::class.java
            EConfigType.PROXYCHAIN -> ServerProxyChainActivity::class.java
            EConfigType.VMESS -> ServerVmessActivity::class.java
            EConfigType.VLESS -> ServerVlessActivity::class.java
            EConfigType.SHADOWSOCKS -> ServerShadowsocksActivity::class.java
            EConfigType.SOCKS -> ServerSocksActivity::class.java
            EConfigType.HTTP -> ServerHttpActivity::class.java
            EConfigType.TROJAN -> ServerTrojanActivity::class.java
            EConfigType.WIREGUARD -> ServerWireguardActivity::class.java
            EConfigType.HYSTERIA2 -> ServerHysteria2Activity::class.java
            EConfigType.MASQUE -> ServerMasqueActivity::class.java
            else -> ServerHttpActivity::class.java
        }
        val intent = Intent(this, activityClass).apply {
            putExtra("guid", guid)
            putExtra("isRunning", mainViewModel.uiState.value.isRunning)
            putExtra("createConfigType", profile.configType.value)
            putExtra("subscriptionId", mainViewModel.uiState.value.selectedGroupId)
        }
        profileEditorLauncher.launch(intent)
    }

    /** System lane rows route to their settings/connect page instead of
     *  selecting the raw internal profile (which would bypass the lane
     *  proof gate and, for Psiphon, dial a dead local SOCKS). */
    private fun openSystemLaneSettings(remarks: String) {
        val warp = remarks.contains("WARP")
        SilcoConnect.setMode(
            if (warp) SilcoConnect.Mode.WARP else SilcoConnect.Mode.PSIPHON
        )
        startActivity(
            Intent(this, SilcoExtrasActivity::class.java).putExtra(
                SilcoExtrasActivity.EXTRA_SECTION,
                if (warp) SilcoExtrasActivity.SECTION_WARP
                else SilcoExtrasActivity.SECTION_PSIPHON
            )
        )
    }

    private fun setSelectServer(guid: String) {
        if (MmkvManager.isSystemProfile(guid)) {
            val remarks = MmkvManager.decodeServerConfig(guid)?.remarks.orEmpty()
            openSystemLaneSettings(remarks)
            return
        }
        val selected = mainViewModel.uiState.value.selectedGuid
        if (guid != selected) {
            mainViewModel.updateSelectedGuid(guid)
            LauncherManager.restartService(this)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BUTTON_B) {
            moveTaskToBack(false)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}
