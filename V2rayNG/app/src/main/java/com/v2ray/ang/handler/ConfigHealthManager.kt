package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import kotlin.math.roundToInt

/**
 * Persisted per-config health, fed only by real measurements: TCP/core
 * ping, traffic proof success/failure, disconnects and the real speed
 * test. Nothing is invented: a config with no measurement has no record
 * and shows no health badge.
 *
 * Identity is the same endpoint hash Smart scoring uses, so health
 * survives subscription refreshes that mint fresh GUIDs.
 */
object ConfigHealthManager {

    enum class Status { HEALTHY, WEAK, DEAD }

    /** Failure reasons are codes; UI localizes them, never raw errors. */
    enum class Reason { NONE, NO_ANSWER, PROOF_FAILED, DISCONNECTED, SPEED_FAILED }

    data class Record(
        val pingMs: Long = -1,
        val downloadMbps: Double = -1.0,
        val uploadMbps: Double = -1.0,
        val loadedPingMs: Long = -1,
        val successes: Int = 0,
        val failures: Int = 0,
        val disconnects: Int = 0,
        val lastTestAt: Long = 0,
        val lastSuccessAt: Long = 0,
        val reason: Reason = Reason.NONE,
        /** Recent speed results, newest first: "at,down,up,loadedPing". */
        val speedHistory: List<String> = emptyList()
    ) {
        /** 0..100, only from measured inputs. */
        val score: Int
            get() {
                var s = 50.0
                if (pingMs > 0) s += when {
                    pingMs <= 150 -> 25.0
                    pingMs <= 350 -> 15.0
                    pingMs <= 700 -> 5.0
                    pingMs <= 1500 -> -10.0
                    else -> -25.0
                }
                if (downloadMbps > 0) s += when {
                    downloadMbps >= 25 -> 15.0
                    downloadMbps >= 10 -> 10.0
                    downloadMbps >= 3 -> 4.0
                    downloadMbps >= 1 -> -4.0
                    else -> -12.0
                }
                val attempts = successes + failures
                if (attempts > 0) s += (successes.toDouble() / attempts - 0.5) * 40.0
                s -= disconnects.coerceAtMost(8) * 4.0
                if (reason == Reason.NO_ANSWER || reason == Reason.PROOF_FAILED) s -= 18.0
                return s.roundToInt().coerceIn(0, 100)
            }

        val status: Status
            get() = when {
                score >= 65 -> Status.HEALTHY
                score >= 35 -> Status.WEAK
                else -> Status.DEAD
            }

        fun serialize(key: String): String = listOf(
            key, pingMs, downloadMbps, uploadMbps, loadedPingMs, successes,
            failures, disconnects, lastTestAt, lastSuccessAt, reason.name,
            speedHistory.joinToString(";")
        ).joinToString("|")

        companion object {
            fun parse(line: String): Pair<String, Record>? {
                val p = line.split("|")
                if (p.size < 11 || p[0].isBlank()) return null
                return p[0] to Record(
                    pingMs = p[1].toLongOrNull() ?: -1,
                    downloadMbps = p[2].toDoubleOrNull() ?: -1.0,
                    uploadMbps = p[3].toDoubleOrNull() ?: -1.0,
                    loadedPingMs = p[4].toLongOrNull() ?: -1,
                    successes = (p[5].toIntOrNull() ?: 0).coerceAtLeast(0),
                    failures = (p[6].toIntOrNull() ?: 0).coerceAtLeast(0),
                    disconnects = (p[7].toIntOrNull() ?: 0).coerceAtLeast(0),
                    lastTestAt = p[8].toLongOrNull() ?: 0,
                    lastSuccessAt = p[9].toLongOrNull() ?: 0,
                    reason = runCatching { Reason.valueOf(p[10]) }.getOrDefault(Reason.NONE),
                    speedHistory = p.getOrNull(11)?.split(";")?.filter { it.isNotBlank() }
                        ?: emptyList()
                )
            }
        }
    }

    private const val KEY = "silco_config_health"

