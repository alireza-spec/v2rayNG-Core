package com.v2ray.ang.core

import kotlin.math.ln
import kotlin.math.max

/**
 * Composite Smart Connection score: real ping, measured speed (when a
 * speed test exists), stability (success vs failure) and disconnect
 * history. Lower is better. A slightly higher ping with a clean history
 * beats a fragile lowest-ping config.
 */
object SmartScoring {
    data class History(
        val pingMs: Long = -1,
        val speedMbps: Double = -1.0,
        val successes: Int = 0,
        val failures: Int = 0,
        val disconnects: Int = 0,
        val lastSuccessAt: Long = 0
    ) {
        fun serialize(key: String): String =
            listOf(key, pingMs, speedMbps, successes, failures, disconnects, lastSuccessAt)
                .joinToString("|")

        companion object {
            fun parse(line: String): Pair<String, History>? {
                val p = line.split("|")
                if (p.size != 7 || p[0].isBlank()) return null
                return p[0] to History(
                    pingMs = p[1].toLongOrNull() ?: -1,
                    speedMbps = p[2].toDoubleOrNull()?.takeIf { it.isFinite() } ?: -1.0,
                    successes = (p[3].toIntOrNull() ?: 0).coerceAtLeast(0),
                    failures = (p[4].toIntOrNull() ?: 0).coerceAtLeast(0),
                    disconnects = (p[5].toIntOrNull() ?: 0).coerceAtLeast(0),
                    lastSuccessAt = p[6].toLongOrNull() ?: 0
                )
            }
        }
    }

    /** Stage order Smart tries, exactly as ordered. */
    enum class Stage { EMERGENCY, PSIPHON, WARP, CDN }
    val STAGE_ORDER: List<Stage> = listOf(
        Stage.EMERGENCY, Stage.PSIPHON, Stage.WARP, Stage.CDN
    )

    fun score(h: History, nowMs: Long = System.currentTimeMillis()): Double {
        // Unknown ping is neutral-bad, never treated as fast.
        val pingPart = if (h.pingMs > 0) h.pingMs.toDouble() else 900.0
        // Speed only helps when really measured; log scale so 100 vs 50
        // Mbps matters less than 5 vs 1.
        val speedBonus = if (h.speedMbps > 0) ln(1.0 + h.speedMbps) * 60.0 else 0.0
        val attempts = h.successes + h.failures
        val failRate = if (attempts > 0) h.failures.toDouble() / attempts else 0.25
        val stabilityPenalty = failRate * 700.0 +
            h.disconnects.coerceAtMost(10) * 90.0 +
            h.failures.coerceAtMost(10) * 35.0
        val successBonus = h.successes.coerceAtMost(10) * 25.0
        // Recent proven success is worth something, decaying over ~3 days.
        val recencyBonus = if (h.lastSuccessAt > 0) {
            val ageDays = max(0.0, (nowMs - h.lastSuccessAt) / 86_400_000.0)
            max(0.0, 120.0 - ageDays * 40.0)
        } else 0.0
        return pingPart - speedBonus + stabilityPenalty - successBonus - recencyBonus
    }

    fun <T> rank(items: List<T>, history: (T) -> History, nowMs: Long = System.currentTimeMillis()): List<T> =
        // Score once per item: sortedBy recomputes its selector on
        // every comparison, and a score that changes mid-sort
        // (concurrent ping/history writes) breaks TimSort's contract
        // ("Comparison method violates its general contract!").
        items.map { it to finiteScore(score(history(it), nowMs)) }
            .sortedBy { it.second }.map { it.first }

    /** NaN/Infinity scores sort last, never poison the comparator. */
    fun finiteScore(score: Double): Double =
        if (score.isFinite()) score else Double.MAX_VALUE

    /** Live status line, e.g. "Smart Connecting - Emergency - attempt 2/5 - Name". */
    fun statusLine(stage: Stage, attempt: Int, total: Int, detail: String = ""): String {
        val stageName = when (stage) {
            Stage.EMERGENCY -> "Emergency"
            Stage.PSIPHON -> "Psiphon"
            Stage.WARP -> "WARP"
            Stage.CDN -> "CDN"
        }
        val base = "Smart Connecting - $stageName - attempt $attempt/$total"
        return if (detail.isBlank()) base else "$base - $detail"
    }

    /** Rewrite an inner lane status into the Smart frame, keeping its detail. */
    fun smartFrame(stage: Stage, innerMessage: String): String {
        val msg = innerMessage.trim()
        if (msg.isEmpty()) return statusLine(stage, 1, 1)
        if (msg.startsWith("Smart ")) return msg
        val stageName = when (stage) {
            Stage.EMERGENCY -> "Emergency"
            Stage.PSIPHON -> "Psiphon"
            Stage.WARP -> "WARP"
            Stage.CDN -> "CDN"
        }
        // "Psiphon Connecting - Wild Mode - attempt 3/11 - ..." becomes
        // "Smart Connecting - Psiphon - Wild Mode - attempt 3/11 - ..."
        val connecting = "$stageName Connecting"
        return if (msg.startsWith(connecting)) {
            "Smart Connecting - $stageName" + msg.removePrefix(connecting)
        } else {
            "Smart - $stageName - $msg"
        }
    }
}
