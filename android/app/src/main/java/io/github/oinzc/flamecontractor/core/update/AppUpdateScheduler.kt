package io.github.oinzc.flamecontractor.core.update

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

object AppUpdateScheduler {
    const val WORK_NAME = "flame_app_update_periodic_check"
    const val PRE_DOWNLOAD_WORK_NAME = "flame_app_update_wifi_predownload"

    fun syncPreDownloadWork(context: Context, enabled: Boolean, configured: Boolean, hasEligibleUpdate: Boolean) {
        val manager = WorkManager.getInstance(context)
        if (!enabled || !configured || !hasEligibleUpdate) {
            manager.cancelUniqueWork(PRE_DOWNLOAD_WORK_NAME)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED)
            .setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true)
            .build()
        val request = OneTimeWorkRequestBuilder<AppUpdatePreDownloadWorker>().setConstraints(constraints).build()
        manager.enqueueUniqueWork(PRE_DOWNLOAD_WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    fun syncPeriodicWork(context: Context, enabled: Boolean, configured: Boolean) {
        val manager = WorkManager.getInstance(context)
        if (!enabled || !configured) {
            manager.cancelUniqueWork(WORK_NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<AppUpdateCheckWorker>(180, TimeUnit.MINUTES, 30, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        manager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }
}
