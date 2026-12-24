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
        // 50 configs, 16 parallel real pings -> 4 waves x 15s + 20s grace.
        assertEquals(80_000L, bulkTestWatchdogMs(count = 50, onlyTcp = false, concurrency = 16))
    }

    @Test
    fun degenerateConcurrencyIsClamped() {
        assertEquals(24_000L, bulkTestWatchdogMs(count = 1, onlyTcp = true, concurrency = 0))
    }
}
