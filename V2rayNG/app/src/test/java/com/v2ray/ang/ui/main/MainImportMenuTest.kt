package com.v2ray.ang.ui.main

import com.v2ray.ang.ui.mobile.main.component.MainMoreMenuAction
import com.v2ray.ang.ui.mobile.main.component.ServerMenuAction
import com.v2ray.ang.ui.mobile.main.component.serverMenuActions
import com.v2ray.ang.ui.tv.main.tvMoreMenuActions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MainImportMenuTest {

    @Test
    fun tvMoreMenuLeavesRestartToTheToolbarAndOmitsDeleteAll() {
        // SelectConfigs is phone multi-select only; TV has no selection UI.
        assertEquals(listOf(MainMoreMenuAction.RestartService, MainMoreMenuAction.DeleteAll, MainMoreMenuAction.DeleteCurrentSubscription, MainMoreMenuAction.DeleteAllSubscriptions, MainMoreMenuAction.ExportSubscription, MainMoreMenuAction.SelectConfigs, MainMoreMenuAction.UpdateSubscriptionsMore),
            MainMoreMenuAction.entries - tvMoreMenuActions.toSet())
    }

    @Test
    fun regularShareMenuContainsOnlyShareActions() {
        val expected = listOf(
            ServerMenuAction.ShareQRCode,
            ServerMenuAction.ShareClipboard,
            ServerMenuAction.ShareFullContent,
        )
        assertEquals(expected, serverMenuActions(isComplexProfile = false, includeManagementActions = false))
    }

    @Test
    fun regularMoreMenuContainsEveryActionInDisplayOrder() {
        // DownloadFile is WireGuard-only, so a regular profile
        // never shows it.
        assertEquals(
            ServerMenuAction.entries - ServerMenuAction.DownloadFile,
            serverMenuActions(isComplexProfile = false, includeManagementActions = true),
        )
        assertEquals(
            ServerMenuAction.entries.filter { it != ServerMenuAction.DownloadFile } +
                ServerMenuAction.DownloadFile,
            serverMenuActions(
                isComplexProfile = false,
                includeManagementActions = true,
                isWireGuard = true,
            ),
        )
    }

    @Test
    fun complexShareMenuContainsOnlyFullContent() {
        assertEquals(
            listOf(ServerMenuAction.ShareFullContent),
            serverMenuActions(isComplexProfile = true, includeManagementActions = false),
        )
    }

    @Test
    fun complexMoreMenuRetainsManagementActions() {
        val expected = listOf(
            ServerMenuAction.ShareFullContent,
            ServerMenuAction.Edit,
            ServerMenuAction.Delete,
        )
        assertEquals(expected, serverMenuActions(isComplexProfile = true, includeManagementActions = true))
    }
}
