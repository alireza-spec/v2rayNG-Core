package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AutoRealDelayTest {

    private fun profile(
        remarks: String,
        server: String = "example.com",
        password: String = "secret-$remarks"
    ) = ProfileItem(
        configType = EConfigType.VLESS,
        remarks = remarks,
        server = server,
        serverPort = "443",
        password = password,
        security = "tls"
    )

    @Test
    fun onlyReallyNewGuidsAreSelected() {
        val existing = (1..10).map { profile("old-$it") }
        val incoming = linkedMapOf<String, ProfileItem>()
        // Refresh shape: the same 10 configs under fresh GUIDs...
        existing.forEachIndexed { index, p ->
            incoming["fresh-old-${index + 1}"] = p.copy()
        }
        // ...plus 5 really new ones.
        (1..5).forEach { incoming["new-$it"] = profile("new-$it") }

        val selected = AutoRealDelay.selectNewGuids(
            incoming = incoming,
            existingProfiles = existing,
            preservedGuids = emptySet()
        )
        assertEquals((1..5).map { "new-$it" }, selected)
    }

    @Test
    fun singleNewConfigAmongExisting() {
        val existing = (1..10).map { profile("old-$it") }
        val selected = AutoRealDelay.selectNewGuids(
            incoming = mapOf("only-new" to profile("only-new")),
            existingProfiles = existing,
            preservedGuids = emptySet()
        )
        assertEquals(listOf("only-new"), selected)
        // Re-adding an identical config is not new: ping inherited.
        val duplicate = AutoRealDelay.selectNewGuids(
            incoming = mapOf("dup" to existing[0].copy(remarks = "renamed")),
            existingProfiles = existing,
            preservedGuids = emptySet()
        )
        assertEquals(emptyList<String>(), duplicate)
    }

    @Test
    fun preservedPingMeansNotNewAndBatchDuplicatesTestOnce() {
        val incoming = linkedMapOf(
            "a" to profile("a"),
            "a-copy" to profile("a-copy", password = "secret-a"),
            "b" to profile("b")
        )
        // "b" inherited a ping by identity from another group.
        val selected = AutoRealDelay.selectNewGuids(
            incoming = incoming,
            existingProfiles = emptyList(),
            preservedGuids = setOf("b")
        )
        assertEquals(listOf("a"), selected)
    }

    @Test
    fun groupIsolationSelectionIgnoresOtherGroups() {
        // Identity present only in ANOTHER group (not passed as
        // existing) with no preserved ping still tests in its own
        // group; nothing here can select another group's GUIDs.
        val selected = AutoRealDelay.selectNewGuids(
            incoming = mapOf("g1-new" to profile("shared")),
            existingProfiles = listOf(profile("other")),
            preservedGuids = emptySet()
        )
        assertEquals(listOf("g1-new"), selected)
        // Dedupe against queued/running batches of other groups.
        val batch = AutoRealDelay.Batch(
            "group-1", listOf("x", "y", "y", "z"), AutoRealDelay.Kind.SUBSCRIPTION
        )
        val deduped = AutoRealDelay.dedupeBatch(
            batch, queuedGuids = setOf("y"), runningGuids = setOf("z")
        )
        assertEquals(listOf("x"), deduped.guids)
        assertEquals("group-1", deduped.groupId)
    }

    @Test
    fun defaultsOnAndOffMeansNoAutoTest() {
        assertTrue(AppConfig.DEFAULT_AUTO_REAL_DELAY_AFTER_SUBSCRIPTION)
        assertTrue(AppConfig.DEFAULT_AUTO_REAL_DELAY_AFTER_CONFIGS)
        assertTrue(
            AutoRealDelay.shouldAutoTest(
                AutoRealDelay.Kind.SUBSCRIPTION,
                subscriptionEnabled = true, configsEnabled = false
            )
        )
        assertFalse(
            AutoRealDelay.shouldAutoTest(
                AutoRealDelay.Kind.SUBSCRIPTION,
                subscriptionEnabled = false, configsEnabled = true
            )
        )
        assertTrue(
            AutoRealDelay.shouldAutoTest(
                AutoRealDelay.Kind.CONFIGS,
                subscriptionEnabled = false, configsEnabled = true
            )
        )
        assertFalse(
            AutoRealDelay.shouldAutoTest(
                AutoRealDelay.Kind.CONFIGS,
                subscriptionEnabled = true, configsEnabled = false
            )
        )
    }

    @Test
    fun plainVlessPublicAndSystemAreNotTested() {
        val plainPublic = ProfileItem(
            configType = EConfigType.VLESS, remarks = "plain",
            server = "203.0.113.7", serverPort = "443",
            password = "x", security = "none", method = "none"
        )
        assertFalse(AutoRealDelay.isTestable(plainPublic))
        val plainDomain = plainPublic.copy(server = "example.com")
        assertTrue(AutoRealDelay.isTestable(plainDomain))
        val tlsPublic = plainPublic.copy(security = "tls")
        assertTrue(AutoRealDelay.isTestable(tlsPublic))
        val system = ProfileItem(
            configType = EConfigType.WIREGUARD, remarks = "SilcoNG WARP"
        ).apply { systemProfile = true }
        assertFalse(AutoRealDelay.isTestable(system))
        // And selection skips them instead of erroring.
        assertEquals(
            emptyList<String>(),
            AutoRealDelay.selectNewGuids(
                mapOf("p" to plainPublic), emptyList(), emptySet()
            )
        )
    }

    @Test
    fun watchdogUsesBulkFormulaWithConcurrency() {
        // Waves of parallel probes x 15s + 20s grace (bulk formula).
        assertEquals(0L, AutoRealDelay.watchdogMs(0, 8))
        assertEquals(35_000L, AutoRealDelay.watchdogMs(1, 8))
        assertEquals(35_000L, AutoRealDelay.watchdogMs(8, 8))
        assertEquals(50_000L, AutoRealDelay.watchdogMs(9, 8))
        assertEquals(125L * 15_000L + 20_000L, AutoRealDelay.watchdogMs(1000, 8))
        // Concurrency 1 is honestly serial; 0 clamps to 1.
        assertEquals(10L * 15_000L + 20_000L, AutoRealDelay.watchdogMs(10, 1))
        assertEquals(10L * 15_000L + 20_000L, AutoRealDelay.watchdogMs(10, 0))
    }

    @Test
    fun stallBudgetFollowsConfiguredTimeout() {
        // Default 45s cap keeps the previous 75s stall budget.
        assertEquals(75_000L, AutoRealDelay.watchdogStallMs(45_000L))
        assertEquals(40_000L, AutoRealDelay.watchdogStallMs(10_000L))
        assertEquals(90_000L, AutoRealDelay.watchdogStallMs(60_000L))
    }

    @Test
    fun autoSortGatesFinishAndPreservedDelaySort() {
        assertTrue(AutoRealDelay.shouldSortAfterAutoFinish(autoSortEnabled = true))
        assertFalse(AutoRealDelay.shouldSortAfterAutoFinish(autoSortEnabled = false))
        // No batch queued + auto-sort on: sort by preserved delays.
        assertTrue(
            AutoRealDelay.shouldSortWithoutAutoBatch(
                autoBatchQueuedForGroup = false, autoSortEnabled = true))
        assertFalse(
            AutoRealDelay.shouldSortWithoutAutoBatch(
                autoBatchQueuedForGroup = false, autoSortEnabled = false))
        // Batch queued: its (gated) finish sort decides, not this one.
        assertFalse(
            AutoRealDelay.shouldSortWithoutAutoBatch(
                autoBatchQueuedForGroup = true, autoSortEnabled = true))
    }

    @Test
    fun autoSortBestPingFirstDeadLast() {
        // Phone case: dead -1 on top, then 213, 147.
        val delays = mapOf(
            "dead" to -1L, "slow" to 213L, "fast" to 147L,
            "untested" to 0L, "mid" to 180L, "dead2" to -1L
        )
        val sorted = AngConfigManager.sortGuidsByDelay(
            listOf("dead", "slow", "fast", "untested", "mid", "dead2")
        ) { delays[it] ?: 0L }
        assertEquals(
            listOf("fast", "mid", "slow", "dead", "untested", "dead2"),
            sorted
        )
    }

    @Test
    fun sortGuidsByDelayPrecomputesEachDelayOnce() {
        val calls = mutableMapOf<String, Int>()
        val guids = (1..50).map { "g$it" }
        val sorted = AngConfigManager.sortGuidsByDelay(guids) { guid ->
            calls[guid] = (calls[guid] ?: 0) + 1
            guid.removePrefix("g").toLong()
        }
        assertEquals(guids, sorted)
        assertEquals(guids.associateWith { 1 }, calls)
    }
}
