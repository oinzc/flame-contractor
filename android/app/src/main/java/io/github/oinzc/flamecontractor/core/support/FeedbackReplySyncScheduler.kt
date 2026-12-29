package io.github.oinzc.flamecontractor.core.support

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/**
 * 反馈新回复低频后台周期检查调度器：
 * - 仅在存在「未关闭且具备有效访问凭据」的反馈工单且已配置中转地址时启用；
 * - 依赖联网约束，采用唯一周期任务与 `UPDATE` 策略防止重复排队；
 * - 无待跟踪工单时立即取消周期任务，避免后台空跑。
 */
object FeedbackReplySyncScheduler {
    const val WORK_NAME = "flame_feedback_reply_periodic_sync"
    const val SYNC_INTERVAL_MINUTES = 60L
    const val SYNC_FLEX_MINUTES = 15L

    internal fun buildConstraints(): Constraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    internal fun buildPeriodicWorkRequest(): PeriodicWorkRequest =
        PeriodicWorkRequestBuilder<FeedbackReplySyncWorker>(
            SYNC_INTERVAL_MINUTES,
            TimeUnit.MINUTES,
            SYNC_FLEX_MINUTES,
            TimeUnit.MINUTES,
        )
            .addTag(WORK_NAME)
            .setConstraints(buildConstraints())
            .build()

    fun syncPeriodicWork(context: Context, shouldSchedule: Boolean) {
        val manager = WorkManager.getInstance(context)
        if (!shouldSchedule) {
            manager.cancelUniqueWork(WORK_NAME)
            return
        }
        manager.enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            buildPeriodicWorkRequest(),
        )
    }

    fun cancelPeriodicWork(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }
}
