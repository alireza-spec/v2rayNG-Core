package com.v2ray.ang.handler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.RealPingResult
import com.v2ray.ang.dto.TestServiceMessage
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.serializable
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.util.LogUtil
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Auto real-delay test after adding: a new subscription or new
 * configs are tested immediately, but ONLY the really-new configs
 * of that one group. Existing configs keep their ping until the
 * user runs a manual test; other groups are never touched.
 *
 * Batches run one at a time through CoreTestService (the same real
 * delay engine as the manual test), deduplicated by GUID, and a
 * manual cancel drops the queue too. Results land in the stored
 * ping of each tested GUID. Sorting follows the Auto sort setting:
 * a finished auto batch sorts its group only when it is on, and
 * when no auto batch is queued at all (auto test off, nothing
 * really new, pings preserved) the group still sorts by its
 * preserved delays when Auto sort is on.
 */
object AutoRealDelay {

    enum class Kind { SUBSCRIPTION, CONFIGS }

    data class Batch(val groupId: String, val guids: List<String>, val kind: Kind)

    /** Both switches default ON; off really means no auto test. */
    fun shouldAutoTest(
        kind: Kind,
        subscriptionEnabled: Boolean,
        configsEnabled: Boolean
    ): Boolean = when (kind) {
        Kind.SUBSCRIPTION -> subscriptionEnabled
        Kind.CONFIGS -> configsEnabled
    }

    fun subscriptionEnabled(): Boolean = runCatching {
        MmkvManager.decodeSettingsBool(
            AppConfig.PREF_AUTO_REAL_DELAY_AFTER_SUBSCRIPTION,
            AppConfig.DEFAULT_AUTO_REAL_DELAY_AFTER_SUBSCRIPTION
        )
    }.getOrDefault(AppConfig.DEFAULT_AUTO_REAL_DELAY_AFTER_SUBSCRIPTION)

    fun configsEnabled(): Boolean = runCatching {
        MmkvManager.decodeSettingsBool(
            AppConfig.PREF_AUTO_REAL_DELAY_AFTER_CONFIGS,
            AppConfig.DEFAULT_AUTO_REAL_DELAY_AFTER_CONFIGS
        )
    }.getOrDefault(AppConfig.DEFAULT_AUTO_REAL_DELAY_AFTER_CONFIGS)

    fun autoSortEnabled(): Boolean = runCatching {
        MmkvManager.decodeSettingsBool(
            AppConfig.PREF_AUTO_SORT_AFTER_TEST,
            AppConfig.DEFAULT_AUTO_SORT_AFTER_TEST
        )
    }.getOrDefault(AppConfig.DEFAULT_AUTO_SORT_AFTER_TEST)

    /** Sort decision: a finished auto batch sorts only when Auto
     *  sort is on; with no batch queued the preserved-delay sort
     *  runs under the same switch. */
    internal fun shouldSortAfterAutoFinish(autoSortEnabled: Boolean): Boolean =
        autoSortEnabled

    internal fun shouldSortWithoutAutoBatch(
        autoBatchQueuedForGroup: Boolean,
        autoSortEnabled: Boolean
    ): Boolean = !autoBatchQueuedForGroup && autoSortEnabled

    /**
     * Stall budget for one auto batch: the watchdog is progress-
     * based (every result reschedules it), so a slow-but-moving
     * batch — serialized chained WireGuard included — is never
     * cancelled for taking long in total. Only a batch with no
     * result for this long is treated as a dead test process. The
     * per-config probe cap (45s by default, user-configurable), so
     * cap + 30s of silence is conclusive.
     */
    internal fun watchdogStallMs(timeoutMs: Long): Long = timeoutMs + 30_000L

    internal fun watchdogMs(count: Int, concurrency: Int): Long {
        if (count <= 0) return 0L
        val parallel = concurrency.coerceAtLeast(1)
        val waves = (count + parallel - 1) / parallel
        return waves * 15_000L + 20_000L
    }

