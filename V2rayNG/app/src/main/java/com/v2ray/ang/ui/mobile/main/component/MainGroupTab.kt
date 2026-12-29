package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.GroupMapItem
import com.v2ray.ang.handler.FavouritesManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.vm.MainViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

private val TAB_BAR_PADDING = 3.dp
private val TAB_SPACING = 2.dp
private val TAB_HEIGHT = 30.dp

private fun GroupMapItem.isPinned(): Boolean =
    id.isEmpty() || id == AppConfig.DEFAULT_SUBSCRIPTION_ID ||
        FavouritesManager.isFavouritesGroup(id)

/**
 * Subscription group tabs: a floating rounded bar whose selected tab is a tinted pill and whose
 * server count is a small badge.
 *
 * While all tabs fit, they share the bar width equally (like Telegram's folder tabs); once they
 * no longer fit, they keep their natural width and the bar scrolls horizontally, keeping the
 * selected tab in view.
 *
 * Holding a tab drags it horizontally to reorder the subscriptions; the new order is reported
 * through [onReorder] when the drag ends so it can be persisted. The Default group (and the
 * virtual All group) stay pinned in place: they cannot be dragged and nothing can cross them.
 */
@Composable
fun GroupTabBar(
    groups: List<GroupMapItem>,
    selectedGroupId: String,
    mainViewModel: MainViewModel,
    onTabClick: (String) -> Unit,
    onReorder: (List<String>) -> Unit,
    onDeleteSubscription: (String) -> Unit,
    onEditSubscription: (String, String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    // The plain surface color equals the screen background in dark mode, so the bar needs its own tone there.
    val dark = colors.surface.luminance() < 0.5f

    // Local order while dragging; committed through onReorder when the drag ends.
    var visualGroups by remember { mutableStateOf(groups) }
    var dragging by remember { mutableStateOf(false) }
    var menuGroup by remember { mutableStateOf<GroupMapItem?>(null) }
    var deleteGroup by remember { mutableStateOf<GroupMapItem?>(null) }
    var editGroup by remember { mutableStateOf<GroupMapItem?>(null) }
    LaunchedEffect(groups, dragging) {
        if (!dragging) visualGroups = groups
    }

    val lazyListState = rememberLazyListState()
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        val current = visualGroups
        if (from.index !in current.indices || to.index !in current.indices) return@rememberReorderableLazyListState
        if (current[from.index].isPinned()) return@rememberReorderableLazyListState
        // Nothing crosses a pinned tab, so Default never moves.
        val crossesPinned = current.indices.any { index ->
            current[index].isPinned() &&
                ((from.index < index && to.index >= index) || (from.index > index && to.index <= index))
        }
        if (crossesPinned) return@rememberReorderableLazyListState
        visualGroups = current.toMutableList().apply {
            add(to.index, removeAt(from.index))
        }
    }

    // Keep the selected tab in view when selection changes from outside the bar.
    LaunchedEffect(selectedGroupId, groups) {
        if (dragging) return@LaunchedEffect
        val index = groups.indexOfFirst { it.id == selectedGroupId }
        if (index >= 0) {
            val visible = lazyListState.layoutInfo.visibleItemsInfo
            if (visible.none { it.index == index }) {
                lazyListState.animateScrollToItem(index)
            }
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = CircleShape,
        color = if (dark) colors.surfaceContainerHigh else colors.surface,
        border = BorderStroke(0.5.dp, colors.outlineVariant.copy(alpha = if (dark) 0.6f else 0.35f)),
        shadowElevation = 3.dp
    ) {
        BoxWithConstraints {
            val count = visualGroups.size.coerceAtLeast(1)
            val available = maxWidth - TAB_BAR_PADDING * 2
            val equalShare = (available - TAB_SPACING * (count - 1)) / count

            LazyRow(
                state = lazyListState,
                contentPadding = PaddingValues(TAB_BAR_PADDING),
                horizontalArrangement = Arrangement.spacedBy(TAB_SPACING),
                verticalAlignment = Alignment.CenterVertically
            ) {
                itemsIndexed(
                    items = visualGroups,
                    key = { _, group -> group.id }
                ) { _, group ->
                    val pinned = group.isPinned()
                    ReorderableItem(
                        state = reorderableState,
                        key = group.id,
                        enabled = !pinned,
                        modifier = Modifier.animateItem()
                    ) { isDragging ->
                        val countFlow = remember(group.id, mainViewModel) {
                            mainViewModel.serverCountForGroup(group.id)
                        }
                        val hapticFeedback = LocalHapticFeedback.current
                        val scale by animateFloatAsState(
                            targetValue = if (isDragging) 1.06f else 1f,
                            label = "GroupTabDragScale"
                        )
                        GroupTabItem(
                            group = group,
                            selected = group.id == selectedGroupId,
                            isDragging = isDragging,
                            countFlow = countFlow,
                            onClick = { onTabClick(group.id) },
                            modifier = Modifier
                                .widthIn(
                                    min = equalShare,
                                    max = maxOf(equalShare, 180.dp)
                                )
                                .height(TAB_HEIGHT)
                                .zIndex(if (isDragging) 1f else 0f)
                                .graphicsLayer {
                                    scaleX = scale
                                    scaleY = scale
                                }
                                .then(
                                    if (isDragging) {
                                        Modifier.shadow(6.dp, CircleShape)
                                    } else {
                                        Modifier
                                    }
                                )
                                .then(
                                    if (pinned) {
                                        Modifier
                                    } else {
                                        Modifier.longHoldObserver(group.id) { menuGroup = group }
                                    }
                                )
                                .then(
                                    if (pinned) {
                                        Modifier
                                    } else {
                                        Modifier.longPressDraggableHandle(
                                            onDragStarted = {
                                                dragging = true
                                                hapticFeedback.performHapticFeedback(
                                                    HapticFeedbackType.GestureThresholdActivate
                                                )
                                            },
                                            onDragStopped = {
                                                dragging = false
                                                val orderedIds = visualGroups.map { it.id }
                                                if (orderedIds != groups.map { it.id }) {
                                                    onReorder(orderedIds)
                                                }
                                            }
                                        )
                                    }
                                )
                        )
                    }
                }
            }
        }
    }

    menuGroup?.let { group ->
        AlertDialog(
            onDismissRequest = { menuGroup = null },
            title = { Text(group.remarks) },
            text = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Emergency is locked: no edit entry at all, so the
                    // mother link can never surface from the hold menu.
                    if (group.remarks != MmkvManager.EMERGENCY_SUBSCRIPTION_NAME) {
                        TextButton(onClick = {
                            menuGroup = null
                            editGroup = group
                        }) { Text(stringResource(R.string.action_edit)) }
                    }
                    TextButton(onClick = {
                        menuGroup = null
                        deleteGroup = group
                    }) {
                        Icon(
                            painterResource(R.drawable.ic_delete_24dp),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.height(18.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            stringResource(R.string.action_delete),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { menuGroup = null }) {
                    Text(stringResource(R.string.silco_cancel))
                }
            }
        )
    }

    deleteGroup?.let { group ->
        AlertDialog(
            onDismissRequest = { deleteGroup = null },
            title = { Text(stringResource(R.string.silco_sub_delete_title)) },
            text = { Text(stringResource(R.string.silco_sub_delete_message, group.remarks)) },
            confirmButton = {
                TextButton(onClick = {
                    deleteGroup = null
                    onDeleteSubscription(group.id)
                }) {
                    Icon(
                        painterResource(R.drawable.ic_delete_24dp),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.height(18.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        stringResource(R.string.action_delete),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteGroup = null }) {
                    Text(stringResource(R.string.silco_cancel))
                }
            }
        )
    }

    editGroup?.let { group ->
        val currentUrl = remember(group.id) {
            val item = MmkvManager.decodeSubscription(group.id)
            if (MmkvManager.isEmergencySubscription(item)) ""
            else item?.url.orEmpty()
        }
        var name by remember(group.id) { mutableStateOf(group.remarks) }
        var link by remember(group.id) { mutableStateOf(currentUrl) }
        AlertDialog(
            onDismissRequest = { editGroup = null },
            title = { Text(stringResource(R.string.silco_sub_edit_title)) },
            text = {
                androidx.compose.foundation.layout.Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(stringResource(R.string.silco_sub_name)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = link,
                        onValueChange = { link = it },
                        label = { Text(stringResource(R.string.silco_sub_link)) },
                        singleLine = false,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank(),
                    onClick = {
                        editGroup = null
                        onEditSubscription(group.id, name.trim(), link.trim())
                    }
                ) { Text(stringResource(R.string.acc_save)) }
            },
            dismissButton = {
                TextButton(onClick = { editGroup = null }) {
                    Text(stringResource(R.string.silco_cancel))
                }
            }
        )
    }
}

@Composable
private fun GroupTabItem(
    group: GroupMapItem,
    selected: Boolean,
    isDragging: Boolean,
    countFlow: StateFlow<Int>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val serverCount by countFlow.collectAsStateWithLifecycle()
    // The default group (empty id) never showed a count.
    val count = if (group.id.isEmpty()) 0 else serverCount
    val colors = MaterialTheme.colorScheme

    // One selectable node: name, count and selected state are announced together.
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(
                when {
                    isDragging -> colors.surfaceContainerHighest
                    selected -> colors.primary.copy(alpha = 0.12f)
                    else -> Color.Transparent
                }
            )
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = group.remarks,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = if (selected) colors.primary else colors.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
        if (count > 0) {
            Spacer(Modifier.width(3.dp))
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
                    .clip(CircleShape)
                    .background(if (selected) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.55f))
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = count.toString(),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 12.sp),
                    color = if (selected) colors.onPrimary else colors.surface,
                    maxLines = 1
                )
            }
        }
    }
}

