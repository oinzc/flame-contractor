package io.github.oinzc.flamecontractor.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.oinzc.flamecontractor.execution.ExecutionMutex
import io.github.oinzc.flamecontractor.core.diagnostics.DiagnosticLogStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Thin alarm -> FGS handoff on the happy path (no Room, recovery wait, planner, or WebView work).
 * Only when FGS start/promotion fails or times out for a business alarm does it run a bounded
 * reschedule fallback so remaining in-window recovery attempts are not dropped.
 */
class AlarmWakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != null && intent.action != ScheduleCoordinator.ACTION_ALARM_WAKE) return
        val app = context.applicationContext ?: context
        val kind = safeAlarmKind(intent?.getStringExtra(ExecutionDispatchContract.EXTRA_ALARM_KIND))
        val receivedAt = System.currentTimeMillis()
        val selfTestGeneration = intent?.getLongExtra(ExecutionDispatchContract.EXTRA_SELF_TEST_GENERATION, -1L) ?: -1L
        val recoveryGeneration = intent?.getLongExtra(ExecutionDispatchContract.EXTRA_RECOVERY_GENERATION, -1L)
            ?.takeIf { it > 0L }
        val release = ReceiverWakeLock.acquire(app, "FlameContractor::AlarmHandoffLock")
        val pending = try { goAsync() } catch (_: Throwable) { release(); return }
        val lifetime = ReceiverHandoffLifetime(release) { pending.finish() }
        try {
            val job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                try {
                    val completed = withTimeoutOrNull(RECEIVER_TOTAL_TIMEOUT_MS) {
                        if (kind != ScheduleCoordinator.KIND_WAKE_SELF_TEST &&
                            ExecutionMutex.isInstallHandoffActive() &&
                            ScheduleCoordinator(app).deferForInstallHandoff()
                        ) return@withTimeoutOrNull true
                        handleAlarmWakeHandoff(
                            kind = kind,
                            receivedAt = receivedAt,
                            selfTestGeneration = selfTestGeneration,
                            recoveryGeneration = recoveryGeneration,
                            nowMillis = System::currentTimeMillis,
                            recordLog = { category, event, level, detail ->
                                DiagnosticLogStore.recordGlobal(category, event, level, detail)
                            },
                            recordWindowRecoveryReceived = { at, gen ->
                                WindowRecoveryBudgetStore.resolve(app).recordAlarmReceived(at, gen)
                            },
                            registerHandoff = WakeHandoffRegistry::register,
                            startFgs = { action, handoffId ->
                                ExecutionDispatchContract.startExecutionForegroundServiceResult(
                                    context = app,
                                    action = action,
                                    alarmKind = kind,
                                    handoffId = handoffId,
                                    receivedAtMs = receivedAt,
                                    selfTestGeneration = selfTestGeneration,
                                )
                            },
                            awaitHandoff = { handoffId -> WakeHandoffRegistry.awaitHandoffResult(handoffId) },
                            removeHandoff = WakeHandoffRegistry::remove,
                            onSelfTestReceiverArrived = { gen, at ->
                                WakeSelfTestManager.resolve(app).onReceiverArrived(gen, at)
                            },
                            onSelfTestFgsDenied = { gen ->
                                WakeSelfTestManager.resolve(app).onFgsDenied(gen)
                            },
                            rescheduleOnHandoffFailure = { source ->
                                withTimeoutOrNull(FAILURE_RESCHEDULE_TIMEOUT_MS) {
                                    ScheduleCoordinator(app).rescheduleAfterHandoffFailure(source = source)
                                }
                            },
                        )
                        true
                    }
                    if (completed == null) {
                        DiagnosticLogStore.recordGlobal("SCHED", "alarm_eval_timeout", "WARN", "kind=$kind")
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (ex: Throwable) {
                    DiagnosticLogStore.recordGlobal(
                        "SCHED", "alarm_fire_error", "ERROR", "kind=$kind ex=${ex.javaClass.simpleName}",
                    )
                } finally {
                    lifetime.close()
                }
            }
            job.invokeOnCompletion { lifetime.close() }
        } catch (_: Throwable) {
            lifetime.close()
        }
    }

    companion object {
        private const val RECEIVER_TOTAL_TIMEOUT_MS = 7_500L
        private const val FAILURE_RESCHEDULE_TIMEOUT_MS = 2_500L
    }
}

