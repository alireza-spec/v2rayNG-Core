package com.v2ray.ang.ui.server

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.ui.mobile.server.ServerUiState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ServerUiStateNameTest {
    @Test
    fun editingConfigInSubscriptionKeepsConfigNameNotSubscriptionName() {
        val config = ProfileItem.create(EConfigType.VLESS).apply {
            remarks = "Germany TLS"
            subscriptionId = "sub-guid"
            server = "example.com"
            serverPort = "443"
        }
        val state = ServerUiState.fromProfileItem(config)
        assertEquals("Germany TLS", state.remarks)
        val saved = state.toProfileItem(config)
        assertEquals("Germany TLS", saved.remarks)
        assertEquals("sub-guid", saved.subscriptionId)
    }
}
