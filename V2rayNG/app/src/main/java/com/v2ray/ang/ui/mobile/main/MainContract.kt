package com.v2ray.ang.ui.mobile.main

import android.graphics.Bitmap
import com.v2ray.ang.dto.ConnectionTestResult
import com.v2ray.ang.dto.GroupMapItem
import com.v2ray.ang.dto.LocateTarget
import com.v2ray.ang.dto.RealPingResult
import com.v2ray.ang.dto.entities.ProfileItem
import java.util.UUID

/** Locale-neutral state formatted only when it reaches the main UI. */
sealed interface MainStatus {
    data object Disconnected : MainStatus
    data object Connected : MainStatus
    data object Testing : MainStatus
    data class TestProgress(val progress: String) : MainStatus
    data class ConnectionTest(val result: ConnectionTestResult) : MainStatus
}

/**
 * Main UI state
 */
data class MainUiState(
    val groups: List<GroupMapItem> = emptyList(),
    val selectedGroupId: String = "",
    val selectedGuid: String? = null,
    val isRunning: Boolean = false,
    val isTesting: Boolean = false,
    val status: MainStatus = MainStatus.Disconnected,
    val searchQuery: String = "",
    val locateTarget: LocateTarget? = null,
    // Test scroll lock: while a bulk/auto test runs on this group,
    // its list is pinned to the top (results rise live) unless the
    // user scrolls manually. Id distinguishes successive tests.
    val testScrollLockGroupId: String? = null,
    // Parallel tests (Test All Subscriptions, or the user testing
    // several subscriptions one by one): every testing list is
    // pinned to its top at once, not just the selected one. The
    // per-group lock id means starting/finishing one group's test
    // never re-pins or unlocks another group's list.
    val testScrollLockGroupIds: Set<String> = emptySet(),
    val testScrollLockId: Long = 0L,
    val testScrollLockIds: Map<String, Long> = emptyMap(),
    val confirmRemove: Boolean = false,
    val doubleColumnDisplay: Boolean = false,
    val shareQRCodeBitmap: Bitmap? = null,
    val favouriteGuids: Set<String> = emptySet(),
    // Groups backed by a local subscription, computed while loading
    // groups off the main thread; the main screen used to decode
    // every subscription from MMKV in composition to derive this.
    val localGroupIds: Set<String> = emptySet()
)

/**
 * All possible user interaction intents
 */
sealed interface MainAction {
    data object Initialize : MainAction
    data object RefreshGroups : MainAction
    data object ToggleService : MainAction
    data object TestCurrentServer : MainAction
    data object TestAllServers : MainAction
    data object TestRealAllServers : MainAction
    /** Real-delay test of every subscription, all in parallel. */
    data object TestAllSubscriptions : MainAction
    data object RemoveAllServers : MainAction
    data object RemoveDuplicateServers : MainAction
    data object RemoveInvalidServers : MainAction
    data class DeleteCurrentSubscription(val groupId: String) : MainAction
    data object DeleteAllSubscriptions : MainAction
    data object SortByTestResults : MainAction
    data object UpdateSubscriptions : MainAction
    data object ExportAll : MainAction
    /** Copy the link of exactly [groupId] (the tab at tap time). */
    data class ExportSubscription(val groupId: String) : MainAction

    data class ImportQRcode(val destinationId: String? = null) : MainAction
    data class ImportClipboard(val destinationId: String? = null) : MainAction
    data class ImportConfigLocal(val destinationId: String? = null) : MainAction
    data object ImportSubscriptionLinks : MainAction
    data object ConnectPsiphon : MainAction
    data object ConnectWarp : MainAction
    data object ConnectSmart : MainAction

    /** Modes-dialog Save: switch the connection mode, tearing the
     *  previous tunnel down first when one is up/connecting.
     *  Smart/WARP/Psiphon auto-connect; Default stays manual. */
    data class ChangeConnectionMode(
        val mode: com.v2ray.ang.core.SilcoConnect.Mode
    ) : MainAction

    /** Sync the Emergency subscription and show its tab in the config list. */
    data object SyncEmergencyServers : MainAction
    data object DisconnectSilco : MainAction
    data class ImportManually(
        val type: Int,
        val destinationId: String? = null
    ) : MainAction
    data object RestartService : MainAction
    data object LocateSelectedServer : MainAction

