package com.v2ray.ang.handler

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.ui.mobile.main.component.ServerMenuAction
import com.v2ray.ang.ui.mobile.main.component.serverMenuActions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EmergencyShareLockTest {

    @Test
    fun emergencyBracketIsShareLocked() {
        assertTrue(MmkvManager.hasEmergencyBracket("Tun PRO (SilcoNG Emergency ¹)"))
        assertTrue(MmkvManager.hasEmergencyBracket("Tun PRO (SilcoNG Emergency 12)"))
        assertFalse(MmkvManager.hasEmergencyBracket("Tun PRO"))
        val profile = ProfileItem(configType = EConfigType.VLESS, remarks = "Tun PRO (SilcoNG Emergency ¹)")
        assertTrue(MmkvManager.isEmergencyProfile(profile))
        assertTrue(MmkvManager.isShareLockedProfile(profile))
        assertFalse(MmkvManager.isShareLockedProfile(ProfileItem(configType = EConfigType.VLESS, remarks = "Mine")))
    }

    @Test
    fun emergencySubscriptionIsShareLocked() {
        assertTrue(
            MmkvManager.isShareLockedSubscription(
                SubscriptionItem(remarks = "Silco Emergency", url = "https://example.invalid/sub")
            )
        )
        assertFalse(
            MmkvManager.isShareLockedSubscription(
                SubscriptionItem(remarks = "Mine", url = "https://example.invalid/sub")
            )
        )
    }

    @Test
    fun lockedMenuKeepsOnlyDelete() {
        assertEquals(
            listOf(ServerMenuAction.Delete),
            serverMenuActions(
                isComplexProfile = false,
                includeManagementActions = true,
                shareLocked = true
            )
        )
        assertEquals(
            emptyList<ServerMenuAction>(),
            serverMenuActions(
                isComplexProfile = false,
                includeManagementActions = false,
                shareLocked = true
            )
        )
    }
    @Test
    fun systemProfileDeleteOnlyWhenConfirmed() {
        // Bulk/cleanup/sync (force=false) never removes a system
        // profile; only the explicit confirmed delete (force=true).
        assertFalse(MmkvManager.canRemoveServer(isSystem = true, force = false))
        assertTrue(MmkvManager.canRemoveServer(isSystem = true, force = true))
        assertTrue(MmkvManager.canRemoveServer(isSystem = false, force = false))
        // System stays share-locked even though delete exists.
        val system = ProfileItem(
            configType = EConfigType.WIREGUARD, remarks = "SilcoNG WARP"
        ).apply { systemProfile = true }
        assertTrue(MmkvManager.isShareLockedProfile(system))
    }
}
