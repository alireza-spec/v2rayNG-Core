package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs as absFloat
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.v2ray.ang.ui.mobile.compose.FlagImage
import com.v2ray.ang.ui.mobile.compose.extractFlag
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.R
import com.v2ray.ang.dto.LocateTarget
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.ServersCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.extension.moveItem
import com.v2ray.ang.extension.nullIfBlank
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.SilcoConnect
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.ConfigHealthManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.Utils
import com.v2ray.ang.ui.mobile.compose.ItemDivider
import com.v2ray.ang.ui.mobile.compose.ReorderableGridItem
import com.v2ray.ang.ui.mobile.compose.ReorderableListItem
import com.v2ray.ang.ui.mobile.compose.colorConfigType
import com.v2ray.ang.ui.mobile.compose.colorPing
import com.v2ray.ang.ui.mobile.compose.colorPingRed
import com.v2ray.ang.ui.mobile.compose.verticalScrollbar
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.vm.MainViewModel
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyGridState
import sh.calvin.reorderable.rememberReorderableLazyListState
import kotlin.math.abs

// @Immutable: every field is a val snapshot built once per load (profile is a
// copy that UI code never mutates), so unchanged rows can skip recomposition
// when e.g. only the selection or another row's ping changes.
@Immutable
internal data class ServerRowUiModel(
    val guid: String,
    val profile: ProfileItem,
    val remarks: String,
    val statistics: String,
    val typeDescription: String,
    val testDelayMillis: Long,
    val subscriptionBadge: String,
    // Flag parse precomputed at build time; rows must not re-parse remarks
    // (allocations + regex) on every recomposition while scrolling.
    val flagCode: String? = null,
    val displayRemarks: String = remarks,
    // Precomputed at build time (background load): deriving these in
    // composition re-ran a regex and an MMKV subscription decode +
    // JSON parse for every row on every recomposition while scrolling.
    val isSystem: Boolean = false,
    val isEmergency: Boolean = false,
    val health: ConfigHealthManager.Record? = null,
)

internal data class ServerGroupUiState(
    val servers: List<ServersCache> = emptyList(),
    val rows: List<ServerRowUiModel> = emptyList(),
    val isFiltered: Boolean = false,
    val pinnedGuids: Set<String> = emptySet(),
    val subscription: SubscriptionItem? = null,
    val usageRefreshing: Boolean = false,
) {
    fun canReorder(groupId: String, searchQuery: String): Boolean =
        groupId.isNotEmpty() && searchQuery.isEmpty() && !isFiltered &&
            groupId != com.v2ray.ang.handler.FavouritesManager.GROUP_ID

    fun moveServer(fromGuid: String, toGuid: String): ServerGroupUiState? {
        if (isFiltered) return null
        val from = servers.indexOfFirst { it.guid == fromGuid }
        val to = servers.indexOfFirst { it.guid == toGuid }
        if (from == to || from < 0 || to < 0) return null
        return copy(
            servers = servers.toMutableList().apply { moveItem(from, to) },
            rows = rows.toMutableList().apply { moveItem(from, to) }
        )
    }
}

internal fun buildServerRowUiModel(
    server: ServersCache,
    subscriptionRemarks: String,
    isEmergencySubscription: Boolean = false,
    healthEnabled: Boolean = true,
): ServerRowUiModel {
    val profile = server.profile
    val (flagCode, displayRemarks) = extractFlag(profile.remarks)
    val isSystem = profile.systemProfile == true ||
        profile.remarks in MmkvManager.SYSTEM_REMARKS
    return ServerRowUiModel(
        guid = server.guid,
        profile = profile,
        remarks = profile.remarks,
        statistics = profile.description.nullIfBlank()
            ?: AngConfigManager.generateDescription(profile),
        typeDescription = serverProtocolDescription(profile),
        testDelayMillis = server.testDelayMillis,
        subscriptionBadge = subscriptionRemarks.firstOrNull()?.uppercase().orEmpty(),
        flagCode = flagCode,
        displayRemarks = displayRemarks,
        isSystem = isSystem,
        isEmergency = !isSystem &&
            (isEmergencySubscription || MmkvManager.hasEmergencyBracket(profile.remarks)),
        // Same rule the row used in composition: system rows never
        // show a health badge. Read here, once per load, off the
        // main thread instead of per row composition.
        health = if (isSystem || !healthEnabled) null
        else ConfigHealthManager.recordFor(profile),
    )
}

