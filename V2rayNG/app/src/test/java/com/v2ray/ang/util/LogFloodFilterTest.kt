package com.v2ray.ang.util

import android.util.Log
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LogFloodFilterTest {

    @Test
    fun accessSpamIsDroppedWithSummary() {
        val filter = LogFloodFilter(accessSummaryEvery = 3)
        val lines = listOf(
            "12-25 05:00:00.100 I/GoLog (42): [Info] [111] app/proxyman/inbound: " +
                "accepted tcp:example.com:443 [socks-in -> proxy]",
            "12-25 05:00:00.101 I/GoLog (42): accepted udp:8.8.8.8:53 [socks-in -> proxy]",
            "12-25 05:00:00.102 I/GoLog (42): inbound/socks[socks-in]: " +
                "inbound connection to example.com:443",
        )
        val decisions = lines.mapIndexed { index, line ->
            filter.offer(line, Log.INFO, 1_000L + index)
        }
        assertTrue(decisions.all { it.kind == LogFloodFilter.Kind.ACCESS })
        assertEquals(3, decisions.last().count)
        val summary = decisions.last().summaries.single()
        assertEquals("access", summary.key)
        assertTrue(summary.text.contains("Suppressed 3"))
        // Counter resets after the summary.
        val next = filter.offer(lines[0], Log.INFO, 2_000L)
        assertEquals(1, next.count)
        assertTrue(next.summaries.isEmpty())
    }

    @Test
    fun otherAccessShapesAreSpam() {
        val spam = listOf(
            "proxy/socks: TCP Connect request to tcp:example.com:443",
            "proxy/vless/outbound: tunneling request to tcp:example.com:443 via 1.2.3.4:443",
            "app/dispatcher: default route for udp:8.8.8.8:53",
            "transport/internet/tcp: dialing TCP to tcp:1.2.3.4:443",
            "outbound connection to example.com:443",
            "app/proxyman/inbound: connection ends > proxy/vless/outbound",
        )
        spam.forEach { line ->
            assertEquals(LogLineKind.ACCESS, classifyLogLine(line), line)
        }
    }

    @Test
    fun errorsWarningsConnectDisconnectAndProofAreKept() {
        val kept = listOf(
            Log.WARN to "accepted tcp:example.com:443 failed to route",
            Log.ERROR to "accepted udp:8.8.8.8:53 error",
            Log.INFO to "Psiphon tunnel connected",
            Log.INFO to "WARP disconnected, reconnecting",
            Log.INFO to "traffic proof verified: 12 KB through proxy",
            Log.INFO to "connection refused by 1.2.3.4:443",
            Log.INFO to "core started, listening on 127.0.0.1:10808",
        )
        // Cap of 2: the five exempt lines must not consume it.
        val filter = LogFloodFilter(maxEmittedPerWindow = 2)
        kept.forEachIndexed { index, (priority, line) ->
            assertFalse(isAccessSpam(line, priority), line)
            val decision = filter.offer(line, priority, 5_000L + index)
            assertEquals(LogFloodFilter.Kind.EMIT, decision.kind, line)
        }
    }

    @Test
    fun repeatsCollapseWithCountAndThrottledRefresh() {
        val filter = LogFloodFilter()
        val first = filter.offer(
            "12-25 05:00:00.100 I/GoLog (42): [Info] [111] core: heartbeat ok",
            Log.INFO, 10_000L,
        )
        assertEquals(LogFloodFilter.Kind.EMIT, first.kind)

        // Same event, new timestamp/pid/connection id: a repeat, not a line.
        val second = filter.offer(
            "12-25 05:00:00.200 I/GoLog (99): [Info] [222] core: heartbeat ok",
            Log.INFO, 10_100L,
        )
        assertEquals(LogFloodFilter.Kind.COLLAPSE, second.kind)
        assertEquals(2, second.count)
        assertFalse(second.refresh)

        val third = filter.offer(
            "12-25 05:00:01.000 I/GoLog (99): [Info] [333] core: heartbeat ok",
            Log.INFO, 10_400L,
        )
        assertEquals(LogFloodFilter.Kind.COLLAPSE, third.kind)
        assertEquals(3, third.count)
        assertTrue(third.refresh)
    }

    @Test
    fun signatureIgnoresEphemeralPortsButKeepsDestinations() {
        assertEquals(
            logSignature("inbound connection from 127.0.0.1:51001"),
            logSignature("inbound connection from 127.0.0.1:62002"),
        )
        assertFalse(
            logSignature("accepted tcp:example.com:443") ==
                logSignature("accepted tcp:other.example:443")
        )
    }

    @Test
    fun rateCapSuppressesExcessAndSummarizesNextWindow() {
        val filter = LogFloodFilter(maxEmittedPerWindow = 3, windowMs = 1_000L)
        val kinds = (1..5).map { index ->
            filter.offer("distinct event $index", Log.INFO, 20_000L + index).kind
        }
        assertEquals(
            listOf(
                LogFloodFilter.Kind.EMIT,
                LogFloodFilter.Kind.EMIT,
                LogFloodFilter.Kind.EMIT,
                LogFloodFilter.Kind.RATE_LIMITED,
                LogFloodFilter.Kind.RATE_LIMITED,
            ),
            kinds,
        )
        // Next window: the suppressed excess is one summary, lines flow again.
        val after = filter.offer("distinct event 6", Log.INFO, 21_500L)
        assertEquals(LogFloodFilter.Kind.EMIT, after.kind)
        val summary = after.summaries.single()
        assertEquals("rate", summary.key)
        assertTrue(summary.text.contains("Suppressed 2"))
    }

    @Test
    fun priorityOfLogcatLineReadsLevelLetter() {
        assertEquals(Log.WARN, priorityOfLogcatLine("12-25 05:00:00.100 W/GoLog (42): x"))
        assertEquals(Log.ERROR, priorityOfLogcatLine("12-25 05:00:00.100 F/GoLog (42): x"))
        assertEquals(Log.INFO, priorityOfLogcatLine("no level here"))
    }

    @Test
    fun entryRepeatCountRoundTripsThroughFormat() {
        val entry = SilcoLog.Entry(
            1_700_000_000_123L, Log.INFO, "GoLog", "core: heartbeat ok",
            repeatCount = 42,
        )
        assertTrue(entry.format().endsWith("core: heartbeat ok (×42)"))
        val parsed = SilcoLog.parseEntry(entry.format())
        assertEquals(42, parsed?.repeatCount)
        assertEquals("core: heartbeat ok", parsed?.message)
    }

    @Test
    fun psiphonCandidateSpamIsSummarizedButConnectedKept() {
        assertEquals(
            LogLineKind.ACCESS,
            classifyLogLine("Psiphon: {\"noticeType\": \"ConnectingServer\", \"data\": {}}")
        )
        assertEquals(
            LogLineKind.ACCESS,
            classifyLogLine("Psiphon: Memory: {\"alloc\": 123}")
        )
        assertEquals(
            LogLineKind.ACCESS,
            classifyLogLine("Psiphon: failed to connect to server candidate 42")
        )
        assertTrue(
            classifyLogLine("Psiphon connected, exit United States, ping 604ms") !=
                LogLineKind.ACCESS
        )
        // v1.0.5 phone-log spam shapes, at every priority.
        val spam = listOf(
            "Psiphon: Memory metrics at 19:17:00: alloc=123",
            "Psiphon: failed to connect to a1b2c3: dial timeout",
            "Psiphon: Inproxy WebRTC ICE candidate failed, STUN timeout",
            "Psiphon: broker round trip failed: fronted meek error",
            "Psiphon: DNS bogon response for candidate",
            "Psiphon: port forward failures: 12",
            "Psiphon: WebRTC data channel closed, closed udp socket"
        )
        spam.forEach { line ->
            assertEquals(LogLineKind.ACCESS, classifyLogLine(line, Log.INFO), line)
            assertEquals(LogLineKind.ACCESS, classifyLogLine(line, Log.WARN), line)
            assertEquals(LogLineKind.ACCESS, classifyLogLine(line, Log.ERROR), line)
        }
        // Connected/proof/reconnect/attempt lines always stay.
        val kept = listOf(
            "SilcoConnect: Psiphon connected, exit Canada, ping 231ms",
            "SilcoConnect: Psiphon wild attempt 6/11 ALL_INPROXY_FRAGMENT",
            "SilcoConnect: Psiphon tunnel lost, reconnect 1/3",
            "traffic proof verified through Psiphon"
        )
        kept.forEach { line ->
            assertTrue(classifyLogLine(line, Log.INFO) != LogLineKind.ACCESS, line)
        }
    }
}
