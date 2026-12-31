package com.v2ray.ang.service

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.RealPingEvent
import com.v2ray.ang.dto.RealPingResult
import com.v2ray.ang.dto.TestServiceMessage
import com.v2ray.ang.enums.NotificationChannelType
import com.v2ray.ang.extension.serializable
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.FavouritesManager
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.helper.NotificationHelper
import com.v2ray.ang.util.LogUtil
import java.util.concurrent.ConcurrentHashMap

class CoreTestService : Service() {

    override fun attachBaseContext(newBase: Context?) {
        super.attachBaseContext(newBase?.let(AppLocaleManager::localizedContext))
    }

    // manage active batch workers so each batch is independent and cancellable
    private val activeWorkers = ConcurrentHashMap<RealPingWorkerService, String>()
    private val cancelAction by lazy {
        val intent = Intent(this, CoreTestService::class.java).putExtra(
            "content",
            TestServiceMessage(AppConfig.MSG_MEASURE_CONFIG_CANCEL)
        )
        val pendingIntent = PendingIntent.getService(
            this,
            NotificationChannelType.CORE_TEST.notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        NotificationCompat.Action.Builder(
            R.drawable.ic_stop_24dp,
            getString(R.string.action_cancel),
            pendingIntent
        ).build()
    }

    /**
     * Initializes the V2Ray environment.
     */
    override fun onCreate() {
        super.onCreate()
        // No native init here: onCreate runs before onStartCommand's
        // startForeground(), and a cold :tasks process under load took
        // over the 5s foreground-service deadline in initCoreEnv,
        // crashing with ForegroundServiceDidNotStartInTimeException
        // (phone log 2026-12-29 07:10, twice). Probes init the core
        // env on their own threads (synchronized, idempotent).
    }

    /**
     * Binds the service.
     * @param intent The intent.
     * @return The binder.
     */
    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    /**
     * Cleans up resources when the service is destroyed.
     */
    override fun onDestroy() {
        LogUtil.i(AppConfig.TAG, "CoreTestService is being destroyed, cancelling ${activeWorkers.size} active workers")
        runCatching { cancelWorkers() }
        runCatching { NotificationHelper.stopForeground(this) }
        super.onDestroy()
    }

    /**
     * Handles the start command for the service.
     * @param intent The intent.
     * @param flags The flags.
     * @param startId The start ID.
     * @return The start mode.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val requestId = intent?.getStringExtra(MessageHelper.EXTRA_REQUEST_ID).orEmpty()
        try {
            NotificationHelper.startForeground(
                this,
                NotificationChannelType.CORE_TEST,
                getString(R.string.app_name),
                getString(R.string.title_real_ping_all_server),
                cancelAction
            )
            val message = intent?.serializable<TestServiceMessage>("content")
            if (message == null) {
                if (requestId.isNotEmpty()) {
                    MessageHelper.sendMsg2UI(this, AppConfig.MSG_MEASURE_CONFIG_CANCEL, "", requestId)
                }
                stopSelf(startId)
                return START_NOT_STICKY
            }

            when (message.key) {
                AppConfig.MSG_MEASURE_CONFIG_START -> handleMeasureStart(message, startId, requestId)

                AppConfig.MSG_MEASURE_CONFIG_CANCEL -> handleMeasureCancel()
                else -> {
                    NotificationHelper.stopForeground(this); stopSelf(startId)
                }
            }
        } catch (t: Throwable) {
            // Always answer the UI, even on native/FGS failure, so testing ends.
            LogUtil.e(AppConfig.TAG, "CoreTestService: start failed", t)
            if (requestId.isNotEmpty()) {
                runCatching {
                    MessageHelper.sendMsg2UI(this, AppConfig.MSG_MEASURE_CONFIG_CANCEL, "", requestId)
                }
            }
            runCatching { NotificationHelper.stopForeground(this) }
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun handleMeasureStart(message: TestServiceMessage, startId: Int, requestId: String) {
        LogUtil.i(AppConfig.TAG, "CoreTestService starting worker   subscription ${message.subscriptionId}")

        // Isolation: test exactly the GUIDs the caller named, never
        // a whole subscription or every server by fallback. A batch
        // for one group must not take, reset or change another
        // group's pings.
        val guidsList = message.serverGuids.distinct()

        if (guidsList.isNotEmpty()) {
            lateinit var worker: RealPingWorkerService
            worker = RealPingWorkerService(
                context = this,
                guids = guidsList,
                onlyTcp = message.onlyTcp,
                onEvent = { event ->
                    if (activeWorkers.containsKey(worker)) {
                        handleWorkerEvent(event, message, requestId) { activeWorkers.remove(worker) }
                    }
                }
            )
            activeWorkers[worker] = requestId
            try {
                worker.start()
            } catch (t: Throwable) {
                LogUtil.e(AppConfig.TAG, "CoreTestService: worker start failed", t)
                activeWorkers.remove(worker)
                MessageHelper.sendMsg2UI(this, AppConfig.MSG_MEASURE_CONFIG_CANCEL, "", requestId)
                if (activeWorkers.isEmpty()) {
                    runCatching { NotificationHelper.stopForeground(this) }
                    stopSelf(startId)
                }
            }
        } else {
            MessageHelper.sendMsg2UI(this, AppConfig.MSG_MEASURE_CONFIG_CANCEL, "", requestId)
            NotificationHelper.stopForeground(this)
            stopSelf(startId)
        }
    }

    private fun handleWorkerEvent(event: RealPingEvent, message: TestServiceMessage, requestId: String, onWorkerDone: () -> Unit) {
        when (event) {
            is RealPingEvent.Progress -> {
                NotificationHelper.updateNotification(
                    channelType = NotificationChannelType.CORE_TEST,
                    context = this,
                    title = getString(R.string.app_name),
                    content = getString(R.string.connection_running_task_left, event.text)
                )
                MessageHelper.sendMsg2UI(this, AppConfig.MSG_MEASURE_CONFIG_NOTIFY, event.text, requestId)
            }

            is RealPingEvent.Result -> {
                // Health is recorded once, in the main process by the
                // result consumer (AutoRealDelay / MainViewModel);
                // recording here too double-counted every auto result
                // and raced the main process's health cache.
                // TCP-only results are transient ranking, never
                // persisted as the row's (real-delay) ping.
                if (!message.onlyTcp) {
                    MmkvManager.encodeServerTestDelayMillis(
                        event.guid, event.delayMillis, recordHealth = false
                    )
                }
                MessageHelper.sendMsg2UI(
                    this,
                    AppConfig.MSG_MEASURE_CONFIG_SUCCESS,
                    RealPingResult(event.guid, event.delayMillis),
                    requestId,
                )
            }

            is RealPingEvent.Finish -> {
                if (message.subscriptionId.isNotEmpty()) {
                    // Auto batches never remove anything; a manual
                    // batch removes invalid only among the GUIDs it
                    // actually tested, not the whole group.
                    // A TCP-only batch never auto-removes: UDP/complex
                    // configs were skipped, not proven dead, and a TCP
                    // connect failure is not a real-delay failure.
                    if (!message.autoTest && !message.onlyTcp &&
                        !FavouritesManager.isFavouritesGroup(message.subscriptionId) &&
                        MmkvManager.decodeSettingsBool(AppConfig.PREF_AUTO_REMOVE_INVALID_AFTER_TEST, false)
                    ) {
                        AngConfigManager.removeInvalidServer(
                            message.subscriptionId, message.serverGuids.toSet()
                        )
                    }

                    // Auto-added configs sort by best ping right after
                    // their auto ping, always (user order 2026-12-26);
                    // manual batches follow the Auto sort setting.
                    if (MmkvManager.decodeSettingsBool(AppConfig.PREF_AUTO_SORT_AFTER_TEST, AppConfig.DEFAULT_AUTO_SORT_AFTER_TEST)) {
                        if (FavouritesManager.isFavouritesGroup(message.subscriptionId)) {
                            FavouritesManager.sortByTestResults()
                        } else {
                            AngConfigManager.sortByTestResultsForSub(message.subscriptionId)
                        }
                    }
                }

                MessageHelper.sendMsg2UI(this, AppConfig.MSG_MEASURE_CONFIG_FINISH, event.status, requestId)
                onWorkerDone()
                if (activeWorkers.isEmpty()) {
                    NotificationHelper.stopForeground(this)
                    stopSelf()
                }
            }
        }
    }

    private fun handleMeasureCancel() {
        LogUtil.i(AppConfig.TAG, "CoreTestService received cancel message, cancelling ${activeWorkers.size} active workers")
        cancelWorkers()
        NotificationHelper.stopForeground(this)
        stopSelf()
    }

    private fun cancelWorkers() {
        // Reply for each cancelled request, never for a newer UI request that has not started here.
        activeWorkers.entries.toList().forEach { (worker, requestId) ->
            if (activeWorkers.remove(worker, requestId)) {
                worker.cancel()
                MessageHelper.sendMsg2UI(this, AppConfig.MSG_MEASURE_CONFIG_CANCEL, "", requestId)
            }
        }
    }
}
