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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.ui.mobile.compose.LocalDarkTheme
import com.v2ray.ang.ui.mobile.compose.QRCodeDialog
import com.v2ray.ang.ui.mobile.compose.SubscriptionUpdateDialog
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.vm.MainViewModel
import androidx.compose.ui.platform.LocalContext
import com.v2ray.ang.core.SilcoConnect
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
    val displayText = mainViewModel.formatStatus(uiState.status)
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
    var showSubscriptionUpdateDialog by remember { mutableStateOf(false) }
    var showRemoveConfirm by rememberSaveable(stateSaver = ServerDeleteTarget.Saver) {
        mutableStateOf<ServerDeleteTarget?>(null)
    }

    var shareTarget by remember { mutableStateOf<Triple<String, ProfileItem, Boolean>?>(null) }
    val silcoStatus by SilcoConnect.status.collectAsStateWithLifecycle()
    var showConnectMenu by remember { mutableStateOf(false) }
    var showSubImport by remember { mutableStateOf(false) }
    var showImportServers by remember { mutableStateOf(false) }
    var showModes by remember { mutableStateOf(false) }
    val connectMode by SilcoConnect.mode.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { SilcoConnect.cleanupReadySubs() }
        onAction(MainAction.RefreshGroups)
        mainViewModel.refreshAllSubscriptionUsageOnEntry()
    }
    val context = LocalContext.current
    val wrappedOnAction: (MainAction) -> Unit = { action ->
        when {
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
    val removeServer: (String, String) -> Unit = { guid, profileName ->
        if (confirmRemove) {
            showRemoveConfirm = ServerDeleteTarget(guid, profileName)
        } else {
            onAction(MainAction.RemoveServer(guid))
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
    // Height of the floating connection bar, so the server lists can scroll clear of it.
    var bottomBarHeightPx by remember { mutableIntStateOf(0) }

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
        onConfirmRemove = { guid -> showRemoveConfirm = null; onAction(MainAction.RemoveServer(guid)) }
    )

    if (shareTarget != null) {
        val (guid, profile, more) = shareTarget!!
        ShareMethodDialog(
            guid = guid,
            profile = profile,
            more = more,
            onDismiss = { shareTarget = null },
            onAction = onAction,
            onRemove = removeServer,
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
            onModeChange = { SilcoConnect.setMode(it) },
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
            onImportText = { text -> onAction(MainAction.ImportBatchConfig(text)) },
            onImportClipboard = { onAction(MainAction.ImportClipboard) }
        )
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            MainDrawerContent(
                drawerState = drawerState,
                onNavigate = { route ->
                    scope.launch { drawerState.close() }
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
                    onAction = wrappedOnAction,
                    onMoreMenuAction = { action ->
                        when (action) {
                            MainMoreMenuAction.RestartService -> onAction(MainAction.RestartService)
                            MainMoreMenuAction.DeleteAll -> showDelAllConfirm = true
                            MainMoreMenuAction.DeleteDuplicate -> showDelDuplicateConfirm = true
                            MainMoreMenuAction.DeleteInvalid -> showDelInvalidConfirm = true
                            MainMoreMenuAction.ExportAll -> onAction(MainAction.ExportAll)
                            MainMoreMenuAction.LocateSelected -> onAction(MainAction.LocateSelectedServer)
                            MainMoreMenuAction.SortByTestResults -> onAction(MainAction.SortByTestResults)
                            MainMoreMenuAction.TestAll -> onAction(MainAction.TestAllServers)
                            MainMoreMenuAction.TestAllRealPing -> onAction(MainAction.TestRealAllServers)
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
                                selectedGroupId = groups.getOrNull(pagerState.currentPage)?.id
                                    ?: uiState.selectedGroupId,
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
                                contentPadding = PaddingValues(
                                    start = 0.dp,
                                    top = 0.dp,
                                    end = 0.dp,
                                    bottom = bottomBarHeight + 8.dp
                                )
                            )
                        }
                    }
                }
                MainBottomBar(
                    displayText = if (silcoStatus.message.isNotEmpty() &&
                        (silcoStatus.connecting || silcoStatus.connected)
                    ) silcoStatus.message else displayText,
                    isRunning = isRunning || silcoStatus.connected || silcoStatus.connecting,
                    isDarkTheme = isDarkTheme,
                    onAction = wrappedOnAction,
                    isConnecting = silcoStatus.connecting,
                    connectMode = connectMode,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .onSizeChanged { bottomBarHeightPx = it.height }
                )
            }
        }
    }
}