    /**
     * A config the auto test may run: never a system profile, never
     * a group/complex profile, and never plain VLESS-no-TLS to a
     * public address (the core refuses it with a red error; it is
     * skipped silently instead of faking a result).
     */
    fun isTestable(profile: ProfileItem): Boolean {
        if (profile.systemProfile == true) return false
        if (profile.remarks in MmkvManager.SYSTEM_REMARKS) return false
        if (profile.configType == EConfigType.POLICYGROUP ||
            profile.configType == EConfigType.PROXYCHAIN ||
            profile.configType == EConfigType.CUSTOM_OUTBOUND
        ) return false
        return isConnectable(profile)
    }

    /** Same plain-VLESS rule as the connect paths. */
    internal fun isConnectable(p: ProfileItem): Boolean {
        if (p.configType != EConfigType.VLESS) return true
        val security = p.security.orEmpty().trim().lowercase()
        if (security == "tls" || security == "reality") return true
        val encryption = p.method.orEmpty().trim().lowercase()
        if (encryption.isNotEmpty() && encryption != "none") return true
        val host = p.server.orEmpty().trim().trim('[', ']')
        if (host.isEmpty()) return false
        if (!host.all { it.isDigit() || it == '.' } && !host.contains(":")) return true
        val parts = host.split(".").map { it.toIntOrNull() }
        if (parts.size == 4 && parts.all { it != null && it in 0..255 }) {
            val a = parts[0]!!
            val b = parts[1]!!
            return a == 10 || a == 127 || (a == 172 && b in 16..31) ||
                (a == 192 && b == 168) || (a == 169 && b == 254) || a == 0
        }
        val lower = host.lowercase()
        return lower == "::1" || lower.startsWith("fe80:") ||
            lower.startsWith("fc") || lower.startsWith("fd")
    }

    /**
     * Really-new GUIDs of one incoming batch: identity not present
     * in the group before the add, and no ping inherited by identity
     * from anywhere ([preservedGuids]). Duplicates inside the batch
     * itself test once. Existing configs are never selected, so
     * their stored ping cannot be reset or replaced by an auto test.
     */
    fun selectNewGuids(
        incoming: Map<String, ProfileItem>,
        existingProfiles: Collection<ProfileItem?>,
        preservedGuids: Set<String>
    ): List<String> {
        val existingIdentities = existingProfiles.filterNotNull()
            .mapTo(HashSet()) { it.duplicateIdentity() }
        val seenIdentities = HashSet<ProfileItem>()
        return incoming.entries.mapNotNull { (guid, profile) ->
            if (guid in preservedGuids) return@mapNotNull null
            if (!isTestable(profile)) return@mapNotNull null
            val identity = profile.duplicateIdentity()
            if (identity in existingIdentities) return@mapNotNull null
            if (!seenIdentities.add(identity)) return@mapNotNull null
            guid
        }
    }

    /** GUIDs of [batch] not already queued or running. */
    internal fun dedupeBatch(
        batch: Batch,
        queuedGuids: Set<String>,
        runningGuids: Set<String>
    ): Batch = batch.copy(
        guids = batch.guids.distinct()
            .filter { it !in queuedGuids && it !in runningGuids }
    )

    // ── Queue ────────────────────────────────────────────────────────

    private const val REQUEST_PREFIX = "auto-real-delay-"

    fun isAutoRequestId(requestId: String): Boolean =
        requestId.startsWith(REQUEST_PREFIX)

    @Volatile private var appContext: Context? = null

    /** Fired on the persist thread right after a group sort lands
     *  (auto-batch finish or preserved-delay sort), so the UI can
     *  reload that group and jump to its top. */
    @Volatile var onGroupSorted: ((String) -> Unit)? = null

