package com.v2ray.ang.vm

import android.app.Application
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.viewModelScope
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.SilcoLog
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * In-app log viewer state: live tail of real logs from three sources merged
 * chronologically (oldest first, newest at the bottom):
 *  - [SilcoLog] ring buffer: core/service/Psiphon/WARP/Emergency events
 *    captured through [LogUtil] in this process;
 *  - the [SilcoLog] file, polled so daemon-process lines merge in;
 *  - a streaming `logcat` tail for the native core (GoLog) and crashes,
 *    which never pass through [LogUtil].
 */
class LogcatViewModel(application: Application) : BaseViewModel(application) {

    sealed interface LogcatViewModelEvent : ViewModelEvent {
        data class ShareLogcat(val uri: Uri, val title: String) : LogcatViewModelEvent
    }

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    /** Native-core logcat lines with an approximate epoch time for merging. */
    private val _coreLines = MutableStateFlow<List<Pair<Long, String>>>(emptyList())

    val logEntries: StateFlow<List<LogcatEntry>> =
        combine(SilcoLog.entries, _coreLines, _searchQuery) { appEntries, coreLines, query ->
            val merged = ArrayList<Pair<Long, String>>(appEntries.size + coreLines.size)
            appEntries.mapTo(merged) { it.timeMillis to it.format() }
            merged.addAll(coreLines)
            merged.sortBy { it.first }
            val lines = merged.map { it.second }
            val filtered = if (query.isBlank()) lines
            else lines.filter { it.contains(query.trim(), ignoreCase = true) }
            keyedEntries(filtered)
        }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var tailJob: Job? = null
    private var tailProcess: Process? = null
    private var filePollJob: Job? = null

    init {
        // The viewer must show logs on open, not only after a manual refresh.
        loadLogcat()
    }

    /** Refresh: merge the log file now and (re)start the live core tail. */
    fun loadLogcat() {
        viewModelScope.launch(Dispatchers.IO) { SilcoLog.refreshFromFile() }
        startFilePolling()
        startCoreTail()
    }

    private fun startFilePolling() {
        if (filePollJob?.isActive == true) return
        filePollJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(FILE_POLL_MS)
                SilcoLog.refreshFromFile()
            }
        }
    }

    private fun startCoreTail() {
        if (tailJob?.isActive == true) return
        tailJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val process = ProcessBuilder(
                    "logcat", "-v", "time", "-T", "200",
                    "-s", "GoLog,AndroidRuntime,System.err"
                ).redirectErrorStream(true).start()
                tailProcess = process
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        if (!isActive) return@forEach
                        if (line.isBlank()) return@forEach
                        val entry = parseLogcatTime(line) to SilcoLog.redact(line)
                        _coreLines.value = (_coreLines.value + entry).takeLast(MAX_CORE_LINES)
                    }
                }
            } catch (e: Exception) {
                if (isActive) {
                    LogUtil.w(AppConfig.TAG, "Log viewer: core logcat tail unavailable", e)
                }
            } finally {
                tailProcess = null
            }
        }
    }

    fun copyLogcat() {
        val all = logEntries.value.joinToString("\n") { it.text }
        Utils.setClipboard(app, all)
        toast(R.string.toast_success)
    }

    fun clearLogcat() {
        SilcoLog.clear()
        _coreLines.value = emptyList()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                ProcessBuilder("logcat", "-c").redirectErrorStream(true).start().waitFor()
            }
        }
        toast(R.string.silco_logs_cleared)
    }

    fun shareLogcat(cacheDir: File) {
        viewModelScope.launch(Dispatchers.IO) {
            val logText = logEntries.value.joinToString("\n") { it.text }
            try {
                val shareDir = File(cacheDir, "shared_logs").apply { mkdirs() }
                shareDir.listFiles()?.forEach { it.delete() }
                val timestamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
                val logFile = File(shareDir, "silcong_log_$timestamp.txt")
                logFile.writeText(logText, Charsets.UTF_8)
                val uri = FileProvider.getUriForFile(app, "${app.packageName}.cache", logFile)
                _viewModelEvent.send(LogcatViewModelEvent.ShareLogcat(uri, logFile.name))
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to share log", e)
                toastError(R.string.toast_failure)
            }
        }
    }

    fun filter(content: String?) {
        _searchQuery.value = content ?: ""
    }

    override fun onCleared() {
        tailJob?.cancel()
        filePollJob?.cancel()
        runCatching { tailProcess?.destroy() }
        tailProcess = null
        super.onCleared()
    }

    private companion object {
        const val FILE_POLL_MS = 2_000L
        const val MAX_CORE_LINES = 1000
    }
}

data class LogcatEntry(val key: String, val text: String)

/** Chronological entries with occurrence keys stable across appends. */
internal fun keyedEntries(logs: List<String>): List<LogcatEntry> {
    val occurrences = HashMap<String, Int>()
    return logs.map { line ->
        val occurrence = occurrences.getOrDefault(line, 0)
        occurrences[line] = occurrence + 1
        LogcatEntry("$occurrence:$line", line)
    }
}

private val logcatTimeRegex = Regex("""^(\d{2})-(\d{2}) (\d{2}):(\d{2}):(\d{2})\.(\d{3})""")

/** Approximate epoch millis for a `logcat -v time` line (current year). */
internal fun parseLogcatTime(line: String, nowMillis: Long = System.currentTimeMillis()): Long {
    val match = logcatTimeRegex.find(line) ?: return nowMillis
    val parts = match.groupValues.drop(1).map { it.toInt() }
    val month = parts[0]
    val day = parts[1]
    val hour = parts[2]
    val minute = parts[3]
    val second = parts[4]
    val milli = parts[5]
    val calendar = Calendar.getInstance().apply {
        timeInMillis = nowMillis
        set(Calendar.MONTH, month - 1)
        set(Calendar.DAY_OF_MONTH, day)
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, second)
        set(Calendar.MILLISECOND, milli)
    }
    var result = calendar.timeInMillis
    // A line from late December read in early January belongs to last year.
    if (result - nowMillis > 24 * 60 * 60 * 1000L) {
        calendar.add(Calendar.YEAR, -1)
        result = calendar.timeInMillis
    }
    return result
}

internal fun createLogcatEntries(logs: List<String>): List<LogcatEntry> {
    val occurrences = HashMap<String, Int>()
    // Identical lines are valid. Count oldest-first so filtering other lines or
    // prepending newer entries does not change the keys of existing occurrences.
    return logs.asReversed().map { line ->
        val occurrence = occurrences.getOrDefault(line, 0)
        occurrences[line] = occurrence + 1
        LogcatEntry("$occurrence:$line", line)
    }.asReversed()
}
