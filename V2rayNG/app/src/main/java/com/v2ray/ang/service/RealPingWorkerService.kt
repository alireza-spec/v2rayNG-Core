package com.v2ray.ang.service

import android.content.Context
import com.v2ray.ang.core.CoreConfigManager
import com.v2ray.ang.core.CoreNativeManager
import com.v2ray.ang.dto.RealPingEvent
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.extension.isNotNullEmpty
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.SpeedtestManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * A mutex whose holder can be abandoned: a native probe stuck past
 * [ABANDON_AFTER_MS] (well beyond the per-config cap, so its batch
 * already gave up on it) must not block every later batch forever.
 * Waiters that time out swap in a fresh mutex and proceed; the stuck
 * holder eventually unlocks the old, orphaned mutex harmlessly.
 */
internal class AbandoningMutex {
    private val current = AtomicReference(Mutex())

    @Volatile
    private var acquiredAtMs = 0L

    suspend fun <T> withLock(block: suspend () -> T): T {
        while (true) {
            val mutex = current.get()
            val acquired = withTimeoutOrNull(WAIT_SLICE_MS) {
                mutex.lock()
                true
            } ?: false
            if (acquired) {
                acquiredAtMs = System.currentTimeMillis()
                try {
                    return block()
                } finally {
                    mutex.unlock()
                }
            }
            // Still waiting: only abandon a holder that has held the
            // lock far past any legitimate probe. A live holder
            // (serialized chained-WG retries included) finishes well
            // inside the per-config cap.
            if (System.currentTimeMillis() - acquiredAtMs > ABANDON_AFTER_MS) {
                current.compareAndSet(mutex, Mutex())
            }
        }
    }

    private companion object {
        const val WAIT_SLICE_MS = 5_000L
        const val ABANDON_AFTER_MS = 60_000L
    }
}

internal object RealPingExecutionLimiter {
    private val customConfigMutex = AbandoningMutex()
    private val chainedWireGuardMutex = AbandoningMutex()

    suspend fun <T> run(configType: EConfigType, block: suspend () -> T): T {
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
    private val concurrency = SettingsManager.getRealPingConcurrency().coerceAtLeast(1)
    private val dispatcher = Executors.newFixedThreadPool(concurrency).asCoroutineDispatcher()
    private val scope = CoroutineScope(job + dispatcher + CoroutineName("RealPingBatchWorker"))

    // Detached elastic pool for the blocking probes themselves. A probe stuck
    // in DNS/native code ignores cancellation, so it must not be a child of
    // the batch job: the batch abandons it at the timeout and still finishes.
    private val probeJob = SupervisorJob()
    private val probeScope = CoroutineScope(probeJob + Dispatchers.IO)

    // The real concurrency bound. The batch dispatcher alone did not
    // bound native probes: a timed-out probe keeps running detached
    // while its batch slot moves on, so stuck probes accumulated far
    // past the configured concurrency (up to every config at once).
    // The permit is held by the probe itself until it truly returns,
    // abandoned or not.
    private val probeSemaphore = Semaphore(concurrency)

    private val openSockets: MutableSet<java.net.Socket> =
        java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())
    private val runningCount = AtomicInteger(0)
    private val totalCount = AtomicInteger(0)

