package com.v2ray.ang.vm

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import androidx.core.content.ContextCompat
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.SilcoConnect
import com.v2ray.ang.dto.ConnectionTestResult
import com.v2ray.ang.dto.GroupMapItem
import com.v2ray.ang.dto.LocateTarget
import com.v2ray.ang.dto.RealPingResult
import com.v2ray.ang.dto.TestServiceMessage
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.ServerAffiliationInfo
import com.v2ray.ang.dto.entities.ServersCache
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.extension.delay
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.extension.matchesPattern
import com.v2ray.ang.extension.serializable
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.AutoRealDelay
import com.v2ray.ang.handler.DataChangeBus
import com.v2ray.ang.handler.FavouritesManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.PinnedManager
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.SubscriptionUpdater
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.ui.mobile.main.MainServiceEvent
import com.v2ray.ang.ui.mobile.main.MainStatus
import com.v2ray.ang.ui.mobile.main.MainTestRequests
import com.v2ray.ang.ui.mobile.main.MainUiState
import com.v2ray.ang.ui.mobile.main.component.ServerGroupUiState
import com.v2ray.ang.ui.mobile.main.component.ServerRowUiModel
import com.v2ray.ang.ui.mobile.main.component.buildServerRowUiModel
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.PatternSyntaxException

internal fun locateProfileGroupId(subscriptionId: String, groups: List<GroupMapItem>): String? {
    // A blank ID in an imported profile means Default; a blank UI group ID means All.
    val groupId = subscriptionId.ifEmpty { AppConfig.DEFAULT_SUBSCRIPTION_ID }
    return groupId.takeIf { id -> groups.any { it.id == id } }
}

private fun applyTestDelayResults(
    servers: List<ServersCache>,
    updates: Map<String, Long>,
): List<ServersCache> = servers.map { server ->
    val delayMillis = updates[server.guid]
    if (delayMillis == null || delayMillis == server.testDelayMillis) {
        server
    } else {
        server.copy(testDelayMillis = delayMillis)
    }
}

/**
 * Upper bound for a bulk test before the UI gives up waiting. The test
 * service runs in another process; if it crashes or is killed, no
 * FINISH/CANCEL ever arrives and "Testing" used to stick forever.
 * Mirrors RealPingWorkerService's per-config caps (TCP 4s, real =
 * the configured real-delay timeout, 45s by default).
 */
internal fun bulkTestWatchdogMs(
    count: Int,
    onlyTcp: Boolean,
    concurrency: Int,
    realTimeoutMs: Long = 45_000L
): Long {
    if (count <= 0) return 0L
    val parallel = (if (onlyTcp) concurrency * 2 else concurrency).coerceAtLeast(1)
    val waves = (count + parallel - 1) / parallel
    val perConfigMs = if (onlyTcp) 4_000L else realTimeoutMs.coerceAtLeast(1_000L)
    return waves * perConfigMs + 20_000L
}

/**
 * Progress-stall budget for a bulk test: the watchdog fires only
 * when no result has arrived for this long, never on total batch
 * time. A slow-but-moving batch (45s per-config cap, serialized
 * chained WireGuard) used to be cancelled mid-flight by the total-
 * time formula above; silence past the cap is the dead-service
 * signal. TCP probes cap at 7s; real probes at the configured
 * timeout (45s default), so stall = timeout + 30s grace.
 */
internal fun bulkTestStallMs(onlyTcp: Boolean, realTimeoutMs: Long = 45_000L): Long =
    if (onlyTcp) 20_000L else realTimeoutMs.coerceAtLeast(1_000L) + 30_000L

private fun applyTestDelayResultsToRows(
    rows: List<ServerRowUiModel>,
    updates: Map<String, Long>,
): List<ServerRowUiModel> {
    // Health is precomputed in the row model; a fresh ping result is
    // when its record may have changed, so refresh it for updated
    // rows only (the row used to re-read it in composition).
    val healthEnabled = com.v2ray.ang.handler.ConfigHealthManager.enabled()
    return rows.map { row ->
        val delayMillis = updates[row.guid]
        if (delayMillis == null || delayMillis == row.testDelayMillis) {
            row
        } else {
            row.copy(
                testDelayMillis = delayMillis,
                health = if (healthEnabled && !row.isSystem) {
                    com.v2ray.ang.handler.ConfigHealthManager.recordFor(row.profile)
                } else {
                    null
                },
            )
        }
    }
}

/** Pure selection for the overflow delete-subscription options.
 *  Default and the virtual Favourites group are never deleted. */
internal object SubscriptionDeletion {
    fun currentTarget(currentGroupId: String, existingIds: List<String>): String? =
        currentGroupId.takeIf {
            it.isNotEmpty() && it != AppConfig.DEFAULT_SUBSCRIPTION_ID &&
                !FavouritesManager.isFavouritesGroup(it) && it in existingIds
        }
    fun allTargets(existingIds: List<String>): List<String> =
        existingIds.filter {
            it.isNotEmpty() && it != AppConfig.DEFAULT_SUBSCRIPTION_ID &&
                !FavouritesManager.isFavouritesGroup(it)
        }.distinct()
}

/** Pure decision for "Export Subscription to clipboard": only the
 *  exact tab at tap time, only a real subscription with a link.
 *  Default, Emergency and the virtual Favourites group are never
 *  copied; a real/local group without a link warns instead. */
internal object SubscriptionExport {
    sealed interface Decision {
        data class Copy(val link: String) : Decision
        data object NoLink : Decision
        data object Blocked : Decision
    }

    fun decide(groupId: String, item: SubscriptionItem?): Decision {
        if (groupId.isEmpty() ||
            groupId == AppConfig.DEFAULT_SUBSCRIPTION_ID ||
            FavouritesManager.isFavouritesGroup(groupId) ||
            MmkvManager.isEmergencySubscription(item)
        ) return Decision.Blocked
        val link = item?.takeUnless { it.isLocal }?.url?.trim().orEmpty()
        return if (link.isEmpty()) Decision.NoLink else Decision.Copy(link)
    }
}

