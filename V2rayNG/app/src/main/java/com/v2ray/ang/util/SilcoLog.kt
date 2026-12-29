package com.v2ray.ang.util

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * In-app log capture: a bounded ring buffer for the live viewer plus an
 * append-only file (rotated once) so logs survive process restarts and the
 * daemon process's core/service lines can be merged back into the UI.
 *
 * [LogUtil] forwards every info-and-above line here, so existing core,
 * service, Psiphon, WARP and Emergency logging is captured without each
 * call site knowing about the viewer. Messages are redacted before they
 * are stored: config links, URL credentials and secret-looking values
 * never reach the ring buffer or the file.
 *
 * Lines pass through [LogFloodFilter] first: per-connection access spam
 * (accepted tcp/udp socks and friends) is dropped with a periodic summary,
 * identical repeats collapse into one entry with a (×N) count, and the
 * emitted rate is capped. Errors, warnings, connect/disconnect and proof
 * lines are always kept.
 */
object SilcoLog {

    data class Entry(
        val timeMillis: Long,
        val priority: Int,
        val tag: String,
        val message: String,
        /** How many identical lines this entry stands for (collapsed repeats). */
        val repeatCount: Int = 1,
        /** Normalized identity used to collapse repeats; not displayed. */
        val signature: String = "",
    ) {
        fun format(): String = formatEntry(this)
    }

    const val MAX_ENTRIES = 1000
    private const val MAX_FILE_BYTES = 512 * 1024L
    private const val DIR_NAME = "silco_logs"
    private const val FILE_NAME = "app.log"

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    @Volatile
    private var logFile: File? = null

    private val lock = Any()
    private val floodFilter = LogFloodFilter()

    /** File lines already merged, so collapsed repeats are not re-counted per poll. */
    private val mergedFileKeys = HashSet<String>()

    /** Call once per process (Application.onCreate); safe to call again. */
    fun init(context: Context) {
        if (logFile != null) return
        synchronized(this) {
            if (logFile != null) return
            runCatching {
                val dir = File(context.filesDir, DIR_NAME).apply { mkdirs() }
                logFile = File(dir, FILE_NAME)
            }
        }
    }