/**
 * Fires [onLongHold] when the tab is held still for 1.5 seconds.
 * Observes in the initial pass without consuming, so the long-press drag
 * reorder handle keeps working; moving beyond touch slop cancels the hold.
 */
private fun Modifier.longHoldObserver(key: Any, onLongHold: () -> Unit): Modifier =
    // Keyed: pointerInput(Unit) kept the first tab's callback, so a
    // recycled/renamed tab could open the menu for a stale group.
    pointerInput(key) {
        val slop = viewConfiguration.touchSlop
        awaitPointerEventScope {
            while (true) {
                val downEvent = awaitPointerEvent(PointerEventPass.Initial)
                val down = downEvent.changes.firstOrNull { it.changedToDown() } ?: continue
                var totalX = 0f
                var totalY = 0f
                var moved = false
                var fired = false
                var lastUptime = down.uptimeMillis
                var pressed = true
                while (pressed) {
                    val remaining = 1500L - (lastUptime - down.uptimeMillis)
                    val event = if (!fired && !moved && remaining > 0) {
                        withTimeoutOrNull(remaining) { awaitPointerEvent(PointerEventPass.Initial) }
                    } else {
                        awaitPointerEvent(PointerEventPass.Initial)
                    }
                    if (event == null) {
                        // Held still for 1.5 seconds.
                        fired = true
                        onLongHold()
                        continue
                    }
                    val change = event.changes.firstOrNull { it.id == down.id } ?: continue
                    lastUptime = change.uptimeMillis
                    if (!change.pressed) {
                        pressed = false
                    } else {
                        val delta = change.positionChange()
                        totalX += delta.x
                        totalY += delta.y
                        if (abs(totalX) > slop || abs(totalY) > slop) moved = true
                    }
                }
            }
        }
    }
