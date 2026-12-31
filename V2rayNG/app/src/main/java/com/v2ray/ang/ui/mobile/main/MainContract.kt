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
    val testScrollLockId: Long = 0L,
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

/** Main-thread request ownership; a late reply must not complete a newer test. */
internal class MainTestRequests {
    data class Bulk(val id: String, val groupId: String, val onlyTcp: Boolean = false)

    private var current: String? = null
    var bulk: Bulk? = null
        private set
    val isTesting: Boolean get() = current != null || bulk != null

    fun beginCurrent(): String = UUID.randomUUID().toString().also { current = it }

    fun completeCurrent(id: String): Boolean {
        if (id != current) return false
        current = null
        return true
    }

    fun invalidateCurrent() {
        current = null
    }

    fun beginBulk(groupId: String, onlyTcp: Boolean = false): Bulk =
        Bulk(UUID.randomUUID().toString(), groupId, onlyTcp).also { bulk = it }

    fun completeBulk(id: String): Bulk? {
        val request = bulk?.takeIf { it.id == id } ?: return null
        bulk = null
        return request
    }

    fun cancelBulk() {
        bulk = null
    }
}
