package com.v2ray.ang.handler

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.CoreServiceManager
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.extension.delay
import com.v2ray.ang.extension.toSpeedString
import com.v2ray.ang.helper.NotificationHelper
import com.v2ray.ang.ui.mobile.main.MainActivity
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.min

object NotificationManager {
    private const val NOTIFICATION_ID = 1
    private const val NOTIFICATION_PENDING_INTENT_CONTENT = 0
    private const val NOTIFICATION_PENDING_INTENT_STOP_V2RAY = 1
    private const val NOTIFICATION_PENDING_INTENT_RESTART_V2RAY = 2
    private const val NOTIFICATION_ICON_THRESHOLD = 3000
    private const val QUERY_INTERVAL_MS = 3000L

    @Volatile private var lastQueryTime = 0L
    // Builder/job/manager are touched from the service thread, the
    // speed loop (IO) and disconnect paths: every access below is
    // under this lock. NotificationCompat.Builder is not thread-safe;
    // unsynchronized mutation raced show/cancel against speed updates
    // and could resurrect a cancelled notification.
    private val lock = Any()
    private var mBuilder: NotificationCompat.Builder? = null
    // Kept so cancel can reach the NotificationManager even
    // after the service (and serviceControl) is already gone.
    @Volatile private var appContext: Context? = null
    private var speedNotificationJob: Job? = null
    private var mNotificationManager: NotificationManager? = null

    /**
     * Starts the speed notification.
     * @param currentConfig The current profile configuration.
     */
    fun startSpeedNotification() {
        if (!MmkvManager.decodeSettingsBool(AppConfig.PREF_SPEED_ENABLED, AppConfig.DEFAULT_SPEED_ENABLED)) return
        synchronized(lock) {
            // Check-and-set atomically: two starters must not spawn
            // two speed loops fighting over the same builder.
            if (speedNotificationJob?.isActive == true ||
                CoreServiceManager.isRunning() == false
            ) return
            var lastZeroSpeed = false
            lateinit var self: Job
            self = CoroutineScope(Dispatchers.IO).launch {
                try {
                    while (isActive) {
                        // Service died without cancelNotification:
                        // stop instead of querying stats forever.
                        if (CoreServiceManager.isRunning() == false) break
                        try {
                            lastZeroSpeed = updateSpeedNotificationOnce(lastZeroSpeed)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // A stats failure must neither crash the
                            // app (uncaught in a bare scope) nor kill
                            // the loop silently.
                            LogUtil.e(AppConfig.TAG, "Speed notification update failed", e)
                        }
                        delay(QUERY_INTERVAL_MS)
                    }
                } finally {
                    synchronized(lock) {
                        if (speedNotificationJob === self) speedNotificationJob = null
                    }
                }
            }
            speedNotificationJob = self
        }
    }

    /**
     * Shows the notification.
     * @param currentConfig The current profile configuration.
     */
    /**
     * Shows the one current-mode foreground notification.
     * Returns false when startForeground fails: callers on the
     * FGS contract path must stopSelf, never swallow-and-continue
     * (that is an FGS crash / silent death on modern Android).
     * The Psiphon service shares this notification id/title, so
     * the Psiphon lane never shows two notifications.
     */
    fun showNotification(currentConfig: ProfileItem?): Boolean = synchronized(lock) {
        val service = getService() ?: return@synchronized false
        appContext = service.applicationContext

        // Reset last query time to avoid querying stats too soon after showing the notification
        lastQueryTime = System.currentTimeMillis()

        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        val startMainIntent = Intent(service, MainActivity::class.java)
        val contentPendingIntent = PendingIntent.getActivity(service, NOTIFICATION_PENDING_INTENT_CONTENT, startMainIntent, flags)

        // Stop/restart route through the non-exported click
        // receiver -> SilcoConnect.disconnectCurrent /
        // restartServiceOrStart, so a notification stop cancels
        // job+lane+monitors instead of only stopping the core
        // (which the lane then revived).
        val stopV2RayIntent = Intent(
            service, com.v2ray.ang.receiver.WidgetClickReceiver::class.java
        ).apply {
            action = AppConfig.BROADCAST_ACTION_WIDGET_CLICK
            putExtra(
                com.v2ray.ang.receiver.WidgetClickReceiver.EXTRA_ACTION,
                com.v2ray.ang.receiver.WidgetClickReceiver.ACTION_STOP
            )
        }
        val stopV2RayPendingIntent = PendingIntent.getBroadcast(service, NOTIFICATION_PENDING_INTENT_STOP_V2RAY, stopV2RayIntent, flags)

        val restartV2RayIntent = Intent(
            service, com.v2ray.ang.receiver.WidgetClickReceiver::class.java
        ).apply {
            action = AppConfig.BROADCAST_ACTION_WIDGET_CLICK
            putExtra(
                com.v2ray.ang.receiver.WidgetClickReceiver.EXTRA_ACTION,
                com.v2ray.ang.receiver.WidgetClickReceiver.ACTION_RESTART
            )
        }
        val restartV2RayPendingIntent = PendingIntent.getBroadcast(service, NOTIFICATION_PENDING_INTENT_RESTART_V2RAY, restartV2RayIntent, flags)

        val channelId =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                createNotificationChannel()
            } else {
                // If earlier version channel ID is not used
                // https://developer.android.com/reference/android/support/v4/app/NotificationCompat.Builder.html#NotificationCompat.Builder(android.content.Context)
                ""
            }

