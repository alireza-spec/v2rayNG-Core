package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Real speed test through the current connection: download, upload and
 * ping under load, measured against Cloudflare's speed endpoints via the
 * core's SOCKS inbound (the app itself is excluded from its own VPN, so a
 * direct request would measure the raw line, not the config).
 *
 * Honest failure: any leg that cannot run throws/returns null detail;
 * numbers are only ever measured bytes over measured time. Cancellable:
 * cancelling the coroutine cancels the in-flight OkHttp calls.
 */
object RealSpeedTestManager {

    data class Result(
        val downloadMbps: Double,
        val uploadMbps: Double,
        /** Median generate_204 time while the download leg was running. */
        val loadedPingMs: Long,
        val downloadBytes: Long,
        val uploadBytes: Long
    )

    private const val DOWN_URL = "https://speed.cloudflare.com/__down?bytes=25000000"
    private const val UP_URL = "https://speed.cloudflare.com/__up"
    private const val PING_URL = "http://cp.cloudflare.com/generate_204"
    private const val LEG_MS = 8_000L

    /** Sentinel error message: another test already owns the line. */
    const val ALREADY_RUNNING = "speed-test-already-running"
    private val running = AtomicBoolean(false)

    private fun client(): OkHttpClient = OkHttpClient.Builder()
        .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", SettingsManager.getSocksPort())))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(40, TimeUnit.SECONDS)
        .build()

    /**
     * Runs download (with loaded-ping probes beside it), then upload.
     * [onPhase] receives "download" / "upload" for live UI text.
     * Throws on failure/cancel; caller shows the honest error.
     */
    suspend fun run(
        onPhase: (String) -> Unit = {},
        /** Live measured Mbps (download, upload); -1 = leg not started. Throttled. */
        onProgress: (Double, Double) -> Unit = { _, _ -> }
    ): Result = withContext(Dispatchers.IO) {
        // Two tests (Tools + hold-the-bar) saturating the same line
        // would each report the other's traffic as their own speed.
        if (!running.compareAndSet(false, true)) {
            throw IllegalStateException(ALREADY_RUNNING)
        }
        try {
            runLocked(onPhase, onProgress)
        } finally {
            running.set(false)
        }
    }

    private suspend fun runLocked(
        onPhase: (String) -> Unit,
        onProgress: (Double, Double) -> Unit
    ): Result {
        val http = client()
        onPhase("download")
        val loadedPings = mutableListOf<Long>()
        val (downBytes, downSecs) = coroutineScope {
            val download = async { downloadLeg(http) { mbps -> onProgress(mbps, -1.0) } }
            // Ping under load: probe while the download leg saturates.
            val pinger = async {
                repeat(5) {
                    currentCoroutineContext().ensureActive()
                    probePing(http)?.let { synchronized(loadedPings) { loadedPings += it } }
                    kotlinx.coroutines.delay(1_200)
                }
            }
            val r = download.await()
            pinger.cancel()
            r
        }
        if (downBytes <= 0 || downSecs <= 0) error("download measured no bytes")
        val downloadMbps = downBytes * 8.0 / downSecs / 1_000_000.0

        onPhase("upload")
        val (upBytes, upSecs) = uploadLeg(http) { mbps -> onProgress(downloadMbps, mbps) }
        if (upBytes <= 0 || upSecs <= 0) error("upload measured no bytes")
        val uploadMbps = upBytes * 8.0 / upSecs / 1_000_000.0

        val loaded = synchronized(loadedPings) { loadedPings.sorted() }
        val loadedPing = if (loaded.isEmpty()) -1L else loaded[loaded.size / 2]
        LogUtil.i(
            AppConfig.TAG,
            "RealSpeedTest: down=${"%.1f".format(downloadMbps)}Mbps " +
                "up=${"%.1f".format(uploadMbps)}Mbps loadedPing=${loadedPing}ms"
        )
        return Result(downloadMbps, uploadMbps, loadedPing, downBytes, upBytes)
    }

