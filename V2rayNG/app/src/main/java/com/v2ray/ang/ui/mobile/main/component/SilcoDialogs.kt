package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R

/** Small dialogs in v2rayNG's own template: subscription import and connect menu. */

@Composable
fun SubscriptionImportDialog(
    onDismiss: () -> Unit,
    onImportClipboard: () -> Unit,
    onCreateProfile: (String, String) -> Unit
) {
    var showCreate by remember { mutableStateOf(false) }
    if (showCreate) {
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.silco_create_profile)) },
            text = {
                Column {
                    OutlinedTextField(
                        value = name, onValueChange = { name = it },
                        label = { Text(stringResource(R.string.silco_sub_name)) },
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = url, onValueChange = { url = it },
                        label = { Text(stringResource(R.string.silco_sub_link)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { onCreateProfile(name.trim(), url.trim()); onDismiss() },
                    enabled = name.isNotBlank() && url.isNotBlank()
                ) {
                    Text(stringResource(R.string.silco_add))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.silco_cancel)) }
            }
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.silco_import_sub_links)) },
        text = {
            Column {
                TextButton(onClick = { onImportClipboard(); onDismiss() }) {
                    Text(stringResource(R.string.silco_import_clipboard))
                }
                TextButton(onClick = { showCreate = true }) {
                    Text(stringResource(R.string.silco_create_profile))
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.silco_cancel)) }
        }
    )
}

@Composable
fun ImportServersDialog(
    onDismiss: () -> Unit,
    onImportText: (String) -> Unit,
    onImportClipboard: () -> Unit
) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.silco_import_servers)) },
        text = {
            Column {
                OutlinedTextField(
                    value = text, onValueChange = { text = it },
                    label = { Text(stringResource(R.string.silco_paste_configs)) },
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton(onClick = { onImportClipboard(); onDismiss() }) {
                    Text(stringResource(R.string.silco_import_clipboard))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onImportText(text); onDismiss() },
                enabled = text.isNotBlank()
            ) {
                Text(stringResource(R.string.silco_add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.silco_cancel)) }
        }
    )
}

@Composable
fun ConnectMenuDialog(
    onDismiss: () -> Unit,
    onImportServers: () -> Unit,
    onImportSubscription: () -> Unit,
    onImportEmergency: () -> Unit,
    onConnectPsiphon: () -> Unit,
    onConnectWarp: () -> Unit,
    onConnectSmart: () -> Unit = {}
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.silco_nothing_to_connect)) },
        text = {
            Column {
                TextButton(onClick = { onDismiss(); onImportServers() }) {
                    Text(stringResource(R.string.silco_import_servers))
                }
                TextButton(onClick = { onDismiss(); onImportSubscription() }) {
                    Text(stringResource(R.string.silco_import_subscription))
                }
                TextButton(onClick = { onDismiss(); onImportEmergency() }) {
                    Text(stringResource(R.string.silco_import_emergency))
                }
                TextButton(onClick = { onDismiss(); onConnectPsiphon() }) {
                    Text(stringResource(R.string.silco_connect_psiphon))
                }
                TextButton(onClick = { onDismiss(); onConnectWarp() }) {
                    Text(stringResource(R.string.silco_connect_warp))
                }
                TextButton(onClick = { onDismiss(); onConnectSmart() }) {
                    Text(stringResource(R.string.silco_connect_smart))
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.silco_cancel)) }
        }
    )
}

