package com.v2ray.ang.vm

import android.app.Application
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.SubscriptionUpdateMessage
import com.v2ray.ang.dto.SubscriptionUpdateResult
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.core.SilcoConnect
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

class SubscriptionUpdateViewModel(application: Application) : BaseViewModel(application) {

    companion object {
        // One update at a time across the fresh ViewModel instances
        // each tap creates; a second tap while updating is a no-op
        // toast, never a queued duplicate sync.
        private val updating = AtomicBoolean(false)
    }

    fun getUpdatableSubscriptions(): List<SubscriptionCache> {
        return MmkvManager.decodeSubscriptions()
            .filter {
                it.subscription.enabled &&
                    (it.subscription.url.isNotEmpty() ||
                        it.subscription.remarks == SilcoConnect.EMERGENCY_NAME)
            }
    }

    fun updateSubscriptionsOnly(
        subId: String? = null,
        onLoadingStateChanged: ((Boolean) -> Unit)? = null,
        onUpdated: (() -> Unit)? = null
    ) = updateSubscriptionsOnly(
        subIds = subId?.let { listOf(it) },
        onLoadingStateChanged = onLoadingStateChanged,
        onUpdated = onUpdated
    )

    /**
     * One batch call for exactly [subIds] (null = every subscription).
     * Selected-subs update used to fire one call per sub: the first
     * took the [updating] latch and every later call was dropped as
     * "already updating", so only the first selected sub updated.
     */
    fun updateSubscriptionsOnly(
        subIds: List<String>?,
        onLoadingStateChanged: ((Boolean) -> Unit)? = null,
        onUpdated: (() -> Unit)? = null
    ) {
        if (!updating.compareAndSet(false, true)) {
            toast(R.string.silco_emergency_fetching)
            onUpdated?.invoke()
            return
        }
        launchLoading {
            onLoadingStateChanged?.invoke(true)
            try {
                val result = withContext(Dispatchers.IO) {
                    val all = MmkvManager.decodeSubscriptions()
                    val targets = if (subIds == null) all
                        else all.filter { it.guid in subIds.toSet() }
                    val emergency = if (targets.any {
                            it.subscription.remarks == SilcoConnect.EMERGENCY_NAME
                        }
                    ) updateEmergency() else SubscriptionUpdateResult()
                    val regular = targets.filter {
                        it.subscription.remarks != SilcoConnect.EMERGENCY_NAME
                    }
                    emergency + AngConfigManager.updateConfigViaSubs(regular)
                }

                when {
                    result.successCount + result.failureCount + result.skipCount == 0 ->
                        toast(R.string.title_update_subscription_no_subscription)

                    result.successCount > 0 && result.failureCount + result.skipCount == 0 ->
                        toast(
                            getQuantityString(
                                R.plurals.title_update_config_count,
                                result.configCount,
                                result.configCount,
                            )
                        )

                    else ->
                        toast(
                            getString(
                                R.string.title_update_subscription_result,
                                result.configCount,
                                result.successCount,
                                result.failureCount,
                                result.skipCount
                            )
                        )
                }
                if (result.configCount > 0) {
                    SettingsChangeManager.makeSetupGroupTab()
                }
                onUpdated?.invoke()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Throwable) {
                // Update tap must never crash the app: toast instead.
                LogUtil.e(AppConfig.TAG, "Subscription update failed", e)
                runCatching { toastError(R.string.toast_failure) }
            } finally {
                updating.set(false)
                onLoadingStateChanged?.invoke(false)
            }
        }
    }

    /** Emergency update = the real Emergency sync: prune removed
     *  sub numbers, add only wholly missing subs, pings preserved. */
    private fun updateEmergency(): SubscriptionUpdateResult {
        runCatching { SilcoConnect.syncEmergency(app) }
            .onFailure {
                LogUtil.e(AppConfig.TAG, "Emergency update failed", it)
                return SubscriptionUpdateResult(failureCount = 1)
            }
        val guid = MmkvManager.decodeSubscriptions()
            .firstOrNull { it.subscription.remarks == SilcoConnect.EMERGENCY_NAME }?.guid
        val count = guid?.let { MmkvManager.decodeServerList(it).size } ?: 0
        return if (count > 0) SubscriptionUpdateResult(configCount = count, successCount = 1)
        else SubscriptionUpdateResult(failureCount = 1)
    }

    fun updateSubscriptionsMore(
        subIds: List<String>? = null,
        onUpdated: (() -> Unit)? = null
    ) {
        if (subIds.isNullOrEmpty()) {
            onUpdated?.invoke()
            return
        }

        SettingsChangeManager.makeSetupGroupTab()
        MessageHelper.sendMsg2SubscriptionService(
            app,
            SubscriptionUpdateMessage(AppConfig.MSG_SUB_UPDATE_START, false, subIds)
        )

        toast(R.string.subscription_updater_job_tips)
        onUpdated?.invoke()
    }
}