    fun append(priority: Int, tag: String, message: String, throwable: Throwable? = null) {
        val text = buildString {
            append(redact(message))
            if (throwable != null) {
                append(" (")
                append(throwable.javaClass.simpleName)
                throwable.message?.takeIf { it.isNotBlank() }?.let {
                    append(": ")
                    append(redact(it))
                }
                append(")")
            }
        }
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val decision = floodFilter.offer(text, priority, now)
            decision.summaries.forEach { upsertSummaryLocked(it, now) }
            when (decision.kind) {
                LogFloodFilter.Kind.EMIT -> {
                    val entry = Entry(now, priority, tag, text, signature = decision.signature)
                    _entries.update { trimRing(it + entry) }
                    appendToFileLocked(entry)
                }
                LogFloodFilter.Kind.COLLAPSE -> {
                    // Repeats only bump the count on the existing entry (and
                    // only at the filter's refresh rate), never a new line.
                    if (decision.refresh) {
                        val updated = bumpRepeatLocked(decision.signature, decision.count)
                        if (!updated) {
                            val entry = Entry(
                                now, priority, tag, text,
                                repeatCount = decision.count,
                                signature = decision.signature,
                            )
                            _entries.update { trimRing(it + entry) }
                        }
                    }
                }
                // Per-connection access spam and over-rate lines are dropped;
                // the filter surfaces them as one collapsed summary instead.
                LogFloodFilter.Kind.ACCESS,
                LogFloodFilter.Kind.RATE_LIMITED -> Unit
            }
        }
    }

    /** Updates the repeat count of the newest entry with [signature]. */
    private fun bumpRepeatLocked(signature: String, count: Int): Boolean {
        val current = _entries.value
        val index = current.indexOfLast { it.signature == signature }
        if (index < 0) return false
        _entries.value = current.toMutableList().also {
            it[index] = it[index].copy(repeatCount = count)
        }
        return true
    }

    /** One in-place summary line per flood type, updated instead of repeated. */
    private fun upsertSummaryLocked(summary: LogFloodFilter.Summary, now: Long) {
        val signature = "silco-summary:${summary.key}"
        val current = _entries.value
        val index = current.indexOfLast { it.signature == signature }
        if (index >= 0) {
            _entries.value = current.toMutableList().also {
                it[index] = it[index].copy(timeMillis = now, message = summary.text)
            }
        } else {
            val entry = Entry(now, Log.INFO, "SilcoLog", summary.text, signature = signature)
            _entries.update { trimRing(it + entry) }
            appendToFileLocked(entry)
        }
    }

    /** Flood-summary lines from another process upsert instead of duplicating. */
    private fun summarySignatureOf(entry: Entry): String? {
        if (entry.tag != "SilcoLog" || !entry.message.startsWith("Suppressed ")) return null
        return if ("access lines" in entry.message) {
            "silco-summary:access"
        } else {
            "silco-summary:rate"
        }
    }

    /**
     * Merges lines written by other processes (daemon core/service) from the
     * log file into the ring buffer. Access spam is dropped and repeats
     * collapse into counts; already-merged lines are remembered, so polling
     * this while the viewer is open neither duplicates nor re-counts.
     */
    fun refreshFromFile() {
        val file = logFile ?: return
        val lines = runCatching {
            if (!file.exists()) return
            file.readLines(Charsets.UTF_8).takeLast(MAX_ENTRIES)
        }.getOrNull() ?: return
        if (lines.isEmpty()) return
        // Files written before flood filtering (or by another process) can
        // still hold per-connection access spam: never merge it into the viewer.
        val parsed = lines.mapNotNull { parseEntry(it) }
            .filter { classifyLogLine(it.message, it.priority) != LogLineKind.ACCESS }
        if (parsed.isEmpty()) return
        synchronized(lock) {
            val known = _entries.value.mapTo(HashSet()) {
                "${it.timeMillis}|${it.tag}|${it.message}"
            }
            val parsedKeys = parsed.mapTo(HashSet()) {
                "${it.timeMillis}|${it.tag}|${it.message}"
            }
            val merged = _entries.value.toMutableList()
            var changed = false
            for (entry in parsed) {
                val key = "${entry.timeMillis}|${entry.tag}|${entry.message}"
                if (key in known || key in mergedFileKeys) continue
                val signature = summarySignatureOf(entry)
                    ?: entry.signature.ifEmpty { logSignature(entry.message) }
                val index = merged.indexOfLast { it.signature == signature }
                when {
                    index >= 0 && signature.startsWith("silco-summary:") ->
                        merged[index] = merged[index].copy(
                            timeMillis = entry.timeMillis, message = entry.message
                        )
                    index >= 0 ->
                        // Same line again (e.g. daemon repeats): fold into count.
                        merged[index] = merged[index].copy(
                            repeatCount = merged[index].repeatCount + entry.repeatCount
                        )
                    else -> merged += entry.copy(signature = signature)
                }
                changed = true
            }
            // Only lines still in the file window need remembering.
            mergedFileKeys.retainAll(parsedKeys)
            mergedFileKeys.addAll(parsedKeys)
            if (changed) {
                _entries.value = trimRing(merged.sortedBy { it.timeMillis })
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            floodFilter.reset()
            mergedFileKeys.clear()
        }
        _entries.value = emptyList()
        synchronized(this) {
            runCatching { logFile?.writeText("", Charsets.UTF_8) }
            runCatching { rotatedFile()?.delete() }
        }
    }

    fun snapshotText(): String = _entries.value.joinToString("\n") { it.format() }

    private fun rotatedFile(): File? = logFile?.let { File(it.parentFile, "$FILE_NAME.1") }

    private fun appendToFileLocked(entry: Entry) {
        val file = logFile ?: return
        synchronized(this) {
            runCatching {
                if (file.exists() && file.length() > MAX_FILE_BYTES) {
                    val rotated = rotatedFile()
                    rotated?.delete()
                    file.renameTo(rotated)
                }
                file.appendText(entry.format() + "\n", Charsets.UTF_8)
            }
        }
    }

    internal fun trimRing(entries: List<Entry>): List<Entry> =
        if (entries.size <= MAX_ENTRIES) entries
        else entries.takeLast(MAX_ENTRIES)

    internal fun levelLetter(priority: Int): Char = when (priority) {
        Log.VERBOSE -> 'V'
        Log.DEBUG -> 'D'
        Log.INFO -> 'I'
        Log.WARN -> 'W'
        Log.ERROR -> 'E'
        else -> 'I'
    }

    internal fun priorityOf(letter: Char): Int = when (letter) {
        'V' -> Log.VERBOSE
        'D' -> Log.DEBUG
        'W' -> Log.WARN
        'E' -> Log.ERROR
        else -> Log.INFO
    }

    private fun timestampFormat() =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    internal fun formatEntry(entry: Entry): String {
        val time = timestampFormat().format(Date(entry.timeMillis))
        val message = entry.message.replace('\n', ' ')
        val repeats = if (entry.repeatCount > 1) " (×${entry.repeatCount})" else ""
        return "$time ${levelLetter(entry.priority)}/${entry.tag}: $message$repeats"
    }

    private val repeatSuffixRegex = Regex(""" \(×(\d+)\)$""")

    private val entryRegex =
        Regex("""^(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}) ([VDIWE])/([^:]+): (.*)$""")

    internal fun parseEntry(line: String): Entry? {
        val match = entryRegex.matchEntire(line.trim()) ?: return null
        val time = runCatching {
            timestampFormat().parse(match.groupValues[1])?.time
        }.getOrNull() ?: return null
        val rawMessage = match.groupValues[4]
        val repeatMatch = repeatSuffixRegex.find(rawMessage)
        val message = if (repeatMatch != null) {
            rawMessage.removeSuffix(repeatMatch.value)
        } else {
            rawMessage
        }
        return Entry(
            timeMillis = time,
            priority = priorityOf(match.groupValues[2][0]),
            tag = match.groupValues[3],
            message = message,
            repeatCount = repeatMatch?.groupValues?.get(1)?.toIntOrNull() ?: 1,
            signature = logSignature(message),
        )
    }

    private val configLinkRegex =
        Regex("""\b(vless|vmess|ss|trojan|hysteria2|hy2|hysteria|wireguard|tuic|socks5?|masque|silcong)://[^\s"']+""", RegexOption.IGNORE_CASE)
    private val urlCredentialRegex = Regex("""(://)[^/@\s:]+:[^/@\s]+@""")
    private val secretValueRegex = Regex(
        """(?i)\b(password|passwd|token|secret|private[_-]?key|api[_-]?key|authorization|bearer)\b(\s*[:=]\s*(?:bearer\s+)?|\s+)([^\s,;]+)"""
    )

    /** Masks credentials/config links so they are never stored or shared. */
    internal fun redact(message: String): String {
        var result = configLinkRegex.replace(message) { "${it.groupValues[1]}://…" }
        result = urlCredentialRegex.replace(result, "$1…@")
        result = secretValueRegex.replace(result) {
            "${it.groupValues[1]}${it.groupValues[2]}…"
        }
        return result
    }
}