internal suspend fun handleAlarmWakeHandoff(
    kind: String,
    receivedAt: Long,
    selfTestGeneration: Long,
    recoveryGeneration: Long?,
    nowMillis: () -> Long = System::currentTimeMillis,
    recordLog: (category: String, event: String, level: String, detail: String) -> Unit,
    recordWindowRecoveryReceived: (Long, Long?) -> Boolean,
    registerHandoff: () -> String,
    startFgs: (action: String, handoffId: String) -> DispatchStartResult,
    awaitHandoff: suspend (String) -> WakeHandoffResult,
    removeHandoff: (String) -> Unit,
    onSelfTestReceiverArrived: (Long, Long) -> Unit,
    onSelfTestFgsDenied: (Long) -> Unit,
    rescheduleOnHandoffFailure: suspend (source: String) -> Unit,
) {
    var handoffId: String? = null
    try {
        recordLog(
            "SCHED",
            "alarm_received",
            "INFO",
            "kind=$kind lagMs=${(nowMillis() - receivedAt).coerceAtLeast(0)}",
        )
        if (kind == ScheduleCoordinator.KIND_WINDOW_RECOVERY) {
            recordWindowRecoveryReceived(receivedAt, recoveryGeneration)
        }
        val isSelfTest = kind == ScheduleCoordinator.KIND_WAKE_SELF_TEST
        val action = if (isSelfTest) {
            ExecutionDispatchContract.ACTION_RUN_WAKE_SELF_TEST
        } else {
            ExecutionDispatchContract.ACTION_EVALUATE_SCHEDULE
        }
        handoffId = registerHandoff()
        val result = startFgs(action, handoffId)
        if (isSelfTest) {
            onSelfTestReceiverArrived(selfTestGeneration, receivedAt)
        }
        var shouldRescheduleFallback = false
        when (result) {
            DispatchStartResult.SUBMITTED -> when (awaitHandoff(handoffId)) {
                WakeHandoffResult.CONFIRMED -> Unit
                WakeHandoffResult.CONFIRMED_WITHOUT_WAKELOCK ->
                    recordLog("SCHED", "fgs_handoff_no_wakelock", "WARN", "kind=$kind")
                WakeHandoffResult.TIMED_OUT -> {
                    recordLog("SCHED", "fgs_handoff_timeout", "WARN", "kind=$kind")
                    if (!isSelfTest) shouldRescheduleFallback = true
                }
                WakeHandoffResult.FAILED -> {
                    if (isSelfTest) onSelfTestFgsDenied(selfTestGeneration)
                    else shouldRescheduleFallback = true
                }
            }
            DispatchStartResult.DENIED -> {
                if (isSelfTest) onSelfTestFgsDenied(selfTestGeneration)
                else shouldRescheduleFallback = true
            }
            DispatchStartResult.NOT_NEEDED -> Unit
        }
        if (shouldRescheduleFallback) {
            try {
                rescheduleOnHandoffFailure(ScheduleCoordinator.ALARM_HANDOFF_RETRY_SOURCE)
            } catch (ce: CancellationException) {
                throw ce
            } catch (ex: Throwable) {
                recordLog(
                    "SCHED",
                    "alarm_retry_resched_err",
                    "ERROR",
                    "kind=$kind ex=${ex.javaClass.simpleName}",
                )
            }
        }
    } finally {
        handoffId?.let(removeHandoff)
    }
}

internal fun safeAlarmKind(kind: String?): String = kind.takeIf { it in setOf(
    ScheduleCoordinator.KIND_SCHEDULED_WAKE, ScheduleCoordinator.KIND_WINDOW_RECOVERY,
    ScheduleCoordinator.KIND_AUTH_RECHECK, ScheduleCoordinator.KIND_RETRY_BACKOFF,
    ScheduleCoordinator.KIND_AUTO_SCAN, ScheduleCoordinator.KIND_WAKE_SELF_TEST,
) } ?: "unknown"
