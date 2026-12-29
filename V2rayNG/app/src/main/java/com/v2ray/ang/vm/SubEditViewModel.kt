package com.v2ray.ang.vm

import android.app.Application
import android.text.TextUtils
import androidx.lifecycle.viewModelScope
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.SubscriptionUpdater
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class SubscriptionEditError { Url, Interval }

internal fun SubscriptionItem.invalidSettings(): SubscriptionEditError? = when {
    url.isNotEmpty() && (!Utils.isValidUrl(url) || (!allowInsecureUrl && !Utils.isValidSubUrl(url))) -> SubscriptionEditError.Url
    autoUpdate && updateInterval < AppConfig.SUBSCRIPTION_MIN_INTERVAL_MINUTES -> SubscriptionEditError.Interval
    else -> null
}

internal fun SubscriptionItem.withSubscriptionMetadata(current: SubscriptionItem): SubscriptionItem =
    copy(
        addedTime = current.addedTime,
        lastUpdated = current.lastUpdated,
        usageInfo = current.usageInfo,
        lastConnectedAt = current.lastConnectedAt,
        lastConnectedConfig = current.lastConnectedConfig,
        lastConnectedGuid = current.lastConnectedGuid,
    )

class SubEditViewModel(application: Application) : BaseViewModel(application) {

    sealed interface SubEditViewModelEvent : ViewModelEvent {
        object SaveSuccess : SubEditViewModelEvent
        object DeleteSuccess : SubEditViewModelEvent
    }

    fun getProfileSuggestions(): List<String> {
        return SettingsManager.getProfileRemarks(
            excludeConfigTypes = setOf(
                EConfigType.CUSTOM,
                EConfigType.CUSTOM_OUTBOUND,
                EConfigType.POLICYGROUP,
                EConfigType.PROXYCHAIN,
            )
        )
    }

    fun loadSubscription(subId: String): SubscriptionItem {
        val item = MmkvManager.decodeSubscription(subId) ?: SubscriptionItem()
        // Emergency edit shows no URL, ever (pre-migration records too);
        // saveSubscription already refuses Emergency saves.
        if (MmkvManager.isEmergencySubscription(item)) {
            return item.copy(url = "", userAgent = "", requestHeaders = "")
        }
        return item
    }

    fun saveSubscription(editSubId: String, rawItem: SubscriptionItem) {
        if (MmkvManager.isEmergencySubscription(MmkvManager.decodeSubscription(editSubId))) return
        val subItem = rawItem.copy(url = Utils.cleanSubscriptionUrl(rawItem.url))
        if (TextUtils.isEmpty(subItem.remarks) || subItem.invalidSettings() != null) return

        // A new sub needs its real GUID before encoding/scheduling:
        // syncOne("") found no record and cancelled, so a new
        // auto-update sub was never scheduled until the next sync.
        val subId = editSubId.ifBlank { Utils.getUuid() }
        MmkvManager.encodeSubscription(subId, subItem)
        SubscriptionUpdater.syncOne(subId = subId)
        SettingsChangeManager.makeSetupGroupTab()
        toastSuccess(R.string.toast_success)
        viewModelScope.launch {
            _viewModelEvent.send(SubEditViewModelEvent.SaveSuccess)
        }
    }

    fun deleteSubscription(editSubId: String) {
        // Default and Emergency are never deleted from the editor
        // (bulk delete already protects both).
        if (editSubId == AppConfig.DEFAULT_SUBSCRIPTION_ID ||
            MmkvManager.isEmergencySubscription(
                MmkvManager.decodeSubscription(editSubId)
            )
        ) return
        if (editSubId.isNotEmpty()) {
            viewModelScope.launch(Dispatchers.IO) {
                SettingsManager.removeSubscriptionWithDefault(editSubId)
                SettingsChangeManager.makeSetupGroupTab()
                _viewModelEvent.send(SubEditViewModelEvent.DeleteSuccess)
            }
        }
    }

    internal fun saveSubscriptionWithCurrentMetadata(id: String, item: SubscriptionItem) {
        if (isLoading.value) return
        launchLoading {
            try {
                withContext(Dispatchers.IO) {
                    // A refresh can finish after the editor was opened.
                    val current = loadSubscription(id)
                    saveSubscription(id.ifEmpty { Utils.getUuid() }, item.withSubscriptionMetadata(current))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Subscription save failed (group=$id)", e)
                toastError(R.string.toast_failure)
            }
        }
    }
}
