package io.github.oinzc.flamecontractor.core.update

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

object AppUpdateScheduler {
    const val WORK_NAME = "flame_app_update_periodic_check"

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
