package com.v2ray.ang.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SmartScoringTest {
    private val now = 1_800_000_000_000L

    @Test
    fun stageOrderIsEmergencyPsiphonWarpCdn() {
        assertEquals(
            listOf(
                SmartScoring.Stage.EMERGENCY, SmartScoring.Stage.PSIPHON,
                SmartScoring.Stage.WARP, SmartScoring.Stage.CDN
            ),
            SmartScoring.STAGE_ORDER
        )
    }

    @Test
    fun stableSlightlySlowerBeatsFragileLowestPing() {
        val fragile = SmartScoring.History(
            pingMs = 120, successes = 1, failures = 6, disconnects = 4
        )
        val stable = SmartScoring.History(
            pingMs = 320, speedMbps = 25.0, successes = 8, failures = 0,
            lastSuccessAt = now - 3_600_000
        )
        assertTrue(SmartScoring.score(stable, now) < SmartScoring.score(fragile, now))
        assertEquals(
            listOf("stable", "fragile"),
            SmartScoring.rank(listOf("fragile", "stable"), {
                if (it == "stable") stable else fragile
            }, now)
        )
    }

    @Test
    fun unknownPingNeverLooksFast() {
        val unknown = SmartScoring.History()
        val known = SmartScoring.History(pingMs = 500, successes = 2)
        assertTrue(SmartScoring.score(known, now) < SmartScoring.score(unknown, now))
    }

    @Test
    fun statusLineAndSmartFrame() {
        assertEquals(
            "Smart Connecting - Emergency - attempt 2/5 - Server A",
            SmartScoring.statusLine(SmartScoring.Stage.EMERGENCY, 2, 5, "Server A")
        )
        assertEquals(
            "Smart Connecting - Psiphon - Wild Mode - attempt 3/11 - user settings - all regions",
            SmartScoring.smartFrame(
                SmartScoring.Stage.PSIPHON,
                "Psiphon Connecting - Wild Mode - attempt 3/11 - user settings - all regions"
            )
        )
        assertEquals(
            "Smart Connecting - WARP - attempt 3/20 - 188.114.97.1:1701",
            SmartScoring.smartFrame(
                SmartScoring.Stage.WARP,
                "WARP Connecting - attempt 3/20 - 188.114.97.1:1701"
            )
        )
    }

    @Test
    fun historyRoundTrips() {
        val h = SmartScoring.History(210, 12.5, 3, 1, 2, now)
        val parsed = SmartScoring.History.parse(h.serialize("abc123"))
        assertEquals("abc123", parsed?.first)
        assertEquals(h, parsed?.second)
    }

    @Test
    fun nanSpeedNeverPoisonsScoreOrRank() {
        // Stored "NaN" speed used to parse to NaN and poison sorting
        // ("Comparison method violates its general contract!").
        val parsed = SmartScoring.History.parse("k|100|NaN|0|0|0|0")
        assertEquals(-1.0, parsed?.second?.speedMbps ?: 0.0, 0.0)
        assertEquals(
            Double.MAX_VALUE,
            SmartScoring.finiteScore(Double.NaN), 0.0
        )
        val ranked = SmartScoring.rank(
            listOf("slow", "fast", "nan"),
            { name ->
                when (name) {
                    "fast" -> SmartScoring.History(pingMs = 50)
                    "nan" -> SmartScoring.History(
                        pingMs = 10, speedMbps = Double.NaN
                    )
                    else -> SmartScoring.History(pingMs = 500)
                }
            },
            now
        )
        assertEquals("fast", ranked.first())
        assertEquals(3, ranked.size)
    }
}
