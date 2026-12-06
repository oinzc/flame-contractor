package io.github.oinzc.flamecontractor.core.update

import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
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
    const val PRE_DOWNLOAD_PERIODIC_WORK_NAME = "flame_app_update_wifi_predownload_periodic"

    internal fun buildStrictWifiPreDownloadConstraints(): Constraints {
        val builder = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            builder.setRequiredNetworkRequest(request, NetworkType.UNMETERED)
        } else {
            builder.setRequiredNetworkType(NetworkType.UNMETERED)
        }
        return builder.build()
    }

    fun syncPreDownloadWork(context: Context, enabled: Boolean, configured: Boolean, hasEligibleUpdate: Boolean) {
        val manager = WorkManager.getInstance(context)
        if (!enabled || !configured) {
            manager.cancelUniqueWork(PRE_DOWNLOAD_WORK_NAME)
            manager.cancelUniqueWork(PRE_DOWNLOAD_PERIODIC_WORK_NAME)
            return
        }
        val constraints = buildStrictWifiPreDownloadConstraints()
        // 即使关闭常规自动检查，开启 Wi-Fi 预下载后仍按 6 小时在纯 Wi-Fi 不计费环境下静默发现并预下载新版本。
        val periodic = PeriodicWorkRequestBuilder<AppUpdatePreDownloadWorker>(6, TimeUnit.HOURS, 30, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        manager.enqueueUniquePeriodicWork(
            PRE_DOWNLOAD_PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            periodic,
        )
        if (!hasEligibleUpdate) {
            manager.cancelUniqueWork(PRE_DOWNLOAD_WORK_NAME)
            return
        }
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