    fun identityKey(p: ProfileItem): String {
        val raw = listOf(
            p.configType.name, p.server.orEmpty().lowercase(),
            p.serverPort.orEmpty(), p.network.orEmpty().lowercase(),
            p.security.orEmpty().lowercase()
        ).joinToString("|")
        return raw.hashCode().toUInt().toString(16)
    }

    @Volatile private var cache: MutableMap<String, Record>? = null

    private fun all(): MutableMap<String, Record> {
        cache?.let { return it }
        val out = mutableMapOf<String, Record>()
        runCatching {
            MmkvManager.decodeSettingsString(KEY).orEmpty()
                .lineSequence().mapNotNull { Record.parse(it) }
                .forEach { out[it.first] = it.second }
        }
        cache = out
        return out
    }

    private fun save() {
        val map = all()
        // Keep the most recently tested 600 records; weak-phone storage.
        val kept = map.entries.sortedByDescending { it.value.lastTestAt }.take(600)
        cache = kept.associate { it.key to it.value }.toMutableMap()
        runCatching {
            MmkvManager.encodeSettings(
                KEY, kept.joinToString("\n") { it.value.serialize(it.key) }
            )
        }
    }

    fun enabled(): Boolean =
        MmkvManager.decodeSettingsBool(AppConfig.PREF_CONFIG_HEALTH_ENABLED, true)

    fun recordFor(p: ProfileItem): Record? =
        if (enabled()) all()[identityKey(p)] else null

    fun recordForGuid(guid: String): Record? =
        MmkvManager.decodeServerConfig(guid)?.let { recordFor(it) }

    @Synchronized
    fun update(p: ProfileItem, transform: (Record) -> Record) {
        if (!enabled()) return
        val key = identityKey(p)
        val map = all()
        map[key] = transform(map[key] ?: Record())
        save()
    }

    fun recordPing(p: ProfileItem, pingMs: Long) = update(p) { old ->
        if (pingMs > 0) old.copy(
            pingMs = pingMs, lastTestAt = System.currentTimeMillis(),
            reason = if (old.reason == Reason.NO_ANSWER) Reason.NONE else old.reason
        ) else old.copy(
            lastTestAt = System.currentTimeMillis(), reason = Reason.NO_ANSWER,
            failures = old.failures + 1
        )
    }

    fun recordProof(p: ProfileItem, pingMs: Long?, success: Boolean) = update(p) { old ->
        val now = System.currentTimeMillis()
        if (success) old.copy(
            pingMs = pingMs?.takeIf { it > 0 } ?: old.pingMs,
            successes = old.successes + 1, lastTestAt = now, lastSuccessAt = now,
            reason = Reason.NONE
        ) else old.copy(
            failures = old.failures + 1, lastTestAt = now,
            reason = Reason.PROOF_FAILED
        )
    }

    fun recordDisconnect(p: ProfileItem) = update(p) { old ->
        old.copy(
            disconnects = old.disconnects + 1,
            lastTestAt = System.currentTimeMillis(), reason = Reason.DISCONNECTED
        )
    }

    fun recordSpeed(
        p: ProfileItem, downloadMbps: Double, uploadMbps: Double, loadedPingMs: Long
    ) = update(p) { old ->
        val now = System.currentTimeMillis()
        val entry = "$now,${"%.2f".format(java.util.Locale.US, downloadMbps)}," +
            "${"%.2f".format(java.util.Locale.US, uploadMbps)},$loadedPingMs"
        old.copy(
            downloadMbps = downloadMbps, uploadMbps = uploadMbps,
            loadedPingMs = loadedPingMs, lastTestAt = now, lastSuccessAt = now,
            reason = Reason.NONE,
            speedHistory = (listOf(entry) + old.speedHistory).take(5)
        )
    }

    fun recordSpeedFailure(p: ProfileItem) = update(p) { old ->
        old.copy(
            lastTestAt = System.currentTimeMillis(), reason = Reason.SPEED_FAILED,
            failures = old.failures + 1
        )
    }
}