    data class SelectGroup(val groupId: String) : MainAction
    data class ReorderGroups(val orderedGroupIds: List<String>) : MainAction
    data class DeleteSubscription(val groupId: String) : MainAction
    data class EditSubscription(val groupId: String, val remarks: String, val url: String) : MainAction
    data class SelectServer(val guid: String) : MainAction
    data class ToggleFavourite(val guid: String) : MainAction
    /** Pin/unpin the selected configs inside [groupId] (the tab
     *  where they were selected). */
    data class TogglePinSelected(
        val guids: List<String>,
        val groupId: String
    ) : MainAction
    /** Move selected configs to [targetGroupId]; null creates a
     *  new numbered SilcoNG subscription and moves them there. */
    data class MoveSelected(
        val guids: List<String>,
        val targetGroupId: String?
    ) : MainAction
    /** [confirmedSystemDelete] is true only after the mandatory
     *  confirmation dialog for a locked system profile. */
    data class RemoveServer(
        val guid: String,
        val confirmedSystemDelete: Boolean = false
    ) : MainAction
    data class EditServer(val guid: String, val profile: ProfileItem) : MainAction
    data class Search(val query: String) : MainAction
    data class ShareQRCode(val guid: String) : MainAction
    data class ShareClipboard(val guid: String) : MainAction
    data class ShareFullContent(val guid: String) : MainAction
    data object DismissQRCodeDialog : MainAction

    data class ImportBatchConfig(
        val configText: String,
        val destinationId: String? = null
    ) : MainAction

    data class LocateHandled(val target: LocateTarget) : MainAction
    data class MoveServer(val groupId: String, val fromGuid: String, val toGuid: String) : MainAction
    data class ExportSelected(val guids: List<String>) : MainAction
    data class DeleteSelected(
        val guids: List<String>,
        val confirmedSystemDelete: Boolean = false
    ) : MainAction
    data class TestSelected(
        val guids: List<String>,
        val groupId: String
    ) : MainAction
    data object Exit : MainAction
}

/**
 * Events received from background V2Ray Core and Test services
 */
sealed class MainServiceEvent {
    data object StateRunning : MainServiceEvent()
    data object StateNotRunning : MainServiceEvent()
    data object StateStartSuccess : MainServiceEvent()
    data class StateStartFailure(val message: String? = null) : MainServiceEvent()
    data object StateStopSuccess : MainServiceEvent()
    data class MeasureDelayResult(val result: ConnectionTestResult, val requestId: String) : MainServiceEvent()
    data class MeasureDelayCancelled(val requestId: String) : MainServiceEvent()
    data class MeasureConfigSuccess(val result: RealPingResult, val requestId: String) : MainServiceEvent()
    data class MeasureConfigNotify(val progress: String, val requestId: String) : MainServiceEvent()
    data class MeasureConfigFinish(val requestId: String) : MainServiceEvent()
    data class MeasureConfigCancelled(val requestId: String) : MainServiceEvent()
    data object SubUpdateFinish : MainServiceEvent()
}

/**
 * Main-thread request ownership; a late reply must not complete a
 * newer test. Bulk batches are per-group and independent: batches
 * for different groups run in parallel and never cancel, replace
 * or complete each other (Test All Subscriptions, or the user
 * testing several subscriptions one by one). Only a new batch for
 * the SAME group supersedes that group's previous batch.
 */
internal class MainTestRequests {
    data class Bulk(
        val id: String,
        val groupId: String,
        val onlyTcp: Boolean = false,
        /** Configs in this batch; aggregate progress across batches. */
        val total: Int = 0,
        /** GUIDs this batch probes, so another batch starting in
         *  parallel never resets this batch's in-flight results. */
        val guids: List<String> = emptyList()
    )

    private var current: String? = null
    private val bulks = linkedMapOf<String, Bulk>()
    val bulk: Bulk? get() = bulks.values.firstOrNull()
    val bulkCount: Int get() = bulks.size
    val bulkSnapshot: List<Bulk> get() = bulks.values.toList()
    fun bulkById(id: String): Bulk? = bulks[id]
    fun bulkByGroup(groupId: String): Bulk? =
        bulks.values.firstOrNull { it.groupId == groupId }
    val isTesting: Boolean get() = current != null || bulks.isNotEmpty()

    fun beginCurrent(): String = UUID.randomUUID().toString().also { current = it }

    fun completeCurrent(id: String): Boolean {
        if (id != current) return false
        current = null
        return true
    }

    fun invalidateCurrent() {
        current = null
    }

    fun beginBulk(
        groupId: String,
        onlyTcp: Boolean = false,
        total: Int = 0,
        guids: List<String> = emptyList()
    ): Bulk {
        // Same group only: the previous batch for this group is
        // superseded (its late replies no longer complete anything).
        // Other groups' batches are untouched and keep running.
        bulks.values.filter { it.groupId == groupId }
            .forEach { bulks.remove(it.id) }
        return Bulk(UUID.randomUUID().toString(), groupId, onlyTcp, total, guids)
            .also { bulks[it.id] = it }
    }

    fun completeBulk(id: String): Bulk? = bulks.remove(id)

    fun cancelBulk() {
        bulks.clear()
    }
}