    /** Fired the moment an auto batch actually starts testing. */
    @Volatile var onBatchStarted: ((String) -> Unit)? = null
    private val lock = Any()
    private val queue = ArrayDeque<Batch>()
    private var running: Batch? = null
    private var runningRequestId: String? = null
    private val runningResults = mutableMapOf<String, Long>()
    private var receiverRegistered = false
    // Result persistence + group sort run here, never on the main
    // thread in onReceive: sorting a large group under the queue lock
    // was an ANR path and blocked enqueue/cancel behind it. One
    // thread keeps result writes ordered before the finish sort.
    private val persistExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "auto-real-delay-persist").apply { isDaemon = true }
    }
    // One shared watchdog timer instead of a sleeping thread per
    // batch (a 1,000-config batch parked a thread for ~85 minutes).
    private val watchdogExecutor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "auto-real-delay-watchdog").apply { isDaemon = true }
    }
    private var watchdogFuture: ScheduledFuture<*>? = null
    // Batch cancelled via cancelAll whose service-side worker may
    // still be stopping: hold the next start briefly so two workers
    // never test at once; its finish/cancel broadcast releases early.
    private var cancelledRequestId: String? = null
    private var cancelledUntilMs = 0L

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /**
     * Queues one isolated batch; returns true when a batch was
     * queued. When nothing is queued (switch off, empty batch, no
     * context) the group still sorts by its preserved delays if
     * Auto sort is on. Never blocks the caller or the UI.
     */
    fun enqueue(batch: Batch): Boolean {
        if (batch.guids.isEmpty()) {
            sortGroupIfNoAutoBatch(batch.groupId)
            return false
        }
        if (!shouldAutoTest(batch.kind, subscriptionEnabled(), configsEnabled())) {
            LogUtil.i(
                AppConfig.TAG,
                "AutoRealDelay: ${batch.kind} auto test off, skipping ${batch.guids.size}"
            )
            sortGroupIfNoAutoBatch(batch.groupId)
            return false
        }
        val ctx = appContext ?: run {
            sortGroupIfNoAutoBatch(batch.groupId)
            return false
        }
        synchronized(lock) {
            val queuedGuids = queue.flatMapTo(HashSet()) { it.guids }
            val deduped = dedupeBatch(
                batch, queuedGuids, running?.guids?.toSet().orEmpty()
            )
            // Every GUID already queued/running: that batch's finish
            // sort (gated by Auto sort) covers this group.
            if (deduped.guids.isEmpty()) return false
            queue.addLast(deduped)
            LogUtil.i(
                AppConfig.TAG,
                "AutoRealDelay: queued ${deduped.guids.size} new ${batch.kind} " +
                    "configs in group ${batch.groupId.ifEmpty { "default" }}"
            )
            ensureReceiverLocked(ctx)
            startNextLocked(ctx)
            return true
        }
    }

    /**
     * No auto batch queued for [groupId] (auto test off, or nothing
     * really new to test): sort the group by its preserved delays
     * when Auto sort is on, so a refresh/import that only preserved
     * pings still lands best-first. Runs on the persist thread,
     * after any queued result writes; a queued/running batch for
     * the group skips this (its finish sort decides).
     */
    fun sortGroupIfNoAutoBatch(groupId: String) {
        if (!autoSortEnabled()) return
        synchronized(lock) {
            val queuedForGroup = running?.groupId == groupId ||
                queue.any { it.groupId == groupId }
            if (!shouldSortWithoutAutoBatch(queuedForGroup, autoSortEnabled = true)) {
                return
            }
        }
        persistExecutor.execute {
            runCatching {
                synchronized(lock) {
                    val queuedForGroup = running?.groupId == groupId ||
                        queue.any { it.groupId == groupId }
                    if (!shouldSortWithoutAutoBatch(queuedForGroup, autoSortEnabled())) {
                        return@execute
                    }
                }
                sortGroup(groupId, emptyMap())
                onGroupSorted?.invoke(groupId)
            }.onFailure {
                LogUtil.e(AppConfig.TAG, "AutoRealDelay: preserved-delay sort failed", it)
            }
        }
    }

    private fun sortGroup(groupId: String, delayOverrides: Map<String, Long>) {
        if (FavouritesManager.isFavouritesGroup(groupId)) {
            FavouritesManager.sortByTestResults()
        } else {
            AngConfigManager.sortByTestResultsForSub(groupId, delayOverrides)
        }
    }

    /** Manual cancel: the running auto batch and the queue go too. */
    fun cancelAll() {
        synchronized(lock) {
            queue.clear()
            val cancelledId = runningRequestId
            running = null
            runningRequestId = null
            runningResults.clear()
            watchdogFuture?.cancel(false)
            watchdogFuture = null
            if (cancelledId != null) {
                cancelledRequestId = cancelledId
                cancelledUntilMs = System.currentTimeMillis() + 5_000L
                val ctx = appContext
                watchdogExecutor.schedule({
                    synchronized(lock) {
                        if (cancelledRequestId == cancelledId) {
                            cancelledRequestId = null
                            if (ctx != null) startNextLocked(ctx)
                        }
                    }
                }, 5_000L, TimeUnit.MILLISECONDS)
            }
        }
    }

    private fun ensureReceiverLocked(ctx: Context) {
        if (receiverRegistered) return
        receiverRegistered = true
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val requestId =
                    intent?.getStringExtra(MessageHelper.EXTRA_REQUEST_ID).orEmpty()
                if (!requestId.startsWith(REQUEST_PREFIX)) return
                val what = intent?.getIntExtra("key", -1) ?: -1
                synchronized(lock) {
                    if (requestId == cancelledRequestId &&
                        (what == AppConfig.MSG_MEASURE_CONFIG_FINISH ||
                            what == AppConfig.MSG_MEASURE_CONFIG_CANCEL)
                    ) {
                        cancelledRequestId = null
                        startNextLocked(ctx)
                        return
                    }
                    if (requestId != runningRequestId) return
                    if (what == AppConfig.MSG_MEASURE_CONFIG_SUCCESS) {
                        // Track + persist in THIS (main) process: the
                        // test service runs in :tasks and its MMKV
                        // writes are not reliably visible here, which
                        // left the list unsorted on the phone (dead
                        // -1ms stayed on top after auto ping).
                        val result = intent?.serializable<RealPingResult>("content")
                        if (result != null) {
                            // Progress: push the stall watchdog out.
                            scheduleWatchdogLocked(ctx, requestId)
                            runningResults[result.guid] = result.delayMillis
                            // MMKV write off the main thread (see
                            // persistExecutor); the in-memory map
                            // above is what the finish sort reads.
                            persistExecutor.execute {
                                runCatching {
                                    MmkvManager.encodeServerTestDelayMillis(
                                        result.guid, result.delayMillis
                                    )
                                }
                            }
                        }
                        return
                    }
                    if (what != AppConfig.MSG_MEASURE_CONFIG_FINISH &&
                        what != AppConfig.MSG_MEASURE_CONFIG_CANCEL
                    ) return
                    val finished = running
                    val results = runningResults.toMap()
                    running = null
                    runningRequestId = null
                    runningResults.clear()
                    watchdogFuture?.cancel(false)
                    watchdogFuture = null
                    if (what == AppConfig.MSG_MEASURE_CONFIG_FINISH &&
                        finished != null &&
                        shouldSortAfterAutoFinish(autoSortEnabled())
                    ) {
                        // Sort the added batch's group, best real
                        // ping first, dead/no-response last -- on
                        // the persist thread, not main under lock.
                        // Queued after every result write above.
                        // Gated by the Auto sort setting: off means
                        // the finish never reorders the group.
                        persistExecutor.execute {
                            runCatching {
                                sortGroup(finished.groupId, results)
                                onGroupSorted?.invoke(finished.groupId)
                            }.onFailure {
                                LogUtil.e(AppConfig.TAG, "AutoRealDelay: sort failed", it)
                            }
                        }
                    }
                    if (what == AppConfig.MSG_MEASURE_CONFIG_CANCEL) {
                        // Cancelled (manual cancel stops the service):
                        // drop the queue instead of restarting tests
                        // the user just stopped.
                        queue.clear()
                        return
                    }
                    startNextLocked(ctx)
                }
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                ctx, receiver,
                IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }.onFailure {
            receiverRegistered = false
            LogUtil.e(AppConfig.TAG, "AutoRealDelay: receiver failed", it)
        }
    }

    /**
     * (Re)arm the progress watchdog for [requestId]. On a stall the
     * test service is cancelled first and the next batch held until
     * its cancel broadcast (or a 5s grace) — starting the next batch
     * beside a still-running worker made two workers test at once.
     */
    private fun scheduleWatchdogLocked(ctx: Context, requestId: String) {
        watchdogFuture?.cancel(false)
        watchdogFuture = watchdogExecutor.schedule({
            synchronized(lock) {
                if (runningRequestId != requestId) return@synchronized
                LogUtil.w(
                    AppConfig.TAG,
                    "AutoRealDelay: watchdog stall, cancelling test service"
                )
                running = null
                runningRequestId = null
                runningResults.clear()
                watchdogFuture = null
                cancelledRequestId = requestId
                cancelledUntilMs = System.currentTimeMillis() + 5_000L
                runCatching {
                    MessageHelper.sendMsg2TestService(
                        ctx,
                        TestServiceMessage(
                            key = AppConfig.MSG_MEASURE_CONFIG_CANCEL
                        ),
                        requestId
                    )
                }.onFailure {
                    LogUtil.e(
                        AppConfig.TAG,
                        "AutoRealDelay: watchdog cancel failed", it
                    )
                }
                watchdogExecutor.schedule({
                    synchronized(lock) {
                        if (cancelledRequestId == requestId) {
                            cancelledRequestId = null
                            startNextLocked(ctx)
                        }
                    }
                }, 5_000L, TimeUnit.MILLISECONDS)
            }
        }, watchdogStallMs(SettingsManager.getRealDelayTestTimeoutMs()),
            TimeUnit.MILLISECONDS)
    }

    private fun startNextLocked(ctx: Context) {
        if (running != null) return
        // A just-cancelled worker may still be stopping in the test
        // service; its broadcast (or the 5s timer) releases this.
        if (cancelledRequestId != null &&
            System.currentTimeMillis() < cancelledUntilMs
        ) return
        cancelledRequestId = null
        val next = queue.removeFirstOrNull() ?: return
        running = next
        runningResults.clear()
        onBatchStarted?.invoke(next.groupId)
        val requestId = REQUEST_PREFIX + UUID.randomUUID()
        runningRequestId = requestId
        LogUtil.i(
            AppConfig.TAG,
            "AutoRealDelay: testing ${next.guids.size} new configs " +
                "in group ${next.groupId.ifEmpty { "default" }}"
        )
        // Starting the test service can throw (background-start
        // limits); that must not crash the save/import that queued
        // this batch, nor leave `running` stuck until the watchdog.
        val sent = runCatching {
            MessageHelper.sendMsg2TestService(
                ctx,
                TestServiceMessage(
                    key = AppConfig.MSG_MEASURE_CONFIG_START,
                    subscriptionId = next.groupId,
                    serverGuids = next.guids,
                    // After-add test is ALWAYS real delay (core
                    // traffic), never TCPing.
                    onlyTcp = false,
                    autoTest = true
                ),
                requestId
            )
        }.onFailure {
            LogUtil.e(AppConfig.TAG, "AutoRealDelay: test service start failed", it)
        }.isSuccess
        if (!sent) {
            running = null
            runningRequestId = null
            runningResults.clear()
            startNextLocked(ctx)
            return
        }
        scheduleWatchdogLocked(ctx, requestId)
    }
}
