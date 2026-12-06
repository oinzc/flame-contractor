package io.github.oinzc.flamecontractor.core.update

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.github.oinzc.flamecontractor.app.FlameApplication
import kotlinx.coroutines.CancellationException

class AppUpdatePreDownloadWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? FlameApplication ?: return Result.success()
        val manager = app.container.appUpdateManager
        val state = manager.state.value
        if (state.isConfigured && state.wifiPreDownloadEnabled) {
            val verifiedWifiNetwork = resolveVerifiedUnmeteredWifiNetwork() ?: return Result.success()
            try {
                manager.preDownloadLatestIfEligible(network = verifiedWifiNetwork)
            } catch (ce: CancellationException) {
                throw ce
            } catch (exc: Exception) {
                android.util.Log.w(TAG, "Update pre-download stopped (${exc.javaClass.simpleName})")
            }
        }
        return Result.success()
    }

    private fun resolveVerifiedUnmeteredWifiNetwork(): Network? {
        val cm = applicationContext.getSystemService(ConnectivityManager::class.java) ?: return null
        val workerNetwork = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) this.network else null
        val candidate = workerNetwork ?: cm.activeNetwork ?: return null
        val caps = cm.getNetworkCapabilities(candidate) ?: return null
        val isUnmeteredWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        return candidate.takeIf { isUnmeteredWifi }
    }

    private companion object {
        const val TAG = "AppUpdatePreDownload"
    }
}
