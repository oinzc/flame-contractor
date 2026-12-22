package io.github.oinzc.flamecontractor.scheduler

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import io.github.oinzc.flamecontractor.core.diagnostics.DiagnosticLogStore
import io.github.oinzc.flamecontractor.data.db.DEFAULT_ACCOUNT_ID

enum class DispatchStartResult { NOT_NEEDED, SUBMITTED, DENIED }

/**
 * 调度层与 Task 6 ExecutionForegroundService 之间的共享启动契约。
 * 零反射直接通过 ComponentName(packageName, EXECUTION_SERVICE_CLASS) 构造显式 Intent，
 * 并在后台启动受限时安全捕获异常避免崩溃。
 */
object ExecutionDispatchContract {

    private const val TAG = "ExecutionDispatch"

    const val EXECUTION_SERVICE_CLASS = "io.github.oinzc.flamecontractor.execution.ExecutionForegroundService"
    const val ACTION_RUN_SCHEDULED = "io.github.oinzc.flamecontractor.action.RUN_SCHEDULED"
    const val ACTION_AUTH_RECHECK = "io.github.oinzc.flamecontractor.action.AUTH_RECHECK"
    const val ACTION_RUN_AUTO_SCAN = "io.github.oinzc.flamecontractor.action.RUN_AUTO_SCAN"
    const val ACTION_EVALUATE_SCHEDULE = "io.github.oinzc.flamecontractor.action.EVALUATE_SCHEDULE"
    const val ACTION_RUN_WAKE_SELF_TEST = "io.github.oinzc.flamecontractor.action.RUN_WAKE_SELF_TEST"
    const val ACTION_CANCEL_QUEUED = "io.github.oinzc.flamecontractor.action.CANCEL_QUEUED"
    const val EXTRA_ALARM_KIND = "alarm_kind"
    const val EXTRA_WAKE_HANDOFF_ID = "wake_handoff_id"
    const val EXTRA_RECEIVED_AT_MS = "received_at_ms"
    const val EXTRA_SELF_TEST_GENERATION = "self_test_generation"
    const val EXTRA_RECOVERY_GENERATION = "recovery_generation"
    const val EXTRA_TRIGGER_REASON = "trigger_reason"
    const val EXTRA_ACCOUNT_ID = "account_id"
    const val EXTRA_REQUEST_ID = "request_id"
    const val EXTRA_QUEUED_BUSINESS_DATE = "queued_business_date"
    const val EXTRA_WINDOW_END_EPOCH_MS = "window_end_epoch_ms"

    fun createExecutionServiceIntent(
        context: Context,
        action: String,
        accountId: String,
        triggerReason: String,
    ): Intent {
        val appContext = context.applicationContext ?: context
        return Intent(action).apply {
            component = ComponentName(appContext.packageName, EXECUTION_SERVICE_CLASS)
            putExtra(EXTRA_ACCOUNT_ID, accountId)
            putExtra(EXTRA_TRIGGER_REASON, triggerReason)
        }
    }

    fun startExecutionForegroundService(
        context: Context,
        action: String,
        accountId: String,
        triggerReason: String,
    ): Boolean = startExecutionForegroundServiceResult(context, action, accountId, triggerReason) == DispatchStartResult.SUBMITTED

    fun startExecutionForegroundServiceResult(
        context: Context,
        action: String,
        accountId: String = DEFAULT_ACCOUNT_ID,
        triggerReason: String = "alarm",
        alarmKind: String? = null,
        handoffId: String? = null,
        receivedAtMs: Long? = null,
        selfTestGeneration: Long? = null,
    ): DispatchStartResult {
        val appContext = context.applicationContext ?: context
        val intent = createExecutionServiceIntent(
            context = appContext,
            action = action,
            accountId = accountId,
            triggerReason = triggerReason,
        )
        alarmKind?.let { intent.putExtra(EXTRA_ALARM_KIND, it) }
        handoffId?.let { intent.putExtra(EXTRA_WAKE_HANDOFF_ID, it) }
        receivedAtMs?.let { intent.putExtra(EXTRA_RECEIVED_AT_MS, it) }
        selfTestGeneration?.let { intent.putExtra(EXTRA_SELF_TEST_GENERATION, it) }
        return startServiceIntent(appContext, intent, accountId, triggerReason)
    }

    private fun startServiceIntent(
        appContext: Context,
        intent: Intent,
        accountId: String,
        triggerReason: String,
    ): DispatchStartResult {
        val safeAccountTag = DiagnosticLogStore.safeAccountTag(accountId)
        val action = intent.action.orEmpty()
        val shortAction = action.substringAfterLast('.')
        return try {
            ContextCompat.startForegroundService(appContext, intent)
            DiagnosticLogStore.recordGlobal(
                category = "SCHED",
                event = "fgs_start_ok",
                level = "INFO",
                detail = "action=$shortAction reason=$triggerReason",
                accountTag = safeAccountTag,
            )
            DispatchStartResult.SUBMITTED
        } catch (ex: SecurityException) {
            DiagnosticLogStore.recordGlobal(
                category = "SCHED",
                event = "fgs_start_denied",
                level = "ERROR",
                detail = "action=$shortAction reason=$triggerReason ex=${ex.javaClass.simpleName}",
                accountTag = safeAccountTag,
            )
            Log.w(TAG, "Foreground service start denied action=$action reason=$triggerReason type=${ex.javaClass.simpleName}")
            DispatchStartResult.DENIED
        } catch (ex: IllegalStateException) {
            // 包含 Android 12+ ForegroundServiceStartNotAllowedException
            DiagnosticLogStore.recordGlobal(
                category = "SCHED",
                event = "fgs_start_denied",
                level = "ERROR",
                detail = "action=$shortAction reason=$triggerReason ex=${ex.javaClass.simpleName}",
                accountTag = safeAccountTag,
            )
            Log.w(TAG, "Foreground service start disallowed action=$action reason=$triggerReason type=${ex.javaClass.simpleName}")
            DispatchStartResult.DENIED
        }
    }

    fun decideAction(
        evaluation: ScheduleEvaluation,
        autoScanEvaluation: AutoScanEvaluation? = null,
    ): String? = when {
        evaluation.shouldTriggerAuthRecheck -> ACTION_AUTH_RECHECK
        evaluation.dueTargets.isNotEmpty() -> ACTION_RUN_SCHEDULED
        autoScanEvaluation?.shouldTriggerNow == true -> ACTION_RUN_AUTO_SCAN
        else -> null
    }

    fun dispatchEvaluationIfNeeded(
        context: Context,
        accountId: String,
        evaluation: ScheduleEvaluation,
        triggerSource: String,
        autoScanEvaluation: AutoScanEvaluation? = null,
    ): Boolean {
        val action = decideAction(evaluation, autoScanEvaluation) ?: return false
        val reasonSuffix = when (action) {
            ACTION_AUTH_RECHECK -> "auth_recheck"
            ACTION_RUN_SCHEDULED -> "scheduled"
            ACTION_RUN_AUTO_SCAN -> "auto_scan"
            else -> "unknown"
        }
        val reason = "${triggerSource}_$reasonSuffix"
        val appContext = context.applicationContext ?: context
        val intent = createExecutionServiceIntent(appContext, action, accountId, reason)
            .putExtra(EXTRA_QUEUED_BUSINESS_DATE, evaluation.businessDate.toString())
        evaluation.earliestDueCutoffAt?.let { intent.putExtra(EXTRA_WINDOW_END_EPOCH_MS, it.toEpochMilli()) }
        return startServiceIntent(appContext, intent, accountId, reason) == DispatchStartResult.SUBMITTED
    }
}