    private suspend fun downloadLeg(http: OkHttpClient, onMbps: (Double) -> Unit = {}): Pair<Long, Double> {
        val call = http.newCall(
            Request.Builder().url(DOWN_URL)
                .header("User-Agent", "SilcoNG")
                .header("Accept-Encoding", "identity")
                .build()
        )
        return cancellable(call) {
            call.execute().use { res ->
                if (!res.isSuccessful) error("download HTTP ${res.code}")
                val body = res.body ?: error("download empty body")
                val start = System.nanoTime()
                var bytes = 0L
                var lastReport = 0L
                body.byteStream().use { input ->
                    val buf = ByteArray(65_536)
                    while ((System.nanoTime() - start) / 1_000_000 < LEG_MS) {
                        val n = input.read(buf)
                        if (n < 0) break
                        bytes += n
                        val elapsedMs = (System.nanoTime() - start) / 1_000_000
                        if (elapsedMs - lastReport >= 250 && elapsedMs > 0) {
                            lastReport = elapsedMs
                            onMbps(bytes * 8.0 / (elapsedMs / 1000.0) / 1_000_000.0)
                        }
                    }
                }
                bytes to (System.nanoTime() - start) / 1e9
            }
        }
    }

    private suspend fun uploadLeg(http: OkHttpClient, onMbps: (Double) -> Unit = {}): Pair<Long, Double> {
        val sent = AtomicReference(0L)
        val startRef = AtomicReference(0L)
        val body = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun writeTo(sink: BufferedSink) {
                val chunk = ByteArray(65_536)
                val start = System.nanoTime()
                startRef.set(start)
                var total = 0L
                var lastReport = 0L
                while ((System.nanoTime() - start) / 1_000_000 < LEG_MS) {
                    sink.write(chunk)
                    sink.flush()
                    total += chunk.size
                    sent.set(total)
                    val elapsedMs = (System.nanoTime() - start) / 1_000_000
                    if (elapsedMs - lastReport >= 250 && elapsedMs > 0) {
                        lastReport = elapsedMs
                        onMbps(total * 8.0 / (elapsedMs / 1000.0) / 1_000_000.0)
                    }
                }
            }
        }
        val call = http.newCall(
            Request.Builder().url(UP_URL)
                .header("User-Agent", "SilcoNG")
                .post(body)
                .build()
        )
        return try {
            cancellable(call) {
                call.execute().use { res ->
                    if (!res.isSuccessful && res.code != 413) error("upload HTTP ${res.code}")
                }
                val secs = (System.nanoTime() - startRef.get()) / 1e9
                sent.get() to secs
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Server closing after receiving data still measured the send.
            val bytes = sent.get()
            val secs = (System.nanoTime() - startRef.get()) / 1e9
            if (bytes > 0 && secs > 0.5) bytes to secs else throw e
        }
    }

    private fun probePing(http: OkHttpClient): Long? = try {
        val t0 = System.currentTimeMillis()
        // Short caps: this blocking call is not cancellable, and with
        // the legs' 40s call timeout a hung probe held the whole
        // test (coroutineScope waits for the pinger) long after the
        // download leg had finished.
        val pingHttp = http.newBuilder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .callTimeout(3, TimeUnit.SECONDS)
            .build()
        pingHttp.newCall(Request.Builder().url(PING_URL).build()).execute().use { res ->
            if (res.code != 204 && !res.isSuccessful) null
            else System.currentTimeMillis() - t0
        }
    } catch (e: Exception) {
        null
    }

    /** Cancelling the coroutine cancels the OkHttp call. */
    private suspend fun <T> cancellable(call: okhttp3.Call, block: () -> T): T {
        val job = currentCoroutineContext()[kotlinx.coroutines.Job]
        val handle = job?.invokeOnCompletion { cause ->
            if (cause is CancellationException) runCatching { call.cancel() }
        }
        try {
            val result = block()
            currentCoroutineContext().ensureActive()
            return result
        } finally {
            handle?.dispose()
        }
    }
}
