package com.v2ray.ang.ui.mobile.main.component

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.ui.mobile.compose.AppDropdownMenuItems
import com.v2ray.ang.ui.mobile.compose.SelectListDialog
import com.v2ray.ang.ui.mobile.main.MainAction

internal enum class ImportMenuAction(@StringRes val labelRes: Int, val action: MainAction) {
    QRCode(R.string.menu_item_import_config_qrcode, MainAction.ImportQRcode()),
    Clipboard(R.string.menu_item_import_config_clipboard, MainAction.ImportClipboard()),
    LocalFile(R.string.menu_item_import_config_local, MainAction.ImportConfigLocal()),
    SubscriptionLinks(R.string.silco_import_sub_links, MainAction.ImportSubscriptionLinks),
    PolicyGroup(R.string.menu_item_import_config_policy_group, MainAction.ImportManually(EConfigType.POLICYGROUP.value)),
    ProxyChain(R.string.menu_item_import_config_proxy_chain, MainAction.ImportManually(EConfigType.PROXYCHAIN.value)),
    Vmess(R.string.menu_item_import_config_manually_vmess, MainAction.ImportManually(EConfigType.VMESS.value)),
    Vless(R.string.menu_item_import_config_manually_vless, MainAction.ImportManually(EConfigType.VLESS.value)),
    Shadowsocks(R.string.menu_item_import_config_manually_ss, MainAction.ImportManually(EConfigType.SHADOWSOCKS.value)),
    Socks(R.string.menu_item_import_config_manually_socks, MainAction.ImportManually(EConfigType.SOCKS.value)),
    Http(R.string.menu_item_import_config_manually_http, MainAction.ImportManually(EConfigType.HTTP.value)),
    Trojan(R.string.menu_item_import_config_manually_trojan, MainAction.ImportManually(EConfigType.TROJAN.value)),
    WireGuard(R.string.menu_item_import_config_manually_wireguard, MainAction.ImportManually(EConfigType.WIREGUARD.value)),
    Hysteria2(R.string.menu_item_import_config_manually_hysteria2, MainAction.ImportManually(EConfigType.HYSTERIA2.value)),
    Masque(R.string.menu_item_import_config_manually_masque, MainAction.ImportManually(EConfigType.MASQUE.value))
}

enum class MainMoreMenuAction(@StringRes val labelRes: Int) {
    RestartService(R.string.title_service_restart),
    DeleteAll(R.string.title_del_all_config),
    DeleteDuplicate(R.string.title_del_duplicate_config),
    DeleteInvalid(R.string.title_del_invalid_config),
    DeleteCurrentSubscription(R.string.silco_delete_current_subscription),
    DeleteAllSubscriptions(R.string.silco_delete_all_subscriptions),
    ExportAll(R.string.title_export_all),
    ExportSubscription(R.string.silco_export_subscription),
    SelectConfigs(R.string.silco_select_configs),
    LocateSelected(R.string.title_locate_selected_config),
    SortByTestResults(R.string.title_sort_by_test_results),
    TestAll(R.string.title_ping_all_server),
    TestAllRealPing(R.string.title_real_ping_all_server),
    TestAllSubscriptions(R.string.title_test_all_subscriptions),
    UpdateSubscriptions(R.string.title_sub_update),
    UpdateSubscriptionsMore(R.string.title_sub_update_more)
}

internal enum class ServerMenuAction(
    @StringRes val labelRes: Int,
    val isShareAction: Boolean,
    val supportsComplexProfiles: Boolean,
) {
    ShareQRCode(R.string.share_method_qrcode, isShareAction = true, supportsComplexProfiles = false),
    ShareClipboard(R.string.share_method_clipboard, isShareAction = true, supportsComplexProfiles = false),
    ShareFullContent(R.string.share_method_full_content, isShareAction = true, supportsComplexProfiles = true),
    DownloadFile(R.string.silco_download_as_file, isShareAction = true, supportsComplexProfiles = false),
    Edit(R.string.action_edit, isShareAction = false, supportsComplexProfiles = true),
    Delete(R.string.action_delete, isShareAction = false, supportsComplexProfiles = true),
}