/** What a log line is, for flood filtering. */
internal enum class LogLineKind {
    /** Ordinary line: kept, collapsed on repeat, subject to the rate cap. */
    NORMAL,

    /** Per-connection access spam: hidden by default, counted in a summary. */
    ACCESS,

    /** Error/warning/connect/disconnect/proof: always kept, never rate-capped. */
    IMPORTANT,
}

private val importantRegex = Regex(
    """(?i)\b(error|errors|failed|failure|exception|fatal|panic|warn|warning|""" +
        """disconnect\w*|connected|connecting|proof|verified|verification|""" +
        """rejected|denied|refused|unreachable|timed?\s*out|timeout)\b"""
)

/** Connect/disconnect/proof stay visible even inside an access-looking line. */
private val rateExemptRegex = Regex(
    """(?i)\b(disconnect\w*|connected|connecting|proof|verified|verification)\b"""
)

private val accessRegexes = listOf(
    // v2ray/xray core access log: "accepted tcp:host:443 [socks-in -> proxy]"
    Regex("""(?i)\baccepted\s+(tcp|udp)\b"""),
    Regex("""(?i)\baccepted\s+connection\b"""),
    // sing-box style per-connection lines
    Regex("""(?i)\b(inbound|outbound)\s+(packet\s+)?connection\s+(from|to)\b"""),
    // xray dispatcher / socks / outbound per-request lines
    Regex("""(?i)\b(tcp|udp)\s+connect\s+request\b"""),
    Regex("""(?i)\btunneling\s+request\s+to\b"""),
    Regex("""(?i)\bdefault\s+route\s+for\s+(tcp|udp)\b"""),
    Regex("""(?i)\bdialing\s+(tcp|udp)\s+to\b"""),
    Regex("""(?i)\bconnection\s+ends\b"""),
    Regex("""(?i)\bsocks(-in)?\b[^:]*:\s*.*\brequest\s+to\b"""),
)

