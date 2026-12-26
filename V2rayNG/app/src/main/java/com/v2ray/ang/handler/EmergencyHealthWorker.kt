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

    /** Idempotent: safe to call on every app start / Emergency sync. */
    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<Task>(24, TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true)
                    .build()
            )
            .build()
        RemoteWorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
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
