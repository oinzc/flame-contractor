package io.github.oinzc.flamecontractor.core.update

import android.content.Context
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
            try {
                manager.preDownloadLatestIfEligible()
            } catch (ce: CancellationException) {
                throw ce
            } catch (exc: Exception) {
                android.util.Log.w(TAG, "Update pre-download stopped (${exc.javaClass.simpleName})")
            }
        }
        return Result.success()
    }

    private companion object {
        const val TAG = "AppUpdatePreDownload"
    }
}
