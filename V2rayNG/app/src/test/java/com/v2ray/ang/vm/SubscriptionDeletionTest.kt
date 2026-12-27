package com.v2ray.ang.vm

import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.FavouritesManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SubscriptionDeletionTest {
    private val ids = listOf(
        AppConfig.DEFAULT_SUBSCRIPTION_ID, "emergency", "sub-a", "sub-b"
    )

    @Test
    fun currentOnlyThatSub() {
        assertEquals("sub-a", SubscriptionDeletion.currentTarget("sub-a", ids))
        assertEquals("emergency", SubscriptionDeletion.currentTarget("emergency", ids))
    }

    @Test
    fun currentNeverDefaultFavouritesOrMissing() {
        assertNull(
            SubscriptionDeletion.currentTarget(
                AppConfig.DEFAULT_SUBSCRIPTION_ID, ids
            )
        )
        assertNull(
            SubscriptionDeletion.currentTarget(FavouritesManager.GROUP_ID, ids)
        )
        assertNull(SubscriptionDeletion.currentTarget("gone", ids))
        assertNull(SubscriptionDeletion.currentTarget("", ids))
    }

    @Test
    fun allExceptDefault() {
        assertEquals(
            listOf("emergency", "sub-a", "sub-b"),
            SubscriptionDeletion.allTargets(ids + FavouritesManager.GROUP_ID)
        )
        assertEquals(
            emptyList<String>(),
            SubscriptionDeletion.allTargets(
                listOf(AppConfig.DEFAULT_SUBSCRIPTION_ID)
            )
        )
    }
}
