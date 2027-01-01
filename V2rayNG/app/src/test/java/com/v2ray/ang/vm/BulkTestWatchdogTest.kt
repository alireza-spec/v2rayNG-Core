package com.v2ray.ang.vm

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class BulkTestWatchdogTest {

    @Test
    fun emptyBatchNeedsNoWatchdog() {
        assertEquals(0L, bulkTestWatchdogMs(count = 0, onlyTcp = true, concurrency = 16))
    }

    @Test
    fun fiftyTcpConfigsFinishWithinTwoWaves() {
        // 50 configs, 32 parallel TCP probes -> 2 waves x 4s + 20s grace.
        assertEquals(28_000L, bulkTestWatchdogMs(count = 50, onlyTcp = true, concurrency = 16))
    }

    @Test
    fun fiftyRealPingConfigsScaleByWaves() {
        // 50 configs, 16 parallel real pings, default 45s timeout
        // -> 4 waves x 45s + 20s grace.
        assertEquals(200_000L, bulkTestWatchdogMs(count = 50, onlyTcp = false, concurrency = 16))
        // A shorter configured timeout scales the watchdog down.
        assertEquals(
            60_000L,
            bulkTestWatchdogMs(count = 50, onlyTcp = false, concurrency = 16, realTimeoutMs = 10_000L)
        )
    }

    @Test
    fun stallBudgetIsTimeoutPlusGrace() {
        assertEquals(20_000L, bulkTestStallMs(onlyTcp = true))
        // Default timeout keeps the previous 75s stall budget.
        assertEquals(75_000L, bulkTestStallMs(onlyTcp = false))
        assertEquals(40_000L, bulkTestStallMs(onlyTcp = false, realTimeoutMs = 10_000L))
        assertEquals(90_000L, bulkTestStallMs(onlyTcp = false, realTimeoutMs = 60_000L))
    }

    @Test
    fun degenerateConcurrencyIsClamped() {
        assertEquals(24_000L, bulkTestWatchdogMs(count = 1, onlyTcp = true, concurrency = 0))
    }
}
