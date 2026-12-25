package com.v2ray.ang.handler

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ConfigHealthManagerTest {

    @Test
    fun healthyRecordScoresHigh() {
        val r = ConfigHealthManager.Record(
            pingMs = 120, downloadMbps = 30.0, successes = 9, failures = 1
        )
        assertEquals(ConfigHealthManager.Status.HEALTHY, r.status)
        assertTrue(r.score >= 65)
    }

    @Test
    fun deadRecordScoresLow() {
        val r = ConfigHealthManager.Record(
            pingMs = 2000, successes = 0, failures = 6, disconnects = 5,
            reason = ConfigHealthManager.Reason.PROOF_FAILED
        )
        assertEquals(ConfigHealthManager.Status.DEAD, r.status)
        assertTrue(r.score < 35)
    }

    @Test
    fun serializeRoundTripKeepsSpeedHistory() {
        val r = ConfigHealthManager.Record(
            pingMs = 200, downloadMbps = 12.5, uploadMbps = 3.25,
            loadedPingMs = 340, successes = 4, failures = 1, disconnects = 1,
            lastTestAt = 123456L, lastSuccessAt = 123000L,
            reason = ConfigHealthManager.Reason.DISCONNECTED,
            speedHistory = listOf("123456,12.50,3.25,340", "100000,9.00,2.00,400")
        )
        val parsed = ConfigHealthManager.Record.parse(r.serialize("abc123"))
        assertEquals("abc123", parsed?.first)
        assertEquals(r, parsed?.second)
    }

    @Test
    fun scoreAlwaysClamped() {
        val best = ConfigHealthManager.Record(
            pingMs = 10, downloadMbps = 500.0, successes = 100, failures = 0
        )
        val worst = ConfigHealthManager.Record(
            pingMs = 9999, downloadMbps = 0.1, successes = 0, failures = 100,
            disconnects = 100, reason = ConfigHealthManager.Reason.NO_ANSWER
        )
        assertTrue(best.score in 0..100)
        assertTrue(worst.score in 0..100)
    }
}