internal fun serverMenuActions(
    isComplexProfile: Boolean,
    includeManagementActions: Boolean,
    shareLocked: Boolean = false,
    isWireGuard: Boolean = false,
): List<ServerMenuAction> = ServerMenuAction.entries.filter { action ->
    (includeManagementActions || action.isShareAction) &&
        (!isComplexProfile || action.supportsComplexProfiles) &&
        // Download as File is WireGuard-only, last in the list.
        (action != ServerMenuAction.DownloadFile || isWireGuard) &&
        // Emergency/system: no share, no edit (edit would expose copyable
        // credentials); delete remains.
        (!shareLocked || action == ServerMenuAction.Delete)
}.sortedBy { it == ServerMenuAction.DownloadFile }

@Composable
fun ImportMenuContent(onAction: (MainAction) -> Unit) = AppDropdownMenuItems(
    items = ImportMenuAction.entries,
    labelRes = { it.labelRes },
    onSelected = { onAction(it.action) }
)

enum class SelectionMenuAction(@StringRes val labelRes: Int) {
    Export(R.string.silco_export_selected),
    Delete(R.string.silco_delete_selected),
    Connect(R.string.silco_connect_selected),
    Pin(R.string.silco_pin_configs),
    Move(R.string.silco_move_to),
    Test(R.string.silco_test_selected),
    SelectAll(R.string.silco_select_all),
    Cancel(R.string.silco_cancel_selection),
}

@Composable
fun SelectionMenuContent(
    allPinned: Boolean = false,
    onSelected: (SelectionMenuAction) -> Unit
) = AppDropdownMenuItems(
    items = SelectionMenuAction.entries,
    labelRes = { action ->
        if (action == SelectionMenuAction.Pin && allPinned) {
            R.string.silco_unpin_configs
        } else {
            action.labelRes
        }
    },
    onSelected = onSelected
)

@Composable
fun MoreMenuContent(onSelected: (MainMoreMenuAction) -> Unit) = AppDropdownMenuItems(
    items = MainMoreMenuAction.entries,
    labelRes = { it.labelRes },
    onSelected = onSelected
)

@Composable
fun ShareMethodDialog(
    guid: String,
    profile: ProfileItem,
    more: Boolean,
    onDismiss: () -> Unit,
    onAction: (MainAction) -> Unit,
    onRemove: (String, String, Boolean) -> Unit,
    onDownloadWireGuard: (ProfileItem) -> Unit = {},
) {
    // isShareLockedProfile can decode the owning subscription from
    // MMKV; do it once per dialog, not per recomposition.
    val menuActions = remember(guid, profile, more) {
        serverMenuActions(
            isComplexProfile = profile.configType.isComplexType(),
            includeManagementActions = more,
            shareLocked = MmkvManager.isShareLockedProfile(profile),
            isWireGuard = profile.configType ==
                com.v2ray.ang.enums.EConfigType.WIREGUARD,
        )
    }
    SelectListDialog(
        options = menuActions,
        optionText = { stringResource(it.labelRes) },
        onSelected = { action ->
            onDismiss()
            if (action == ServerMenuAction.DownloadFile) {
                onDownloadWireGuard(profile)
            } else {
                action.dispatch(guid, profile, onAction, onRemove)
            }
        },
        onDismiss = onDismiss
    )
}

internal fun ServerMenuAction.dispatch(guid: String, profile: ProfileItem, onAction: (MainAction) -> Unit, onRemove: (String, String, Boolean) -> Unit) {
    when (this) {
        ServerMenuAction.ShareQRCode -> onAction(MainAction.ShareQRCode(guid))
        ServerMenuAction.ShareClipboard -> onAction(MainAction.ShareClipboard(guid))
        ServerMenuAction.ShareFullContent -> onAction(MainAction.ShareFullContent(guid))
        ServerMenuAction.Edit -> onAction(MainAction.EditServer(guid, profile))
        ServerMenuAction.DownloadFile -> Unit
        ServerMenuAction.Delete -> onRemove(
            guid,
            profile.remarks,
            profile.systemProfile == true || profile.remarks in MmkvManager.SYSTEM_REMARKS,
        )
    }
}
