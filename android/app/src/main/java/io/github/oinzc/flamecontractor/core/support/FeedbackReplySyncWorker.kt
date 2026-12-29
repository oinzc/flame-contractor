package io.github.oinzc.flamecontractor.core.support

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.github.oinzc.flamecontractor.app.FlameApplication

enum class FeedbackBackgroundSyncOutcome {
    SYNCED,
    SKIPPED_AND_CANCELLED,
    THROTTLED,
    FAILED,
}

class FeedbackReplySyncWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? FlameApplication ?: return Result.failure()
        runBackgroundSync(
            manager = app.container.feedbackThreadManager,
            onCancelPeriodicWork = {
                FeedbackReplySyncScheduler.cancelPeriodicWork(applicationContext)
            },
        )
        return Result.success()
    }

    companion object {
        internal suspend fun runBackgroundSync(
            manager: FeedbackThreadManager,
            onCancelPeriodicWork: () -> Unit,
        ): FeedbackBackgroundSyncOutcome {
            if (!manager.shouldScheduleBackgroundSync()) {
                onCancelPeriodicWork()
                return FeedbackBackgroundSyncOutcome.SKIPPED_AND_CANCELLED
            }
            val result = manager.syncBackground()
            if (!manager.shouldScheduleBackgroundSync()) {
                onCancelPeriodicWork()
            }
            return when (result) {
                is FeedbackSyncResult.Success -> FeedbackBackgroundSyncOutcome.SYNCED
                is FeedbackSyncResult.Failure -> FeedbackBackgroundSyncOutcome.FAILED
                null -> FeedbackBackgroundSyncOutcome.THROTTLED
            }
        }
    }
}
