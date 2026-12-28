package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.core.SilcoConnect
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.compose.verticalScrollbar
import com.v2ray.ang.dto.GroupMapItem
import com.v2ray.ang.ui.mobile.compose.AppDropdownMenuTextItems
import com.v2ray.ang.ui.mobile.main.MainAction

@Composable
fun MainTopBar(
    isLoading: Boolean,
    showSearch: Boolean,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onSearchClose: () -> Unit,
    onSearchToggle: (Boolean) -> Unit,
    onMenuClick: () -> Unit,
    onModesClick: () -> Unit,
    connectMode: SilcoConnect.Mode = SilcoConnect.Mode.DEFAULT,
    selectionCount: Int? = null,
    selectionAllPinned: Boolean = false,
    onSelectionAction: (SelectionMenuAction) -> Unit = {},
    moveTargets: List<GroupMapItem> = emptyList(),
    onMoveSelected: (String?) -> Unit = {},
    onCancelSelection: () -> Unit = {},
    onAction: (MainAction) -> Unit,
    onMoreMenuAction: (MainMoreMenuAction) -> Unit
) {
    var showImportMenu by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var showMoveMenu by remember { mutableStateOf(false) }
    val importMenuScrollState = rememberScrollState()
    val moreMenuScrollState = rememberScrollState()
    val statusBarHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBarHeight = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val maxMenuHeight = LocalConfiguration.current.screenHeightDp.dp - statusBarHeight - navBarHeight - 20.dp

    AppTopBar(
        title = if (selectionCount != null) {
            stringResource(R.string.silco_selected_count, selectionCount)
        } else {
            stringResource(R.string.title_server)
        },
        onBackClick = {},
        isLoading = isLoading,
        isSearchActive = showSearch,
        searchQuery = searchQuery,
        onSearchQueryChange = onSearchQueryChange,
        onSearchClose = onSearchClose,
        searchPlaceholder = stringResource(R.string.menu_item_search),
        navigationIcon = {
            if (showSearch) {
                IconButton(onClick = onSearchClose) {
                    Icon(painterResource(R.drawable.ic_arrow_back_24dp), contentDescription = stringResource(R.string.acc_back))
                }
            } else {
                // Selection mode: a clean × slides in before the
                // hamburger, pushing it and the title one slot over;
                // leaving selection slides everything back. Same
                // 220ms motion as the row checkboxes.
                Row(
                    modifier = Modifier.animateContentSize(tween(220)),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AnimatedVisibility(
                        visible = selectionCount != null,
                        enter = expandHorizontally(tween(220)) +
                            slideInHorizontally(tween(220)) { if (isRtl) it else -it } +
                            fadeIn(tween(220)),
                        exit = shrinkHorizontally(tween(200)) +
                            slideOutHorizontally(tween(200)) { if (isRtl) it else -it } +
                            fadeOut(tween(200))
                    ) {
                        IconButton(onClick = onCancelSelection) {
                            Icon(
                                painterResource(R.drawable.ic_close_24dp),
                                contentDescription = stringResource(
                                    R.string.silco_cancel_selection
                                ),
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                    IconButton(onClick = onMenuClick) {
                        Icon(painterResource(R.drawable.ic_menu_24dp), contentDescription = stringResource(R.string.acc_open_menu))
                    }
                }
            }
        },
        actions = {
            if (!showSearch) {
                // SilcoNG modes: the exact logo S (traced vector, not a font
                // letter) in the same 48dp target and row centre as the
                // search/add/more IconButtons, at the same 24dp width.
                // The mode label is overlaid at the bottom of that fixed
                // box, so it appears/disappears (Default has none) without
                // shifting the S or any neighbouring icon.
                val modesDescription = stringResource(R.string.silco_modes_title)
                Box(
                    modifier = Modifier
                        .size(width = 56.dp, height = 48.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onModesClick)
                        .semantics {
                            contentDescription = modesDescription
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_silco_s),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                        // Same 24dp width as the other top-bar icons; logo
                        // bounding-box aspect (203x191) kept exact, centred
                        // on the row like search/add/more.
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(width = 24.dp, height = 22.6.dp)
                    )
                    val modeLabel = when (connectMode) {
                        SilcoConnect.Mode.PSIPHON -> stringResource(R.string.silco_mode_label_psiphon)
                        SilcoConnect.Mode.WARP -> stringResource(R.string.silco_mode_label_warp)
                        SilcoConnect.Mode.SMART -> stringResource(R.string.silco_mode_label_smart)
                        SilcoConnect.Mode.DEFAULT -> null
                    }
                    if (modeLabel != null) {
                        Text(
                            text = modeLabel,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 8.sp,
                            lineHeight = 10.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(horizontal = 2.dp)
                        )
                    }
                }
                IconButton(onClick = { onSearchToggle(true) }) {
                    Icon(painterResource(R.drawable.ic_search_24dp), contentDescription = stringResource(R.string.acc_search))
                }
            }
            Box(modifier = Modifier.wrapContentSize(Alignment.TopEnd)) {
                IconButton(onClick = { showImportMenu = true }) {
                    Icon(painterResource(R.drawable.ic_add_24dp), contentDescription = stringResource(R.string.acc_add))
                }
                DropdownMenu(
                    expanded = showImportMenu,
                    onDismissRequest = { showImportMenu = false },
                    scrollState = importMenuScrollState,
                    containerColor = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .heightIn(max = maxMenuHeight)
                        .verticalScrollbar(importMenuScrollState)
                ) {
                    ImportMenuContent(
                        onAction = { action ->
                            showImportMenu = false
                            onAction(action)
                        }
                    )
                }
            }
            Box(modifier = Modifier.wrapContentSize(Alignment.TopEnd)) {
                IconButton(onClick = { showMenu = true }) {
                    Icon(painterResource(R.drawable.ic_more_vert_24dp), contentDescription = stringResource(R.string.acc_more))
                }
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false; showMoveMenu = false },
                    scrollState = moreMenuScrollState,
                    containerColor = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .heightIn(max = maxMenuHeight)
                        .verticalScrollbar(moreMenuScrollState)
                ) {
                    if (selectionCount != null && showMoveMenu) {
                        // Move to…: New Subscription first, then
                        // every current subscription, same menu.
                        AppDropdownMenuTextItems(
                            items = listOf<GroupMapItem?>(null) + moveTargets,
                            label = { target ->
                                target?.remarks
                                    ?: stringResource(R.string.silco_new_subscription)
                            },
                            onSelected = { target ->
                                showMenu = false
                                showMoveMenu = false
                                onMoveSelected(target?.id)
                            }
                        )
                    } else if (selectionCount != null) {
                        SelectionMenuContent(
                            allPinned = selectionAllPinned
                        ) { action ->
                            if (action == SelectionMenuAction.Move) {
                                showMoveMenu = true
                            } else {
                                showMenu = false
                                onSelectionAction(action)
                            }
                        }
                    } else {
                        MoreMenuContent { action ->
                            showMenu = false
                            onMoreMenuAction(action)
                        }
                    }
                }
            }
        }
    )
}
