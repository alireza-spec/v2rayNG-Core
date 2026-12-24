package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
                TextButton(onClick = { onCreateProfile(name, url); onDismiss() }) {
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
            TextButton(onClick = { onImportText(text); onDismiss() }) {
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
    onConnectPsiphon: () -> Unit,
    onConnectWarp: () -> Unit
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
                TextButton(onClick = { onDismiss(); onConnectPsiphon() }) {
                    Text(stringResource(R.string.silco_connect_psiphon))
                }
                TextButton(onClick = { onDismiss(); onConnectWarp() }) {
                    Text(stringResource(R.string.silco_connect_warp))
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.silco_cancel)) }
        }
    )
}