/**
 * Classifies one line. Warnings/errors and connect/disconnect/proof lines
 * win over the access patterns, so a failing or proving line is never
 * hidden just because it mentions a connection.
 */
private val psiphonSpamRegex = Regex(
    """(?i)(ConnectingServer|ConnectedServerCandidate|Memory\s*[:{]|Memory metrics|""" +
        """"noticeType"\s*:\s*"(Memory|ConnectingServer)"|""" +
        """failed to connect to \S+|candidate\s+#?\d+|""" +
        """establishing tunnel.*candidate|server entry.*candidate|""" +
        // Inproxy/WebRTC churn: hundreds of ICE/STUN/broker lines per
        // connect at INFO, WARN and ERROR alike (v1.0.5 phone log).
        """inproxy|webrtc|\bICE\b|\bSTUN\b|data ?channel|broker|bogon|""" +
        """port forward failures|closed udp|await.*port mapping|""" +
        """discover.*NAT|offer.*timeout|answer.*timeout)"""
)
private val psiphonKeepRegex = Regex(
    """(?i)(tunnel connected|connected, exit|egress|proof|""" +
        """Psiphon connected|reconnect|wild attempt|attempt \d+/\d+|""" +
        """tunnel lost|disconnect|bound to underlying)"""
)

/** WARP core diagnosis: MASQUE/WireGuard/Aether lines from the Go
 *  core must survive the filter, or the next phone log again shows
 *  coreUp with no reason. Per-connection access shapes still drop. */
private val warpCoreKeepRegex = Regex(
    """(?i)(masque|wireguard|aether|connect-ip|handshake|""" +
        """selected .* gateway|selected .* endpoint|gool ready)"""
)

internal fun classifyLogLine(text: String, priority: Int = Log.INFO): LogLineKind {
    // Psiphon per-candidate churn (ConnectingServer/Memory/failed
    // candidates, hundreds per connect) is summarized like access
    // spam; connected/proof/reconnect lines always stay.
    if (psiphonSpamRegex.containsMatchIn(text) &&
        !psiphonKeepRegex.containsMatchIn(text)
    ) return LogLineKind.ACCESS
    if (warpCoreKeepRegex.containsMatchIn(text) &&
        accessRegexes.none { it.containsMatchIn(text) }
    ) return LogLineKind.IMPORTANT
    if (priority >= Log.WARN) return LogLineKind.IMPORTANT
    if (rateExemptRegex.containsMatchIn(text)) return LogLineKind.IMPORTANT
    if (accessRegexes.any { it.containsMatchIn(text) }) return LogLineKind.ACCESS
    if (importantRegex.containsMatchIn(text)) return LogLineKind.IMPORTANT
    return LogLineKind.NORMAL
}

