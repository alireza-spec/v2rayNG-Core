package com.v2ray.ang.vm

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.handler.FavouritesManager
import com.v2ray.ang.handler.MmkvManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SubscriptionExportTest {

    @Test
    fun realSubWithLinkCopiesTrimmedLink() {
        val item = SubscriptionItem(remarks = "Mine", url = " https://example.com/sub ")
        assertEquals(
            SubscriptionExport.Decision.Copy("https://example.com/sub"),
            SubscriptionExport.decide("sub-a", item)
        )
    }

    @Test
    fun defaultEmergencyFavouritesNeverCopied() {
        val item = SubscriptionItem(remarks = "Mine", url = "https://example.com/sub")
        assertEquals(
            SubscriptionExport.Decision.Blocked,
            SubscriptionExport.decide(AppConfig.DEFAULT_SUBSCRIPTION_ID, item)
        )
        assertEquals(
            SubscriptionExport.Decision.Blocked,
            SubscriptionExport.decide(FavouritesManager.GROUP_ID, item)
        )
        assertEquals(
            SubscriptionExport.Decision.Blocked,
            SubscriptionExport.decide(
                "emergency",
                SubscriptionItem(
                    remarks = MmkvManager.EMERGENCY_SUBSCRIPTION_NAME,
                    url = "https://example.com/sub"
                )
            )
        )
        assertEquals(
            SubscriptionExport.Decision.Blocked,
            SubscriptionExport.decide("", item)
        )
    }

    @Test
    fun noLinkWarns() {
        assertEquals(
            SubscriptionExport.Decision.NoLink,
            SubscriptionExport.decide("sub-a", SubscriptionItem(remarks = "Mine", url = ""))
        )
        assertEquals(
            SubscriptionExport.Decision.NoLink,
            SubscriptionExport.decide("sub-a", SubscriptionItem(remarks = "Mine", url = "  "))
        )
        assertEquals(
            SubscriptionExport.Decision.NoLink,
            SubscriptionExport.decide(
                "local",
                SubscriptionItem(remarks = "Local", url = "", isLocal = true)
            )
        )
        assertEquals(
            SubscriptionExport.Decision.NoLink,
            SubscriptionExport.decide("gone", null)
        )
    }
}
