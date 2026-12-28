package com.v2ray.ang.service

import android.content.Context
import com.v2ray.ang.core.CoreConfigManager
import com.v2ray.ang.core.CoreNativeManager
import com.v2ray.ang.dto.RealPingEvent
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.extension.isNotNullEmpty
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.SpeedtestManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

internal object RealPingExecutionLimiter {
    private val customConfigMutex = Mutex()
    private val chainedWireGuardMutex = Mutex()

    suspend fun <T> run(configType: EConfigType, block: () -> T): T {
        // Custom profiles bypass speed-test trimming and start complete Xray configs.
        // Parallel teardown can abort the native probe process, so serialize their
        // JNI measurements globally across batches.
        return if (configType == EConfigType.CUSTOM) {
            customConfigMutex.withLock { block() }
        } else {
            block()
        }
    }

    /** Chained WireGuard pings run one at a time: eight parallel
     *  WG handshakes through the same chain config overload it
     *  and Proton rate-limits handshakes, so healthy configs
     *  randomly showed -1 (2 of 10 one run, 4 the next). */
    suspend fun <T> runChainedWireGuard(block: suspend () -> T): T =
        chainedWireGuardMutex.withLock { block() }
}

/**
 * Worker that runs a batch of real-ping tests independently.
 * Each batch owns its own CoroutineScope/dispatcher and can be cancelled separately.
 */
