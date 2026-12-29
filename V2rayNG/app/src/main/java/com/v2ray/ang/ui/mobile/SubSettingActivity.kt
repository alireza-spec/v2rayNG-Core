package com.v2ray.ang.ui.mobile

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.extension.toTrafficString
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.compose.DeleteConfirmDialog
import com.v2ray.ang.ui.mobile.compose.ItemDivider
import com.v2ray.ang.ui.mobile.compose.NavigationBarsBottomPadding
import com.v2ray.ang.ui.mobile.compose.QRCodeDialog
import com.v2ray.ang.ui.mobile.compose.ReorderableListItem
import com.v2ray.ang.ui.mobile.compose.SelectListDialog
import com.v2ray.ang.ui.mobile.compose.SubscriptionUpdateDialog
import com.v2ray.ang.ui.mobile.compose.verticalScrollbar
import com.v2ray.ang.util.Utils
import com.v2ray.ang.vm.SubscriptionsViewModel
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

private enum class SubscriptionShareAction(@StringRes val labelRes: Int) {
    QRCode(R.string.share_subscription_qrcode),
    Clipboard(R.string.share_subscription_clipboard)
}

private data class SubscriptionDeleteTarget(val guid: String, val name: String)

class SubSettingActivity : BaseComponentActivity() {
    private val viewModel: SubscriptionsViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    @Composable
    override fun ScreenContent() {
        val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
        SubSettingScreen(
            viewModel = viewModel,
            isLoading = isLoading,
            onBackClick = { finish() },
            onAddClick = { startActivity(Intent(this, SubEditActivity::class.java)) },
            onSubUpdate = { subId -> viewModel.updateSubscriptionsOnly(subId) },
            onSubUpdateSelected = { subIds -> viewModel.updateSubscriptionsOnly(subIds) },
            onEditSub = { subId ->
                startActivity(Intent(this, SubEditActivity::class.java).putExtra("subId", subId))
            },
            onRemoveSub = { subId -> removeSub(subId) },
            onShareQRCode = viewModel::shareQRCode,
            onShareClipboard = { url -> viewModel.shareClipboard(url) }
        )
    }

    override fun onResume() {
        super.onResume()
        viewModel.reload()
    }

    private fun removeSub(subId: String) {
        viewModel.remove(subId)
    }
}