/** True for per-connection access spam below warning level. */
internal fun isAccessSpam(text: String, priority: Int = Log.INFO): Boolean =
    classifyLogLine(text, priority) == LogLineKind.ACCESS

private val logcatPrefixRegex = Regex(
    """^\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}\s+[VDIWEF]/[^\s:(]+\s*(?:\(\s*\d+\))?\s*:\s*"""
)
private val silcoPrefixRegex = Regex(
    """^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}\s+[VDIWE]/[^:]+:\s*"""
)
private val logcatLevelRegex = Regex(
    """^\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}\s+([VDIWEF])/"""
)

/** Priority of a `logcat -v time` line; INFO when it has no level letter. */
internal fun priorityOfLogcatLine(line: String): Int =
    when (logcatLevelRegex.find(line)?.groupValues?.get(1)) {
        "V" -> Log.VERBOSE
        "D" -> Log.DEBUG
        "W" -> Log.WARN
        "E", "F" -> Log.ERROR
        else -> Log.INFO
    }

/**
 * Repeat identity of a line: timestamps, pids, connection ids, durations
 * and ephemeral loopback ports are stripped, so the same event logged a
 * thousand times collapses to one entry. Destinations stay in the
 * signature, so different hosts never merge into each other.
 */
internal fun logSignature(text: String): String {
    var result = text.trim()
    result = logcatPrefixRegex.replace(result, "")
    result = silcoPrefixRegex.replace(result, "")
    // sing-box "INFO[0001] [123 0ms] ..." prefixes and xray "[123456]" conn ids
    result = result.replace(Regex("""(?i)^[a-z]+\[\d+\]\s*"""), "")
    result = result.replace(Regex("""\[\d+(?:\s+\d+(?:\.\d+)?\s?ms)?\]"""), "[]")
    result = result.replace(Regex("""\b\d+(?:\.\d+)?\s?ms\b"""), "<ms>")
    result = result.replace(Regex("""\b(?:127\.0\.0\.1|\[::1\]|::1):\d+\b"""), "loopback:<port>")
    result = result.replace(Regex("""\b\d{6,}\b"""), "<n>")
    result = result.replace(
        Regex("""\b\d{1,3}(?:\.\d{1,3}){3}(?::\d+)?\b"""), "<ip>"
    )
    result = result.replace(Regex("""(?i)candidate\s+#?\d+"""), "candidate <n>")
    result = result.replace(Regex("""\s*\(×\d+\)$"""), "")
    return result.replace(Regex("""\s+"""), " ").trim().lowercase()
}

/**
 * Stateful flood gate shared by the in-app log ([SilcoLog]) and the native
 * core logcat tail (LogcatViewModel):
 *  - per-connection access spam is dropped and reported as one summary,
 *  - identical repeats collapse: the caller bumps a (×N) count on the
 *    existing entry, at most once per [collapseRefreshMs] so a flood does
 *    not recompose the viewer per line,
 *  - new ordinary lines are capped at [maxEmittedPerWindow] per
 *    [windowMs]; the excess is counted into a summary, not shown line by
 *    line. Errors/warnings/connect/disconnect/proof lines are exempt.
 *
 * Pure and clock-injected ([offer] takes `nowMillis`) so it is unit-tested
 * without Android. Thread-safe.
 */