class MainViewModel(
    application: Application,
    private val savedStateHandle: SavedStateHandle
) : BaseViewModel(application) {

    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default
    private val preloadDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)

    // Probe results are finite and must remain lossless until the ViewModel coalesces them.
    private val mainServiceEventChannel = Channel<MainServiceEvent>(Channel.UNLIMITED)

    private val serviceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val safeIntent = intent ?: return
            val requestId = safeIntent.getStringExtra(MessageHelper.EXTRA_REQUEST_ID).orEmpty()
            val event = when (safeIntent.getIntExtra("key", 0)) {
                AppConfig.MSG_STATE_RUNNING -> MainServiceEvent.StateRunning
                AppConfig.MSG_STATE_NOT_RUNNING -> MainServiceEvent.StateNotRunning
                AppConfig.MSG_STATE_START_SUCCESS -> MainServiceEvent.StateStartSuccess
                AppConfig.MSG_STATE_START_FAILURE -> MainServiceEvent.StateStartFailure(
                    safeIntent.getStringExtra("content")
                )

                AppConfig.MSG_STATE_STOP_SUCCESS -> MainServiceEvent.StateStopSuccess
                AppConfig.MSG_MEASURE_DELAY_RESULT -> safeIntent
                    .serializable<ConnectionTestResult>("content")
                    ?.let { MainServiceEvent.MeasureDelayResult(it, requestId) }

                AppConfig.MSG_MEASURE_DELAY_CANCEL -> MainServiceEvent.MeasureDelayCancelled(requestId)

                AppConfig.MSG_MEASURE_CONFIG_SUCCESS -> safeIntent
                    .serializable<RealPingResult>("content")
                    ?.let { MainServiceEvent.MeasureConfigSuccess(it, requestId) }

                AppConfig.MSG_MEASURE_CONFIG_NOTIFY -> MainServiceEvent.MeasureConfigNotify(
                    safeIntent.getStringExtra("content").orEmpty(), requestId
                )

                AppConfig.MSG_MEASURE_CONFIG_FINISH -> MainServiceEvent.MeasureConfigFinish(
                    requestId
                )

                AppConfig.MSG_MEASURE_CONFIG_CANCEL -> MainServiceEvent.MeasureConfigCancelled(requestId)

                AppConfig.MSG_SUB_UPDATE_FINISH -> MainServiceEvent.SubUpdateFinish

                else -> null
            }
            event?.let { mainServiceEventChannel.trySend(it) }
        }
    }

    private fun registerServiceReceiver() {
        runCatching {
            ContextCompat.registerReceiver(
                app,
                serviceReceiver,
                IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY),
                Utils.receiverFlags()
            )
            MessageHelper.sendMsg2Service(app, AppConfig.MSG_REGISTER_CLIENT, "")
        }.onFailure {
            LogUtil.e(AppConfig.TAG, "Failed to register main service receiver", it)
        }
    }

    private fun unregisterServiceReceiver() {
        runCatching {
            MessageHelper.sendMsg2Service(app, AppConfig.MSG_UNREGISTER_CLIENT, "")
        }.onFailure {
            LogUtil.e(AppConfig.TAG, "Failed to unregister service client", it)
        }
        runCatching {
            app.unregisterReceiver(serviceReceiver)
        }.onFailure {
            LogUtil.e(AppConfig.TAG, "Failed to unregister main service receiver", it)
        }
        mainServiceEventChannel.close()
    }

    // ---------- UI state ----------
    private val _uiState = MutableStateFlow(
        MainUiState(
            selectedGroupId = getSelectedSubscriptionId(),
            selectedGuid = getSelectServer(),
            confirmRemove = getConfirmRemove(),
            doubleColumnDisplay = getDoubleColumnDisplay(),
            searchQuery = savedStateHandle[SEARCH_QUERY_KEY] ?: "",
            favouriteGuids = runCatching { FavouritesManager.set() }
                .getOrDefault(emptySet())
        )
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    // ---------- Keyword filtering ----------
    private var filterJob: Job? = null

    // ---------- Groups & cache ----------
    private val cacheMutex = Mutex()
    // Concurrent: cached reads (select-all, system check) happen on
    // the main thread while loads write from IO/Default.
    private val groupDataCache = ConcurrentHashMap<String, List<ServersCache>>()
    private val groupUiFlows = ConcurrentHashMap<String, MutableStateFlow<ServerGroupUiState>>()
    private val groupServerFlows = ConcurrentHashMap<String, StateFlow<List<ServersCache>>>()
    private val groupCountFlows = ConcurrentHashMap<String, StateFlow<Int>>()
    private val groupLoadMutexes = ConcurrentHashMap<String, Mutex>()
    private val serverOrderPersistenceJobs = mutableMapOf<String, Job>()

    private var emergencySyncJob: Job? = null
    private var proofToastJob: Job? = null
    private var lastAutoRetryAt = 0L
    private var lastAutoRetryGuid: String? = null

    // New-subscription tab switch: group IDs seen by the last setup, plus a
    // newly added group still waiting for a setup job to actually select it
    // (a cancelled setup must not consume the switch). Guarded by the lock
    // because setup jobs run on IO and can overlap while cancelling.
    private val newGroupLock = Any()
    private var knownGroupIds: Set<String>? = null
    private var pendingNewGroupId: String? = null
    private var setupGroupJob: Job? = null
    private var preloadJob: Job? = null
    private var selectedGroupLoadJob: Job? = null
    private var reloadJob: Job? = null
    private var testResultFlushJob: Job? = null
    // Per-request pending results: parallel subscription batches
    // must never drain each other's results into the wrong group.
    private val pendingTestResults =
        linkedMapOf<String, LinkedHashMap<String, Long>>()
    // Per-batch progress, keyed by request id: parallel batches
    // (several subscriptions tested one by one, or Test All
    // Subscriptions) aggregate for the status bar without ever
    // resetting or draining each other's counters.
    private val bulkProgressDoneById = mutableMapOf<String, Int>()
    // Per-batch last-progress time for the stall watchdog: one
    // batch moving must not keep a stalled batch alive, and one
    // batch starting must not reset another batch's watchdog.
    private val bulkLastProgressAtMs = mutableMapOf<String, Long>()
    // Groups whose scroll lock is owned by a manual batch / by an
    // auto batch, so finishing one kind never unlocks the other.
    private val manualScrollLockGroups = mutableSetOf<String>()
    private val autoScrollLockGroups = mutableSetOf<String>()

    private val testRequests = MainTestRequests()
    // Watchdog/launch job per batch, keyed by request id, so
    // superseding or cancelling one batch never cancels another.
    private val bulkTestJobs = mutableMapOf<String, Job>()

    private val initialPageReady = CompletableDeferred<Unit>()

    internal suspend fun awaitInitialProfilePage() = initialPageReady.await()

    // ---------- Service events ----------
    init {
        // After an auto sort lands on the tab the user is looking
        // at, jump to the very top so the best (green) pings are
        // what they see, not the reds mid-list.
        // Test-start scroll law (all subs incl. Emergency/Chain):
        // the moment an auto test starts (sub added/updated), pin
        // that group's list to its top until the test ends.
        AutoRealDelay.onBatchStarted = { groupId ->
            // Additive lock: an auto batch starting must not unlock
            // groups the user is testing manually in parallel.
            autoScrollLockGroups += groupId
            lockTestScrollToTop(groupId)
        }
        AutoRealDelay.onGroupSorted = { groupId ->
            if (groupId == _uiState.value.selectedGroupId) {
                scrollSortedGroupToTop(groupId)
            }
        }
        registerServiceReceiver()
        collectServiceEvents()
        collectDataChanges()
        setupGroupTab()
    }

    /**
     * Live refresh: any server/subscription write anywhere in the app
     * (Emergency sync, WARP/Psiphon profile, sub add/update/delete, config
     * add/delete, import) reloads group tabs and lists immediately, even
     * while another section is on top. Bursts are coalesced: a bulk import
     * emits per write, the reload runs once the writes go quiet.
     */
    private fun collectDataChanges() {
        // Writes after this point must reload even if they land before the
        // collector starts; the initial setupGroupTab covers earlier ones.
        val initialRevision = DataChangeBus.changes.value.revision
        viewModelScope.launch {
            DataChangeBus.changes
                .dropWhile { it.revision <= initialRevision }
                .collectLatest { change ->
                    if (change.reason == DataChangeBus.Reason.SELECTION) {
                        refreshSelectedGuid()
                        return@collectLatest
                    }
                    delay(DATA_CHANGE_DEBOUNCE_MS)
                    refreshSelectedGuid()
                    setupGroupTab(forceRefresh = true)
                }
        }
    }

    private fun collectServiceEvents() {
        viewModelScope.launch {
            mainServiceEventChannel.receiveAsFlow().collect { event ->
                handleServiceEvent(event)
            }
        }
    }

    private fun handleServiceEvent(event: MainServiceEvent) {
        when (event) {
            MainServiceEvent.StateRunning -> updateRunningState(true, clearTestingText = false)
            MainServiceEvent.StateNotRunning -> {
                proofToastJob?.cancel()
                updateRunningState(false, clearTestingText = false)
            }
            MainServiceEvent.StateStartSuccess -> {
                // Core started is NOT connected: WARP showed the green
                // success toast while still "Connecting" with no traffic.
                // Only toast after real traffic proof (lane connected
                // status, which itself is proof-gated, or a through-core
                // probe for Emergency/normal configs).
                updateRunningState(true)
                proofToastJob?.cancel()
                proofToastJob = viewModelScope.launch {
                    val lane = SilcoConnect.status.value
                    val proven = if (lane.connecting || lane.connected) {
                        val deadline = System.currentTimeMillis() + 180_000
                        var ok = lane.connected
                        while (!ok && System.currentTimeMillis() < deadline) {
                            delay(1_000)
                            val st = SilcoConnect.status.value
                            if (st.connected) ok = true
                            else if (!st.connecting) break
                        }
                        ok
                    } else {
                        var ping = SilcoConnect.awaitTrafficProof()
                        if (ping == null && SilcoConnect.autoRetryEnabled() &&
                            uiState.value.isRunning
                        ) {
                            // Auto-retry manual connect: restart the
                            // same config once (guarded per guid/time
                            // so the new proof cannot loop forever).
                            val guid = MmkvManager.getSelectServer()
                            val now = System.currentTimeMillis()
                            if (guid != null &&
                                !(guid == lastAutoRetryGuid &&
                                    now - lastAutoRetryAt < 120_000L)
                            ) {
                                lastAutoRetryGuid = guid
                                lastAutoRetryAt = now
                                com.v2ray.ang.core.LauncherManager
                                    .restartService(getApplication())
                                delay(3_000)
                                ping = SilcoConnect.awaitTrafficProof()
                            }
                        }
                        if (ping != null) {
                            SilcoConnect.markNormalConnected(getApplication(), ping)
                            // Land on the classic bar (flag +
                            // succeeded + country/IP) without a
                            // tap and without a Testing flash: run
                            // the connection test once, silently.
                            _uiState.update { it.copy(isTesting = true) }
                            testCurrentServerRealPingService("")
                            viewModelScope.launch {
                                delay(CURRENT_TEST_WATCHDOG_MS)
                                if (uiState.value.isTesting &&
                                    testRequests.bulk == null &&
                                    uiState.value.status !is MainStatus.ConnectionTest
                                ) {
                                    _uiState.update { it.copy(isTesting = false) }
                                }
                            }
                        }
                        ping != null
                    }
                    if (proven && uiState.value.isRunning) {
                        toastSuccess(R.string.toast_services_success)
                    }
                }
            }

            is MainServiceEvent.StateStartFailure -> {
                proofToastJob?.cancel()
                if (!event.message.isNullOrBlank()) {
                    toastError(event.message)
                } else {
                    toastError(R.string.toast_services_failure)
                }
                updateRunningState(false)
            }

            MainServiceEvent.StateStopSuccess -> {
                proofToastJob?.cancel()
                updateRunningState(false)
            }
            is MainServiceEvent.MeasureDelayResult -> {
                if (!uiState.value.isRunning) return
                // Never let a delay-only result erase the classic
                // flag + country/IP line already on the bar.
                val prev = (uiState.value.status as? MainStatus.ConnectionTest)?.result
                val result = if (event.result.delayMillis >= 0 &&
                    event.result.country == null && event.result.ipAddress == null &&
                    prev != null && prev.delayMillis >= 0 &&
                    (prev.country != null || prev.ipAddress != null)
                ) {
                    event.result.copy(country = prev.country, ipAddress = prev.ipAddress)
                } else {
                    event.result
                }
                _uiState.update { it.copy(isTesting = false, status = MainStatus.ConnectionTest(result)) }
            }

            is MainServiceEvent.MeasureConfigSuccess -> {
                val request = testRequests.bulkById(event.requestId)
                if (request != null) {
                    bulkLastProgressAtMs[event.requestId] =
                        System.currentTimeMillis()
                    queueTestResult(event.result, request)
                } else if (AutoRealDelay.isAutoRequestId(event.requestId)) {
                    // Auto test after adding: show the real ping on
                    // its row at once, without locking the UI into a
                    // manual Testing state.
                    applyAutoTestResult(event.result)
                }
            }

            is MainServiceEvent.MeasureConfigNotify -> {
                if (testRequests.bulkById(event.requestId) != null) {
                    bulkLastProgressAtMs[event.requestId] =
                        System.currentTimeMillis()
                    // Parallel batches: one aggregate counter, not
                    // each worker overwriting the bar with its own.
                    val progress = if (testRequests.bulkCount > 1) {
                        aggregateBulkProgress()
                    } else event.progress
                    _uiState.update { it.copy(status = MainStatus.TestProgress(progress)) }
                }
            }

            is MainServiceEvent.MeasureConfigFinish -> {
                if (AutoRealDelay.isAutoRequestId(event.requestId)) {
                    // Pick up the sorted order + stored pings, reset
                    // the live-scroll latch so the NEXT auto batch
                    // scrolls again, and land on top of the selected
                    // group whether Auto sort is on or off. Only the
                    // auto batch's own group unlocks — manual tests
                    // running in parallel keep their scroll locks.
                    lastAutoBatchGroupId?.let {
                        liveSortScrolledRequestIds.remove("auto-$it")
                        autoScrollLockGroups.remove(it)
                        maybeClearTestScrollLock(it)
                    }
                    // Reloading every list while manual batches
                    // test in parallel would thrash the lists
                    // still sorting live; the last manual batch's
                    // finish reloads everything, auto results
                    // included.
                    if (testRequests.bulkCount == 0) {
                        viewModelScope.launch(ioDispatcher) {
                            cacheMutex.withLock { groupDataCache.clear() }
                            reloadAllGroups(_uiState.value.groups.map { it.id })
                        }
                    }
                    // Scroll the BATCH's group, never whatever group
                    // happens to be selected now; if the batch group
                    // is not on screen, don't yank the viewed list.
                    // Not while a manual batch tests that group:
                    // its list is already pinned and sorting live.
                    lastAutoBatchGroupId
                        ?.takeIf { it == _uiState.value.selectedGroupId }
                        ?.takeIf { testRequests.bulkByGroup(it) == null }
                        ?.let { scrollSortedGroupToTop(it) }
                    lastAutoBatchGroupId = null
                    return
                }
                val request = testRequests.bulkById(event.requestId) ?: return
                viewModelScope.launch {
                    if (testRequests.bulkById(request.id) == null) return@launch
                    flushPendingTestResults(request)
                    onTestsFinished(request.id)
                }
            }

            is MainServiceEvent.MeasureDelayCancelled -> {
                //if (testRequests.completeCurrent(event.requestId)) resetTestStatus()
            }

            is MainServiceEvent.MeasureConfigCancelled -> {
                if (AutoRealDelay.isAutoRequestId(event.requestId)) {
                    lastAutoBatchGroupId?.let {
                        liveSortScrolledRequestIds.remove("auto-$it")
                        autoScrollLockGroups.remove(it)
                        maybeClearTestScrollLock(it)
                    }
                    lastAutoBatchGroupId
                        ?.takeIf { it == _uiState.value.selectedGroupId }
                        ?.let { scrollSortedGroupToTop(it) }
                    lastAutoBatchGroupId = null
                } else {
                    onTestsFinished(event.requestId, cancelled = true)
                }
            }

            MainServiceEvent.SubUpdateFinish -> {
                setupGroupTab(forceRefresh = true)
            }
        }
    }

    // Auto results are batched like manual ones: sorting a
    // 1,000-row group on every single result (main thread) is what
    // made big imports hang. One sort per flush window instead;
    // rows still climb live, just coalesced.
    private val pendingAutoResults = linkedMapOf<String, Long>()
    private var autoResultFlushJob: Job? = null

    private fun applyAutoTestResult(result: RealPingResult) {
        pendingAutoResults[result.guid] = result.delayMillis
        if (autoResultFlushJob?.isActive == true) return
        autoResultFlushJob = viewModelScope.launch {
            while (pendingAutoResults.isNotEmpty()) {
                delay(TEST_RESULT_FLUSH_INTERVAL_MS)
                flushAutoTestResults()
            }
        }
    }

    private suspend fun flushAutoTestResults() {
        if (pendingAutoResults.isEmpty()) return
        val updates = pendingAutoResults.toMap()
        pendingAutoResults.clear()
        // Same live-sort law for every path: Emergency, new sub
        // import, single configs, auto tests — ping lands, row
        // climbs to its place at once.
        val touchedGroups = mutableListOf<String>()
        // Sort off Main (Default): sorting every loaded group plus
        // per-row health reads on each flush window janked the list.
        // StateFlow update is thread-safe.
        withContext(defaultDispatcher) {
        groupUiFlows.forEach { (groupId, flow) ->
            val pinned = PinnedManager.pinnedSet(groupId)
            fun rank(delay: Long) = when {
                delay > 0 -> 0
                delay == 0L -> 1
                else -> 2
            }
            var touched = false
            flow.update { current ->
                if (current.rows.none { it.guid in updates }) current
                else {
                    touched = true
                    current.copy(
                        servers = applyTestDelayResults(current.servers, updates)
                            .sortedWith(
                                compareByDescending<ServersCache> { it.guid in pinned }
                                    .thenBy { rank(it.testDelayMillis) }
                                    .thenBy {
                                        if (it.testDelayMillis > 0) it.testDelayMillis
                                        else Long.MAX_VALUE
                                    }
                            ),
                        rows = applyTestDelayResultsToRows(current.rows, updates)
                            .sortedWith(
                                compareByDescending<com.v2ray.ang.ui.mobile.main.component.ServerRowUiModel> { it.guid in pinned }
                                    .thenBy { rank(it.testDelayMillis) }
                                    .thenBy {
                                        if (it.testDelayMillis > 0) it.testDelayMillis
                                        else Long.MAX_VALUE
                                    }
                            ),
                    )
                }
            }
            if (touched) touchedGroups += groupId
            if (touched && updates.values.any { it in 1..399 } &&
                groupId == _uiState.value.selectedGroupId &&
                "auto-$groupId" !in liveSortScrolledRequestIds
            ) {
                liveSortScrolledRequestIds += "auto-$groupId"
                scrollSortedGroupToTop(groupId)
            }
        }
        }
        // Batch group = the specific group its rows live in ("All"
        // contains everything, so it only wins when nothing else did).
        touchedGroups.firstOrNull { it.isNotEmpty() }
            ?.let { lastAutoBatchGroupId = it }
            ?: touchedGroups.firstOrNull()?.let { lastAutoBatchGroupId = it }
    }

    // Per-batch live-sort scroll latch: each parallel batch jumps
    // its own list to the top on its first green ping, once.
    // Concurrent: the auto flush mutates it off the main thread.
    private val liveSortScrolledRequestIds: MutableSet<String> =
        java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Group of the running auto-test batch, from its result rows. */
    private var lastAutoBatchGroupId: String? = null

    private fun queueTestResult(result: RealPingResult, request: MainTestRequests.Bulk) {
        pendingTestResults.getOrPut(request.id) { linkedMapOf() }[result.guid] =
            result.delayMillis
        bulkProgressDoneById[request.id] =
            (bulkProgressDoneById[request.id] ?: 0) + 1
        if (testRequests.bulkCount > 1) {
            _uiState.update {
                it.copy(
                    status = MainStatus.TestProgress(
                        aggregateBulkProgress()
                    )
                )
            }
        }
        if (testResultFlushJob?.isActive == true) return

        testResultFlushJob = viewModelScope.launch {
            while (pendingTestResults.values.any { it.isNotEmpty() }) {
                delay(TEST_RESULT_FLUSH_INTERVAL_MS)
                // Flush every parallel batch, each into its own group.
                pendingTestResults.keys.toList().forEach { requestId ->
                    testRequests.bulkById(requestId)?.let {
                        flushPendingTestResults(it)
                    }
                }
            }
        }
    }

    private suspend fun flushPendingTestResults(request: MainTestRequests.Bulk) {
        if (pendingTestResults[request.id].isNullOrEmpty()) return
        if (testRequests.bulkById(request.id) == null) return

        val updates = cacheMutex.withLock {
            val drained = pendingTestResults[request.id]?.toMap().orEmpty()
            pendingTestResults[request.id]?.clear()
            // Same config may also sit in All/Favourites caches.
            groupDataCache.keys.toList().forEach { groupId ->
                groupDataCache[groupId]?.let { cached ->
                    if (cached.any { it.guid in drained }) {
                        groupDataCache[groupId] =
                            applyTestDelayResults(cached, drained)
                    }
                }
            }
            drained
        }
        if (updates.isEmpty()) return
        if (testRequests.bulkById(request.id) == null) return
        // Record health once, here in the main process: the :tasks
        // service stores the delay with recordHealth=false, so a
        // manual result is not double-counted (auto results are
        // recorded by AutoRealDelay instead).
        // TCP-only batch: rows show it transiently under its own
        // label, but it is never persisted as real-delay ping/health.
        if (!request.onlyTcp) {
            withContext(ioDispatcher) {
                updates.forEach { (guid, delayMs) ->
                    MmkvManager.encodeServerTestDelayMillis(guid, delayMs)
                }
            }
        }
        if (testRequests.bulkById(request.id) == null) return
        // Live sort: as each ping lands the row climbs to its
        // place at once — best ping top, untested middle, dead
        // bottom; pinned configs keep their top spots.
        // Sort off Main (Default): 1,000 rows plus per-row health
        // reads on every flush window janked the list.
        withContext(defaultDispatcher) {
        fun rank(delay: Long) = when {
            delay > 0 -> 0
            delay == 0L -> 1
            else -> 2
        }
        // Every loaded list holding these configs sorts live at
        // once (its own subscription, All, Favourites) — parallel
        // batches each sort their own subscription in real time.
        val groupIds = groupUiFlows.keys.filter { groupId ->
            groupId == request.groupId ||
                groupUiFlows[groupId]?.value?.rows
                    ?.any { it.guid in updates } == true
        }
        groupIds.forEach { groupId ->
        val pinned = PinnedManager.pinnedSet(groupId)
        mutableServerGroupState(groupId).update { current ->
            val servers = applyTestDelayResults(current.servers, updates)
            val rows = applyTestDelayResultsToRows(current.rows, updates)
            current.copy(
                servers = servers.sortedWith(
                    compareByDescending<ServersCache> { it.guid in pinned }
                        .thenBy { rank(it.testDelayMillis) }
                        .thenBy {
                            if (it.testDelayMillis > 0) {
                                it.testDelayMillis
                            } else Long.MAX_VALUE
                        }
                ),
                rows = rows.sortedWith(
                    compareByDescending<com.v2ray.ang.ui.mobile.main.component.ServerRowUiModel> { it.guid in pinned }
                        .thenBy { rank(it.testDelayMillis) }
                        .thenBy {
                            if (it.testDelayMillis > 0) it.testDelayMillis
                            else Long.MAX_VALUE
                        }
                ),
            )
        }
        }
        }
        // First green ping: jump to the top so the user watches
        // the live ranking instead of being stuck mid-list.
        if (updates.values.any { it in 1..399 } &&
            request.id !in liveSortScrolledRequestIds &&
            request.groupId == _uiState.value.selectedGroupId
        ) {
            liveSortScrolledRequestIds += request.id
            scrollSortedGroupToTop(request.groupId)
        }
    }

    internal fun formatStatus(status: MainStatus): String = when (status) {
        MainStatus.Disconnected -> getString(R.string.connection_not_connected)
        MainStatus.Connected -> getString(R.string.connection_connected)
        MainStatus.Testing -> getString(R.string.connection_test_testing)
        is MainStatus.TestProgress -> getString(
            R.string.connection_running_task_left,
            status.progress
        )

        is MainStatus.ConnectionTest -> formatConnectionTestResult(status.result)
    }

    private fun formatConnectionTestResult(result: ConnectionTestResult): String {
        val status = if (result.delayMillis >= 0) {
            val delay = getString(R.string.server_test_delay_value, result.delayMillis)
            // A Psiphon/WARP exit names its lane: "Psiphon Connected
            // in X ms", never the generic line. The lane comes from
            // the live status, or from the selected system profile
            // after a process restart cleared that status.
            val lane = SilcoConnect.status.value
                .takeIf { it.connected }?.lane
                ?: SilcoConnect.laneForRemarks(selectedRemarksCached())
            when (lane) {
                SilcoConnect.Lane.PSIPHON ->
                    getString(R.string.silco_psiphon_connected_in, delay)
                SilcoConnect.Lane.WARP ->
                    getString(R.string.silco_warp_connected_in, delay)
                else -> getString(R.string.connection_test_available, delay)
            }
        } else {
            val detail = result.errorMessage.ifBlank {
                getString(R.string.connection_test_empty_message)
            }
            getString(R.string.connection_test_error, detail)
        }

        if (result.delayMillis < 0 || (result.country == null && result.ipAddress == null)) {
            return status
        }

        val unknown = getString(R.string.value_unknown)
        return "$status\n(${result.country ?: unknown}) ${result.ipAddress ?: unknown}"
    }

    // formatStatus runs in composition; decoding the selected
    // profile from MMKV there on every recomposition is waste when
    // the selection has not changed.
    @Volatile
    private var cachedSelectedRemarks: Pair<String?, String?>? = null

    private fun selectedRemarksCached(): String? {
        val guid = MmkvManager.getSelectServer()
        cachedSelectedRemarks?.let { (cachedGuid, remarks) ->
            if (cachedGuid == guid) return remarks
        }
        val remarks = guid?.let { MmkvManager.decodeServerConfig(it)?.remarks }
        cachedSelectedRemarks = guid to remarks
        return remarks
    }

    // ---------- Public state accessors ----------
    fun serversForGroup(groupId: String): StateFlow<List<ServersCache>> =
        groupServerFlows.computeIfAbsent(groupId) {
            val groupState = mutableServerGroupState(groupId)
            groupState
                .map { it.servers }
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000),
                    initialValue = groupState.value.servers,
                )
        }

    /**
     * Server count for a group tab badge. Tabs used to collect the
     * whole server list, so every ping-result flush recomposed every
     * tab even though only the count is shown.
     */
    fun serverCountForGroup(groupId: String): StateFlow<Int> =
        groupCountFlows.computeIfAbsent(groupId) {
            val groupState = mutableServerGroupState(groupId)
            groupState
                .map { it.servers.size }
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000),
                    initialValue = groupState.value.servers.size,
                )
        }

    /**
     * GUIDs of a group from the already-loaded cache, or null when
     * the group was never loaded. Select-all used to decode the
     * whole list from MMKV on the main thread.
     */
    internal fun cachedServerGuids(groupId: String): List<String>? =
        groupDataCache[groupId]?.map { it.guid }

    /**
     * Whether any of [guids] is a locked system profile, answered
     * from loaded caches where possible. The delete-selected dialog
     * used to MMKV-decode every selected profile in composition.
     */
    internal fun hasSystemProfileAmong(guids: Collection<String>): Boolean {
        if (guids.isEmpty()) return false
        val wanted = guids.toHashSet()
        for (servers in groupDataCache.values) {
            for (server in servers) {
                if (server.guid in wanted) {
                    if (server.profile.systemProfile == true ||
                        server.profile.remarks in MmkvManager.SYSTEM_REMARKS
                    ) {
                        return true
                    }
                    wanted.remove(server.guid)
                    if (wanted.isEmpty()) return false
                }
            }
        }
        return wanted.any { MmkvManager.isSystemProfile(it) }
    }

    internal fun serverGroupState(groupId: String): StateFlow<ServerGroupUiState> =
        mutableServerGroupState(groupId).asStateFlow()

    private fun mutableServerGroupState(groupId: String): MutableStateFlow<ServerGroupUiState> =
        groupUiFlows.computeIfAbsent(groupId) { MutableStateFlow(ServerGroupUiState()) }

    private fun currentServers(): List<ServersCache> =
        mutableServerGroupState(uiState.value.selectedGroupId).value.servers

    // ---------- Action handler ----------
    fun onAction(action: MainAction) {
        when (action) {
            MainAction.Initialize -> initialize()
            MainAction.RefreshGroups -> setupGroupTab(forceRefresh = true)
            MainAction.TestAllServers -> testAllRealPing(true)
            MainAction.TestRealAllServers -> testAllRealPing()
            MainAction.TestAllSubscriptions -> testAllSubscriptions()
            MainAction.RemoveAllServers -> removeAllServerAsync()
            MainAction.RemoveDuplicateServers -> removeDuplicateServerAsync()
            MainAction.RemoveInvalidServers -> removeInvalidServerAsync()
            MainAction.SortByTestResults -> sortByTestResultsAsync()
            MainAction.UpdateSubscriptions -> updateSubscriptionsOnly(
                uiState.value.selectedGroupId
                    .takeUnless { FavouritesManager.isFavouritesGroup(it) }
                    ?.ifEmpty { null }
            )
            MainAction.ExportAll -> exportAllAsync()
            is MainAction.ExportSubscription -> exportSubscriptionAsync(action.groupId)
            is MainAction.ExportSelected -> exportSelectedAsync(action.guids)
            is MainAction.DeleteSelected ->
                deleteSelectedAsync(action.guids, action.confirmedSystemDelete)
            is MainAction.TestSelected ->
                testSelectedRealPing(action.guids, action.groupId)
            is MainAction.SelectGroup -> subscriptionIdChanged(action.groupId)
            MainAction.SyncEmergencyServers -> syncEmergencyServers()
            is MainAction.ReorderGroups -> reorderGroups(action.orderedGroupIds)
            is MainAction.DeleteSubscription -> deleteSubscription(action.groupId)
            is MainAction.DeleteCurrentSubscription -> deleteCurrentSubscription(action.groupId)
            MainAction.DeleteAllSubscriptions -> deleteAllSubscriptions()
            is MainAction.EditSubscription -> editSubscription(action)
            is MainAction.SelectServer -> updateSelectedGuid(action.guid)
            is MainAction.ToggleFavourite -> toggleFavourite(action.guid)
            is MainAction.TogglePinSelected ->
                togglePinSelected(action.guids, action.groupId)
            is MainAction.MoveSelected ->
                moveSelected(action.guids, action.targetGroupId)
            is MainAction.RemoveServer -> removeServerAndRefresh(action.guid, action.confirmedSystemDelete)
            is MainAction.Search -> filterConfig(action.query)
            is MainAction.ImportBatchConfig -> importBatchConfig(action.configText, action.destinationId)
            is MainAction.ImportClipboard -> importClipboardAsync(action.destinationId)
            is MainAction.ShareClipboard -> {
                if (MmkvManager.isShareLockedProfile(action.guid)) {
                    toast(R.string.silco_emergency_locked)
                } else {
                    AngConfigManager.share2Clipboard(app, action.guid)
                }
            }

            is MainAction.ShareFullContent -> shareFullContentAsync(action.guid)
            is MainAction.LocateHandled -> consumeLocateTarget(action.target)
            is MainAction.MoveServer -> moveServer(action)
            is MainAction.ShareQRCode -> {
                val bitmap = if (MmkvManager.isShareLockedProfile(action.guid)) {
                    toast(R.string.silco_emergency_locked); null
                } else share2QRCode(action.guid)
                _uiState.update { it.copy(shareQRCodeBitmap = bitmap) }
            }

            MainAction.DismissQRCodeDialog -> {
                _uiState.update { it.copy(shareQRCodeBitmap = null) }
            }

            MainAction.Exit,
            MainAction.ConnectPsiphon,
            MainAction.ConnectWarp,
            MainAction.ConnectSmart,
            MainAction.DisconnectSilco,
            MainAction.ImportSubscriptionLinks,
            MainAction.ToggleService,
            MainAction.TestCurrentServer,
            is MainAction.ImportQRcode,
            is MainAction.ImportConfigLocal,
            is MainAction.ImportManually,
            MainAction.RestartService,
            MainAction.LocateSelectedServer,
            is MainAction.ChangeConnectionMode,
            is MainAction.EditServer -> {
                // Handled by Activity via its onAction lambda
            }
        }
    }

    // ---------- Initialization ----------
    fun initialize() {
        viewModelScope.launch(preloadDispatcher) {
            try {
                initialPageReady.await()
                delay(32)
                initAssets()
                syncSubscriptions()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LogUtil.e(AppConfig.TAG, "Main background initialization failed", error)
            }
        }
    }

    fun refreshUiSettings() {
        _uiState.update {
            it.copy(
                confirmRemove = getConfirmRemove(),
                doubleColumnDisplay = getDoubleColumnDisplay()
            )
        }
    }

    // ---------- Group & server loading ----------
    private suspend fun buildServersCache(guids: List<String>): List<ServersCache> =
        guids.mapNotNull { guid ->
            currentCoroutineContext().ensureActive()
            val profile = decodeServerConfig(guid) ?: return@mapNotNull null
            val affiliation = decodeAffiliationInfo(guid)
            ServersCache(
                guid = guid,
                profile = profile.copy(),
                testDelayMillis = affiliation?.testDelayMillis ?: 0L
            )
        }

    private suspend fun loadGroup(
        groupId: String,
        forceRefresh: Boolean = false
    ): List<ServersCache> {
        val loadMutex = groupLoadMutexes.computeIfAbsent(groupId) { Mutex() }
        return loadMutex.withLock {
            if (!forceRefresh) {
                val cached = cacheMutex.withLock { groupDataCache[groupId] }
                if (cached != null) return@withLock cached
            }
            val servers = buildServersCache(getServerGuidList(groupId))
            currentCoroutineContext().ensureActive()
            cacheMutex.withLock { groupDataCache[groupId] = servers }
            servers
        }
    }

    private fun applyKeywordFilter(servers: List<ServersCache>, keyword: String): List<ServersCache> {
        if (keyword.isEmpty()) return servers
        val regex = try {
            Regex(keyword, RegexOption.IGNORE_CASE)
        } catch (_: PatternSyntaxException) {
            return servers
        }
        return servers.filter { cache ->
            val profile = cache.profile
            profile.remarks.matchesPattern(regex, keyword) ||
                    profile.description.orEmpty().matchesPattern(regex, keyword) ||
                    profile.server.orEmpty().matchesPattern(regex, keyword) ||
                    profile.configType.name.matchesPattern(regex, keyword)
        }
    }

    private fun updateGroupUi(groupId: String, servers: List<ServersCache>) {
        val keyword = uiState.value.searchQuery.trim()
        val filteredServers = applyKeywordFilter(servers, keyword)
        val previous = mutableServerGroupState(groupId).value
        val subscription = if (groupId.isEmpty() ||
            FavouritesManager.isFavouritesGroup(groupId)
        ) null else decodeSubscription(groupId)
        mutableServerGroupState(groupId).value = ServerGroupUiState(
            servers = filteredServers,
            rows = buildServerRows(
                groupId,
                filteredServers,
                groupIsEmergencySubscription =
                    subscription?.remarks == MmkvManager.EMERGENCY_SUBSCRIPTION_NAME,
            ),
            isFiltered = keyword.isNotEmpty(),
            pinnedGuids = if (groupId.isEmpty()) {
                PinnedManager.allPinnedGuids()
            } else {
                PinnedManager.pinnedSet(groupId)
            },
            subscription = subscription,
            usageRefreshing = previous.usageRefreshing,
        )
    }

    // ---------- Subscription usage (header values only) ----------
    private val usageRefreshJobs = ConcurrentHashMap<String, Job>()
    private var lastUsageAutoRefreshAt = 0L

    /**
     * Refreshes usage/expiry for every real subscription (Emergency and
     * URL-less groups excluded). Called on app entry; throttled so rotation
     * or quick re-entry does not hammer panels. Never disconnects the VPN,
     * never touches configs or pings.
     */
    fun refreshAllSubscriptionUsageOnEntry() {
        val now = System.currentTimeMillis()
        if (now - lastUsageAutoRefreshAt < 60_000L) return
        lastUsageAutoRefreshAt = now
        viewModelScope.launch(ioDispatcher) {
            // Fast start: first frame and list first, usage refresh after.
            delay(3_000)
            val targets = getSubscriptions().filter { cache ->
                !cache.subscription.isLocal &&
                    cache.subscription.url.isNotEmpty() &&
                    cache.subscription.remarks != com.v2ray.ang.core.SilcoConnect.EMERGENCY_NAME &&
                    (cache.subscription.usageInfo?.fetchedAt ?: 0L) < now - 5 * 60_000L
            }
            val gate = Semaphore(4)
            targets.map { cache ->
                async { gate.withPermit { refreshSubscriptionUsageNow(cache.guid) } }
            }.awaitAll()
        }
    }

    /** Manual refresh from the header / info panel. */
    fun refreshSubscriptionUsage(groupId: String) {
        if (groupId.isEmpty()) return
        viewModelScope.launch(ioDispatcher) { refreshSubscriptionUsageNow(groupId) }
    }

    private suspend fun refreshSubscriptionUsageNow(groupId: String) {
        val existing = usageRefreshJobs[groupId]
        if (existing != null && existing.isActive) return
        val job = viewModelScope.launch(ioDispatcher) {
            val flow = mutableServerGroupState(groupId)
            flow.update { it.copy(usageRefreshing = true) }
            try {
                val cache = getSubscriptions().firstOrNull { it.guid == groupId } ?: return@launch
                if (cache.subscription.isLocal || cache.subscription.url.isEmpty() ||
                    cache.subscription.remarks == com.v2ray.ang.core.SilcoConnect.EMERGENCY_NAME
                ) return@launch
                AngConfigManager.refreshSubscriptionUsage(cache)
            } catch (error: Throwable) {
                // Header refresh (incl. Emergency, blank URL) never crashes.
                LogUtil.e(AppConfig.TAG, "Subscription usage refresh failed", error)
            } finally {
                flow.update {
                    it.copy(
                        usageRefreshing = false,
                        subscription = decodeSubscription(groupId) ?: it.subscription,
                    )
                }
            }
        }
        usageRefreshJobs[groupId] = job
        job.join()
    }

    private fun buildServerRows(
        groupId: String,
        servers: List<ServersCache>,
        groupIsEmergencySubscription: Boolean = false,
    ): List<ServerRowUiModel> {
        val subscriptionRemarks = if (groupId.isEmpty() ||
            FavouritesManager.isFavouritesGroup(groupId)
        ) {
            servers.asSequence()
                .map { it.profile.subscriptionId }
                .filter { it.isNotEmpty() }
                .distinct()
                .associateWith { subscriptionId ->
                    decodeSubscription(subscriptionId)?.remarks.orEmpty()
                }
        } else {
            emptyMap()
        }
        val healthEnabled = com.v2ray.ang.handler.ConfigHealthManager.enabled()
        return servers.map { server ->
            val remarks = subscriptionRemarks[server.profile.subscriptionId].orEmpty()
            buildServerRowUiModel(
                server = server,
                subscriptionRemarks = remarks,
                // In All/Favourites the owning subscription varies per
                // row; in a single group it is the group's own.
                isEmergencySubscription = groupIsEmergencySubscription ||
                    remarks == MmkvManager.EMERGENCY_SUBSCRIPTION_NAME,
                healthEnabled = healthEnabled,
            )
        }
    }

    private fun resolveSelectedGroup(groups: List<GroupMapItem>): String {
        val current = uiState.value.selectedGroupId
        val resolved = when {
            groups.isEmpty() -> ""
            groups.any { it.id == current } -> current
            else -> groups.first().id
        }
        if (resolved != current) {
            setSelectedSubscriptionId(resolved)
        }
        return resolved
    }

    private fun radialPreloadOrder(groups: List<GroupMapItem>, selectedIndex: Int): List<String> {
        if (groups.isEmpty()) return emptyList()
        val result = ArrayList<String>((groups.size - 1).coerceAtLeast(0))
        for (distance in 1 until groups.size) {
            val right = selectedIndex + distance
            val left = selectedIndex - distance
            if (right in groups.indices) result += groups[right].id
            if (left in groups.indices) result += groups[left].id
        }
        return result
    }

    fun setupGroupTab(forceRefresh: Boolean = false): Job {
        setupGroupJob?.cancel()
        preloadJob?.cancel()
        selectedGroupLoadJob?.cancel()

        return viewModelScope.launch(ioDispatcher) {
            try {
                if (forceRefresh) {
                    cacheMutex.withLock { groupDataCache.clear() }
                }
                val subscriptionCaches = getSubscriptions()
                val groups = subscriptionCaches.map {
                    GroupMapItem(
                        id = it.guid,
                        remarks = it.subscription.remarks,
                    )
                }
                val localGroupIds = subscriptionCaches
                    .filter { it.subscription.isLocal }
                    .mapTo(HashSet()) { it.guid }
                // Any newly added subscription (manual, import, Emergency,
                // restore) immediately becomes the selected tab, whichever
                // screen added it: creation notifies DataChangeBus, which
                // lands here. The first setup only seeds the known set.
                var switchedToNewGroup = false
                val selectedGroup = synchronized(newGroupLock) {
                    val ids = groups.map { it.id }.filter { it.isNotEmpty() }
                    val known = knownGroupIds
                    // The virtual Favourites group appearing on the
                    // first star is not a new subscription: never
                    // steal the tab for it.
                    val newIds = if (known == null) emptyList()
                    else ids.filter {
                        it !in known && !FavouritesManager.isFavouritesGroup(it)
                    }
                    knownGroupIds = ids.toSet()
                    val target = newIds.lastOrNull()
                        ?: pendingNewGroupId?.takeIf { it in ids }
                    if (target != null) {
                        pendingNewGroupId = target
                        switchedToNewGroup = true
                        setSelectedSubscriptionId(target)
                        target
                    } else {
                        pendingNewGroupId = null
                        resolveSelectedGroup(groups)
                    }
                }
                if (switchedToNewGroup) {
                    // A leftover search filter would hide the new sub's servers.
                    filterJob?.cancel()
                    savedStateHandle[SEARCH_QUERY_KEY] = ""
                }
                val validIds = groups.mapTo(HashSet()) { it.id }
                groupUiFlows.keys.removeAll { it !in validIds }
                groupServerFlows.keys.removeAll { it !in validIds }
                groupCountFlows.keys.removeAll { it !in validIds }
                groupLoadMutexes.keys.removeAll { it !in validIds }
                // Evict deleted groups' cached rows and pending
                // order-persistence jobs too, not just their flows.
                groupDataCache.keys.removeAll { it !in validIds }
                serverOrderPersistenceJobs.keys
                    .filter { it !in validIds }
                    .forEach { serverOrderPersistenceJobs.remove(it)?.cancel() }

                _uiState.update {
                    it.copy(
                        groups = groups,
                        selectedGroupId = selectedGroup,
                        selectedGuid = getSelectServer(),
                        searchQuery = if (switchedToNewGroup) "" else it.searchQuery,
                        favouriteGuids = FavouritesManager.set(),
                        localGroupIds = localGroupIds,
                    )
                }
                synchronized(newGroupLock) {
                    if (pendingNewGroupId == selectedGroup) pendingNewGroupId = null
                }
                groups.forEach { mutableServerGroupState(it.id) }

                if (groups.isEmpty()) {
                    cacheMutex.withLock { groupDataCache.clear() }
                    return@launch
                }

                val selectedServers = loadGroup(selectedGroup, forceRefresh)
                updateGroupUi(selectedGroup, selectedServers)

                if (!initialPageReady.isCompleted) {
                    initialPageReady.complete(Unit)
                }

                val selectedIndex =
                    groups.indexOfFirst { it.id == selectedGroup }.coerceAtLeast(0)
                // Adjacent tabs only: preloading every group decoded
                // thousands of configs per heavy sub into memory and
                // built every row list up front. Far tabs load on
                // selection (subscriptionIdChanged), off-main.
                val preloadOrder = radialPreloadOrder(groups, selectedIndex).take(2)
                preloadJob = viewModelScope.launch(preloadDispatcher) {
                    preloadOrder.forEach { groupId ->
                        ensureActive()
                        delay(32)
                        val servers = loadGroup(groupId, forceRefresh)
                        updateGroupUi(groupId, servers)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to set up group tabs", error)
            } finally {
                if (!initialPageReady.isCompleted) {
                    initialPageReady.complete(Unit)
                }
            }
        }.also { setupGroupJob = it }
    }

    // ---------- Business actions (coroutine-based) ----------
    private fun importClipboardAsync(destinationId: String? = null) {
        try {
            val text = Utils.getClipboard(app)
            importBatchConfig(text, destinationId)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to import config from clipboard", e)
            toastError(R.string.toast_failure)
        }
    }

    private fun shareFullContentAsync(guid: String) {
        if (MmkvManager.isShareLockedProfile(guid)) {
            toast(R.string.silco_emergency_locked); return
        }
        launchLoading {
            val result = withContext(ioDispatcher) {
                AngConfigManager.shareFullContent2Clipboard(app, guid)
            }
            if (result == 0) toastSuccess(R.string.toast_success)
            else toastError(R.string.toast_failure)
        }
    }

    private fun importBatchConfig(configText: String, destinationId: String? = null) {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    val destination = (destinationId
                        ?: uiState.value.selectedGroupId)
                        .takeUnless { FavouritesManager.isFavouritesGroup(it) }
                        ?: AppConfig.DEFAULT_SUBSCRIPTION_ID
                    val (count, countSub) =
                        if (com.v2ray.ang.ui.mobile.SilcoSubLink.isSubLink(configText)) {
                            AngConfigManager.importSilcoSubLink(configText) to 0
                        } else if (com.v2ray.ang.ui.mobile.SilcoChainLink.isChainLink(configText)) {
                            AngConfigManager.importChainLink(configText, destination) to 0
                        } else {
                            importBatchConfigFromText(configText, destination, true)
                        }
                    when {
                        count > 0 -> {
                            toast(getString(R.string.title_import_config_count, count))
                            if (destination.isNotEmpty()) {
                                subscriptionIdChanged(destination)
                            }
                            setupGroupTab(forceRefresh = true)
                        }

                        countSub > 0 -> setupGroupTab(forceRefresh = true)
                        else -> toastError(R.string.toast_failure)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Failed to import batch config", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    fun updateSubscriptionsOnly(subId: String? = null) {
        SubscriptionUpdateViewModel(app).updateSubscriptionsOnly(
            subId = subId,
            onLoadingStateChanged = { loading -> setLoading(loading) },
            onUpdated = {
                onAction(MainAction.RefreshGroups)
                refreshSelectedGuid()
            }
        )
    }

    private fun exportSelectedAsync(guids: List<String>) {
        launchLoading {
            withContext(ioDispatcher) {
                val (exportable, skipped) =
                    com.v2ray.ang.handler.VeloceLogic.partitionExportable(guids) {
                        MmkvManager.isShareLockedProfile(it)
                    }
                val ret = if (exportable.isEmpty()) 0
                else shareNonCustomConfigsToClipboard(exportable)
                when {
                    ret > 0 && skipped.isNotEmpty() -> toast(
                        getString(
                            R.string.silco_export_selected_skipped,
                            ret, skipped.size
                        )
                    )
                    ret > 0 -> toast(
                        getString(R.string.title_export_config_count, ret)
                    )
                    skipped.isNotEmpty() -> toastError(
                        getString(
                            R.string.silco_export_selected_all_skipped,
                            skipped.size
                        )
                    )
                    else -> toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun deleteSelectedAsync(
        guids: List<String>,
        confirmedSystemDelete: Boolean,
    ) {
        launchLoading {
            withContext(ioDispatcher) {
                val (normal, system) =
                    com.v2ray.ang.handler.VeloceLogic.partitionDeletable(guids) {
                        MmkvManager.isSystemProfile(it)
                    }
                var deleted = 0
                // Batched by group (removeServers): per-config
                // removeServer was O(n^2) on a 1,000-config
                // selection (list rewrite + chain scan each).
                val deletable = normal.filter { guid ->
                    // The running selected config is never deleted
                    // from under the core.
                    !(guid == uiState.value.selectedGuid &&
                        uiState.value.isRunning)
                }
                val existed = deletable.filter {
                    decodeServerConfig(it) != null
                }
                existed.groupBy { guid ->
                    decodeServerConfig(guid)?.subscriptionId
                        ?.ifBlank { AppConfig.DEFAULT_SUBSCRIPTION_ID }
                        ?: AppConfig.DEFAULT_SUBSCRIPTION_ID
                }.forEach { (subId, guids) ->
                    MmkvManager.removeServers(guids, subId)
                }
                deleted += existed.count { decodeServerConfig(it) == null }
                if (confirmedSystemDelete && system.isNotEmpty()) {
                    SilcoConnect.cancelConnectJob()
                    system.forEach { guid ->
                        val remarks = decodeServerConfig(guid)?.remarks
                        when (SilcoConnect.laneForRemarks(remarks)) {
                            SilcoConnect.Lane.PSIPHON ->
                                SilcoConnect.disconnectPsiphon(app)
                            SilcoConnect.Lane.WARP ->
                                SilcoConnect.disconnectWarp(app)
                            else -> SilcoConnect.clear()
                        }
                        val existed = decodeServerConfig(guid) != null
                        MmkvManager.removeServer(guid, force = true)
                        if (existed && decodeServerConfig(guid) == null) deleted++
                    }
                }
                cacheMutex.withLock { groupDataCache.clear() }
                setupGroupTab(forceRefresh = true)
                toast(getString(R.string.title_del_config_count, deleted))
            }
        }
    }

    /** Real-delay test for exactly [guids] of [groupId]; nothing else
     *  is tested, reset or sorted. Auto-sort (when on) reorders only
     *  this group in the test service. Runs in parallel with tests
     *  of other groups: starting it cancels nothing except a
     *  previous batch of this same group, which it supersedes. */
    fun testSelectedRealPing(guids: List<String>, groupId: String) {
        if (guids.isEmpty()) return
        val distinctGuids = guids.distinct()
        supersedeBulkForGroup(groupId)
        // Never reset a config another parallel batch is probing
        // right now; its result must land, not be wiped to 0.
        val resetGuids = distinctGuids - otherActiveBulkGuids()
        val request = testRequests.beginBulk(
            groupId, onlyTcp = false,
            total = distinctGuids.size, guids = distinctGuids
        )
        registerBulkBatch(request)
        val reset = resetGuids.toHashSet()
        mutableServerGroupState(groupId).update { current ->
            current.copy(
                servers = current.servers.map {
                    if (it.guid in reset) it.copy(testDelayMillis = 0L) else it
                },
                rows = current.rows.map {
                    if (it.guid in reset) it.copy(testDelayMillis = 0L) else it
                }
            )
        }
        _uiState.update { it.copy(isTesting = true, status = MainStatus.Testing) }
        lockManualTestScroll(groupId)
        val message = TestServiceMessage(
            key = AppConfig.MSG_MEASURE_CONFIG_START,
            subscriptionId = groupId,
            serverGuids = distinctGuids,
            onlyTcp = false
        )
        bulkTestJobs[request.id] = viewModelScope.launch {
            withContext(ioDispatcher) { clearAllTestDelayResults(resetGuids) }
            // Superseded by a same-group retest while preparing:
            // never send this batch beside its replacement.
            if (testRequests.bulkById(request.id) == null) return@launch
            sendMsg2TestService(message, request.id)
            if (awaitBulkStall(request.id, onlyTcp = false)) {
                // This batch stalled: cancel only this batch, the
                // other subscriptions' tests keep running.
                cancelPingService(request.id)
                onTestsFinished(request.id, cancelled = true)
            }
        }
    }

    private fun exportSubscriptionAsync(groupId: String) {
        viewModelScope.launch(ioDispatcher) {
            try {
                // Decode off the main thread; the group id was captured
                // at tap time, so a later tab swipe cannot retarget it.
                val item = if (groupId.isEmpty() ||
                    groupId == AppConfig.DEFAULT_SUBSCRIPTION_ID ||
                    FavouritesManager.isFavouritesGroup(groupId)
                ) null else MmkvManager.decodeSubscription(groupId)
                when (val decision = SubscriptionExport.decide(groupId, item)) {
                    is SubscriptionExport.Decision.Copy -> {
                        val copied = withContext(Dispatchers.Main) {
                            Utils.setClipboard(app, decision.link)
                        }
                        if (copied) toastSuccess(R.string.silco_subscription_link_copied)
                        else toastError(R.string.toast_failure)
                    }
                    SubscriptionExport.Decision.NoLink ->
                        toastError(R.string.silco_subscription_no_link)
                    SubscriptionExport.Decision.Blocked ->
                        toastError(R.string.silco_subscription_cannot_copy)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                // Never log the link itself.
                LogUtil.e(AppConfig.TAG, "Export subscription failed", e)
                toastError(R.string.toast_failure)
            }
        }
    }

    private fun exportAllAsync() {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    val groupId = uiState.value.selectedGroupId
                    val list = if (groupId.isEmpty() && uiState.value.searchQuery.isEmpty()) {
                        getServerGuidList("")
                    } else {
                        currentServers().map { it.guid }
                    }
                    val ret = shareNonCustomConfigsToClipboard(list)
                    if (ret > 0) {
                        toast(getString(R.string.title_export_config_count, ret))
                    } else {
                        toastError(R.string.toast_failure)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Export failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun removeAllServerAsync() {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    val count =
                        if (uiState.value.selectedGroupId.isEmpty() && uiState.value.searchQuery.isEmpty()) {
                            removeAllServer()
                        } else {
                            val servers = currentServers()
                                .filter { !MmkvManager.isSystemProfile(it.guid) }
                            servers.groupBy { server ->
                                server.profile.subscriptionId
                                    .ifBlank { AppConfig.DEFAULT_SUBSCRIPTION_ID }
                            }.forEach { (subId, group) ->
                                MmkvManager.removeServers(
                                    group.map { it.guid }, subId
                                )
                            }
                            servers.count {
                                decodeServerConfig(it.guid) == null
                            }
                        }
                    viewModelScope.launch(ioDispatcher) {
                        cacheMutex.withLock { groupDataCache.clear() }
                    }
                    setupGroupTab(forceRefresh = true)
                    toast(getString(R.string.title_del_config_count, count))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Delete all failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun removeDuplicateServerAsync() {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    val seen = HashSet<ProfileItem>()
                    val duplicates = ArrayList<String>()
                    currentServers().forEach { server ->
                        val profile = server.profile
                        if (MmkvManager.isSystemProfile(server.guid)) return@forEach
                        if (!profile.configType.isComplexType()) {
                            val identity = profile.duplicateIdentity()
                            if (!seen.add(identity)) duplicates += server.guid
                        }
                    }
                    duplicates.groupBy { guid ->
                        decodeServerConfig(guid)?.subscriptionId
                            ?.ifBlank { AppConfig.DEFAULT_SUBSCRIPTION_ID }
                            ?: AppConfig.DEFAULT_SUBSCRIPTION_ID
                    }.forEach { (subId, guids) ->
                        MmkvManager.removeServers(guids, subId)
                    }
                    setupGroupTab(forceRefresh = true)
                    toast(getString(R.string.title_del_duplicate_config_count, duplicates.size))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Delete duplicate failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun removeInvalidServerAsync() {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    val count = removeInvalidServerInternal()
                    viewModelScope.launch(ioDispatcher) {
                        cacheMutex.withLock { groupDataCache.clear() }
                        setupGroupTab(forceRefresh = true)
                    }
                    toast(getString(R.string.title_del_config_count, count))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Delete invalid failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun removeInvalidServerInternal(): Int {
        val visibleServersOnly =
            uiState.value.selectedGroupId.isNotEmpty() || uiState.value.searchQuery.isNotBlank()
        return if (visibleServersOnly) {
            val invalid = currentServers().filter { server ->
                val aff = decodeAffiliationInfo(server.guid)
                aff != null && aff.testDelayMillis < 0L &&
                    !MmkvManager.isSystemProfile(server.guid)
            }
            invalid.groupBy { server ->
                server.profile.subscriptionId
                    .ifBlank { AppConfig.DEFAULT_SUBSCRIPTION_ID }
            }.forEach { (subId, group) ->
                MmkvManager.removeServers(group.map { it.guid }, subId)
            }
            invalid.size
        } else {
            removeInvalidServersInGroup("")
        }
    }

    private fun sortByTestResultsAsync() {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    sortByTestResultsInternal()
                    cacheMutex.withLock { groupDataCache.clear() }
                    setupGroupTab(forceRefresh = true).join()
                    val selectedGroup = uiState.value.selectedGroupId
                    val firstServer = mutableServerGroupState(selectedGroup)
                        .value.rows.firstOrNull()?.guid
                        ?: loadGroup(selectedGroup).firstOrNull()?.guid
                    if (firstServer != null) {
                        val target = LocateTarget(
                            selectedGroup, firstServer, System.nanoTime()
                        )
                        _uiState.update { it.copy(locateTarget = target) }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Sort by test results failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun sortByTestResultsInternal() {
        val selected = uiState.value.selectedGroupId
        if (FavouritesManager.isFavouritesGroup(selected)) {
            FavouritesManager.sortByTestResults()
            return
        }
        val subs = if (selected.isEmpty()) {
            getSubsList()
        } else {
            listOf(selected)
        }
        subs.forEach { sortByTestResultsForSub(it) }
    }

    /**
     * Persists a new subscription tab order from drag-reordering on the main screen.
     * The stored subscription list order is the tab order, so writing it back keeps the
     * order after the app is closed and reopened. Pinned groups (All and Default) keep
     * their stored positions; an order that would move them is ignored.
     */
    private fun reorderGroups(orderedGroupIds: List<String>) {
        val currentGroups = uiState.value.groups
        if (orderedGroupIds.size != currentGroups.size) return
        if (orderedGroupIds.toSet() != currentGroups.mapTo(HashSet()) { it.id }) return
        val pinnedIds = setOf("", AppConfig.DEFAULT_SUBSCRIPTION_ID, FavouritesManager.GROUP_ID)
        val pinnedMoved = currentGroups.indices.any { index ->
            currentGroups[index].id in pinnedIds && orderedGroupIds[index] != currentGroups[index].id
        }
        if (pinnedMoved) return

        val byId = currentGroups.associateBy { it.id }
        _uiState.update { state ->
            state.copy(groups = orderedGroupIds.mapNotNull { byId[it] })
        }
        viewModelScope.launch(ioDispatcher) {
            try {
                val stored = MmkvManager.decodeSubsList()
                val reordered = orderedGroupIds.filter { it in stored }.toMutableList()
                // Keep any stored subscription the UI did not show, in its stored order.
                stored.filterTo(reordered) { it !in reordered }
                if (reordered != stored) {
                    MmkvManager.encodeSubsList(reordered)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to persist subscription tab order", error)
            }
        }
    }

    /** Deletes a subscription from the tab long-hold menu, then refreshes the tabs. */
    private fun deleteSubscription(groupId: String) {
        if (groupId.isEmpty() || groupId == AppConfig.DEFAULT_SUBSCRIPTION_ID ||
            FavouritesManager.isFavouritesGroup(groupId)
        ) return
        viewModelScope.launch(ioDispatcher) {
            try {
                com.v2ray.ang.handler.SettingsManager.removeSubscriptionWithDefault(groupId)
                com.v2ray.ang.handler.SettingsChangeManager.makeSetupGroupTab()
                setupGroupTab(forceRefresh = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to delete subscription: $groupId", error)
            }
        }
    }


    private fun deleteCurrentSubscription(groupId: String) {
        // Re-verify at confirm time: still the selected tab, still
        // exists, never Default/Favourites.
        if (groupId != uiState.value.selectedGroupId) return
        viewModelScope.launch(ioDispatcher) {
            try {
                val target = SubscriptionDeletion.currentTarget(
                    groupId, MmkvManager.decodeSubsList()
                ) ?: return@launch
                SettingsManager.removeSubscriptionWithDefault(target)
                SettingsChangeManager.makeSetupGroupTab()
                setupGroupTab(forceRefresh = true)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to delete current subscription", error)
            }
        }
    }

    private fun deleteAllSubscriptions() {
        viewModelScope.launch(ioDispatcher) {
            try {
                SubscriptionDeletion.allTargets(MmkvManager.decodeSubsList())
                    .forEach { SettingsManager.removeSubscriptionWithDefault(it) }
                SettingsChangeManager.makeSetupGroupTab()
                setupGroupTab(forceRefresh = true)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to delete all subscriptions", error)
            }
        }
    }

    /** Saves name/link edits from the tab long-hold menu and refreshes the tabs. */
    private fun editSubscription(action: MainAction.EditSubscription) {
        if (action.groupId.isEmpty() || action.groupId == AppConfig.DEFAULT_SUBSCRIPTION_ID ||
            FavouritesManager.isFavouritesGroup(action.groupId)
        ) return
        viewModelScope.launch(ioDispatcher) {
            try {
                val current = MmkvManager.decodeSubscription(action.groupId) ?: return@launch
                // Emergency is locked: name/link edits never apply.
                if (MmkvManager.isEmergencySubscription(current)) return@launch
                current.remarks = action.remarks
                current.url = com.v2ray.ang.util.Utils.cleanSubscriptionUrl(action.url)
                MmkvManager.encodeSubscription(action.groupId, current)
                com.v2ray.ang.handler.SettingsChangeManager.makeSetupGroupTab()
                setupGroupTab(forceRefresh = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to edit subscription: ${action.groupId}", error)
            }
        }
    }

    /**
     * Emergency Servers has no intermediate page: one tap immediately
     * switches the config list to the Emergency subscription tab (creating
     * the subscription first if needed, never staying on Default), then
     * syncs/adds its servers into that tab. Progress is the top-bar loading
     * state plus a fetching toast; the sync result is toasted at the end.
     */
    private fun syncEmergencyServers() {
        if (emergencySyncJob?.isActive == true) {
            toast(R.string.silco_emergency_fetching)
            return
        }
        emergencySyncJob = viewModelScope.launch {
            setLoading(true)
            toast(R.string.silco_emergency_fetching)
            try {
                // A leftover search filter would hide the synced servers.
                filterJob?.cancel()
                savedStateHandle[SEARCH_QUERY_KEY] = ""
                _uiState.update { it.copy(searchQuery = "") }
                // Create the subscription record first (no network), then
                // switch to its tab right away, before fetching servers.
                val emergencyId = withContext(ioDispatcher) {
                    SilcoConnect.ensureEmergencySubscription()
                }
                showEmergencyTab(emergencyId)
                val message = withContext(ioDispatcher) { SilcoConnect.syncEmergency(app) }
                // Reload groups/servers from the synced data and re-select
                // the Emergency tab in case a reload reset the selection.
                setupGroupTab(forceRefresh = true).join()
                showEmergencyTab(emergencyId)
                toast(message)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                LogUtil.e(AppConfig.TAG, "Failed to sync Emergency servers", error)
                runCatching { toastError(R.string.silco_emergency_none) }
            } finally {
                setLoading(false)
            }
        }
    }

    /**
     * Selects the Emergency tab as soon as it exists in the group list.
     * The DataChangeBus collector also reloads groups after subscription
     * writes and can cancel a setup job before the tab lands, so retry
     * the reload until the tab is present, then select it.
     */
    private suspend fun showEmergencyTab(emergencyId: String) {
        repeat(3) {
            if (uiState.value.groups.any { it.id == emergencyId }) {
                subscriptionIdChanged(emergencyId)
                return
            }
            setupGroupTab(forceRefresh = true).join()
        }
        if (uiState.value.groups.any { it.id == emergencyId }) {
            subscriptionIdChanged(emergencyId)
        }
    }

    fun subscriptionIdChanged(id: String) {
        if (_uiState.value.groups.none { it.id == id }) return
        mutableServerGroupState(id)
        if (uiState.value.selectedGroupId != id) {
            setSelectedSubscriptionId(id)
            _uiState.update { it.copy(selectedGroupId = id) }
        }
        selectedGroupLoadJob?.cancel()
        selectedGroupLoadJob = viewModelScope.launch(ioDispatcher) {
            try {
                updateGroupUi(id, loadGroup(id))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to load selected group: $id", error)
            }
        }
    }

    fun reloadAllGroups(groupIds: List<String>) {
        reloadJob?.cancel()
        reloadJob = viewModelScope.launch(preloadDispatcher) {
            // Heavy subs: reload only the visible tab and its pager
            // neighbours now; far groups just lose their cache and
            // reload fresh when selected. Reloading every group
            // decoded thousands of configs after every test/sort.
            val groups = uiState.value.groups.map { it.id }
            val selected = uiState.value.selectedGroupId
            val selectedIndex = groups.indexOf(selected)
            val near = buildList {
                if (selected in groupIds) add(selected)
                listOf(selectedIndex - 1, selectedIndex + 1)
                    .mapNotNull { groups.getOrNull(it) }
                    .filter { it in groupIds && it != selected }
                    .forEach { add(it) }
            }
            cacheMutex.withLock {
                groupIds.filter { it !in near }
                    .forEach { groupDataCache.remove(it) }
            }
            near.forEachIndexed { index, groupId ->
                ensureActive()
                if (index > 0) delay(32)
                updateGroupUi(groupId, loadGroup(groupId, forceRefresh = true))
            }
        }
    }

    fun filterConfig(keyword: String) {
        if (keyword == uiState.value.searchQuery) return
        savedStateHandle[SEARCH_QUERY_KEY] = keyword
        _uiState.update { it.copy(searchQuery = keyword) }
        filterJob?.cancel()
        filterJob = viewModelScope.launch(defaultDispatcher) {
            delay(300)
            // Current tab only; far groups apply the filter when
            // they load on selection. Filtering every cached heavy
            // group per keystroke was pure waste.
            val selected = uiState.value.selectedGroupId
            val servers = cacheMutex.withLock { groupDataCache[selected] }
            ensureActive()
            if (servers != null) updateGroupUi(selected, servers)
        }
    }

    fun updateSelectedGuid(guid: String) {
        setSelectServer(guid)
        _uiState.update { it.copy(selectedGuid = guid) }
    }

    fun refreshSelectedGuid() {
        _uiState.update { it.copy(selectedGuid = getSelectServer()) }
    }

    /** Star/unstar a config. No ping test and no sort is triggered;
     *  the virtual Favourites group appears/disappears with the
     *  first/last star, and the current tab is kept unless it was
     *  the Favourites group that just emptied. */
    private fun toggleFavourite(guid: String) {
        viewModelScope.launch(ioDispatcher) {
            FavouritesManager.toggle(guid)
            _uiState.update { it.copy(favouriteGuids = FavouritesManager.set()) }
            cacheMutex.withLock { groupDataCache.remove(FavouritesManager.GROUP_ID) }
            setupGroupTab(forceRefresh = true)
        }
    }

    /** Pin/unpin selected configs in the group where they were
     *  selected (All pins each in its own subscription). Pinned
     *  stay on top through sort/new configs; ping tests still run
     *  on them like the rest, they just never move. */
    private fun togglePinSelected(guids: List<String>, groupId: String) {
        if (guids.isEmpty()) return
        viewModelScope.launch(ioDispatcher) {
            val pinned = if (groupId.isEmpty()) {
                // All group: pin each config in its own group.
                val byGroup = guids.groupBy { guid ->
                    MmkvManager.decodeServerConfig(guid)?.subscriptionId.orEmpty()
                }
                byGroup.map { (ownGroup, ownGuids) ->
                    PinnedManager.toggle(ownGroup, ownGuids)
                }.any { it }
            } else {
                PinnedManager.toggle(groupId, guids)
            }
            // Re-apply stored order so pins jump to the top now.
            val affected = if (groupId.isEmpty()) {
                guids.mapNotNull {
                    MmkvManager.decodeServerConfig(it)?.subscriptionId
                }.toSet() + groupId
            } else setOf(groupId)
            affected.forEach { id ->
                if (id.isNotEmpty() &&
                    !FavouritesManager.isFavouritesGroup(id)
                ) {
                    MmkvManager.encodeServerList(
                        MmkvManager.decodeServerList(id), id
                    )
                }
                cacheMutex.withLock { groupDataCache.remove(id) }
                updateGroupUi(id, loadGroup(id, forceRefresh = true))
            }
            toast(
                getString(
                    if (pinned) R.string.silco_pinned_count
                    else R.string.silco_unpinned_count,
                    guids.size
                )
            )
        }
    }

    /** Move selected configs to another subscription (never a
     *  copy): profile subscriptionId changes and the GUID leaves
     *  its old list. Null target creates a new numbered SilcoNG
     *  subscription (same naming/counter as silcong:// imports).
     *  Locked system/Emergency profiles never move. */
    private fun moveSelected(guids: List<String>, targetGroupId: String?) {
        if (guids.isEmpty()) return
        viewModelScope.launch(ioDispatcher) {
            val movable = guids.distinct().filter { guid ->
                val profile = MmkvManager.decodeServerConfig(guid)
                profile != null && !MmkvManager.isShareLockedProfile(profile)
            }
            if (movable.isEmpty()) {
                toast(R.string.silco_emergency_locked)
                return@launch
            }
            val target = targetGroupId ?: run {
                val existing = MmkvManager.decodeSubscriptions()
                    .map { it.subscription.remarks }
                val lastUsed = MmkvManager.decodeSettingsInt(
                    AppConfig.CACHE_SILCO_SUB_LINK_COUNTER, 0
                )
                val (remarks, used) =
                    com.v2ray.ang.ui.mobile.SilcoSubLink.resolveImportName(
                        "", existing, lastUsed
                    )
                val guid = Utils.getUuid()
                MmkvManager.encodeSubscription(
                    guid,
                    SubscriptionItem(
                        remarks = remarks, url = "", enabled = true,
                        autoUpdate = false, isLocal = true
                    )
                )
                if (used != null) {
                    MmkvManager.encodeSettings(
                        AppConfig.CACHE_SILCO_SUB_LINK_COUNTER, used
                    )
                }
                guid
            }
            val oldGroups = mutableSetOf<String>()
            var moved = 0
            movable.forEach { guid ->
                val profile = MmkvManager.decodeServerConfig(guid)
                    ?: return@forEach
                val old = profile.subscriptionId
                    .ifBlank { AppConfig.DEFAULT_SUBSCRIPTION_ID }
                if (old == target) return@forEach
                oldGroups += old
                profile.subscriptionId = target
                MmkvManager.encodeServerConfig(guid, profile)
                val oldList = MmkvManager.decodeServerList(old)
                if (oldList.remove(guid)) {
                    MmkvManager.encodeServerList(oldList, old)
                }
                moved++
            }
            if (moved > 0) {
                // Keep the moved configs in their selected order
                // at the top of the destination.
                val targetList = MmkvManager.decodeServerList(target)
                val movedGuids = movable.filter { it in targetList }
                MmkvManager.encodeServerList(
                    (movedGuids + targetList.filter { it !in movedGuids })
                        .toMutableList(),
                    target
                )
                // Pins follow the config into its new group.
                PinnedManager.moveToGroup(movable, target)
                cacheMutex.withLock { groupDataCache.clear() }
                setupGroupTab(forceRefresh = true).join()
                subscriptionIdChanged(target)
            }
            toast(getString(R.string.silco_moved_count, moved))
        }
    }

    fun removeServerAndRefresh(guid: String, confirmedSystemDelete: Boolean = false) {
        val isSystem = MmkvManager.isSystemProfile(guid)
        if (isSystem && !confirmedSystemDelete) {
            // Bulk/menu paths never delete a system profile; only the
            // explicit confirmed trash tap does.
            toast(R.string.silco_system_locked)
            return
        }
        if (!isSystem && guid == uiState.value.selectedGuid) {
            toast(R.string.toast_action_not_allowed)
            return
        }
        if (isSystem) {
            // Never leave a running core pointing at a deleted
            // profile: cancel + disconnect its lane first. The
            // profile is recreated on the next connection.
            val remarks = MmkvManager.decodeServerConfig(guid)?.remarks
            SilcoConnect.cancelConnectJob()
            when (SilcoConnect.laneForRemarks(remarks)) {
                SilcoConnect.Lane.PSIPHON -> SilcoConnect.disconnectPsiphon(app)
                SilcoConnect.Lane.WARP -> SilcoConnect.disconnectWarp(app)
                else -> SilcoConnect.clear()
            }
        }
        viewModelScope.launch(ioDispatcher) {
            if (isSystem) MmkvManager.removeServer(guid, force = true)
            else removeServer(guid)
            cacheMutex.withLock { groupDataCache.clear() }
            setupGroupTab(forceRefresh = true).join()
            refreshSelectedGuid()
        }
    }

    private fun moveServer(action: MainAction.MoveServer) {
        val groupId = action.groupId
        val groupFlow = groupUiFlows[groupId] ?: return
        val current = groupFlow.value
        if (!current.canReorder(groupId, uiState.value.searchQuery)) return
        groupFlow.value = current.moveServer(action.fromGuid, action.toGuid) ?: return
        // Keep immediate D-pad feedback, but apply queued moves by GUID to the stored index.
        val previousPersistenceJob = serverOrderPersistenceJobs[groupId]
        serverOrderPersistenceJobs[groupId] = viewModelScope.launch {
            previousPersistenceJob?.join()
            val saved = withContext(ioDispatcher) {
                try {
                    val order = moveServerInGroup(groupId, action.fromGuid, action.toGuid)
                    cacheMutex.withLock {
                        val cached = groupDataCache.remove(groupId)?.associateBy { it.guid }
                        if (order != null && cached != null && order.size == cached.size && order.all(cached::containsKey)) {
                            groupDataCache[groupId] = order.map(cached::getValue)
                        }
                    }
                    // Let an in-flight All preload finish before invalidating its old order.
                    groupLoadMutexes[""]?.withLock {
                        cacheMutex.withLock { groupDataCache.remove("") }
                    }
                    order != null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    LogUtil.e(AppConfig.TAG, "Failed to save profile order for group: $groupId", error)
                    false
                }
            }
            if (serverOrderPersistenceJobs[groupId] == coroutineContext[Job]) {
                serverOrderPersistenceJobs.remove(groupId)
                if (!saved) setupGroupTab(forceRefresh = true)
            }
        }
    }

    // ---------- Testing ----------

    /**
     * Progress watchdog for a bulk batch: returns true only when
     * the batch is still current and no result/progress arrived
     * for the stall budget. Slow batches that keep producing
     * results are never cancelled for total elapsed time.
     */
    private suspend fun awaitBulkStall(requestId: String, onlyTcp: Boolean): Boolean {
        // Per-batch clock: another batch's progress neither keeps
        // this batch alive nor is reset by this batch starting.
        if (requestId !in bulkLastProgressAtMs) {
            bulkLastProgressAtMs[requestId] = System.currentTimeMillis()
        }
        while (testRequests.bulkById(requestId) != null) {
            delay(5_000L)
            if (testRequests.bulkById(requestId) == null) return false
            val lastProgress = bulkLastProgressAtMs[requestId]
                ?: System.currentTimeMillis()
            if (System.currentTimeMillis() - lastProgress >
                bulkTestStallMs(onlyTcp, SettingsManager.getRealDelayTestTimeoutMs())
            ) return true
        }
        return false
    }

    /** Aggregate "done / total" across all parallel batches. */
    private fun aggregateBulkProgress(): String {
        val bulks = testRequests.bulkSnapshot
        val total = bulks.sumOf { it.total }
        val done = bulks.sumOf {
            minOf(bulkProgressDoneById[it.id] ?: 0, it.total)
        }
        return "$done / $total"
    }

    /** Fresh per-batch bookkeeping for a just-registered batch. */
    private fun registerBulkBatch(request: MainTestRequests.Bulk) {
        bulkProgressDoneById[request.id] = 0
        bulkLastProgressAtMs[request.id] = System.currentTimeMillis()
    }

    /** GUIDs other running batches are probing right now. */
    private fun otherActiveBulkGuids(): Set<String> =
        testRequests.bulkSnapshot.flatMapTo(HashSet()) { it.guids }

    /**
     * A new manual test of [groupId] supersedes only that group's
     * previous batch: its worker is cancelled by request id, its
     * watchdog/pending results/progress are dropped, and every
     * other group's test keeps running untouched. The group's
     * scroll lock stays (the new batch re-locks it).
     */
    private fun supersedeBulkForGroup(groupId: String) {
        val previous = testRequests.bulkByGroup(groupId) ?: return
        testRequests.completeBulk(previous.id)
        bulkTestJobs.remove(previous.id)?.cancel()
        pendingTestResults.remove(previous.id)
        bulkProgressDoneById.remove(previous.id)
        bulkLastProgressAtMs.remove(previous.id)
        liveSortScrolledRequestIds.remove(previous.id)
        cancelPingService(previous.id)
    }

    /**
     * Explicit cancel-everything (ViewModel cleared). Starting a
     * manual test never calls this anymore: parallel per-group
     * batches must not stop each other.
     */
    fun cancelAllPing() {
        clearTestScrollLock()
        manualScrollLockGroups.clear()
        autoScrollLockGroups.clear()
        AutoRealDelay.cancelAll()
        bulkTestJobs.values.forEach { it.cancel() }
        bulkTestJobs.clear()
        bulkProgressDoneById.clear()
        bulkLastProgressAtMs.clear()
        liveSortScrolledRequestIds.clear()
        testRequests.cancelBulk()
        testRequests.invalidateCurrent()
        cancelPendingTestResults()
        resetTestStatus()
        cancelAllPingService()
    }

    private fun resetTestStatus() {
        _uiState.update {
            it.copy(
                isTesting = testRequests.isTesting,
                status = if (testRequests.isTesting) MainStatus.Testing
                else if (it.isRunning) MainStatus.Connected else MainStatus.Disconnected
            )
        }
    }

    /**
     * Manual test of the selected group (one subscription, All or
     * Favourites). Independent per-group batch: testing another
     * subscription right after starts a second batch beside this
     * one — neither stops, resets or unlocks the other; both
     * live-sort and stay pinned to their tops. Only retesting
     * this same group supersedes its own previous batch.
     */
    fun testAllRealPing(onlyTcp: Boolean = false) {
        val groupId = uiState.value.selectedGroupId
        val servers = currentServers()
        if (servers.isEmpty()) {
            return
        }
        val serverGuids = servers.map { it.guid }
        supersedeBulkForGroup(groupId)
        // TCP-only batch: UDP/complex/chained configs are skipped
        // by the worker, so their stored ping must not be reset
        // here either — untouched means untouched. Same for
        // configs another parallel batch is probing right now:
        // resetting them would wipe that batch's landed results.
        val otherActive = otherActiveBulkGuids()
        val resetGuids = (if (onlyTcp) {
            servers.filter {
                com.v2ray.ang.service.RealPingWorkerService
                    .isTcpProbeable(it.profile)
            }.mapTo(HashSet()) { it.guid }
        } else {
            serverGuids.toHashSet()
        }) - otherActive
        mutableServerGroupState(groupId).update { current ->
            current.copy(
                servers = current.servers.map { server ->
                    if (server.testDelayMillis == 0L ||
                        server.guid !in resetGuids
                    ) server
                    else server.copy(testDelayMillis = 0L)
                },
                rows = current.rows.map { row ->
                    if (row.testDelayMillis == 0L ||
                        row.guid !in resetGuids
                    ) row
                    else row.copy(testDelayMillis = 0L)
                }
            )
        }
        val request = testRequests.beginBulk(
            groupId, onlyTcp,
            total = serverGuids.size, guids = serverGuids
        )
        registerBulkBatch(request)
        val message = TestServiceMessage(
            key = AppConfig.MSG_MEASURE_CONFIG_START,
            subscriptionId = groupId,
            // Always explicit: the test service must never widen a
            // batch to a whole group or every server by fallback.
            serverGuids = serverGuids,
            onlyTcp = onlyTcp
        )
        _uiState.update {
            it.copy(
                isTesting = true,
                status = MainStatus.Testing
            )
        }
        lockManualTestScroll(groupId)
        bulkTestJobs[request.id] = viewModelScope.launch {
            withContext(ioDispatcher) {
                clearAllTestDelayResults(resetGuids.toList())
                cacheMutex.withLock {
                    groupDataCache[groupId]?.let { cached ->
                        groupDataCache[groupId] = cached.map { server ->
                            if (server.guid !in resetGuids || server.testDelayMillis == 0L) server
                            else server.copy(testDelayMillis = 0L)
                        }
                    }
                }
            }
            if (testRequests.bulkById(request.id) == null) return@launch
            sendMsg2TestService(message, request.id)
            // Watchdog: if the :tasks test process died without replying,
            // finish locally instead of showing "Testing" forever.
            // Progress-based and per-batch: a moving batch is never
            // cancelled, and a stalled batch cancels only itself —
            // the other subscriptions' tests keep running.
            if (awaitBulkStall(request.id, onlyTcp)) {
                LogUtil.e(AppConfig.TAG, "Bulk test watchdog fired for group $groupId; test service did not finish")
                cancelPingService(request.id)
                onTestsFinished(request.id, cancelled = true)
            }
        }
    }


    /**
     * Test All Subscriptions: every subscription in the app gets
     * its own real-delay batch and ALL of them start at the same
     * moment — no subscription's test waits behind another's.
     * Each batch is an independent CoreTestService worker with the
     * configured per-batch concurrency; results live-sort each
     * subscription as they land and every list stays pinned to
     * its top (scroll lock) until its own test ends. Virtual
     * groups (All / Favourites) are not subscriptions and are not
     * tested separately — their rows still update and sort live
     * from the owning subscription's results. A config indexed by
     * two subscriptions is probed once; its result sorts both.
     * Batches already running (manual per-subscription tests)
     * are never cancelled or restarted by this; their groups
     * are skipped and keep testing in parallel.
     */
    fun testAllSubscriptions() {
        // No cancelAllPing(): batches already running (the user
        // testing subscriptions one by one, an auto batch) keep
        // running; this only adds batches for groups not already
        // testing, all in parallel with them.
        val groupIds = uiState.value.groups.map { it.id }
            .filter { it.isNotEmpty() && !FavouritesManager.isFavouritesGroup(it) }
            .distinct()
        if (groupIds.isEmpty()) return
        val selectedGroupId = uiState.value.selectedGroupId
        _uiState.update { it.copy(isTesting = true, status = MainStatus.Testing) }
        val outerJobKey = "test-all-subscriptions-${System.nanoTime()}"
        bulkTestJobs[outerJobKey] = viewModelScope.launch {
            // Prepare every batch first (GUID lists off-main), then
            // fire them all back-to-back: simultaneous start.
            val prepared = withContext(ioDispatcher) {
                val seen = HashSet<String>()
                groupIds.mapNotNull { groupId ->
                    val guids = getServerGuidList(groupId)
                        .filter { seen.add(it) }
                    if (guids.isEmpty()) null else groupId to guids
                }
            }
            // A group already testing (manual batch started before
            // or while preparing) is left exactly as it is — never
            // superseded, reset or double-probed. Configs another
            // batch (e.g. a manual All test) is probing are not
            // re-probed or reset either; their results sort every
            // list holding them live.
            val otherActive = otherActiveBulkGuids()
            val batches = prepared.mapNotNull { (groupId, guids) ->
                if (testRequests.bulkByGroup(groupId) != null) {
                    lockManualTestScroll(groupId)
                    null
                } else {
                    val fresh = guids - otherActive
                    if (fresh.isEmpty()) {
                        lockManualTestScroll(groupId)
                        null
                    } else groupId to fresh
                }
            }
            if (batches.isEmpty()) {
                // Everything is already testing (or empty): the
                // running batches own the status and the locks.
                if (testRequests.bulkCount == 0) {
                    manualScrollLockGroups.toList().forEach {
                        manualScrollLockGroups.remove(it)
                        maybeClearTestScrollLock(it)
                    }
                    resetTestStatus()
                }
                bulkTestJobs.remove(outerJobKey)
                return@launch
            }
            val allGuids = batches.flatMap { it.second }
            // Reset shown pings in every loaded list at once.
            val reset = allGuids.toHashSet()
            groupUiFlows.values.forEach { flow ->
                flow.update { current ->
                    if (current.rows.none { it.guid in reset }) current
                    else current.copy(
                        servers = current.servers.map { server ->
                            if (server.guid in reset &&
                                server.testDelayMillis != 0L
                            ) server.copy(testDelayMillis = 0L) else server
                        },
                        rows = current.rows.map { row ->
                            if (row.guid in reset &&
                                row.testDelayMillis != 0L
                            ) row.copy(testDelayMillis = 0L) else row
                        }
                    )
                }
            }
            val requests = batches.map { (groupId, guids) ->
                testRequests.beginBulk(
                    groupId, onlyTcp = false,
                    total = guids.size, guids = guids
                ).also { registerBulkBatch(it) } to guids
            }
            // Every testing list pinned to its top, each with its
            // own lock id; the selected virtual group (All /
            // Favourites) pins too, its rows sort live.
            requests.forEach { (request, _) ->
                lockManualTestScroll(request.groupId)
            }
            lockManualTestScroll(selectedGroupId)
            withContext(ioDispatcher) {
                clearAllTestDelayResults(allGuids)
                cacheMutex.withLock {
                    groupDataCache.keys.toList().forEach { groupId ->
                        groupDataCache[groupId]?.let { cached ->
                            groupDataCache[groupId] = cached.map { server ->
                                if (server.guid in reset &&
                                    server.testDelayMillis != 0L
                                ) server.copy(testDelayMillis = 0L)
                                else server
                            }
                        }
                    }
                }
            }
            // Fire all batches now, none awaited: truly parallel.
            requests.forEach { (request, guids) ->
                sendMsg2TestService(
                    TestServiceMessage(
                        key = AppConfig.MSG_MEASURE_CONFIG_START,
                        subscriptionId = request.groupId,
                        serverGuids = guids,
                        onlyTcp = false
                    ),
                    request.id
                )
            }
            bulkTestJobs.remove(outerJobKey)
            // One watchdog per batch, each on its own progress
            // clock; a stalled batch cancels only itself, never
            // the other subscriptions' tests.
            requests.forEach { (request, _) ->
                bulkTestJobs[request.id] = viewModelScope.launch {
                    if (awaitBulkStall(request.id, onlyTcp = false)) {
                        LogUtil.e(
                            AppConfig.TAG,
                            "Parallel bulk test watchdog fired for " +
                                "group ${request.groupId}; test " +
                                "service did not finish"
                        )
                        cancelPingService(request.id)
                        onTestsFinished(request.id, cancelled = true)
                    }
                }
            }
        }
    }

    private fun cancelPendingTestResults() {
        testResultFlushJob?.cancel()
        testResultFlushJob = null
        pendingTestResults.clear()
    }

    fun testCurrentServerRealPing() {
        if (!uiState.value.isRunning) return
        _uiState.update { it.copy(isTesting = true, status = MainStatus.Testing) }
        testCurrentServerRealPingService("")
        viewModelScope.launch {
            delay(CURRENT_TEST_WATCHDOG_MS)
            if (uiState.value.isTesting && testRequests.bulk == null) {
                // Never silently fall back to "Connected": the
                // probe timed out, say so plainly.
                _uiState.update {
                    it.copy(
                        isTesting = false,
                        status = MainStatus.ConnectionTest(
                            ConnectionTestResult(
                                delayMillis = -1L,
                                errorMessage = getString(
                                    R.string.silco_connection_test_timeout
                                ),
                                country = null,
                                ipAddress = null
                            )
                        )
                    )
                }
            }
        }
    }

    private fun onTestsFinished(requestId: String, cancelled: Boolean = false) {
        val request = testRequests.completeBulk(requestId) ?: return
        // Only this batch's bookkeeping goes; parallel batches keep
        // their progress, watchdog clock, pending results and lock.
        bulkTestJobs.remove(requestId)
        bulkProgressDoneById.remove(requestId)
        bulkLastProgressAtMs.remove(requestId)
        liveSortScrolledRequestIds.remove(requestId)
        pendingTestResults.remove(requestId)
        // Another batch still probing these configs (e.g. a manual
        // All test beside this subscription's test) keeps sorting
        // this list live, so its scroll lock stays until the last
        // batch ends instead of unlocking mid-sort.
        val stillProbingThese = testRequests.bulkSnapshot.any { other ->
            other.guids.any { it in request.guids }
        }
        if (!stillProbingThese) {
            manualScrollLockGroups.remove(request.groupId)
            maybeClearTestScrollLock(request.groupId)
        }
        val lastBatch = testRequests.bulkCount == 0
        // The service may have saved results that the UI hasn't flushed yet.
        if (cancelled && lastBatch) cancelPendingTestResults()
        resetTestStatus()
        // Parallel batches: reloading every group as each one ends
        // would thrash the lists still testing live. Reload once,
        // when the last subscription finishes.
        if (lastBatch) {
            // Release manual locks with no batch of their own
            // (selected All/Favourites pinned by Test All
            // Subscriptions, groups skipped as already testing).
            // Auto-owned locks stay until their batch ends.
            manualScrollLockGroups.toList().forEach {
                manualScrollLockGroups.remove(it)
                maybeClearTestScrollLock(it)
            }
            viewModelScope.launch(ioDispatcher) {
                cacheMutex.withLock { groupDataCache.clear() }
                reloadAllGroups(_uiState.value.groups.map { it.id })
            }
        }
        // Manual test finished or cancelled: the group reordered
        // live best-first; jump to its top in every section
        // (main/Emergency/every sub, list and grid alike). Not
        // while another batch still probes these configs: the
        // reload inside would reset the list mid-test.
        if (request.groupId == _uiState.value.selectedGroupId &&
            !stillProbingThese
        ) {
            scrollSortedGroupToTop(request.groupId)
        }
    }

    /** Pin [groupId]'s list for a manual batch (additive: other
     *  groups' locks and lock ids are untouched). */
    private fun lockManualTestScroll(groupId: String) {
        manualScrollLockGroups += groupId
        lockTestScrollToTop(groupId)
    }

    private fun lockTestScrollToTop(groupId: String) =
        lockTestScrollToTop(setOf(groupId))

    private fun lockTestScrollToTop(groupIds: Set<String>) {
        _uiState.update {
            // Union, never replace: starting one group's test must
            // not unlock another group testing in parallel. Groups
            // already locked keep their lock id, so their list is
            // not re-pinned (and a manual scroll override there
            // survives) when a new group's test starts.
            val ids = it.testScrollLockIds.toMutableMap()
            groupIds.forEach { groupId ->
                if (groupId !in ids) ids[groupId] = System.nanoTime()
            }
            val locked = it.testScrollLockGroupIds + groupIds
            it.copy(
                testScrollLockGroupId = locked.firstOrNull(),
                testScrollLockGroupIds = locked,
                testScrollLockId = ids.values.maxOrNull() ?: 0L,
                testScrollLockIds = ids
            )
        }
    }

    /**
     * Unlock [groupId] only when nothing still owns its lock: no
     * manual batch for the group and no auto batch for it. One
     * test finishing never unlocks another test's list.
     */
    private fun maybeClearTestScrollLock(groupId: String) {
        if (testRequests.bulkByGroup(groupId) != null) return
        if (groupId in autoScrollLockGroups) return
        if (groupId in manualScrollLockGroups) return
        clearTestScrollLock(groupId)
    }

    private fun clearTestScrollLock(groupId: String? = null) {
        _uiState.update {
            when {
                groupId == null -> it.copy(
                    testScrollLockGroupId = null,
                    testScrollLockGroupIds = emptySet(),
                    testScrollLockIds = emptyMap()
                )
                // Parallel batches: only this subscription unlocks;
                // the rest stay pinned until their own test ends.
                groupId in it.testScrollLockGroupIds ||
                    groupId in it.testScrollLockIds -> {
                    val remaining = it.testScrollLockGroupIds - groupId
                    it.copy(
                        testScrollLockGroupId = remaining.firstOrNull(),
                        testScrollLockGroupIds = remaining,
                        testScrollLockIds = it.testScrollLockIds - groupId
                    )
                }
                it.testScrollLockGroupId == groupId ->
                    it.copy(testScrollLockGroupId = null)
                else -> it
            }
        }
    }

    /** Reload [groupId] in its new sorted order and scroll its
     *  list straight to the first config (instant scrollToItem,
     *  no animation, so no jank on weak phones). */
    private fun scrollSortedGroupToTop(groupId: String) {
        viewModelScope.launch(ioDispatcher) {
            runCatching {
                updateGroupUi(groupId, loadGroup(groupId, forceRefresh = true))
                val first = mutableServerGroupState(groupId)
                    .value.rows.firstOrNull()?.guid ?: return@runCatching
                val target = LocateTarget(groupId, first, System.nanoTime())
                _uiState.update { it.copy(locateTarget = target) }
            }.onFailure {
                LogUtil.e(AppConfig.TAG, "Scroll to sorted top failed", it)
            }
        }
    }

    fun triggerLocateSelectedServer() {
        val selected = getSelectServer() ?: return
        locateServer(selected)
    }

    /** Navigate to [guid]'s subscription tab and scroll it into view. */
    fun locateServer(guid: String) {
        viewModelScope.launch(ioDispatcher) {
            val selected = guid
            val profile = decodeServerConfig(selected) ?: return@launch
            val groupId = locateProfileGroupId(profile.subscriptionId, uiState.value.groups) ?: return@launch
            updateGroupUi(groupId, loadGroup(groupId))
            if (_uiState.value.selectedGroupId != groupId) {
                setSelectedSubscriptionId(groupId)
            }
            val target = LocateTarget(groupId, selected)
            _uiState.update {
                it.copy(selectedGroupId = groupId, locateTarget = target)
            }
        }
    }

    private fun consumeLocateTarget(target: LocateTarget) {
        _uiState.update { state ->
            if (state.locateTarget == target) state.copy(locateTarget = null) else state
        }
    }

    // ---------- Running state ----------
    private fun updateRunningState(running: Boolean, clearTestingText: Boolean = true) {
        if (!running || clearTestingText) testRequests.invalidateCurrent()
        _uiState.update { state ->
            state.copy(
                isRunning = running,
                isTesting = testRequests.isTesting,
                status = if (!clearTestingText && state.isRunning == running) state.status
                else if (running) MainStatus.Connected else MainStatus.Disconnected
            )
        }
    }

    override fun onCleared() {
        AutoRealDelay.onGroupSorted = null
        AutoRealDelay.onBatchStarted = null
        emergencySyncJob?.cancel()
        setupGroupJob?.cancel()
        preloadJob?.cancel()
        selectedGroupLoadJob?.cancel()
        reloadJob?.cancel()
        filterJob?.cancel()
        cancelAllPing()
        unregisterServiceReceiver()
        super.onCleared()
    }

    // ---------- Encapsulated Storage Helpers ----------
    private fun getSelectedSubscriptionId(): String =
        MmkvManager.decodeSettingsString(AppConfig.CACHE_SUBSCRIPTION_ID, "").orEmpty()

    private fun setSelectedSubscriptionId(id: String) {
        MmkvManager.encodeSettings(AppConfig.CACHE_SUBSCRIPTION_ID, id)
    }

    private fun getSelectServer(): String? =
        MmkvManager.getSelectServer()

    private fun setSelectServer(guid: String) {
        MmkvManager.setSelectServer(guid)
    }

    private fun getConfirmRemove(): Boolean =
        MmkvManager.decodeSettingsBool(AppConfig.PREF_CONFIRM_REMOVE, false)

    private fun getDoubleColumnDisplay(): Boolean =
        MmkvManager.decodeSettingsBool(AppConfig.PREF_DOUBLE_COLUMN_DISPLAY, false)

    private fun decodeServerConfig(guid: String): ProfileItem? =
        MmkvManager.decodeServerConfig(guid)

    private fun decodeAffiliationInfo(guid: String): ServerAffiliationInfo? =
        MmkvManager.decodeServerAffiliationInfo(guid)

    private fun decodeSubscription(id: String) =
        MmkvManager.decodeSubscription(id)

    private fun removeServer(guid: String) =
        MmkvManager.removeServer(guid)

    private fun removeAllServer(): Int =
        MmkvManager.removeAllServer()

    private fun removeInvalidServer(guid: String): Int =
        MmkvManager.removeInvalidServer(guid)

    private fun moveServerInGroup(groupId: String, fromGuid: String, toGuid: String) =
        MmkvManager.moveServerInGroup(groupId, fromGuid, toGuid)

    private fun clearAllTestDelayResults(guids: List<String>) =
        MmkvManager.clearAllTestDelayResults(guids)

    private fun getSubsList(): List<String> =
        MmkvManager.decodeSubsList()

    private fun initAssets() {
        SettingsManager.initAssets(app, app.assets)
    }

    private fun syncSubscriptions() {
        SubscriptionUpdater.sync(app)
    }

    private fun getSubscriptions(): List<SubscriptionCache> {
        val result = mutableListOf<SubscriptionCache>()
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_GROUP_ALL_DISPLAY)) {
            result += SubscriptionCache(
                guid = "",
                subscription = SubscriptionItem().apply {
                    remarks = getString(R.string.filter_config_all)
                }
            )
        }
        result += MmkvManager.decodeSubscriptions()
        // Virtual Favourites group: only while a starred config
        // exists, always immediately after Default.
        if (FavouritesManager.hasAny()) {
            val favourites = SubscriptionCache(
                guid = FavouritesManager.GROUP_ID,
                subscription = SubscriptionItem().apply {
                    remarks = getString(R.string.silco_favourites_group)
                    isLocal = true
                }
            )
            val defaultIndex = result.indexOfFirst {
                it.guid == AppConfig.DEFAULT_SUBSCRIPTION_ID
            }
            if (defaultIndex >= 0) result.add(defaultIndex + 1, favourites)
            else result.add(if (result.firstOrNull()?.guid.isNullOrEmpty()) 1 else 0, favourites)
        }
        return result
    }

    private fun getServerGuidList(groupId: String): List<String> = when {
        groupId.isEmpty() -> PinnedManager.applyOrder(
            groupId, MmkvManager.decodeAllServerList()
        )
        FavouritesManager.isFavouritesGroup(groupId) -> FavouritesManager.list()
        else -> PinnedManager.applyOrder(
            groupId, MmkvManager.decodeServerList(groupId)
        )
    }

    private fun removeInvalidServersInGroup(groupId: String): Int =
        if (groupId.isEmpty()) {
            MmkvManager.removeInvalidServer("")
        } else {
            getServerGuidList(groupId).sumOf { MmkvManager.removeInvalidServer(it) }
        }

    private fun sortByTestResultsForSub(subId: String) {
        AngConfigManager.sortByTestResultsForSub(subId)
    }

    private fun importBatchConfigFromText(
        server: String?,
        subscriptionId: String,
        updateUI: Boolean
    ): Pair<Int, Int> = AngConfigManager.importBatchConfig(server, subscriptionId, updateUI)


    private fun shareNonCustomConfigsToClipboard(guids: List<String>): Int =
        AngConfigManager.shareNonCustomConfigsToClipboard(app, guids)

    private fun share2QRCode(guid: String): Bitmap? =
        AngConfigManager.share2QRCode(guid)

    private fun sendMsg2TestService(msg: TestServiceMessage, requestId: String? = null) {
        MessageHelper.sendMsg2TestService(app, msg, requestId)
    }

    /** Cancel exactly one batch in the test service, by request
     *  id; every other subscription's test keeps running. */
    private fun cancelPingService(requestId: String) {
        sendMsg2TestService(
            TestServiceMessage(key = AppConfig.MSG_MEASURE_CONFIG_CANCEL),
            requestId
        )
    }

    /** Explicit cancel-all: stops the whole test service. */
    private fun cancelAllPingService() {
        sendMsg2TestService(
            TestServiceMessage(key = AppConfig.MSG_MEASURE_CONFIG_CANCEL)
        )
    }

    private fun testCurrentServerRealPingService(requestId: String) {
        MessageHelper.sendMsg2ServiceForResult(app, AppConfig.MSG_MEASURE_DELAY, requestId) { handled ->
            if (!handled) {
                viewModelScope.launch {
                    _uiState.update { it.copy(isTesting = false) }
                }
            }
        }
    }

    // ---------- Factory ----------
    class Factory(private val application: Application) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
            if (modelClass.isAssignableFrom(MainViewModel::class.java)) {
                return MainViewModel(application, extras.createSavedStateHandle()) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class")
        }
    }

    private companion object {
        const val SEARCH_QUERY_KEY = "main_search_query"
        const val TEST_RESULT_FLUSH_INTERVAL_MS = 120L
        const val CURRENT_TEST_WATCHDOG_MS = 30_000L
        const val DATA_CHANGE_DEBOUNCE_MS = 350L
    }
}
