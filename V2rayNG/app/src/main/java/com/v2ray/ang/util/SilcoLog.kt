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
 */
object SilcoLog {

    data class Entry(
        val timeMillis: Long,
        val priority: Int,
        val tag: String,
        val message: String,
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
        val entry = Entry(System.currentTimeMillis(), priority, tag, text)
        _entries.update { trimRing(it + entry) }
        appendToFile(entry)
    }

    /**
     * Merges lines written by other processes (daemon core/service) from the
     * log file into the ring buffer. Deduped by full formatted line, so
     * polling this while the viewer is open is safe.
     */
    fun refreshFromFile() {
        val file = logFile ?: return
        val lines = runCatching {
            if (!file.exists()) return
            file.readLines(Charsets.UTF_8).takeLast(MAX_ENTRIES)
        }.getOrNull() ?: return
        if (lines.isEmpty()) return
        val known = _entries.value.mapTo(HashSet()) { it.format() }
        val fresh = lines.mapNotNull { parseEntry(it) }
            .filter { it.format() !in known }
        if (fresh.isEmpty()) return
        _entries.update { current ->
            trimRing((current + fresh).sortedBy { it.timeMillis })
        }
    }

    fun clear() {
        _entries.value = emptyList()
        synchronized(this) {
            runCatching { logFile?.writeText("", Charsets.UTF_8) }
            runCatching { rotatedFile()?.delete() }
        }
    }

    fun snapshotText(): String = _entries.value.joinToString("\n") { it.format() }

    private fun rotatedFile(): File? = logFile?.let { File(it.parentFile, "$FILE_NAME.1") }

    private fun appendToFile(entry: Entry) {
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
        return "$time ${levelLetter(entry.priority)}/${entry.tag}: $message"
    }

    private val entryRegex =
        Regex("""^(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}) ([VDIWE])/([^:]+): (.*)$""")

    internal fun parseEntry(line: String): Entry? {
        val match = entryRegex.matchEntire(line.trim()) ?: return null
        val time = runCatching {
            timestampFormat().parse(match.groupValues[1])?.time
        }.getOrNull() ?: return null
        return Entry(
            timeMillis = time,
            priority = priorityOf(match.groupValues[2][0]),
            tag = match.groupValues[3],
            message = match.groupValues[4],
        )
    }

    private val configLinkRegex =
        Regex("""\b(vless|vmess|ss|trojan|hysteria2|hy2|wireguard)://[^\s"']+""", RegexOption.IGNORE_CASE)
    private val urlCredentialRegex = Regex("""(://)[^/@\s:]+:[^/@\s]+@""")
    private val secretValueRegex = Regex(
        """(?i)\b(password|passwd|token|secret|private[_-]?key|api[_-]?key|authorization)\b(\s*[:=]\s*|\s+bearer\s+)([^\s,;]+)"""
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
