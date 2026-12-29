package com.v2ray.ang.vm

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.extension.moveItem
import com.v2ray.ang.handler.DataChangeBus
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.QRCodeDecoder
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class SubscriptionsViewModel private constructor(application: Application, loadImmediately: Boolean) : BaseViewModel(application) {
    constructor(application: Application) : this(application, true)

    companion object {
        internal val deferredLoadFactory = viewModelFactory {
            initializer { SubscriptionsViewModel(checkNotNull(this[APPLICATION_KEY]), loadImmediately = false) }
        }
    }

    private var qrCodeJob: Job? = null
    private val _qrCode = MutableStateFlow<Bitmap?>(null)
    internal val qrCode = _qrCode.asStateFlow()
    private val subscriptions: MutableList<SubscriptionCache> =
        if (loadImmediately) MmkvManager.decodeSubscriptions().toMutableList() else mutableListOf()

    private val _subsFlow = MutableStateFlow(subscriptions.toList())
    val subsFlow: StateFlow<List<SubscriptionCache>> = _subsFlow.asStateFlow()
    private val storage = Mutex()

    init {
        // Live refresh: sub/server writes from any section (Emergency sync,
        // import, main-screen tab menu) update this list immediately.
        val initialRevision = DataChangeBus.changes.value.revision
        viewModelScope.launch {
            DataChangeBus.changes
                .dropWhile { it.revision <= initialRevision }
                .collectLatest { change ->
                    if (change.reason == DataChangeBus.Reason.SELECTION) return@collectLatest
                    delay(350)
                    reloadInBackground()
                }
        }
    }

    internal fun reloadInBackground() = editStoredList("reload") { reload() }

    internal fun setEnabled(subId: String, enabled: Boolean) = editStoredList("set enabled", subId) {
        val current = MmkvManager.decodeSubscription(subId) ?: return@editStoredList
        update(subId, current.copy(enabled = enabled))
    }

    internal fun moveById(fromId: String, toId: String) = editStoredList("move", fromId) {
        move(subscriptions.indexOfFirst { it.guid == fromId }, subscriptions.indexOfFirst { it.guid == toId })
    }

    internal fun removeInBackground(subId: String) = editStoredList("remove", subId) {
        // Deleting the last group can create a replacement Default group.
        if (remove(subId)) reload()
    }

    private fun editStoredList(operation: String, id: String? = null, edit: () -> Unit) =
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                // An edit queued before an onResume reload must be visible to that reload.
                storage.withLock { withContext(Dispatchers.IO) { edit() } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Subscription list: $operation failed (group=$id)", e)
                toastError(R.string.toast_failure)
            }
        }

    fun getAll(): List<SubscriptionCache> = subscriptions.toList()

    fun reload() {
        subscriptions.clear()
        subscriptions.addAll(MmkvManager.decodeSubscriptions())
        _subsFlow.value = subscriptions.toList()
    }

    fun remove(subId: String): Boolean {
        // Single delete protects Default/Emergency exactly like
        // bulk delete does.
        val target = subscriptions.firstOrNull { it.guid == subId }
        if (subId == AppConfig.DEFAULT_SUBSCRIPTION_ID ||
            MmkvManager.isEmergencySubscription(target?.subscription)
        ) return false
        val changed = subscriptions.removeAll { it.guid == subId }
        if (changed) {
            SettingsManager.removeSubscriptionWithDefault(subId)
            SettingsChangeManager.makeSetupGroupTab()
        }
        _subsFlow.value = subscriptions.toList()
        return changed
    }

    fun update(subId: String, item: SubscriptionItem) {
        val idx = subscriptions.indexOfFirst { it.guid == subId }
        if (idx >= 0) {
            subscriptions[idx] = SubscriptionCache(subId, item)
            MmkvManager.encodeSubscription(subId, item)
        }
        _subsFlow.value = subscriptions.toList()
    }

    internal fun shareQRCode(url: String) {
        if (MmkvManager.isShareLockedSubscriptionUrl(url)) {
            toastError(R.string.silco_emergency_locked); return
        }
        dismissQRCode()
        qrCodeJob = viewModelScope.launch {
            val bitmap = withContext(Dispatchers.Default) { QRCodeDecoder.createQRCode(url) }
            if (bitmap == null) toastError(R.string.toast_failure)
            _qrCode.value = bitmap
        }
    }

    fun shareClipboard(url: String) {
        if (url.isBlank()) {
            toastError(R.string.toast_failure); return
        }
        if (MmkvManager.isShareLockedSubscriptionUrl(url)) {
            toastError(R.string.silco_emergency_locked); return
        }
        Utils.setClipboard(app, url)
        toastSuccess(R.string.toast_success)
    }

    internal fun dismissQRCode() {
        qrCodeJob?.cancel()
        qrCodeJob = null
        _qrCode.value = null
    }

    fun move(fromPosition: Int, toPosition: Int) {
        if (subscriptions.moveItem(fromPosition, toPosition)) {
            MmkvManager.encodeSubsList(subscriptions.mapTo(mutableListOf()) { it.guid })
            SettingsChangeManager.makeSetupGroupTab()
            _subsFlow.value = subscriptions.toList()
        }
    }

    fun updateSubscriptionsOnly(subId: String? = null) {
        SubscriptionUpdateViewModel(app).updateSubscriptionsOnly(
            subId = subId,
            onLoadingStateChanged = { loading -> setLoading(loading) },
            onUpdated = { reload() }
        )
    }

    /** Selected subs in ONE batch call (see SubscriptionUpdateViewModel). */
    fun updateSubscriptionsOnly(subIds: List<String>) {
        if (subIds.isEmpty()) return
        SubscriptionUpdateViewModel(app).updateSubscriptionsOnly(
            subIds = subIds,
            onLoadingStateChanged = { loading -> setLoading(loading) },
            onUpdated = { reload() }
        )
    }

    /**
     * Bulk delete: Emergency and Default are never removed here,
     * whatever the caller selected. Returns how many were deleted.
     */
    fun removeBulk(subIds: Collection<String>): Int {
        val deletable = subscriptions.filter {
            it.guid in subIds &&
                it.guid != AppConfig.DEFAULT_SUBSCRIPTION_ID &&
                !MmkvManager.isEmergencySubscription(it.subscription)
        }.map { it.guid }
        deletable.forEach { remove(it) }
        if (deletable.isNotEmpty()) reload()
        return deletable.size
    }
}
