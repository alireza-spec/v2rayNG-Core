package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.res.stringResource
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.compose.DeleteConfirmDialog

data class ServerDeleteTarget(
    val guid: String,
    val profileName: String,
    /** Locked system profile: confirmation is mandatory and the
     *  dialog says it will be recreated on the next connection. */
    val isSystem: Boolean = false,
) {
    companion object {
        val Saver = listSaver<ServerDeleteTarget?, String>(
            save = { target ->
                target?.let {
                    listOf(it.guid, it.profileName, it.isSystem.toString())
                }.orEmpty()
            },
            restore = {
                if (it.size >= 2) {
                    ServerDeleteTarget(it[0], it[1], it.getOrNull(2) == "true")
                } else {
                    null
                }
            },
        )
    }
}

@Composable
fun MainDialogs(
    showDelAllConfirm: Boolean,
    onDismissDelAll: () -> Unit,
    onConfirmDelAll: () -> Unit,
    showDelDuplicateConfirm: Boolean,
    onDismissDelDuplicate: () -> Unit,
    onConfirmDelDuplicate: () -> Unit,
    showDelInvalidConfirm: Boolean,
    onDismissDelInvalid: () -> Unit,
    onConfirmDelInvalid: () -> Unit,
    showRemoveConfirm: ServerDeleteTarget?,
    onDismissRemove: () -> Unit,
    onConfirmRemove: (ServerDeleteTarget) -> Unit,
) {
    if (showDelAllConfirm) {
        DeleteConfirmDialog(
            message = stringResource(R.string.confirm_delete_visible_profiles),
            onConfirm = onConfirmDelAll,
            onDismiss = onDismissDelAll
        )
    }
    if (showDelDuplicateConfirm) {
        DeleteConfirmDialog(
            message = stringResource(R.string.confirm_delete_duplicate_profiles),
            onConfirm = onConfirmDelDuplicate,
            onDismiss = onDismissDelDuplicate
        )
    }
    if (showDelInvalidConfirm) {
        DeleteConfirmDialog(
            message = stringResource(R.string.confirm_delete_invalid_profiles),
            onConfirm = onConfirmDelInvalid,
            onDismiss = onDismissDelInvalid
        )
    }
    showRemoveConfirm?.let { target ->
        if (target.isSystem) {
            DeleteConfirmDialog(
                message = stringResource(
                    R.string.silco_delete_system_title, target.profileName
                ) + "\n\n" + stringResource(R.string.silco_delete_system_body),
                onConfirm = { onConfirmRemove(target) },
                onDismiss = onDismissRemove
            )
        } else {
            DeleteConfirmDialog(
                message = stringResource(R.string.confirm_delete_profile),
                itemName = target.profileName,
                onConfirm = { onConfirmRemove(target) },
                onDismiss = onDismissRemove
            )
        }
    }
}