        mBuilder = NotificationCompat.Builder(service, channelId)
            .setSmallIcon(R.drawable.ic_stat_name)
            .setContentTitle(currentConfig?.remarks ?: service.getString(R.string.app_name))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPendingIntent)
            .addAction(
                R.drawable.ic_delete_24dp,
                service.getString(R.string.notification_action_stop_v2ray),
                stopV2RayPendingIntent
            )
            .addAction(
                R.drawable.ic_restore_24dp,
                service.getString(R.string.title_service_restart),
                restartV2RayPendingIntent
            )

        //mBuilder?.setDefaults(NotificationCompat.FLAG_ONLY_ALERT_ONCE)

        killBlocking = false
        // startForeground can throw on FGS restrictions; report
        // it so the service stops itself cleanly instead of
        // continuing without a foreground notification.
        runCatching { service.startForeground(NOTIFICATION_ID, mBuilder?.build()) }
            .onFailure { LogUtil.e(AppConfig.TAG, "startForeground failed", it) }
            .isSuccess
    }

    @Volatile private var killBlocking = false

    /**
     * Kill-switch block notification: explicit text that traffic
     * is blocked, with the manual stop action that releases it.
     * Never a generic connected-looking notification.
     */
    fun showKillSwitchBlockNotification(): Boolean = synchronized(lock) {
        val service = getService() ?: return@synchronized false
        appContext = service.applicationContext
        killBlocking = true
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val contentPendingIntent = PendingIntent.getActivity(
            service, NOTIFICATION_PENDING_INTENT_CONTENT,
            Intent(service, MainActivity::class.java), flags
        )
        val stopIntent = Intent(
            service, com.v2ray.ang.receiver.WidgetClickReceiver::class.java
        ).apply {
            action = AppConfig.BROADCAST_ACTION_WIDGET_CLICK
            putExtra(
                com.v2ray.ang.receiver.WidgetClickReceiver.EXTRA_ACTION,
                com.v2ray.ang.receiver.WidgetClickReceiver.ACTION_STOP
            )
        }
        val channelId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            createNotificationChannel()
        } else ""
        mBuilder = NotificationCompat.Builder(service, channelId)
            .setSmallIcon(R.drawable.ic_stat_name)
            .setContentTitle(service.getString(R.string.silco_kill_switch_blocking_title))
            .setContentText(service.getString(R.string.silco_kill_switch_blocking_text))
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    service.getString(R.string.silco_kill_switch_blocking_text)
                )
            )
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPendingIntent)
            .addAction(
                R.drawable.ic_delete_24dp,
                service.getString(R.string.notification_action_stop_v2ray),
                PendingIntent.getBroadcast(
                    service, NOTIFICATION_PENDING_INTENT_STOP_V2RAY,
                    stopIntent, flags
                )
            )
        runCatching { service.startForeground(NOTIFICATION_ID, mBuilder?.build()) }
            .onFailure {
                LogUtil.e(AppConfig.TAG, "kill-block startForeground failed", it)
            }
            .isSuccess
    }

    /**
     * Fulfills or refreshes the foreground-service contract before a start command can
     * return early. A duplicate startForegroundService call still requires the service
     * to enter foreground state promptly, even when the core is already running.
     */
    fun ensureForeground(): Boolean = synchronized(lock) {
        val service = getService() ?: return@synchronized false
        if (killBlocking) {
            return@synchronized showKillSwitchBlockNotification()
        }
        val builder = mBuilder
        if (builder == null) {
            showNotification(null)
        } else {
            // A builder surviving a lane switch still carries the
            // previous profile's title; refresh it from the running
            // profile so WARP never shows as Psiphon (or vice versa).
            val runningName = CoreServiceManager.getRunningServerName()
            builder.setContentTitle(
                runningName.ifBlank { service.getString(R.string.app_name) }
            )
            runCatching { service.startForeground(NOTIFICATION_ID, builder.build()) }
                .onFailure { LogUtil.e(AppConfig.TAG, "ensureForeground failed", it) }
                .isSuccess
        }
    }

    /**
     * Cancels the notification.
     */
    fun cancelNotification(): Unit = synchronized(lock) {
        // Always tear down job/builder, even when the service is
        // already gone: the old early return leaked a speed loop
        // querying stats forever after a disconnect race.
        getService()?.let { service ->
            runCatching { service.stopForeground(Service.STOP_FOREGROUND_REMOVE) }
        }
        // The speed loop posts via notify() on the same id; if
        // the service is already gone, stopForeground never runs
        // and that notification stayed stale after disconnect.
        // Cancel by id unconditionally (Psiphon shares the id
        // and its stop path cancels it too; a live Psiphon lane
        // re-asserts on its next start command).
        val psiLaneLive = runCatching {
            val lane = com.v2ray.ang.core.SilcoConnect.persistedLane()
            (lane == com.v2ray.ang.core.SilcoConnect.Lane.PSIPHON ||
                lane == com.v2ray.ang.core.SilcoConnect.Lane.SMART) &&
                (com.v2ray.ang.core.SilcoConnect.isPersistedConnecting() ||
                    com.v2ray.ang.core.SilcoConnect.isPersistedConnected())
        }.getOrDefault(false)
        if (!psiLaneLive) {
            runCatching {
                (appContext?.getSystemService(Context.NOTIFICATION_SERVICE)
                    as? NotificationManager)?.cancel(NOTIFICATION_ID)
            }
        }
        mBuilder = null
        killBlocking = false
        speedNotificationJob?.cancel()
        speedNotificationJob = null
        mNotificationManager = null
    }

    /**
     * Stops the speed notification.
     */
    fun stopSpeedNotification(): Unit = synchronized(lock) {
        speedNotificationJob?.let {
            it.cancel()
            speedNotificationJob = null
            updateNotification("", 0, 0)
        }
    }

    /**
     * Creates a notification channel for Android O and above.
     * @return The channel ID.
     */
    @RequiresApi(Build.VERSION_CODES.O)
    private fun createNotificationChannel(): String {
        val channelId = AppConfig.RAY_NG_CHANNEL_ID
        val service = getService() ?: return channelId
        NotificationHelper.ensureNotificationChannel(
            context = service,
            channelId = channelId,
            channelNameRes = R.string.notification_channel_service,
            // Foreground-service notifications must remain visible; LOW is silent but valid.
            importance = NotificationManager.IMPORTANCE_LOW,
        ) {
            lightColor = Color.DKGRAY
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        return channelId
    }

    /**
     * Updates the notification with the given content text and traffic data.
     * @param contentText The content text.
     * @param proxyTraffic The proxy traffic.
     * @param directTraffic The direct traffic.
     */
    private fun updateNotification(contentText: String?, proxyTraffic: Long, directTraffic: Long): Unit =
        synchronized(lock) {
            // The kill-switch block text is the notification while
            // traffic is blocked; a speed tick must not replace it
            // with traffic numbers that look like a live tunnel.
            if (killBlocking) return@synchronized
            // Local snapshot under the lock: a concurrent cancel
            // nulls mBuilder, and no notify may land after it.
            val builder = mBuilder ?: return@synchronized
            if (proxyTraffic < NOTIFICATION_ICON_THRESHOLD && directTraffic < NOTIFICATION_ICON_THRESHOLD) {
                builder.setSmallIcon(R.drawable.ic_stat_name)
            } else if (proxyTraffic > directTraffic) {
                builder.setSmallIcon(R.drawable.ic_stat_proxy)
            } else {
                builder.setSmallIcon(R.drawable.ic_stat_direct)
            }
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            builder.setContentText(contentText)
            runCatching {
                getNotificationManager()?.notify(NOTIFICATION_ID, builder.build())
            }
        }

    /**
     * Gets the notification manager.
     * @return The notification manager.
     */
    private fun getNotificationManager(): NotificationManager? {
        if (mNotificationManager == null) {
            val service = getService() ?: return null
            mNotificationManager = service.getSystemService(Context.NOTIFICATION_SERVICE)
                as? NotificationManager
        }
        return mNotificationManager
    }

    /**
     * Appends the speed string to the given text.
     * @param text The text to append to.
     * @param name The name of the tag.
     * @param up The uplink speed.
     * @param down The downlink speed.
     */
    private fun appendSpeedString(text: StringBuilder, name: String?, up: Double, down: Double) {
        var n = name ?: "no tag"
        n = n.take(min(n.length, 6))
        text.append(n)
        for (i in n.length..6 step 2) {
            text.append("\t")
        }
        text.append("•  ${up.toLong().toSpeedString()}↑  ${down.toLong().toSpeedString()}↓\n")
    }

    /**
     * Updates the speed notification once.
     * Queries traffic stats, separates proxy and direct, and updates the notification.
     * @param lastZeroSpeed The previous zero speed state.
     * @return The current zero speed state.
     */
    private fun updateSpeedNotificationOnce(lastZeroSpeed: Boolean): Boolean {
        val queryTime = System.currentTimeMillis()
        val sinceLastQueryIn = (queryTime - lastQueryTime)

        // If the query interval is too short, skip this round to avoid excessive CPU usage
        if (sinceLastQueryIn < QUERY_INTERVAL_MS) {
            LogUtil.w(AppConfig.TAG, "Query interval too short: ${sinceLastQueryIn}ms, skipping")
            lastQueryTime = queryTime
            return lastZeroSpeed
        }
        val sinceLastQueryInSeconds = sinceLastQueryIn / 1000.0

        var proxyUplink = 0L
        var proxyDownlink = 0L
        var directUplink = 0L
        var directDownlink = 0L

        CoreServiceManager.queryAllOutboundTrafficStats().forEach { stat ->
            when {
                stat.tag == AppConfig.TAG_DIRECT -> {
                    when (stat.direction) {
                        AppConfig.UPLINK -> directUplink += stat.value
                        AppConfig.DOWNLINK -> directDownlink += stat.value
                    }
                }

                // Accumulate stats for all proxy outbounds (including custom subscription tags)
                stat.tag != AppConfig.TAG_BLOCKED -> {
                    when (stat.direction) {
                        AppConfig.UPLINK -> proxyUplink += stat.value
                        AppConfig.DOWNLINK -> proxyDownlink += stat.value
                    }
                }
            }
        }

        val proxyTotal = proxyUplink + proxyDownlink
        val directTotal = directUplink + directDownlink
        val zeroSpeed = proxyTotal + directTotal == 0L
        if (!zeroSpeed || !lastZeroSpeed) {
            val text = StringBuilder()
            appendSpeedString(
                text, AppConfig.TAG_PROXY,
                proxyUplink / sinceLastQueryInSeconds,
                proxyDownlink / sinceLastQueryInSeconds
            )

            appendSpeedString(
                text, AppConfig.TAG_DIRECT,
                directUplink / sinceLastQueryInSeconds,
                directDownlink / sinceLastQueryInSeconds
            )
            updateNotification(text.toString(), proxyTotal, directTotal)
        }
        lastQueryTime = queryTime
        return zeroSpeed
    }

    /**
     * Gets the service instance.
     * @return The service instance.
     */
    private fun getService(): Service? {
        return CoreServiceManager.serviceControl?.get()?.getService()
    }
}