class RealPingWorkerService(
    private val context: Context,
    private val guids: List<String>,
    private val onlyTcp: Boolean = false,
    private val onEvent: (RealPingEvent) -> Unit = {}
) {
    private val job = SupervisorJob()
    private val concurrency = SettingsManager.getRealPingConcurrency()
    private val dispatcher = Executors.newFixedThreadPool(if (onlyTcp) concurrency * 2 else concurrency).asCoroutineDispatcher()
    private val scope = CoroutineScope(job + dispatcher + CoroutineName("RealPingBatchWorker"))

    // Detached elastic pool for the blocking probes themselves. A probe stuck
    // in DNS/native code ignores cancellation, so it must not be a child of
    // the batch job: the batch abandons it at the timeout and still finishes.
    private val probeJob = SupervisorJob()
    private val probeScope = CoroutineScope(probeJob + Dispatchers.IO)

    private val openSockets: MutableSet<java.net.Socket> =
        java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())
    private val runningCount = AtomicInteger(0)
    private val totalCount = AtomicInteger(0)

    fun start() {
        val jobs = guids.map { guid ->
            totalCount.incrementAndGet()
            scope.launch {
                runningCount.incrementAndGet()
                try {
                    // Hard per-config cap. socketConnectTime's timeout does not
                    // cover DNS resolution, and a native measureOutboundDelay
                    // can block its thread indefinitely; either used to wedge
                    // joinAll so Finish never fired ("Testing" forever).
                    // The probe runs detached on Dispatchers.IO; timing out
                    // abandons the wait even if DNS/native code never returns.
                    val probe = probeScope.async {
                        if (onlyTcp) startTcping(guid) else startRealPing(guid)
                    }
                    val result = withTimeoutOrNull(if (onlyTcp) TCPING_TIMEOUT_MS else REAL_PING_TIMEOUT_MS) {
                        probe.await()
                    } ?: run {
                        probe.cancel()
                        -1L
                    }
                    if (scope.isActive) {
                        onEvent(RealPingEvent.Result(guid, result))
                    }
                } catch (_: Throwable) {
                    // Still report a failure result so counts/UI can finish.
                    if (scope.isActive) {
                        runCatching { onEvent(RealPingEvent.Result(guid, -1L)) }
                    }
                } finally {
                    val count = totalCount.decrementAndGet()
                    val left = runningCount.decrementAndGet()
                    if (scope.isActive) {
                        onEvent(RealPingEvent.Progress("$left / $count"))
                    }
                }
            }
        }

        scope.launch {
            try {
                joinAll(*jobs.toTypedArray())
                if (isActive) {
                    onEvent(RealPingEvent.Finish("0"))
                }
            } catch (_: CancellationException) {
                // If cancelled, don't send finish event to avoid confusion
            } catch (_: Throwable) {
                if (isActive) runCatching { onEvent(RealPingEvent.Finish("0")) }
            } finally {
                close()
            }
        }
    }

    fun cancel() {
        job.cancel()
        probeJob.cancel()
        // Really close in-flight TCP probes; a native measure cannot
        // be interrupted and is abandoned at its timeout instead.
        SpeedtestManager.closeSockets(openSockets)
    }

    private fun close() {
        try {
            dispatcher.close()
        } catch (_: Throwable) {
            // ignore
        }
        // Do not cancel probeJob here on normal finish: abandoned probes are
        // already timed out from the batch's point of view and end on their own.
    }

    companion object {
        // Iran-suitable budgets: on a filtered/throttled link DNS plus a
        // TCP handshake to a healthy foreign server routinely takes
        // 1-3s, so a 1s cap marked working servers dead before the real
        // test even ran. TCP connect is capped at 3s; the rest is DNS
        // grace. Real ping also pays TLS/WS handshake + generate_204.
        const val TCP_CONNECT_TIMEOUT_MS = 3_000
        const val TCPING_TIMEOUT_MS = 7_000L
        const val REAL_PING_TIMEOUT_MS = 45_000L
    }

    private suspend fun startRealPing(guid: String): Long {
        val retFailure = -1L

        val config = MmkvManager.decodeServerConfig(guid) ?: return retFailure
        if (!config.configType.isComplexType()
            && config.configType != EConfigType.HYSTERIA2
            && config.configType != EConfigType.WIREGUARD
            && config.alpn?.startsWith("h3") != true
            && config.server.isNotNullEmpty()
            && config.serverPort?.toIntOrNull() != null
        ) {
            val url = config.server.orEmpty()
            val port = config.serverPort.orEmpty().toInt()
            // TCP pre-check is advisory only: a filtered/throttled
            // link can drop the bare TCP probe while the real
            // tunnel (TLS/WS/Reality) still works, which marked
            // healthy configs -1. Always run the real measure.
            SpeedtestManager.socketConnectTime(url, port, TCP_CONNECT_TIMEOUT_MS, openSockets)
        }

        val configResult = CoreConfigManager.getV2rayConfig4Speedtest(context, guid)
        if (!configResult.status) {
            return retFailure
        }
        val chainedWireGuard = config.configType == EConfigType.WIREGUARD &&
            (!config.chainAfterGuid.isNullOrBlank() ||
                !config.chainAfterRemarks.isNullOrBlank())
        val measure: suspend () -> Long = {
          RealPingExecutionLimiter.run(config.configType) {
            val url = SettingsManager.getDelayTestUrl()
            if (SettingsManager.isWarmDelayTest()) {
                // Warm: first request warms the path, only the second
                // is reported. Cold: a single request.
                val first = CoreNativeManager.measureOutboundDelay(
                    configResult.content, url
                )
                com.v2ray.ang.handler.VeloceLogic.warmResult(first) {
                    CoreNativeManager.measureOutboundDelay(configResult.content, url)
                }
            } else {
                CoreNativeManager.measureOutboundDelay(configResult.content, url)
            }
          }
        }
        return if (config.configType == EConfigType.WIREGUARD) {
            // WireGuard handshakes are UDP and easily dropped on
            // filtered links: a healthy config that connects must
            // also ping. Retry up to three times, chained ones
            // serialized, and report the real measured delay even
            // when it is several seconds.
            val attempts: suspend () -> Long = {
                var result = measure()
                var tries = 1
                while (result <= 0 && tries < 5) {
                    result = measure()
                    tries++
                }
                result
            }
            if (chainedWireGuard) {
                RealPingExecutionLimiter.runChainedWireGuard { attempts() }
            } else {
                attempts()
            }
        } else {
            // One retry for every protocol: a single dropped
            // handshake on a filtered link must not mark a
            // healthy config dead.
            val first = measure()
            if (first > 0) first else measure()
        }
    }

    private fun startTcping(guid: String): Long {
        val retFailure = -1L

        val config = MmkvManager.decodeServerConfig(guid) ?: return retFailure
        if (!config.configType.isComplexType()
            && config.configType != EConfigType.HYSTERIA2
            && config.configType != EConfigType.WIREGUARD
            && config.alpn?.split(',')?.all { it.trim().startsWith("h3") } != true
            && config.server.isNotNullEmpty()
            && config.serverPort?.toIntOrNull() != null
        ) {
            val url = config.server.orEmpty()
            val port = config.serverPort.orEmpty().toInt()
            val first = SpeedtestManager.socketConnectTime(
                url, port, TCP_CONNECT_TIMEOUT_MS, openSockets
            )
            if (!SettingsManager.isWarmDelayTest()) return first
            return com.v2ray.ang.handler.VeloceLogic.warmResult(first) {
                SpeedtestManager.socketConnectTime(
                    url, port, TCP_CONNECT_TIMEOUT_MS, openSockets
                )
            }
        }

        return retFailure
    }
}