internal class LogFloodFilter(
    private val maxEmittedPerWindow: Int = 40,
    private val windowMs: Long = 1_000L,
    private val collapseRefreshMs: Long = 250L,
    private val accessSummaryEvery: Int = 500,
    private val accessSummaryMs: Long = 60_000L,
    private val signatureTtlMs: Long = 60_000L,
    private val maxSignatures: Int = 128,
) {
    enum class Kind { EMIT, COLLAPSE, ACCESS, RATE_LIMITED }

    /** A collapsed flood report; callers upsert one line per [key]. */
    data class Summary(val key: String, val text: String)

    data class Decision(
        val kind: Kind,
        val signature: String,
        /** Repeat count for COLLAPSE, suppressed count for ACCESS/RATE_LIMITED. */
        val count: Int = 1,
        /** COLLAPSE only: true when the displayed (×N) count should update now. */
        val refresh: Boolean = false,
        /** Summaries to upsert before handling this line, whatever its kind. */
        val summaries: List<Summary> = emptyList(),
    )

    private class Seen(var count: Int, var lastSeen: Long, var lastRefresh: Long)

    private val seen = LinkedHashMap<String, Seen>()
    private var windowStart = Long.MIN_VALUE
    private var emittedInWindow = 0
    private var rateSuppressed = 0
    private var accessSuppressed = 0
    private var accessWindowStart = Long.MIN_VALUE

    @Synchronized
    fun reset() {
        seen.clear()
        windowStart = Long.MIN_VALUE
        emittedInWindow = 0
        rateSuppressed = 0
        accessSuppressed = 0
        accessWindowStart = Long.MIN_VALUE
    }

    @Synchronized
    fun offer(text: String, priority: Int, nowMillis: Long): Decision {
        val summaries = mutableListOf<Summary>()

        if (windowStart == Long.MIN_VALUE || nowMillis - windowStart >= windowMs) {
            if (rateSuppressed > 0) {
                summaries += Summary(
                    "rate",
                    "Suppressed $rateSuppressed log lines over the rate cap " +
                        "($maxEmittedPerWindow/s); repeats, errors and warnings kept"
                )
                rateSuppressed = 0
            }
            windowStart = nowMillis
            emittedInWindow = 0
        }
        pruneSeen(nowMillis)

        val signature = logSignature(text)
        val kind = classifyLogLine(text, priority)

        if (kind == LogLineKind.ACCESS) {
            if (accessWindowStart == Long.MIN_VALUE) accessWindowStart = nowMillis
            accessSuppressed++
            val count = accessSuppressed
            if (count >= accessSummaryEvery ||
                nowMillis - accessWindowStart >= accessSummaryMs
            ) {
                summaries += Summary(
                    "access",
                    "Suppressed $count per-connection access / Psiphon " +
                        "candidate lines — hidden by default"
                )
                accessSuppressed = 0
                accessWindowStart = nowMillis
            }
            return Decision(Kind.ACCESS, signature, count, summaries = summaries)
        }

        seen[signature]?.let { entry ->
            entry.count++
            entry.lastSeen = nowMillis
            val refresh = nowMillis - entry.lastRefresh >= collapseRefreshMs
            if (refresh) entry.lastRefresh = nowMillis
            return Decision(
                Kind.COLLAPSE, signature, entry.count,
                refresh = refresh, summaries = summaries,
            )
        }

        val exempt = kind == LogLineKind.IMPORTANT &&
            (priority >= Log.WARN || rateExemptRegex.containsMatchIn(text))
        if (!exempt && emittedInWindow >= maxEmittedPerWindow) {
            rateSuppressed++
            return Decision(
                Kind.RATE_LIMITED, signature, rateSuppressed,
                summaries = summaries,
            )
        }

        if (!exempt) emittedInWindow++
        seen[signature] = Seen(count = 1, lastSeen = nowMillis, lastRefresh = nowMillis)
        return Decision(Kind.EMIT, signature, summaries = summaries)
    }

    private fun pruneSeen(nowMillis: Long) {
        val iterator = seen.entries.iterator()
        while (iterator.hasNext()) {
            if (nowMillis - iterator.next().value.lastSeen > signatureTtlMs) {
                iterator.remove()
            }
        }
        while (seen.size > maxSignatures) {
            seen.remove(seen.keys.first())
        }
    }
}
