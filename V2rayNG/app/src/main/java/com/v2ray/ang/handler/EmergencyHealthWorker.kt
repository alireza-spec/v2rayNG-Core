package com.v2ray.ang.handler

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.multiprocess.RemoteWorkManager
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.SilcoConnect
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Every 24 hours, re-checks the Emergency subscriptions: a sub whose
 * volume is fully consumed or whose time expired is pruned from the
 * Emergency group by [SilcoConnect.syncEmergency], so Emergency only
 * ever hands out healthy subs. Log only, no notifications.
 */
object EmergencyHealthWorker {

    private const val WORK_NAME = "silco_emergency_health_24h"

    /**
     * Idempotent: safe to call on every app start / Emergency sync.
     * [replace] is for a Settings change (on/off or interval), so the
     * new value applies now instead of keeping the old periodic work.
     * Manual Emergency sync is never affected by this setting.
     */
    fun schedule(context: Context, replace: Boolean = false) {
        val enabled = MmkvManager.decodeSettingsBool(
            AppConfig.PREF_EMERGENCY_HEALTH_ENABLED,
            AppConfig.DEFAULT_EMERGENCY_HEALTH_ENABLED
        )
        if (!enabled) {
            RemoteWorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
            return
        }
        val intervalHours = MmkvManager.decodeSettingsString(
            AppConfig.PREF_EMERGENCY_HEALTH_INTERVAL_HOURS,
            AppConfig.DEFAULT_EMERGENCY_HEALTH_INTERVAL_HOURS
        )?.toLongOrNull()?.takeIf { it in setOf(6L, 12L, 24L, 48L) } ?: 24L
        val request = PeriodicWorkRequestBuilder<Task>(intervalHours, TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true)
                    .build()
            )
            .build()
        RemoteWorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME,
            if (replace) ExistingPeriodicWorkPolicy.REPLACE
            else ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    class Task(context: Context, params: WorkerParameters) :
        CoroutineWorker(context, params) {

        override suspend fun doWork(): Result {
            // Only when the user actually has the Emergency group.
            val exists = MmkvManager.decodeSubscriptions()
                .any { it.subscription.remarks == SilcoConnect.EMERGENCY_NAME }
            if (!exists) {
                LogUtil.i(AppConfig.TAG, "EmergencyHealth: no Emergency group, skipping")
                return Result.success()
            }
            return withContext(Dispatchers.IO) {
                runCatching { SilcoConnect.syncEmergency(applicationContext) }
                    .onSuccess {
                        LogUtil.i(AppConfig.TAG, "EmergencyHealth: 24h check done")
                    }
                    .onFailure {
                        LogUtil.e(AppConfig.TAG, "EmergencyHealth: 24h check failed", it)
                    }
                Result.success()
            }
        }
    }
}
