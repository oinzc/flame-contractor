package io.github.oinzc.flamecontractor.scheduler

import android.content.Context
import android.util.Log
import android.os.SystemClock
import io.github.oinzc.flamecontractor.BuildConfig
import io.github.oinzc.flamecontractor.core.diagnostics.SafetyNetHeartbeatStore
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.github.oinzc.flamecontractor.core.diagnostics.DiagnosticLogStore
import io.github.oinzc.flamecontractor.execution.DeviceNetworkReadiness
import io.github.oinzc.flamecontractor.execution.ExecutionMutex
import java.time.Instant
import kotlinx.coroutines.CancellationException

/**
 * 定期检查调度，也可由联网约束的一次性任务唤起。
 *
 * 严格只读 SQLite（严禁接触或初始化 WebView），对当日遗留 CRASH_IN_PROGRESS_STATUSES
 * 与正常调度计划执行评估，仅在 shouldTriggerAuthRecheck 或 dueTargets 非空时拉起执行服务，
 * 并始终调用 ScheduleCoordinator.rescheduleAll() 同步精确闹钟。
 */
class SafetyNetWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val heartbeat = SafetyNetHeartbeatStore.resolve(applicationContext)
        return try {
            heartbeat.trackRun(BuildConfig.VERSION_CODE.toLong(), System::currentTimeMillis, SystemClock::elapsedRealtime) {
                val networkRestored = ScheduleCoordinator.WORK_NAME_NETWORK_RESTORED_CATCHUP in tags
                if (networkRestored && !DeviceNetworkReadiness.snapshot(applicationContext).usable) {
                    return@trackRun Result.retry()
                }
                val now = Instant.now()
                if (networkRestored) {
                    AccountNetworkDeferStore.resolve(applicationContext).markConnectivityRestored(now.toEpochMilli())
                }
                val snapshot = ScheduleCoordinator(applicationContext).evaluateAndDispatchIfNeeded(
                    triggerSource = if (networkRestored) ScheduleCoordinator.NETWORK_RESTORED_SOURCE else "safety_net",
                    now = now,
                    staleCrashRecoveryMillis = STALE_CRASH_THRESHOLD_MS,
                )
                if (snapshot == null && networkRestored && ExecutionMutex.isInstallHandoffActive()) {
                    return@trackRun Result.retry()
                }
                if (snapshot != null) {
                    val evaluation = snapshot.evaluation
                    val hasDispatchOrCrash = evaluation.dueTargets.isNotEmpty() ||
                        evaluation.shouldTriggerAuthRecheck || snapshot.crashInProgressCount > 0
                    if (hasDispatchOrCrash || shouldRecordQuietTick(evaluation.expiredTargets.size, now.toEpochMilli())) {
                        DiagnosticLogStore.recordGlobal(
                            category = "SCHED",
                            event = "safety_net_tick",
                            level = "INFO",
                            detail = "due=${evaluation.dueTargets.size} " +
                                "authRecheck=${evaluation.shouldTriggerAuthRecheck} " +
                                "expired=${evaluation.expiredTargets.size} " +
                                "crash=${snapshot.crashInProgressCount}",
                        )
                    }
                    Log.i(
                        TAG,
                        "SafetyNet checked due=${evaluation.dueTargets.size} " +
                            "authRecheck=${evaluation.shouldTriggerAuthRecheck} " +
                            "expired=${evaluation.expiredTargets.size} " +
                            "crashInProgress=${snapshot.crashInProgressCount}",
                    )
                }
                Result.success()
            }
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Throwable) {
            DiagnosticLogStore.recordGlobal("SCHED", "safety_net_error", "ERROR", "ex=${ex.javaClass.simpleName}")
            Log.w(TAG, "SafetyNet check failed: ${ex.javaClass.simpleName}")
            Result.success()
        }
    }

    private fun shouldRecordQuietTick(expiredCount: Int, nowMs: Long): Boolean = synchronized(quietTickLock) {
        val prefs = applicationContext.getSharedPreferences("flame_safety_net_log", Context.MODE_PRIVATE)
        val lastLoggedAt = prefs.getLong("last_logged_at", 0L)
        val lastExpiredCount = prefs.getInt("last_expired_count", 0)
        if (expiredCount < lastExpiredCount) {
            prefs.edit().putInt("last_expired_count", expiredCount).apply()
        }
        if (expiredCount <= lastExpiredCount || nowMs - lastLoggedAt in 0 until QUIET_LOG_INTERVAL_MS) {
            return@synchronized false
        }
        prefs.edit().putLong("last_logged_at", nowMs).putInt("last_expired_count", expiredCount).apply()
        true
    }

    companion object {
        private const val TAG = "SafetyNetWorker"
        private const val STALE_CRASH_THRESHOLD_MS = 10L * 60L * 1000L
        private const val QUIET_LOG_INTERVAL_MS = 6L * 60L * 60L * 1000L
        private val quietTickLock = Any()
    }
}