@Composable
fun SubSettingScreen(
    viewModel: SubscriptionsViewModel,
    isLoading: Boolean,
    onBackClick: () -> Unit,
    onAddClick: () -> Unit,
    onSubUpdate: (String?) -> Unit,
    onSubUpdateSelected: (List<String>) -> Unit = {},
    onEditSub: (String) -> Unit,
    onRemoveSub: (String) -> Unit,
    onShareQRCode: (String) -> Unit,
    onShareClipboard: (String) -> Unit
) {
    val subscriptions by viewModel.subsFlow.collectAsStateWithLifecycle()
    var showMenu by remember { mutableStateOf(false) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var removeTarget by remember { mutableStateOf<SubscriptionDeleteTarget?>(null) }
    val confirmRemove = androidx.compose.runtime.remember {
        MmkvManager.decodeSettingsBool(AppConfig.PREF_CONFIRM_REMOVE, false)
    }

    var shareTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirmDeleteAll by remember { mutableStateOf(false) }
    var confirmDeleteSelected by remember { mutableStateOf(false) }
    val qrCodeBitmap by viewModel.qrCode.collectAsStateWithLifecycle()

    // Prune stale GUIDs: a sub deleted/merged elsewhere must not stay
    // "selected" (count lied, actions silently no-oped on it).
    LaunchedEffect(subscriptions) {
        val alive = subscriptions.mapTo(HashSet()) { it.guid }
        if (selected.any { it !in alive }) selected = selected.intersect(alive)
    }
    // Back leaves selection first, not the screen.
    BackHandler(enabled = selecting) {
        selecting = false
        selected = emptySet()
    }
    // Bulk delete never touches Emergency or Default.
    val deletableGuids = subscriptions.filter {
        it.guid != AppConfig.DEFAULT_SUBSCRIPTION_ID &&
            !MmkvManager.isEmergencySubscription(it.subscription)
    }.mapTo(HashSet()) { it.guid }
    val deletableSelected = selected.intersect(deletableGuids)

    val lazyListState = rememberLazyListState()
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        viewModel.move(from.index, to.index)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(
                title = stringResource(R.string.title_sub_setting),
                onBackClick = onBackClick,
                isLoading = isLoading,
                actions = {
                    IconButton(onClick = onAddClick) {
                        Icon(painterResource(R.drawable.ic_add_24dp), contentDescription = stringResource(R.string.acc_add_subscription))
                    }
                    Box {
                        IconButton(onClick = { showMenu = true }) {
                            Icon(
                                painterResource(R.drawable.ic_more_vert_24dp),
                                contentDescription = stringResource(R.string.acc_more)
                            )
                        }
                        DropdownMenu(
                            expanded = showMenu,
                            onDismissRequest = { showMenu = false },
                            containerColor = MaterialTheme.colorScheme.surface
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.title_sub_update)) },
                                onClick = {
                                    showMenu = false
                                    onSubUpdate(null)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.silco_select_subscriptions)) },
                                onClick = { showMenu = false; selecting = true }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.silco_copy_all_subscription_links)) },
                                onClick = {
                                    showMenu = false
                                    val links = subscriptions
                                        .filter { it.subscription.url.isNotEmpty() && !MmkvManager.isEmergencySubscription(it.subscription) }
                                        .joinToString("\n") { it.subscription.url }
                                    // Always call: empty must toast,
                                    // not silently do nothing.
                                    onShareClipboard(links)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.silco_delete_all_subscriptions)) },
                                enabled = deletableGuids.isNotEmpty(),
                                onClick = { showMenu = false; confirmDeleteAll = true }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.title_sub_update_more)) },
                                onClick = {
                                    showMenu = false
                                    showUpdateDialog = true
                                }
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
      Column(modifier = Modifier.padding(innerPadding)) {
        if (selecting) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { selecting = false; selected = emptySet() }) {
                    Icon(painterResource(R.drawable.ic_close_24dp), contentDescription = stringResource(R.string.silco_cancel_selection))
                }
                Text(
                    text = stringResource(R.string.silco_selected_count, selected.size),
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = {
                    selected = subscriptions.map { it.guid }.toSet()
                }) {
                    Icon(painterResource(R.drawable.ic_select_all_24dp), contentDescription = stringResource(R.string.silco_select_all))
                }
                IconButton(
                    onClick = {
                        // ONE batch call: per-sub calls dropped all
                        // but the first on the update latch.
                        onSubUpdateSelected(selected.toList())
                        selecting = false; selected = emptySet()
                    },
                    enabled = selected.isNotEmpty()
                ) {
                    Icon(painterResource(R.drawable.ic_refresh_24dp), contentDescription = stringResource(R.string.silco_update_selected))
                }
                IconButton(
                    onClick = {
                        val links = subscriptions
                            .filter { it.guid in selected && it.subscription.url.isNotEmpty() && !MmkvManager.isEmergencySubscription(it.subscription) }
                            .joinToString("\n") { it.subscription.url }
                        onShareClipboard(links)
                    },
                    enabled = selected.isNotEmpty()
                ) {
                    Icon(painterResource(R.drawable.ic_share_24dp), contentDescription = stringResource(R.string.silco_copy_selected_links))
                }
                IconButton(
                    onClick = { confirmDeleteSelected = true },
                    enabled = deletableSelected.isNotEmpty()
                ) {
                    Icon(painterResource(R.drawable.ic_delete_24dp), contentDescription = stringResource(R.string.silco_delete_selected))
                }
            }
        }
        LazyColumn(
            state = lazyListState,
            modifier = Modifier
                .fillMaxSize()
                .verticalScrollbar(lazyListState),
            contentPadding = NavigationBarsBottomPadding()
        ) {
            itemsIndexed(
                items = subscriptions,
                key = { _, item -> item.guid }
            ) { _, subCache ->
                ReorderableItem(reorderableState, key = subCache.guid) { isDragging ->
                    ReorderableListItem(
                        scope = this,
                        isDragging = isDragging
                    ) {
                        val isEmergencySub = MmkvManager.isEmergencySubscription(subCache.subscription)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (selecting) Modifier.clickable {
                                            selected =
                                                if (subCache.guid in selected)
                                                    selected - subCache.guid
                                                else selected + subCache.guid
                                        } else Modifier
                                    )
                                    .padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (selecting) {
                                    Checkbox(
                                        checked = subCache.guid in selected,
                                        onCheckedChange = { checked ->
                                            selected = if (checked) selected + subCache.guid
                                                else selected - subCache.guid
                                        }
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = subCache.subscription.remarks,
                                        style = MaterialTheme.typography.bodyLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (subCache.subscription.url.isNotEmpty() || isEmergencySub) {
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = if (isEmergencySub) stringResource(R.string.silco_locked)
                                                else subCache.subscription.url,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                if (!selecting) Column(
                                    horizontalAlignment = Alignment.End,
                                    modifier = Modifier.padding(start = 8.dp)
                                ) {
                                    Row {
                                        if (subCache.subscription.url.isNotEmpty() || isEmergencySub) {
                                            IconButton(onClick = { onSubUpdate(subCache.guid) }) {
                                                Icon(
                                                    painter = painterResource(R.drawable.ic_refresh_24dp),
                                                    contentDescription = stringResource(R.string.title_sub_update)
                                                )
                                            }
                                            if (!isEmergencySub) IconButton(onClick = {
                                                shareTarget = Pair(subCache.guid, subCache.subscription.url)
                                            }) {
                                                Icon(
                                                    painter = painterResource(R.drawable.ic_share_24dp),
                                                    contentDescription = stringResource(R.string.acc_share_subscription)
                                                )
                                            }
                                        }
                                        if (isEmergencySub) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_lock_24dp),
                                                contentDescription = stringResource(R.string.silco_locked),
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.padding(12.dp)
                                            )
                                        } else IconButton(onClick = { onEditSub(subCache.guid) }) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_edit_24dp),
                                                contentDescription = stringResource(R.string.acc_edit)
                                            )
                                        }
                                        // Emergency/Default rows: no
                                        // delete at all (locked mother
                                        // subscription / built-in group).
                                        if (!isEmergencySub &&
                                            subCache.guid != AppConfig.DEFAULT_SUBSCRIPTION_ID
                                        ) IconButton(onClick = {
                                            if (confirmRemove) removeTarget = SubscriptionDeleteTarget(subCache.guid, subCache.subscription.remarks)
                                            else onRemoveSub(subCache.guid)
                                        }) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_delete_24dp),
                                                contentDescription = stringResource(R.string.acc_delete)
                                            )
                                        }
                                    }
                                    if (subCache.subscription.url.isNotEmpty() || isEmergencySub) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Switch(
                                            checked = subCache.subscription.enabled,
                                            onCheckedChange = { checked ->
                                                val updated = subCache.subscription.copy()
                                                updated.enabled = checked
                                                viewModel.update(subCache.guid, updated)
                                            },
                                            modifier = Modifier.scale(0.7f),
                                            colors = SwitchDefaults.colors(
                                                checkedThumbColor = MaterialTheme.colorScheme.onSecondary,
                                                checkedTrackColor = MaterialTheme.colorScheme.secondary
                                            )
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val usageInfo = subCache.subscription.usageInfo
                                if (usageInfo != null && usageInfo.hasVolume && usageInfo.usedKnown) {
                                    val totalText = if (usageInfo.total > 0L) {
                                        usageInfo.total.toTrafficString()
                                    } else {
                                        stringResource(R.string.sub_info_unlimited)
                                    }
                                    Text(
                                        text = stringResource(R.string.sub_info_traffic, usageInfo.used.toTrafficString(), totalText),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                } else {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                                Text(
                                    text = Utils.formatTimestamp(subCache.subscription.lastUpdated),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                    ItemDivider()
                }
            }
        }
      }
    }

    if (confirmDeleteAll) {
        DeleteConfirmDialog(
            message = stringResource(
                R.string.silco_delete_subscriptions_confirm_count,
                deletableGuids.size
            ),
            itemName = "",
            onConfirm = {
                confirmDeleteAll = false
                viewModel.removeBulk(deletableGuids)
            },
            onDismiss = { confirmDeleteAll = false }
        )
    }
    if (confirmDeleteSelected) {
        DeleteConfirmDialog(
            message = stringResource(
                R.string.silco_delete_subscriptions_confirm_count,
                deletableSelected.size
            ),
            itemName = "",
            onConfirm = {
                confirmDeleteSelected = false
                viewModel.removeBulk(deletableSelected)
                selecting = false; selected = emptySet()
            },
            onDismiss = { confirmDeleteSelected = false }
        )
    }

    shareTarget?.let { (_, url) ->
        SelectListDialog(
            options = SubscriptionShareAction.entries,
            optionText = { stringResource(it.labelRes) },
            onSelected = { action ->
                shareTarget = null
                when (action) {
                    SubscriptionShareAction.QRCode -> onShareQRCode(url)
                    SubscriptionShareAction.Clipboard -> onShareClipboard(url)
                }
            },
            onDismiss = { shareTarget = null }
        )
    }

    // QR Code Dialog
    if (qrCodeBitmap != null) {
        QRCodeDialog(
            bitmap = qrCodeBitmap,
            onDismiss = viewModel::dismissQRCode
        )
    }

    removeTarget?.let { target ->
        DeleteConfirmDialog(
            message = stringResource(R.string.confirm_delete_subscription_group),
            itemName = target.name,
            onConfirm = {
                removeTarget = null
                onRemoveSub(target.guid)
            },
            onDismiss = { removeTarget = null }
        )
    }

    if (showUpdateDialog) {
        SubscriptionUpdateDialog(
            onLoadingStateChanged = { loading -> viewModel.setLoading(loading) },
            onUpdated = { viewModel.reload() },
            onDismiss = { showUpdateDialog = false }
        )
    }
}
