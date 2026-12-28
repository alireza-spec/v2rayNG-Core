package com.v2ray.ang.handler

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PinnedManagerTest {

    private fun pin(guid: String, remarks: String = guid) =
        PinnedManager.Entry(groupId = "g", guid = guid, remarks = remarks)

    @Test
    fun pinnedStayTopInPinOrderNewConfigsDoNotDisplace() {
        val (ordered, remapped) = PinnedManager.applyOrderPure(
            // New config inserted at 0, then a ping sort put the
            // fastest first: pins still win the top slots.
            guids = listOf("new", "fast", "b", "slow", "a"),
            pins = listOf(pin("a"), pin("b")),
        ) { it }
        assertEquals(listOf("a", "b", "new", "fast", "slow"), ordered)
        assertTrue(remapped.isEmpty())
    }

    @Test
    fun sortKeepsPinnedTestedButUnmoved() {
        // Delay sort of the rest only; pinned keep pin order even
        // when their ping is the worst.
        val delays = mapOf("a" to 900L, "b" to 800L, "c" to 100L, "d" to -1L)
        val (ordered, _) = PinnedManager.applyOrderPure(
            guids = listOf("c", "a", "d", "b"),
            pins = listOf(pin("a"), pin("b")),
        ) { it }
        val head = ordered.take(2)
        val tail = ordered.drop(2).sortedBy {
            val delay = delays[it] ?: 0L
            if (delay <= 0L) Long.MAX_VALUE else delay
        }
        assertEquals(listOf("a", "b", "c", "d"), head + tail)
    }

    @Test
    fun refreshGuidChurnReattachesByRemarks() {
        val (ordered, remapped) = PinnedManager.applyOrderPure(
            guids = listOf("x", "new-guid", "y"),
            pins = listOf(pin("old-guid", remarks = "Germany TLS")),
        ) { guid -> if (guid == "new-guid") "Germany TLS" else guid }
        assertEquals(listOf("new-guid", "x", "y"), ordered)
        assertEquals(mapOf("old-guid" to "new-guid"), remapped)
    }

    @Test
    fun missingPinClaimsNoSlotAndRestUntouched() {
        val (ordered, _) = PinnedManager.applyOrderPure(
            guids = listOf("x", "y"),
            pins = listOf(pin("gone", remarks = "Gone")),
        ) { it }
        assertEquals(listOf("x", "y"), ordered)
    }

    @Test
    fun duplicateRemarksClaimedOnce() {
        val (ordered, _) = PinnedManager.applyOrderPure(
            guids = listOf("one", "two"),
            pins = listOf(
                pin("gone1", remarks = "Same"),
                pin("gone2", remarks = "Same"),
            ),
        ) { "Same" }
        assertEquals(listOf("one", "two"), ordered)
    }

    @Test
    fun blankAndDefaultGroupCollapse() {
        assertEquals(
            PinnedManager.groupKey(""),
            PinnedManager.groupKey(
                com.v2ray.ang.AppConfig.DEFAULT_SUBSCRIPTION_ID
            )
        )
    }
}
