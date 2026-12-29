package com.v2ray.ang.service

import com.v2ray.ang.core.SilcoConnect
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.CoreNativeManager
import com.v2ray.ang.dto.SubscriptionUpdateMessage
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.enums.NotificationChannelType
import com.v2ray.ang.extension.serializable
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.helper.NotificationHelper
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class SubscriptionUpdateService : Service() {

    override fun attachBaseContext(newBase: Context?) {
        super.attachBaseContext(newBase?.let(AppLocaleManager::localizedContext))
    }

    private val serviceJob = Job()
    private val serviceScope = CoroutineScope(Dispatchers.IO + serviceJob)

    private val runningTasks = AtomicInteger(0)

    // manage active batch workers so each batch is independent and cancellable
    private val activeWorkers = Collections.synchronizedList(mutableListOf<RealPingWorkerService>())

    // One update batch at a time; inside a batch, subscription
    // fetches run in parallel under Semaphore(4) and each commit
    // is serialized in AngConfigManager. Per-subscription
    // notification/storage notify already fire per sub.
    private val updateSemaphore = Semaphore(1)
    private val fetchSemaphore = Semaphore(4)

    override fun onCreate() {
        super.onCreate()
        // No native init here: it runs before startForeground() and
        // can exceed the 5s foreground-service deadline on a cold
        // process (CoreTestService crashed exactly this way,
        // 2026-12-29). Init lazily on the IO scope instead.
        serviceScope.launch {
            runCatching { CoreNativeManager.initCoreEnv(this@SubscriptionUpdateService) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        LogUtil.i(AppConfig.TAG, "SubscriptionUpdateService is being destroyed")
        val snapshot = ArrayList(activeWorkers)
        snapshot.forEach { it.cancel() }
        activeWorkers.clear()
        serviceJob.cancel()
        NotificationHelper.stopForeground(this)
        NotificationHelper.cancel(NotificationChannelType.SUBSCRIPTION_UPDATE, this)
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        NotificationHelper.startForeground(
            this,
            NotificationChannelType.SUBSCRIPTION_UPDATE,
            getString(R.string.title_pref_auto_update_subscription),
            getString(R.string.app_name)
        )
        val message = intent?.serializable<SubscriptionUpdateMessage>("content")
        if (message == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        when (message.key) {
            AppConfig.MSG_SUB_UPDATE_START -> handleUpdateStart(message)
            AppConfig.MSG_SUB_UPDATE_CANCEL -> {
                NotificationHelper.stopForeground(this)
                stopSelf(startId)
            }

            else -> {
                NotificationHelper.stopForeground(this)
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun handleUpdateStart(message: SubscriptionUpdateMessage) {
        LogUtil.i(AppConfig.TAG, "SubscriptionUpdateService starting update task for ${message.subIds.size} subscriptions")

        runningTasks.incrementAndGet()
        serviceScope.launch {
            updateSemaphore.withPermit {
                try {
                    coroutineScope {
                        message.subIds.distinct().map { subId ->
                            async(Dispatchers.IO) {
                                fetchSemaphore.withPermit {
                                    // One sub failing never cancels
                                    // the rest of the batch.
                                    try {
                                        updateSingle(subId, message.forcedUpdate)
                                    } catch (e: Throwable) {
                                        LogUtil.e(
                                            AppConfig.TAG,
                                            "SubscriptionUpdateService sub update failed", e
                                        )
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                } catch (e: Throwable) {
                    LogUtil.e(AppConfig.TAG, "SubscriptionUpdateService update failed", e)
                } finally {
                    if (runningTasks.decrementAndGet() == 0 && activeWorkers.isEmpty()) {
                        MessageHelper.sendMsg2UI(this@SubscriptionUpdateService, AppConfig.MSG_SUB_UPDATE_FINISH, "")
                        NotificationHelper.stopForeground(this@SubscriptionUpdateService)
                        stopSelf()
                    }
                }
            }
        }
    }

    private suspend fun updateSingle(subId: String, forcedUpdate: Boolean) {
        val subItem = MmkvManager.decodeSubscription(subId) ?: return
        // Emergency stores no URL (mother link never on the record);
        // it still updates through syncEmergency below.
        if (!subItem.enabled ||
            (subItem.url.isEmpty() && subItem.remarks != SilcoConnect.EMERGENCY_NAME)
        ) {
            return
        }

        val sub = SubscriptionCache(subId, subItem)

        LogUtil.i(AppConfig.TAG, "SubscriptionUpdateService: Updating ${subItem.remarks}")
        showNotification(
            context = this,
            titleResId = R.string.title_pref_auto_update_subscription,
            content = getString(R.string.subscription_update_updating, subItem.remarks)
        )

        if (forcedUpdate || MmkvManager.decodeSettingsBool(AppConfig.PREF_UPDATE_SUBSCRIPTION, false)) {
            if (subItem.remarks == SilcoConnect.EMERGENCY_NAME) {
                SilcoConnect.syncEmergency(this)
            } else {
                AngConfigManager.updateConfigViaSub(sub)
            }
        }

        // Auto real-delay after adding/updating a subscription is
        // queued by the storage layer for only the really-new
        // configs of this subscription (AutoRealDelay, default on);
        // it sorts this group afterwards when Auto sort is on. The
        // old all-servers test here re-tested and reset every ping
        // of the group on each update, so it is gone.

        LogUtil.i(AppConfig.TAG, "SubscriptionUpdateService: Finished ${subItem.remarks}")
    }

    private fun showNotification(context: Context, titleResId: Int, content: String) {
        NotificationHelper.notify(
            NotificationChannelType.SUBSCRIPTION_UPDATE,
            context,
            context.getString(titleResId),
            content
        )
    }
}
