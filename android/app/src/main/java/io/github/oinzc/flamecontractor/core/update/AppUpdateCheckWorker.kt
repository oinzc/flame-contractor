package io.github.oinzc.flamecontractor.core.update

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.github.oinzc.flamecontractor.app.FlameApplication

class AppUpdateCheckWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? FlameApplication ?: return Result.failure()
        val manager = app.container.appUpdateManager
        val state = manager.state.value
        if (state.isConfigured && state.autoCheckEnabled) {
            manager.checkForUpdates(AppUpdateTrigger.BACKGROUND_WORKER)
        }
        // The update manager persists retry deadlines across foreground and periodic checks.
        return Result.success()
    }
}
