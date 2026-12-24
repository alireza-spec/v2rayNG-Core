package com.v2ray.ang.util

import android.util.Log
import com.v2ray.ang.vm.keyedEntries
import com.v2ray.ang.vm.parseLogcatTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Calendar

class SilcoLogTest {

    @Test
    fun redactMasksConfigLinksAndCredentials() {
        val redacted = SilcoLog.redact(
            "imported vless://uuid@host:443?security=tls#name and " +
                "https://user:pass@example.com/sub token=abc123 password: hunter2"
        )
        assertFalse(redacted.contains("uuid@host"))
        assertFalse(redacted.contains("user:pass"))
        assertFalse(redacted.contains("abc123"))
        assertFalse(redacted.contains("hunter2"))
        assertTrue(redacted.contains("vless://…"))
    }

    @Test
    fun redactKeepsOrdinaryWords() {
        assertEquals(
            "Psiphon tunnel connected, token refreshed",
            SilcoLog.redact("Psiphon tunnel connected, token refreshed")
        )
    }

    @Test
    fun formatParseRoundTrip() {
        val entry = SilcoLog.Entry(1_700_000_000_123L, Log.WARN, "SilcoNG", "Emergency sync finished")
        val parsed = SilcoLog.parseEntry(entry.format())
        assertEquals(entry.timeMillis, parsed?.timeMillis)
        assertEquals(Log.WARN, parsed?.priority)
        assertEquals("SilcoNG", parsed?.tag)
        assertEquals("Emergency sync finished", parsed?.message)
    }

    @Test
    fun ringTrimKeepsNewest() {
        val entries = (1..SilcoLog.MAX_ENTRIES + 5).map {
            SilcoLog.Entry(it.toLong(), Log.INFO, "T", "m$it")
        }
        val trimmed = SilcoLog.trimRing(entries)
        assertEquals(SilcoLog.MAX_ENTRIES, trimmed.size)
        assertEquals("m6", trimmed.first().message)
        assertEquals("m${SilcoLog.MAX_ENTRIES + 5}", trimmed.last().message)
    }

    @Test
    fun keyedEntriesStableAcrossAppends() {
        val first = keyedEntries(listOf("a", "b", "a"))
        val appended = keyedEntries(listOf("a", "b", "a", "a"))
        assertEquals(first, appended.take(3))
        assertEquals(4, appended.map { it.key }.distinct().size)
    }

    @Test
    fun parseLogcatTimeUsesCurrentYear() {
        val now = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 24, 23, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val parsed = parseLogcatTime("12-24 22:59:58.500 I/GoLog (42): core started", now)
        val calendar = Calendar.getInstance().apply { timeInMillis = parsed }
        assertEquals(2026, calendar.get(Calendar.YEAR))
        assertEquals(22, calendar.get(Calendar.HOUR_OF_DAY))
        assertEquals(500, calendar.get(Calendar.MILLISECOND))
    }
}
