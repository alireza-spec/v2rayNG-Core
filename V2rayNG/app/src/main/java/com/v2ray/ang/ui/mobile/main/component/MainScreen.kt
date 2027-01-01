package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.ui.mobile.compose.LocalDarkTheme
import com.v2ray.ang.ui.mobile.compose.QRCodeDialog
import com.v2ray.ang.ui.mobile.compose.SubscriptionUpdateDialog
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.ui.mobile.main.MainStatus
import com.v2ray.ang.vm.MainViewModel
import androidx.compose.ui.platform.LocalContext
import com.v2ray.ang.core.SilcoConnect
import com.v2ray.ang.handler.FavouritesManager
import com.v2ray.ang.handler.PinnedManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.VeloceLogic
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.v2ray.ang.ui.mobile.compose.DeleteConfirmDialog
import androidx.compose.ui.res.stringResource
import com.v2ray.ang.R
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@Composable
fun MainScreen(
    mainViewModel: MainViewModel,
    onAction: (MainAction) -> Unit,
    onNavigate: (MainDestination) -> Unit,
) {
    val uiState by mainViewModel.uiState.collectAsStateWithLifecycle()
    val groups = uiState.groups
    val isLoading by mainViewModel.isLoading.collectAsStateWithLifecycle()
    val isRunning = uiState.isRunning
    val selectedGuid = uiState.selectedGuid
    val doubleColumnDisplay = uiState.doubleColumnDisplay
    val confirmRemove = uiState.confirmRemove
    val shareQRCodeBitmap = uiState.shareQRCodeBitmap

    val isDarkTheme = LocalDarkTheme.current
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var showSearch by rememberSaveable { mutableStateOf(false) }
    val searchQuery = uiState.searchQuery
    var showDelAllConfirm by remember { mutableStateOf(false) }
    var showDelDuplicateConfirm by remember { mutableStateOf(false) }
    var showDelInvalidConfirm by remember { mutableStateOf(false) }
    var deleteCurrentSubTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var showDeleteAllSubsConfirm by remember { mutableStateOf(false) }
    var showSubscriptionUpdateDialog by remember { mutableStateOf(false) }
    var showRemoveConfirm by rememberSaveable(stateSaver = ServerDeleteTarget.Saver) {
        mutableStateOf<ServerDeleteTarget?>(null)
    }

    var shareTarget by remember { mutableStateOf<Triple<String, ProfileItem, Boolean>?>(null) }
    var pendingWireGuardConf by remember { mutableStateOf<String?>(null) }
    val contextForSave = LocalContext.current
    val wireGuardSaveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val conf = pendingWireGuardConf
        pendingWireGuardConf = null
        if (uri != null && conf != null) {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    contextForSave.contentResolver.openOutputStream(uri)
                        ?.use { it.write(conf.toByteArray(Charsets.UTF_8)) }
                }
            }
        }
    }
    val silcoStatus by SilcoConnect.status.collectAsStateWithLifecycle()
    var showConnectMenu by remember { mutableStateOf(false) }
    var showSubImport by remember { mutableStateOf(false) }
    var showImportServers by remember { mutableStateOf(false) }
    var showModes by remember { mutableStateOf(false) }
    // Multi-select: long-press (1.5s) a config to enter; selection is
    // bound to one group and cleared on tab change / back / action.
    var selectionMode by remember { mutableStateOf(false) }
    var selectedGuids by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectionGroupId by remember { mutableStateOf("") }
    var showDeleteSelectedConfirm by remember { mutableStateOf(false) }
    var pendingImport by remember { mutableStateOf<MainAction?>(null) }
    fun exitSelection() {
        selectionMode = false
        selectedGuids = emptySet()
        selectionGroupId = ""
    }
    BackHandler(enabled = selectionMode) { exitSelection() }
    LaunchedEffect(uiState.selectedGroupId) {
        if (selectionMode && selectionGroupId != uiState.selectedGroupId) {
            exitSelection()
        }
    }
    val connectMode by SilcoConnect.mode.collectAsStateWithLifecycle()
    val displayText = remember(uiState.status, silcoStatus.connected, silcoStatus.lane) {
        mainViewModel.formatStatus(uiState.status)
    }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { SilcoConnect.cleanupReadySubs() }
        onAction(MainAction.RefreshGroups)
        mainViewModel.refreshAllSubscriptionUsageOnEntry()
    }
    val context = LocalContext.current
    // Local-group ids are computed by the ViewModel while loading
    // groups; decoding every subscription from MMKV here ran on the
    // main thread whenever the group list changed.
    val localGroups = remember(groups, uiState.localGroupIds) {
        groups.filter { group -> group.id in uiState.localGroupIds }
    }
    val wrappedOnAction: (MainAction) -> Unit = { action ->
        val isLocalImport = action is MainAction.ImportClipboard ||
            action is MainAction.ImportConfigLocal ||
            action is MainAction.ImportQRcode ||
            action is MainAction.ImportManually ||
            action is MainAction.ImportBatchConfig
        when {
            isLocalImport && localGroups.isNotEmpty() &&
                pendingImport == null -> pendingImport = action
            action == MainAction.ImportSubscriptionLinks -> showSubImport = true
            action == MainAction.ToggleService && !isRunning &&
                !silcoStatus.connected && !silcoStatus.connecting &&
                connectMode == SilcoConnect.Mode.PSIPHON -> onAction(MainAction.ConnectPsiphon)
            action == MainAction.ToggleService && !isRunning &&
                !silcoStatus.connected && !silcoStatus.connecting &&
                connectMode == SilcoConnect.Mode.WARP -> onAction(MainAction.ConnectWarp)
            action == MainAction.ToggleService && !isRunning &&
                !silcoStatus.connected && !silcoStatus.connecting &&
                connectMode == SilcoConnect.Mode.SMART -> onAction(MainAction.ConnectSmart)
            action == MainAction.ToggleService && !isRunning &&
                !silcoStatus.connected && !silcoStatus.connecting &&
                selectedGuid.isNullOrEmpty() -> showConnectMenu = true
            else -> onAction(action)
        }
    }
    val latestConfirmRemove by rememberUpdatedState(confirmRemove)
    val latestOnAction by rememberUpdatedState(onAction)
    // Stable identity (latest values via rememberUpdatedState) so
    // server rows can skip recomposition; isSystem comes from the
    // row model instead of an MMKV decode on the delete tap.
    val removeServer: (String, String, Boolean) -> Unit = remember {
        { guid, profileName, isSystem ->
        // System profiles always confirm, whatever the general
        // confirm-remove preference says.
        if (latestConfirmRemove || isSystem) {
            showRemoveConfirm = ServerDeleteTarget(guid, profileName, isSystem)
        } else {
            latestOnAction(MainAction.RemoveServer(guid))
        }
        }
    }

    val pagerState = rememberPagerState(
        initialPage = 0,
        pageCount = { groups.size.coerceAtLeast(1) }
    )

    LaunchedEffect(groups, uiState.selectedGroupId) {
        if (groups.isEmpty()) return@LaunchedEffect
        val selectedIndex = groups.indexOfFirst { it.id == uiState.selectedGroupId }
            .takeIf { it >= 0 } ?: 0
        if (!pagerState.isScrollInProgress && pagerState.settledPage != selectedIndex) {
            pagerState.scrollToPage(selectedIndex)
        }
    }

    val latestGroups by rememberUpdatedState(groups)
    // derivedStateOf: reading pagerState.currentPage directly in
    // composition recomposed the whole main screen on pager scroll;
    // this only invalidates when the settled tab actually changes.
    val tabSelectedGroupId by remember(groups, uiState.selectedGroupId) {
        derivedStateOf {
            groups.getOrNull(pagerState.currentPage)?.id ?: uiState.selectedGroupId
        }
    }
    // Stable selection callbacks: capturing selectedGuids directly
    // gave every visible row a new lambda on each toggle, defeating
    // row skipping.
    val latestSelectedGuids by rememberUpdatedState(selectedGuids)
    val onToggleSelectStable: (String) -> Unit = remember {
        { guid ->
            selectedGuids = VeloceLogic.toggleSelection(latestSelectedGuids, guid)
        }
    }
    // Height of the floating connection bar, so the server lists can scroll clear of it.
    var bottomBarHeightPx by remember { mutableIntStateOf(0) }
    // Persistent speed result in the bottom bar: dismissed by a touch
    // anywhere outside the bar (Alireza 2026-12-29).
    var speedDismissSignal by remember { mutableIntStateOf(0) }
    var bottomBarWindowOffset by remember { mutableStateOf(Offset.Zero) }
    var bottomBarWindowSize by remember { mutableStateOf(IntSize.Zero) }
    var rootWindowOffset by remember { mutableStateOf(Offset.Zero) }
    // Taps on a dialog/menu/drawer are not "outside the bar" taps:
    // they must not dismiss the persistent speed result.
    val anyDialogOpen = showDelAllConfirm || showDelDuplicateConfirm ||
        showDelInvalidConfirm || showRemoveConfirm != null ||
        deleteCurrentSubTarget != null || showDeleteAllSubsConfirm ||
        shareTarget != null || shareQRCodeBitmap != null ||
        showSubscriptionUpdateDialog || showModes || showConnectMenu ||
        showSubImport || showImportServers || pendingImport != null ||
        showDeleteSelectedConfirm || drawerState.isOpen
    val latestAnyDialogOpen by rememberUpdatedState(anyDialogOpen)

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { page ->
                val currentGroups = latestGroups
                if (page in currentGroups.indices) {
                    onAction(MainAction.SelectGroup(currentGroups[page].id))
                }
            }
    }

    MainDialogs(
        showDelAllConfirm = showDelAllConfirm,
        onDismissDelAll = { showDelAllConfirm = false },
        onConfirmDelAll = { showDelAllConfirm = false; onAction(MainAction.RemoveAllServers) },
        showDelDuplicateConfirm = showDelDuplicateConfirm,
        onDismissDelDuplicate = { showDelDuplicateConfirm = false },
        onConfirmDelDuplicate = { showDelDuplicateConfirm = false; onAction(MainAction.RemoveDuplicateServers) },
        showDelInvalidConfirm = showDelInvalidConfirm,
        onDismissDelInvalid = { showDelInvalidConfirm = false },
        onConfirmDelInvalid = { showDelInvalidConfirm = false; onAction(MainAction.RemoveInvalidServers) },
        showRemoveConfirm = showRemoveConfirm,
        onDismissRemove = { showRemoveConfirm = null },
        onConfirmRemove = { target ->
            showRemoveConfirm = null
            onAction(
                MainAction.RemoveServer(
                    target.guid,
                    confirmedSystemDelete = target.isSystem
                )
            )
        }
    )


    deleteCurrentSubTarget?.let { (groupId, name) ->
        DeleteConfirmDialog(
            message = stringResource(
                R.string.silco_delete_current_subscription_confirm, name
            ),
            onConfirm = {
                deleteCurrentSubTarget = null
                // Only if the user is still on that exact tab.
                if (tabSelectedGroupId == groupId) {
                    onAction(MainAction.DeleteCurrentSubscription(groupId))
                }
            },
            onDismiss = { deleteCurrentSubTarget = null }
        )
    }
    if (showDeleteAllSubsConfirm) {
        val count = groups.count {
            it.id.isNotEmpty() &&
                it.id != com.v2ray.ang.AppConfig.DEFAULT_SUBSCRIPTION_ID &&
                !FavouritesManager.isFavouritesGroup(it.id)
        }
        DeleteConfirmDialog(
            message = stringResource(
                R.string.silco_delete_all_subscriptions_confirm, count
            ),
            onConfirm = {
                showDeleteAllSubsConfirm = false
                onAction(MainAction.DeleteAllSubscriptions)
            },
            onDismiss = { showDeleteAllSubsConfirm = false }
        )
    }
    shareTarget?.let { (guid, profile, more) ->
        ShareMethodDialog(
            guid = guid,
            profile = profile,
            more = more,
            onDismiss = { shareTarget = null },
            onAction = onAction,
            onRemove = removeServer,
            onDownloadWireGuard = { profile ->
                val conf = com.v2ray.ang.fmt.WireguardFmt.toConfFile(profile)
                if (conf != null) {
                    pendingWireGuardConf = conf
                    val name = profile.remarks
                        .replace(Regex("[^A-Za-z0-9._-]+"), "_")
                        .trim('_').ifEmpty { "wireguard" }
                    wireGuardSaveLauncher.launch("$name.conf")
                }
            },
        )
    }
    if (shareQRCodeBitmap != null) {
        QRCodeDialog(bitmap = shareQRCodeBitmap, onDismiss = { onAction(MainAction.DismissQRCodeDialog) })
    }
    if (showSubscriptionUpdateDialog) {
        SubscriptionUpdateDialog(
            onLoadingStateChanged = { loading -> mainViewModel.setLoading(loading) },
            onUpdated = {
                onAction(MainAction.RefreshGroups)
                mainViewModel.refreshSelectedGuid()
            },
            onDismiss = { showSubscriptionUpdateDialog = false }
        )
    }

    // Same one-tap flow as the drawer item: sync/add Emergency servers and
    // land on their tab, with progress + result toasts from the ViewModel.
    val importEmergency: () -> Unit = { onAction(MainAction.SyncEmergencyServers) }
    if (showModes) {
        ConnectionModesDialog(
            mode = connectMode,
            onModeChange = { onAction(MainAction.ChangeConnectionMode(it)) },
            onResetMode = { SilcoConnect.resetMode() },
            onDismiss = { showModes = false },
            onImportServers = { showImportServers = true },
            onImportSubscription = { showSubImport = true },
            onImportEmergency = importEmergency,
            onConnectPsiphon = { onAction(MainAction.ConnectPsiphon) },
            onConnectWarp = { onAction(MainAction.ConnectWarp) },
            onConnectSmart = { onAction(MainAction.ConnectSmart) },
            onSettings = { onNavigate(it) }
        )
    }
    if (showConnectMenu) {
        ConnectMenuDialog(
            onDismiss = { showConnectMenu = false },
            onImportServers = { showImportServers = true },
            onImportSubscription = { showSubImport = true },
            onImportEmergency = importEmergency,
            onConnectPsiphon = { onAction(MainAction.ConnectPsiphon) },
            onConnectWarp = { onAction(MainAction.ConnectWarp) },
            onConnectSmart = { onAction(MainAction.ConnectSmart) }
        )
    }
    if (showSubImport) {
        SubscriptionImportDialog(
            onDismiss = { showSubImport = false },
            onImportClipboard = {
                scope.launch {
                    withContext(Dispatchers.IO) {
                        SilcoConnect.importSubscriptionLinks(Utils.getClipboard(context).orEmpty())
                    }
                    onAction(MainAction.RefreshGroups)
                }
            },
            onCreateProfile = { name, url ->
                scope.launch {
                    withContext(Dispatchers.IO) { SilcoConnect.createSubscriptionProfile(name, url) }
                    onAction(MainAction.RefreshGroups)
                }
            }
        )
    }
    if (showImportServers) {
        ImportServersDialog(
            onDismiss = { showImportServers = false },
            onImportText = { text ->
                wrappedOnAction(MainAction.ImportBatchConfig(text))
            },
            onImportClipboard = { wrappedOnAction(MainAction.ImportClipboard()) }
        )
    }

    if (pendingImport != null) {
        val destinations = buildList {
            groups.firstOrNull { it.id == uiState.selectedGroupId }
                ?.let { add(it.id to it.remarks) }
            localGroups.forEach { group ->
                if (group.id != uiState.selectedGroupId) {
                    add(group.id to group.remarks)
                }
            }
            if (none { it.first == com.v2ray.ang.AppConfig.DEFAULT_SUBSCRIPTION_ID }) {
                add(
                    com.v2ray.ang.AppConfig.DEFAULT_SUBSCRIPTION_ID to
                        stringResource(R.string.silco_default_group)
                )
            }
        }
        ImportDestinationDialog(
            groups = destinations,
            selectedGroupId = uiState.selectedGroupId,
            onDismiss = { pendingImport = null },
            onPick = { destinationId ->
                val action = pendingImport
                pendingImport = null
                when (action) {
                    is MainAction.ImportClipboard ->
                        onAction(MainAction.ImportClipboard(destinationId))
                    is MainAction.ImportConfigLocal ->
                        onAction(MainAction.ImportConfigLocal(destinationId))
                    is MainAction.ImportQRcode ->
                        onAction(MainAction.ImportQRcode(destinationId))
                    is MainAction.ImportManually ->
                        onAction(MainAction.ImportManually(action.type, destinationId))
                    is MainAction.ImportBatchConfig ->
                        onAction(
                            MainAction.ImportBatchConfig(
                                action.configText, destinationId
                            )
                        )
                    else -> Unit
                }
            }
        )
    }
    if (showDeleteSelectedConfirm) {
        val hasSystem = remember(selectedGuids) {
            mainViewModel.hasSystemProfileAmong(selectedGuids)
        }
        DeleteConfirmDialog(
            message = stringResource(
                R.string.silco_delete_selected_confirm, selectedGuids.size
            ) + if (hasSystem) {
                "\n\n" + stringResource(R.string.silco_delete_system_body)
            } else "",
            onConfirm = {
                val guids = selectedGuids.toList()
                showDeleteSelectedConfirm = false
                exitSelection()
                onAction(
                    MainAction.DeleteSelected(
                        guids, confirmedSystemDelete = hasSystem
                    )
                )
            },
            onDismiss = { showDeleteSelectedConfirm = false }
        )
    }

    ModalNavigationDrawer(
        modifier = Modifier
            .onGloballyPositioned { rootWindowOffset = it.positionInWindow() }
            .pointerInput(Unit) {
                // Observe only (Initial pass, nothing consumed): a touch
                // down outside the bottom bar dismisses its persistent
                // speed result; normal taps/scrolls are untouched.
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val down = event.changes.firstOrNull { it.changedToDown() }
                            ?: continue
                        if (latestAnyDialogOpen) continue
                        val pos = down.position + rootWindowOffset
                        val bar = bottomBarWindowOffset
                        val size = bottomBarWindowSize
                        if (size.width > 0 &&
                            (pos.x < bar.x || pos.x > bar.x + size.width ||
                                pos.y < bar.y || pos.y > bar.y + size.height)
                        ) {
                            speedDismissSignal++
                        }
                    }
                }
            },
        drawerState = drawerState,
        drawerContent = {
            MainDrawerContent(
                drawerState = drawerState,
                onNavigate = { route ->
                    // Snap, don't animate: the close animation ran
                    // against the new activity's first composition,
                    // making every sidebar section feel heavy.
                    scope.launch { drawerState.snapTo(DrawerValue.Closed) }
                    onNavigate(route)
                }
            )
        }
    ) {
        Scaffold(
            contentWindowInsets = ScaffoldDefaults.contentWindowInsets,
            topBar = {
                MainTopBar(
                    isLoading = isLoading,
                    showSearch = showSearch,
                    searchQuery = searchQuery,
                    onSearchQueryChange = { onAction(MainAction.Search(it)) },
                    onSearchClose = {
                        onAction(MainAction.Search(""))
                        showSearch = false
                    },
                    onSearchToggle = { show: Boolean -> showSearch = show },
                    onMenuClick = { scope.launch { drawerState.open() } },
                    onModesClick = { showModes = true },
                    connectMode = connectMode,
                    selectionCount = if (selectionMode) selectedGuids.size else null,
                    selectionAllPinned = selectionMode &&
                        selectedGuids.isNotEmpty() &&
                        selectedGuids.all { guid ->
                            PinnedManager.isPinned(selectionGroupId, guid) ||
                                (selectionGroupId.isEmpty() &&
                                    guid in PinnedManager.allPinnedGuids())
                        },
                    onCancelSelection = { exitSelection() },
                    moveTargets = groups.filter {
                        it.id.isNotEmpty() &&
                            !FavouritesManager.isFavouritesGroup(it.id) &&
                            it.remarks != MmkvManager.EMERGENCY_SUBSCRIPTION_NAME
                    },
                    onMoveSelected = { targetId ->
                        val guids = selectedGuids.toList()
                        exitSelection()
                        onAction(MainAction.MoveSelected(guids, targetId))
                    },
                    onSelectionAction = { selectionAction ->
                        // Empty selection: only Select All / Cancel
                        // make sense; Delete used to ask to delete
                        // 0 configs and the rest exited silently.
                        if (selectedGuids.isEmpty() &&
                            selectionAction != SelectionMenuAction.SelectAll &&
                            selectionAction != SelectionMenuAction.Cancel
                        ) {
                            return@MainTopBar
                        }
                        when (selectionAction) {
                            SelectionMenuAction.Export -> {
                                val guids = selectedGuids.toList()
                                exitSelection()
                                onAction(MainAction.ExportSelected(guids))
                            }
                            SelectionMenuAction.Delete ->
                                showDeleteSelectedConfirm = true
                            SelectionMenuAction.Connect -> {
                                // Cycle in the order shown in the
                                // list, not tap order: displayed
                                // rows first (live-sorted/pinned),
                                // then the group cache for rows a
                                // search filter hides, then any
                                // leftover selection.
                                val listOrder = (
                                    mainViewModel
                                        .serverGroupState(selectionGroupId)
                                        .value.rows.map { it.guid } +
                                        mainViewModel.cachedServerGuids(
                                            selectionGroupId
                                        ).orEmpty()
                                    ).distinct()
                                val inListOrder = listOrder.toSet()
                                val guidsInListOrder =
                                    listOrder.filter { it in selectedGuids } +
                                        selectedGuids.filter {
                                            it !in inListOrder
                                        }
                                exitSelection()
                                SilcoConnect.connectSelectedCycle(
                                    context, guidsInListOrder
                                )
                            }
                            SelectionMenuAction.Pin -> {
                                val guids = selectedGuids.toList()
                                val groupId = selectionGroupId
                                exitSelection()
                                onAction(
                                    MainAction.TogglePinSelected(guids, groupId)
                                )
                            }
                            SelectionMenuAction.Move -> Unit
                            SelectionMenuAction.Test -> {
                                val guids = selectedGuids.toList()
                                val groupId = selectionGroupId
                                exitSelection()
                                onAction(MainAction.TestSelected(guids, groupId))
                            }
                            SelectionMenuAction.SelectAll -> {
                                // Select every config in this group at
                                // once; stay in selection mode so the
                                // user can act on them right away.
                                // From the loaded cache: decoding
                                // the whole list from MMKV here ran
                                // on the main thread. The MMKV read
                                // remains only for a group that was
                                // never loaded.
                                selectedGuids =
                                    mainViewModel.cachedServerGuids(selectionGroupId)
                                        ?.toSet()
                                        ?: when {
                                            selectionGroupId.isEmpty() ->
                                                MmkvManager.decodeAllServerList().toSet()
                                            FavouritesManager.isFavouritesGroup(
                                                selectionGroupId
                                            ) -> FavouritesManager.set()
                                            else -> MmkvManager.decodeServerList(
                                                selectionGroupId
                                            ).toSet()
                                        }
                            }
                            SelectionMenuAction.Cancel -> exitSelection()
                        }
                    },
                    onAction = wrappedOnAction,
                    onMoreMenuAction = { action ->
                        when (action) {
                            MainMoreMenuAction.RestartService -> onAction(MainAction.RestartService)
                            MainMoreMenuAction.DeleteAll -> showDelAllConfirm = true
                            MainMoreMenuAction.DeleteDuplicate -> showDelDuplicateConfirm = true
                            MainMoreMenuAction.DeleteInvalid -> showDelInvalidConfirm = true
                            MainMoreMenuAction.DeleteCurrentSubscription -> {
                                val current = groups.firstOrNull { it.id == tabSelectedGroupId }
                                if (current != null &&
                                    current.id != com.v2ray.ang.AppConfig.DEFAULT_SUBSCRIPTION_ID &&
                                    !FavouritesManager.isFavouritesGroup(current.id)
                                ) {
                                    deleteCurrentSubTarget = current.id to current.remarks
                                }
                            }
                            MainMoreMenuAction.DeleteAllSubscriptions ->
                                showDeleteAllSubsConfirm = true
                            MainMoreMenuAction.ExportAll -> onAction(MainAction.ExportAll)
                            MainMoreMenuAction.ExportSubscription ->
                                onAction(MainAction.ExportSubscription(tabSelectedGroupId))
                            MainMoreMenuAction.SelectConfigs -> {
                                // Menu entry: checkboxes and the top ×
                                // slide in, nothing is pre-checked; the
                                // user picks configs one by one.
                                selectionGroupId = uiState.selectedGroupId
                                selectedGuids = emptySet()
                                selectionMode = true
                            }
                            MainMoreMenuAction.LocateSelected -> onAction(MainAction.LocateSelectedServer)
                            MainMoreMenuAction.SortByTestResults -> onAction(MainAction.SortByTestResults)
                            MainMoreMenuAction.TestAll -> onAction(MainAction.TestAllServers)
                            MainMoreMenuAction.TestAllRealPing -> onAction(MainAction.TestRealAllServers)
                            MainMoreMenuAction.TestAllSubscriptions -> onAction(MainAction.TestAllSubscriptions)
                            MainMoreMenuAction.UpdateSubscriptions -> onAction(MainAction.UpdateSubscriptions)
                            MainMoreMenuAction.UpdateSubscriptionsMore -> showSubscriptionUpdateDialog = true
                        }
                    }
                )
            },
            floatingActionButton = {},
        ) { innerPadding ->
            val layoutDirection = LocalLayoutDirection.current
            val bottomBarHeight = with(LocalDensity.current) { bottomBarHeightPx.toDp() }
            val listContentPadding = remember(bottomBarHeight) {
                PaddingValues(
                    start = 0.dp,
                    top = 0.dp,
                    end = 0.dp,
                    bottom = bottomBarHeight + 8.dp
                )
            }

            Box(Modifier.fillMaxSize()) {
                if (groups.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            // No bottom padding: the lists run behind the floating connection bar.
                            .padding(
                                start = innerPadding.calculateStartPadding(layoutDirection),
                                top = innerPadding.calculateTopPadding(),
                                end = innerPadding.calculateEndPadding(layoutDirection)
                            )
                    ) {
                        if (groups.size > 1) {
                            GroupTabBar(
                                groups = groups,
                                selectedGroupId = tabSelectedGroupId,
                                mainViewModel = mainViewModel,
                                onTabClick = { groupId ->
                                    val targetIndex = groups.indexOfFirst { it.id == groupId }
                                    if (targetIndex >= 0) {
                                        scope.launch {
                                            pagerState.navigateToPageOptimized(
                                                targetPage = targetIndex,
                                                animateAdjacentPage = true
                                            )
                                        }
                                    }
                                },
                                onReorder = { orderedIds ->
                                    onAction(MainAction.ReorderGroups(orderedIds))
                                },
                                onDeleteSubscription = { groupId ->
                                    onAction(MainAction.DeleteSubscription(groupId))
                                },
                                onEditSubscription = { groupId, remarks, url ->
                                    onAction(MainAction.EditSubscription(groupId, remarks, url))
                                }
                            )
                        }

                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.fillMaxSize(),
                            userScrollEnabled = true,
                            beyondViewportPageCount = 1,
                            key = { page -> groups.getOrNull(page)?.id ?: "group-page-$page" }
                        ) { page ->
                            val group = groups.getOrNull(page) ?: return@HorizontalPager

                            GroupPagerPage(
                                groupId = group.id,
                                mainViewModel = mainViewModel,
                                selectedGuid = selectedGuid,
                                locateTarget = uiState.locateTarget,
                                // Per-group lock id: this list pins
                                // only for its own test; another
                                // group's test starting/finishing
                                // must not re-pin or unlock it.
                                testScrollLockId =
                                    uiState.testScrollLockIds[group.id] ?: 0L,
                                doubleColumnDisplay = doubleColumnDisplay,
                                searchQuery = searchQuery,
                                onSelectServer = { guid -> onAction(MainAction.SelectServer(guid)) },
                                onEditServer = { guid, profile -> onAction(MainAction.EditServer(guid, profile)) },
                                onShareServer = { guid, profile ->
                                    shareTarget = Triple(guid, profile, false)
                                },
                                onMoreServer = { guid, profile ->
                                    shareTarget = Triple(guid, profile, true)
                                },
                                onRemoveServer = removeServer,
                                favouriteGuids = uiState.favouriteGuids,
                                onToggleFavourite = { guid ->
                                    onAction(MainAction.ToggleFavourite(guid))
                                },
                                selectionMode = selectionMode &&
                                    selectionGroupId == group.id,
                                selectedGuids = selectedGuids,
                                onToggleSelect = onToggleSelectStable,
                                onLongPressSelect = { guid ->
                                    selectionGroupId = group.id
                                    selectionMode = true
                                    selectedGuids = setOf(guid)
                                },
                                contentPadding = listContentPadding
                            )
                        }
                    }
                }
                MainBottomBar(
                    // Classic bar, exactly as before: a connected
                    // normal config shows flag + "Connection
                    // succeeded in X ms" + "(CC) IP" (displayText).
                    // Lane messages (Psiphon/WARP/Smart) and
                    // connecting progress still override; a normal
                    // config's name never does.
                    displayText = if (silcoStatus.message.isNotEmpty() &&
                        (silcoStatus.connecting ||
                            (silcoStatus.connected &&
                                silcoStatus.lane != SilcoConnect.Lane.NONE))
                    ) silcoStatus.message else displayText,
                    // Flag only in the classic connected state
                    // (normal config, lane NONE): not beside lane,
                    // connecting, speed or disconnected/test text.
                    flagCountryCode = if (silcoStatus.connected &&
                        silcoStatus.lane == SilcoConnect.Lane.NONE &&
                        silcoStatus.countryCode.length == 2
                    ) silcoStatus.countryCode else "",
                    isRunning = isRunning || silcoStatus.connected || silcoStatus.connecting,
                    isDarkTheme = isDarkTheme,
                    onAction = wrappedOnAction,
                    isConnecting = silcoStatus.connecting,
                    connectMode = connectMode,
                    speedDismissSignal = speedDismissSignal,
                    onBoundsChanged = { offset, size ->
                        bottomBarWindowOffset = offset
                        bottomBarWindowSize = size
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .onSizeChanged { bottomBarHeightPx = it.height }
                )
            }
        }
    }
}