@Composable
fun ConnectionModesDialog(
    mode: com.v2ray.ang.core.SilcoConnect.Mode,
    onModeChange: (com.v2ray.ang.core.SilcoConnect.Mode) -> Unit,
    onResetMode: () -> Unit,
    onDismiss: () -> Unit,
    onImportServers: () -> Unit,
    onImportSubscription: () -> Unit,
    onImportEmergency: () -> Unit,
    onConnectPsiphon: () -> Unit,
    onConnectWarp: () -> Unit,
    onConnectSmart: () -> Unit = {},
    onSettings: (MainDestination) -> Unit
) {
    // Pending selection: Save stays dim until the mode differs from
    // the current one; Save applies it and closes to the main screen.
    var pendingMode by remember(mode) { mutableStateOf(mode) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.silco_modes_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                // Default model: normal server / subscription / config flow.
                ModeRow(
                    selected = pendingMode == com.v2ray.ang.core.SilcoConnect.Mode.DEFAULT,
                    label = stringResource(R.string.silco_mode_default),
                    onSelect = { pendingMode = com.v2ray.ang.core.SilcoConnect.Mode.DEFAULT }
                )
                SettingsLink(stringResource(R.string.silco_default_settings)) {
                    onDismiss(); onSettings(MainDestination.Settings)
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                Text(
                    stringResource(R.string.silco_mode_import),
                    style = MaterialTheme.typography.titleSmall
                )
                TextButton(onClick = { onDismiss(); onImportServers() }) {
                    Text(stringResource(R.string.silco_import_servers))
                }
                SettingsLink(stringResource(R.string.silco_import_servers_settings)) {
                    onDismiss(); onSettings(MainDestination.Subscriptions)
                }
                TextButton(onClick = { onDismiss(); onImportSubscription() }) {
                    Text(stringResource(R.string.silco_import_subscription))
                }
                SettingsLink(stringResource(R.string.silco_subscription_settings)) {
                    onDismiss(); onSettings(MainDestination.Subscriptions)
                }
                // No Emergency settings page: importing syncs and shows the
                // Emergency tab directly.
                TextButton(onClick = { onDismiss(); onImportEmergency() }) {
                    Text(stringResource(R.string.silco_import_emergency))
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                Text(
                    stringResource(R.string.silco_mode_connect),
                    style = MaterialTheme.typography.titleSmall
                )
                ModeRow(
                    selected = pendingMode == com.v2ray.ang.core.SilcoConnect.Mode.PSIPHON,
                    label = stringResource(R.string.silco_connect_psiphon),
                    onSelect = { pendingMode = com.v2ray.ang.core.SilcoConnect.Mode.PSIPHON },
                    iconRes = R.drawable.ic_psiphon_logo
                )
                SettingsLink(stringResource(R.string.silco_psiphon_settings)) {
                    onDismiss(); onSettings(MainDestination.SilcoPsiphon)
                }
                ModeRow(
                    selected = pendingMode == com.v2ray.ang.core.SilcoConnect.Mode.WARP,
                    label = stringResource(R.string.silco_connect_warp),
                    onSelect = { pendingMode = com.v2ray.ang.core.SilcoConnect.Mode.WARP },
                    iconRes = R.drawable.ic_warp_logo
                )
                SettingsLink(stringResource(R.string.silco_warp_settings)) {
                    onDismiss(); onSettings(MainDestination.SilcoWarp)
                }
                ModeRow(
                    selected = pendingMode == com.v2ray.ang.core.SilcoConnect.Mode.SMART,
                    label = stringResource(R.string.silco_connect_smart),
                    onSelect = { pendingMode = com.v2ray.ang.core.SilcoConnect.Mode.SMART },
                    iconRes = R.drawable.ic_smart_bolt
                )
                Text(
                    stringResource(R.string.silco_smart_desc),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(start = 48.dp, top = 2.dp, bottom = 6.dp)
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                TextButton(onClick = { pendingMode = com.v2ray.ang.core.SilcoConnect.Mode.DEFAULT }) {
                    Text(stringResource(R.string.silco_reset_default))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onModeChange(pendingMode); onDismiss() },
                enabled = pendingMode != mode
            ) { Text(stringResource(R.string.acc_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.silco_cancel)) }
        }
    )
}

@Composable
private fun ModeRow(
    selected: Boolean,
    label: String,
    onSelect: () -> Unit,
    onAction: (() -> Unit)? = null,
    iconRes: Int? = null
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                role = androidx.compose.ui.semantics.Role.RadioButton,
                onClick = onSelect
            )
    ) {
        RadioButton(selected = selected, onClick = null)
        if (iconRes != null) {
            androidx.compose.material3.Icon(
                painter = androidx.compose.ui.res.painterResource(iconRes),
                contentDescription = label,
                modifier = Modifier.padding(end = 4.dp)
            )
        }
        if (onAction != null) {
            TextButton(onClick = onAction) { Text(label) }
        } else {
            TextButton(onClick = onSelect) { Text(label) }
        }
    }
}

@Composable
private fun SettingsLink(label: String, onClick: () -> Unit) {
    Text(
        text = label,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(start = 48.dp, top = 2.dp, bottom = 6.dp)
            .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                onClick()
            }
            .padding(vertical = 8.dp, horizontal = 4.dp)
    )
}

/** Destination picker for a local import: current group, Default, or
 *  any local group. Shown only when a local group exists. */
@Composable
fun ImportDestinationDialog(
    groups: List<Pair<String, String>>,
    selectedGroupId: String,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.silco_import_destination)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                groups.forEach { (id, remarks) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPick(id) }
                            .padding(vertical = 6.dp)
                    ) {
                        RadioButton(
                            selected = id == selectedGroupId,
                            onClick = { onPick(id) }
                        )
                        Text(remarks, modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.silco_cancel)) }
        }
    )
}