private fun serverProtocolDescription(profile: ProfileItem): String {
    if (profile.configType.isComplexType()) return profile.configType.name
    val parts = mutableListOf(profile.configType.name)
    profile.network?.let { network ->
        if (network.isNotBlank() && !network.equals("tcp", ignoreCase = true)) {
            parts.add(network)
        }
    }
    profile.security?.let { security ->
        if (security.isNotBlank()) {
            parts.add(
                if (profile.insecure == true && security.equals("tls", ignoreCase = true)) {
                    "$security insecure"
                } else {
                    security
                }
            )
        }
    }
    return parts.joinToString(" / ")
}

@Composable
fun GroupPagerPage(
    groupId: String,
    mainViewModel: MainViewModel,
    selectedGuid: String?,
    locateTarget: LocateTarget?,
    testScrollLockId: Long = 0L,
    doubleColumnDisplay: Boolean,
    searchQuery: String,
    onSelectServer: (String) -> Unit,
    onEditServer: (String, ProfileItem) -> Unit,
    onShareServer: (String, ProfileItem) -> Unit,
    onMoreServer: (String, ProfileItem) -> Unit,
    onRemoveServer: (String, String, Boolean) -> Unit,
    favouriteGuids: Set<String> = emptySet(),
    onToggleFavourite: (String) -> Unit = {},
    selectionMode: Boolean = false,
    selectedGuids: Set<String> = emptySet(),
    onToggleSelect: (String) -> Unit = {},
    onLongPressSelect: (String) -> Unit = {},
    contentPadding: PaddingValues
) {
    val groupStateFlow = remember(groupId) {
        mainViewModel.serverGroupState(groupId)
    }
    val groupState by groupStateFlow.collectAsStateWithLifecycle()
    val canReorder = !selectionMode &&
        groupState.canReorder(groupId, searchQuery)
    val groupLocateTarget = locateTarget?.takeIf { it.groupId == groupId }
    val actions = remember(
        onSelectServer,
        onEditServer,
        onShareServer,
        onMoreServer,
        onRemoveServer,
        onToggleFavourite,
    ) {
        ServerRowActions(
            select = onSelectServer,
            edit = onEditServer,
            share = onShareServer,
            more = onMoreServer,
            remove = onRemoveServer,
            toggleFavourite = onToggleFavourite,
        )
    }

    // Stable callbacks: fresh lambdas here made the header and the
    // whole server list recompose on every group-state change (each
    // ping-result flush), even when nothing they show had changed.
    val onRefreshUsage = remember(groupId, mainViewModel) {
        { mainViewModel.refreshSubscriptionUsage(groupId) }
    }
    val onLocateHandled = remember(groupLocateTarget, mainViewModel) {
        { groupLocateTarget?.let { mainViewModel.onAction(MainAction.LocateHandled(it)) }; Unit }
    }
    val onMoveServer = remember(groupId, mainViewModel) {
        { from: String, to: String ->
            mainViewModel.onAction(MainAction.MoveServer(groupId, from, to))
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        SubscriptionUsageHeader(
            groupId = groupId,
            subscription = groupState.subscription,
            groupStateFlow = groupStateFlow,
            refreshing = groupState.usageRefreshing,
            onRefresh = onRefreshUsage ?: {},
        )
        Box(modifier = Modifier.weight(1f)) {
            ServerListPage(
                rows = groupState.rows,
        selectedGuid = selectedGuid,
        locateTarget = groupLocateTarget,
        testScrollLockId = testScrollLockId,
        canReorder = canReorder,
        doubleColumnDisplay = doubleColumnDisplay,
        actions = actions,
        onLocateHandled = onLocateHandled,
                favouriteGuids = favouriteGuids,
                pinnedGuids = groupState.pinnedGuids,
                selectionMode = selectionMode,
                selectedGuids = selectedGuids,
                onToggleSelect = onToggleSelect,
                onLongPressSelect = onLongPressSelect,
                onMoveServer = onMoveServer,
                contentPadding = contentPadding
            )
        }
    }
}

@Immutable
private class ServerRowActions(
    val select: (String) -> Unit,
    val edit: (String, ProfileItem) -> Unit,
    val share: (String, ProfileItem) -> Unit,
    val more: (String, ProfileItem) -> Unit,
    val remove: (String, String, Boolean) -> Unit,
    val toggleFavourite: (String) -> Unit = {},
)

@Composable
private fun ServerListPage(
    rows: List<ServerRowUiModel>,
    selectedGuid: String?,
    locateTarget: LocateTarget?,
    testScrollLockId: Long = 0L,
    canReorder: Boolean,
    doubleColumnDisplay: Boolean,
    actions: ServerRowActions,
    favouriteGuids: Set<String> = emptySet(),
    pinnedGuids: Set<String> = emptySet(),
    selectionMode: Boolean = false,
    selectedGuids: Set<String> = emptySet(),
    onToggleSelect: (String) -> Unit = {},
    onLongPressSelect: (String) -> Unit = {},
    onLocateHandled: () -> Unit,
    onMoveServer: (String, String) -> Unit,
    contentPadding: PaddingValues
) {
    fun move(from: Any?, to: Any?) {
        if (from is String && to is String) onMoveServer(from, to)
    }

    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    // Test scroll law: pinned to top from test start until test
    // end; a manual drag by the user releases the pin for this
    // test only (never fight the user).
    var userScrollOverride by remember(testScrollLockId) {
        mutableStateOf(false)
    }
    val testLockModifier = Modifier.pointerInput(testScrollLockId) {
        if (testScrollLockId == 0L) return@pointerInput
        awaitPointerEventScope {
            while (true) {
                val down = awaitPointerEvent().changes
                    .firstOrNull { it.pressed } ?: continue
                val startY = down.position.y
                var dragging = false
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull() ?: break
                    if (!change.pressed) break
                    if (absFloat(change.position.y - startY) >
                        viewConfiguration.touchSlop
                    ) dragging = true
                }
                if (dragging) userScrollOverride = true
            }
        }
    }
    LaunchedEffect(testScrollLockId, rows, userScrollOverride, doubleColumnDisplay) {
        if (testScrollLockId != 0L && !userScrollOverride && rows.isNotEmpty()) {
            if (doubleColumnDisplay) gridState.scrollToItem(0, 0)
            else listState.scrollToItem(0, 0)
        }
    }
    if (doubleColumnDisplay) {
        val reorderableGridState = if (canReorder) {
            rememberReorderableLazyGridState(gridState) { from, to ->
                move(from.key, to.key)
            }
        } else null

        LocateTargetEffect(locateTarget, rows, gridState, onLocateHandled)

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            state = gridState,
            modifier = Modifier
                .fillMaxSize()
                .then(testLockModifier)
                .verticalScrollbar(gridState),
            contentPadding = contentPadding
        ) {
            itemsIndexed(items = rows, key = { _, item -> item.guid }, contentType = { _, _ -> "server" }) { _, row ->
                val content: @Composable () -> Unit = {
                    ServerItemColumn(
                        row = row,
                        isSelected = row.guid == selectedGuid,
                        doubleColumnDisplay = true,
                        actions = actions,
                        isFavourite = row.guid in favouriteGuids,
                        isPinned = row.guid in pinnedGuids,
                        selectionMode = selectionMode,
                        isChecked = row.guid in selectedGuids,
                        onToggleSelect = onToggleSelect,
                        onLongPressSelect = onLongPressSelect
                    )
                }
                if (canReorder && reorderableGridState != null) {
                    ReorderableItem(
                        reorderableGridState,
                        key = row.guid
                    ) { isDragging ->
                        ReorderableGridItem(
                            scope = this,
                            isDragging = isDragging
                        ) { content() }
                    }
                } else {
                    Box(modifier = Modifier.animateItem(placementSpec = androidx.compose.animation.core.tween(220))) { content() }
                }
            }
        }
    } else {
        val reorderableState = if (canReorder) {
            rememberReorderableLazyListState(listState) { from, to ->
                move(from.key, to.key)
            }
        } else null

        LocateTargetEffect(locateTarget, rows, listState, onLocateHandled)

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .then(testLockModifier)
                .verticalScrollbar(listState),
            contentPadding = contentPadding
        ) {
            itemsIndexed(items = rows, key = { _, item -> item.guid }, contentType = { _, _ -> "server" }) { _, row ->
                if (canReorder && reorderableState != null) {
                    ReorderableItem(
                        reorderableState,
                        key = row.guid
                    ) { isDragging ->
                        val itemScope = this
                        // ReorderableItem is a Box, so a bare divider would be drawn over the top of the
                        // row (including the first one); the Column puts it below the row instead.
                        Column {
                            ReorderableListItem(
                                scope = itemScope,
                                isDragging = isDragging
                            ) {
                                ServerItemRow(
                                    row = row,
                                    isSelected = row.guid == selectedGuid,
                                    actions = actions,
                                    isFavourite = row.guid in favouriteGuids,
                                    isPinned = row.guid in pinnedGuids,
                                    selectionMode = selectionMode,
                                    isChecked = row.guid in selectedGuids,
                                    onToggleSelect = onToggleSelect,
                                    onLongPressSelect = onLongPressSelect
                                )
                            }
                            ItemDivider()
                        }
                    }
                } else {
                    Column(modifier = Modifier.animateItem(placementSpec = androidx.compose.animation.core.tween(220))) {
                    ServerItemRow(
                        row = row,
                        isSelected = row.guid == selectedGuid,
                        actions = actions,
                        isFavourite = row.guid in favouriteGuids,
                        isPinned = row.guid in pinnedGuids,
                        selectionMode = selectionMode,
                        isChecked = row.guid in selectedGuids,
                        onToggleSelect = onToggleSelect,
                        onLongPressSelect = onLongPressSelect
                    )
                    ItemDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun LocateTargetEffect(
    target: LocateTarget?,
    rows: List<ServerRowUiModel>,
    state: LazyListState,
    onHandled: () -> Unit,
) {
    if (target == null) return
    LaunchedEffect(target, rows) {
        val index = rows.indexOfFirst { it.guid == target.serverGuid }
        if (index < 0) {
            // Filtered out (search) or gone: disarm instead of
            // staying armed and yanking the list much later when
            // the filter clears. Short grace for a rows reload
            // already in flight; a rows change restarts this.
            kotlinx.coroutines.delay(700)
            onHandled()
            return@LaunchedEffect
        }
        val offset = if (index == 0) 0 else -state.layoutInfo.viewportSize.height / 3
        state.scrollToItem(index, offset)
        onHandled()
    }
}

@Composable
private fun LocateTargetEffect(
    target: LocateTarget?,
    rows: List<ServerRowUiModel>,
    state: LazyGridState,
    onHandled: () -> Unit,
) {
    if (target == null) return
    LaunchedEffect(target, rows) {
        val index = rows.indexOfFirst { it.guid == target.serverGuid }
        if (index < 0) {
            // Filtered out (search) or gone: disarm instead of
            // staying armed and yanking the list much later when
            // the filter clears. Short grace for a rows reload
            // already in flight; a rows change restarts this.
            kotlinx.coroutines.delay(700)
            onHandled()
            return@LaunchedEffect
        }
        val offset = if (index == 0) 0 else -state.layoutInfo.viewportSize.height / 3
        state.scrollToItem(index, offset)
        onHandled()
    }
}

/** Star toggle shown on every config row (Emergency and system
 *  included), immediately before the delete icon. Empty star adds
 *  to Favourites, filled star removes; no ping or sort follows. */
@Composable
private fun FavouriteStarButton(
    isFavourite: Boolean,
    onToggle: () -> Unit,
) {
    IconButton(onClick = onToggle, Modifier.size(36.dp)) {
        Icon(
            painterResource(
                if (isFavourite) R.drawable.ic_star_24dp
                else R.drawable.ic_star_border_24dp
            ),
            stringResource(
                if (isFavourite) R.string.silco_favourite_remove
                else R.string.silco_favourite_add
            ),
            Modifier.size(24.dp),
            tint = if (isFavourite) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
}

@Composable
private fun ServerItemRow(
    row: ServerRowUiModel,
    isSelected: Boolean,
    actions: ServerRowActions,
    isFavourite: Boolean = false,
    isPinned: Boolean = false,
    selectionMode: Boolean = false,
    isChecked: Boolean = false,
    onToggleSelect: (String) -> Unit = {},
    onLongPressSelect: (String) -> Unit = {},
) {
    ServerListItem(
        row = row,
        isSelected = isSelected,
        doubleColumnDisplay = false,
        actions = actions,
        isFavourite = isFavourite,
        isPinned = isPinned,
        selectionMode = selectionMode,
        isChecked = isChecked,
        onToggleSelect = onToggleSelect,
        onLongPressSelect = onLongPressSelect
    )
}

@Composable
private fun ServerItemColumn(
    row: ServerRowUiModel,
    isSelected: Boolean,
    doubleColumnDisplay: Boolean,
    actions: ServerRowActions,
    isFavourite: Boolean = false,
    isPinned: Boolean = false,
    selectionMode: Boolean = false,
    isChecked: Boolean = false,
    onToggleSelect: (String) -> Unit = {},
    onLongPressSelect: (String) -> Unit = {},
) {
    Column {
        ServerListItem(
            row = row,
            isSelected = isSelected,
            doubleColumnDisplay = doubleColumnDisplay,
            actions = actions,
            isFavourite = isFavourite,
            isPinned = isPinned,
            selectionMode = selectionMode,
            isChecked = isChecked,
            onToggleSelect = onToggleSelect,
            onLongPressSelect = onLongPressSelect
        )
        ItemDivider()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ServerListItem(
    row: ServerRowUiModel,
    isSelected: Boolean,
    doubleColumnDisplay: Boolean,
    actions: ServerRowActions,
    isFavourite: Boolean = false,
    isPinned: Boolean = false,
    selectionMode: Boolean = false,
    isChecked: Boolean = false,
    onToggleSelect: (String) -> Unit = {},
    onLongPressSelect: (String) -> Unit = {},
) {
    val isSystem = row.isSystem
    val isEmergency = row.isEmergency
    val context = LocalContext.current
    // System lane rows never show a fake -1ms; real proof ping lives in
    // the lane status, not in a stored test delay.
    val testResult = if (isSystem || row.testDelayMillis == 0L) {
        ""
    } else {
        stringResource(R.string.server_test_delay_value, row.testDelayMillis)
    }
    val selectedStateDescription = if (isSelected) {
        stringResource(R.string.acc_selected_server)
    } else {
        null
    }
    // Hold 1.5 seconds to enter multi-select (first held config is
    // checked automatically). In selection mode a tap toggles.
    val baseViewConfiguration = LocalViewConfiguration.current
    val longPressConfiguration = remember(baseViewConfiguration) {
        object : ViewConfiguration by baseViewConfiguration {
            override val longPressTimeoutMillis: Long = 1_500L
        }
    }
    // Checked rows get a layered, theme-aware wash over the whole
    // row: surfaceContainerHighest is several steps lighter than the
    // near-black dark surface and several steps darker than the white
    // light surface, blended with primaryContainer so it follows the
    // app/dynamic theme. Animated with the checkbox motion; text,
    // ping and icons stay on their theme colors and remain readable.
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val checkedRowColor = lerp(
        MaterialTheme.colorScheme.surfaceContainerHighest,
        MaterialTheme.colorScheme.primaryContainer,
        0.35f
    )
    val rowBackground by animateColorAsState(
        targetValue = if (selectionMode && isChecked) checkedRowColor
        else Color.Transparent,
        animationSpec = tween(220),
        label = "selectionRowBackground"
    )
    CompositionLocalProvider(
        LocalViewConfiguration provides longPressConfiguration
    ) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBackground)
            .height(IntrinsicSize.Min)
            .semantics {
                if (selectedStateDescription != null) {
                    stateDescription = selectedStateDescription
                }
            }
            .combinedClickable(
                onClick = {
                    if (selectionMode) onToggleSelect(row.guid)
                    else actions.select(row.guid)
                },
                onLongClick = {
                    if (!selectionMode) onLongPressSelect(row.guid)
                }
            )
    ) {
        AnimatedVisibility(
            visible = selectionMode,
            enter = expandHorizontally(tween(220)) +
                slideInHorizontally(tween(220)) { if (isRtl) it else -it } + fadeIn(tween(220)),
            exit = shrinkHorizontally(tween(200)) +
                slideOutHorizontally(tween(200)) { if (isRtl) it else -it } + fadeOut(tween(200))
        ) {
            Checkbox(
                checked = isChecked,
                onCheckedChange = { onToggleSelect(row.guid) },
                colors = CheckboxDefaults.colors(
                    checkedColor = MaterialTheme.colorScheme.primary,
                    checkmarkColor = MaterialTheme.colorScheme.onPrimary,
                    uncheckedColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    disabledCheckedColor = MaterialTheme.colorScheme.primary
                        .copy(alpha = 0.5f),
                    disabledUncheckedColor = MaterialTheme.colorScheme
                        .onSurfaceVariant.copy(alpha = 0.5f),
                    disabledIndeterminateColor = MaterialTheme.colorScheme
                        .primary.copy(alpha = 0.5f)
                ),
                modifier = Modifier.padding(start = 4.dp)
            )
        }
        Box(
            Modifier
                .width(10.dp)
                .fillMaxHeight()
        ) {
            if (isSelected) {
                Row {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier
                            .width(4.dp)
                            .fillMaxHeight()
                            .padding(vertical = 10.dp)
                            .background(MaterialTheme.colorScheme.primary)
                    )
                }
            }
        }

        Column(
            Modifier
                .weight(1f)
                .padding(start = 8.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                row.flagCode?.let { FlagImage(it, 20.dp); Spacer(Modifier.width(8.dp)) }
                val titleStyle = MaterialTheme.typography.bodyLarge
                Text(row.displayRemarks, Modifier.weight(1f), style = remember(titleStyle) { titleStyle.copy(lineBreak = LineBreak.Paragraph) }, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val cycleGuids by SilcoConnect.selectedCycleGuids.collectAsStateWithLifecycle()
                if (row.guid in cycleGuids) {
                    Icon(
                        painterResource(R.drawable.ic_refresh_24dp),
                        stringResource(R.string.silco_connect_selected),
                        Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(2.dp))
                }
                if (isPinned) {
                    // Small faint pin beside the row options: pinned
                    // here, stays on top, still ping-tested.
                    Icon(
                        painterResource(R.drawable.ic_push_pin_24dp),
                        stringResource(R.string.silco_pin_configs),
                        Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                            .copy(alpha = 0.55f)
                    )
                    Spacer(Modifier.width(2.dp))
                }
                // In selection mode the row tap toggles the
                // checkbox; share/edit/delete/star must not fire
                // from the same row.
                if (selectionMode) {
                    // no row actions while selecting
                } else if (isSystem) {
                    // Locked system profile: lock + System badge, no
                    // share/edit. Delete exists but only behind a
                    // confirmation dialog; the profile is recreated
                    // on the next connection.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            painterResource(R.drawable.ic_lock_24dp),
                            stringResource(R.string.silco_system_profile),
                            Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            stringResource(R.string.silco_system_profile),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1
                        )
                        FavouriteStarButton(isFavourite) {
                            actions.toggleFavourite(row.guid)
                        }
                        IconButton(
                            onClick = { actions.remove(row.guid, row.remarks, row.isSystem) },
                            Modifier.size(36.dp)
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_delete_24dp),
                                stringResource(R.string.acc_delete),
                                Modifier.size(24.dp)
                            )
                        }
                    }
                } else if (isEmergency) {
                    // Emergency: no Locked badge/icon and no share/edit
                    // (the absence shows the lock; the logic still
                    // locks). Only Telegram + star + delete, both layouts.
                    IconButton(
                        onClick = { Utils.openUri(context, AppConfig.TG_CHANNEL_URL) },
                        Modifier.size(36.dp)
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_telegram_24dp),
                            stringResource(R.string.sub_usage_telegram),
                            Modifier.size(24.dp)
                        )
                    }
                    FavouriteStarButton(isFavourite) {
                        actions.toggleFavourite(row.guid)
                    }
                    IconButton(onClick = { actions.remove(row.guid, row.remarks, row.isSystem) }, Modifier.size(36.dp)) {
                        Icon(
                            painterResource(R.drawable.ic_delete_24dp),
                            stringResource(R.string.acc_delete),
                            Modifier.size(24.dp)
                        )
                    }
                } else if (doubleColumnDisplay) {
                    FavouriteStarButton(isFavourite) {
                        actions.toggleFavourite(row.guid)
                    }
                    IconButton(onClick = { actions.more(row.guid, row.profile) }, Modifier.size(36.dp)) {
                        Icon(
                            painterResource(R.drawable.ic_more_vert_24dp),
                            stringResource(R.string.acc_more),
                            Modifier.size(24.dp)
                        )
                    }
                } else {
                    IconButton(onClick = { actions.share(row.guid, row.profile) }, Modifier.size(36.dp)) {
                        Icon(
                            painterResource(R.drawable.ic_share_24dp),
                            stringResource(R.string.title_configuration_share),
                            Modifier.size(24.dp)
                        )
                    }
                    IconButton(onClick = { actions.edit(row.guid, row.profile) }, Modifier.size(36.dp)) {
                        Icon(
                            painterResource(R.drawable.ic_edit_24dp),
                            stringResource(R.string.acc_edit),
                            Modifier.size(24.dp)
                        )
                    }
                    FavouriteStarButton(isFavourite) {
                        actions.toggleFavourite(row.guid)
                    }
                    IconButton(onClick = { actions.remove(row.guid, row.remarks, row.isSystem) }, Modifier.size(36.dp)) {
                        Icon(
                            painterResource(R.drawable.ic_delete_24dp),
                            stringResource(R.string.acc_delete),
                            Modifier.size(24.dp)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (row.subscriptionBadge.isNotBlank()) {
                    Box(
                        Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)), Alignment.Center
                    ) {
                        Text(row.subscriptionBadge, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    }
                }
                Text(
                    row.statistics,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    row.typeDescription,
                    modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorConfigType,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    testResult,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (row.testDelayMillis < 0L) colorPingRed else colorPing,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            // Config health: only when a real measurement exists.
            // Precomputed in the row model; refreshed with ping results.
            val health = row.health
            if (health != null) {
                val statusText = stringResource(
                    when (health.status) {
                        ConfigHealthManager.Status.HEALTHY -> R.string.silco_health_healthy
                        ConfigHealthManager.Status.WEAK -> R.string.silco_health_weak
                        ConfigHealthManager.Status.DEAD -> R.string.silco_health_dead
                    }
                )
                val reasonText = when (health.reason) {
                    ConfigHealthManager.Reason.NONE -> ""
                    ConfigHealthManager.Reason.NO_ANSWER ->
                        " · " + stringResource(R.string.silco_health_reason_no_answer)
                    ConfigHealthManager.Reason.PROOF_FAILED ->
                        " · " + stringResource(R.string.silco_health_reason_proof)
                    ConfigHealthManager.Reason.DISCONNECTED ->
                        " · " + stringResource(R.string.silco_health_reason_disconnected)
                    ConfigHealthManager.Reason.SPEED_FAILED ->
                        " · " + stringResource(R.string.silco_health_reason_speed)
                }
                val lastText = if (health.lastTestAt > 0) {
                    " · " + android.text.format.DateFormat.format(
                        "MM-dd HH:mm", health.lastTestAt
                    ).toString()
                } else ""
                Text(
                    stringResource(
                        R.string.silco_health_row, statusText, health.score
                    ) + reasonText + lastText,
                    style = MaterialTheme.typography.bodySmall,
                    color = when (health.status) {
                        ConfigHealthManager.Status.HEALTHY -> colorPing
                        ConfigHealthManager.Status.WEAK ->
                            MaterialTheme.colorScheme.onSurfaceVariant
                        ConfigHealthManager.Status.DEAD -> colorPingRed
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
    }
}

internal suspend fun PagerState.navigateToPageOptimized(
    targetPage: Int,
    animateAdjacentPage: Boolean = true
) {
    if (pageCount <= 0) return
    val target = targetPage.coerceIn(0, pageCount - 1)
    val current = settledPage.coerceIn(0, pageCount - 1)
    if (target == current) return

    if (abs(target - current) == 1 && animateAdjacentPage) {
        animateScrollToPage(target)
    } else {
        scrollToPage(target)
    }
}