    fun start() {
        val capMs = if (onlyTcp) TCPING_TIMEOUT_MS
        else SettingsManager.getRealDelayTestTimeoutMs()
        // Queueing for a permit is not probe time: a config in a later
        // wave must not burn its cap waiting. The queue wait itself is
        // bounded by the whole batch's waves so permits leaked to
        // stuck native probes cannot hang the batch forever.
        val waves = (guids.size + concurrency - 1) / concurrency
        val queueWaitMs = waves.coerceAtLeast(1) * capMs + capMs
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
                    val started = CompletableDeferred<Unit>()
                    val probe = probeScope.async {
                        probeSemaphore.withPermit {
                            started.complete(Unit)
                            // Core env init on the probe thread, never on
                            // a service main thread (FGS 5s deadline).
                            // Synchronized + idempotent in CoreNativeManager.
                            if (!onlyTcp) {
                                runCatching { CoreNativeManager.initCoreEnv(context) }
                            }
                            if (onlyTcp) startTcping(guid) else startRealPing(guid)
                        }
                    }
                    val probeStarted = withTimeoutOrNull(queueWaitMs) {
                        started.await()
                        true
                    } ?: false
                    val result: Long? = if (!probeStarted) {
                        probe.cancel()
                        -1L
                    } else {
                        withTimeoutOrNull(capMs) { probe.await() } ?: run {
                            probe.cancel()
                            -1L
                        }
                    }
                    // Null = skipped (TCP-only batch, non-TCP config):
                    // no result is emitted, so its stored ping and
                    // health record stay exactly as they were.
                    if (result != null && scope.isActive) {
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
        /** Default per-config cap; user setting may change it. */
        const val REAL_PING_TIMEOUT_MS = 45_000L

        /** ALPN lists arrive as "h3", "H3,h2", "h2, h3-29", ...:
         *  any h3 token, any case, any position means QUIC/UDP. */
        internal fun hasH3Alpn(alpn: String?): Boolean =
            alpn.orEmpty().split(',').any {
                it.trim().lowercase().startsWith("h3")
            }

        /**
         * True when a plain direct TCP connect to server:port says
         * anything about this config. UDP types (WireGuard, MASQUE,
         * Hysteria), QUIC/KCP transports, h3 ALPN, complex profiles
         * and chained configs (the exit is dialed through the hop,
         * never directly) are not TCP-probeable: a failed direct
         * connect must never mark them dead.
         */
        fun isTcpProbeable(config: ProfileItem): Boolean {
            if (config.configType.isComplexType()) return false
            if (config.configType == EConfigType.HYSTERIA2 ||
                config.configType == EConfigType.HYSTERIA ||
                config.configType == EConfigType.WIREGUARD ||
                config.configType == EConfigType.MASQUE
            ) return false
            if (!config.chainAfterGuid.isNullOrBlank() ||
                (!config.chainAfterRemarks.isNullOrBlank() &&
                    config.chainAfterRemarks !=
                    com.v2ray.ang.core.SilcoChain.ALONE_MARKER)
            ) return false
            if (hasH3Alpn(config.alpn)) return false
            val network = config.network.orEmpty().trim().lowercase()
            if (network == "kcp" || network == "quic") return false
            return config.server.isNotNullEmpty() &&
                config.serverPort?.toIntOrNull() != null
        }
    }

    private suspend fun startRealPing(guid: String): Long {
        val retFailure = -1L

        val config = MmkvManager.decodeServerConfig(guid) ?: return retFailure
        // Direct TCP pre-check only where it is meaningful (see
        // isTcpProbeable): a chained config's exit is reached through
        // its hop, so a direct connect failing says nothing and used
        // to kill healthy chains before the real test ran.
        if (isTcpProbeable(config)) {
            val url = config.server.orEmpty()
            val port = config.serverPort.orEmpty().toInt()
            val tcpTime = SpeedtestManager.socketConnectTime(url, port, TCP_CONNECT_TIMEOUT_MS, openSockets)
            if (tcpTime <= -1L) {
                return retFailure
            }
        }

        val configResult = CoreConfigManager.getV2rayConfig4Speedtest(context, guid)
        if (!configResult.status) {
            return retFailure
        }
        val chainedWireGuard = config.configType == EConfigType.WIREGUARD &&
            (!config.chainAfterGuid.isNullOrBlank() ||
                (!config.chainAfterRemarks.isNullOrBlank() &&
                    config.chainAfterRemarks !=
                    com.v2ray.ang.core.SilcoChain.ALONE_MARKER))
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
            // also ping, even near/above 5000ms. Direct WireGuard
            // stays light (2 tries total: Octohide direct list was
            // heavy/slow on the phone); chained WireGuard gets 5
            // tries, serialized, so a healthy chain shows its real
            // ping instead of -1.
            val maxTries = if (chainedWireGuard) 5 else 2
            val attempts: suspend () -> Long = {
                var result = measure()
                var tries = 1
                while (result <= 0 && tries < maxTries) {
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
            // Fast failure (EOF/reset in <4s, TCP pre-check already
            // passed) is often transient on filtered links: one
            // retry, so a healthy config does not flip green->-1
            // (Germany TLS EOF, phone 2026-12-31 14:37). Slow
            // timeouts are not retried, keeping the batch light.
            val startedAt = System.currentTimeMillis()
            val first = measure()
            if (first <= 0 &&
                System.currentTimeMillis() - startedAt < 4_000L
            ) measure() else first
        }
    }

    /** TCP-only probe; null = skipped, ping untouched. */
    private fun startTcping(guid: String): Long? {
        val config = MmkvManager.decodeServerConfig(guid) ?: return -1L
        if (!isTcpProbeable(config)) return null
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
}
