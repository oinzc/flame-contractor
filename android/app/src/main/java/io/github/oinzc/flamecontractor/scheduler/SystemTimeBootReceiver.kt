package io.github.oinzc.flamecontractor.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.oinzc.flamecontractor.app.FlameApplication
import io.github.oinzc.flamecontractor.core.diagnostics.DiagnosticLogStore
import io.github.oinzc.flamecontractor.core.update.AppUpdateScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** System events ONLY rebuild alarms/work; BOOT_COMPLETED never starts a dataSync FGS. */
class SystemTimeBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action?.takeIf { it in SUPPORTED_ACTIONS } ?: return
        val app = context.applicationContext ?: context
        val release = ReceiverWakeLock.acquire(app, "FlameContractor::SystemReschedLock")
        val pending = try { goAsync() } catch (_: Throwable) { release(); return }
        val lifetime = ReceiverHandoffLifetime(release) { pending.finish() }
        try {
            val job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                try {
                    val completed = withTimeoutOrNull(8_000L) {
                        (app as? FlameApplication)?.container?.appUpdateManager?.let { manager ->
                            if (action == Intent.ACTION_MY_PACKAGE_REPLACED) {
                                manager.handleUpgradeCompletedIfNeeded(packageReplaced = true)
                            }
                            val state = manager.state.value
                            AppUpdateScheduler.syncPeriodicWork(app, state.autoCheckEnabled, state.isConfigured)
                        }
                        val coordinator = ScheduleCoordinator(app)
                        executeSystemRescheduleWork(
                            action = action,
                            onEnvironmentChanged = { act ->
                                WakeSelfTestManager.resolve(app).onEnvironmentChanged(act)
                            },
                            ensureSafetyNet = coordinator::ensureSafetyNetPeriodicWork,
                            rescheduleAll = { src -> coordinator.rescheduleAll(source = src) != null },
                            recordLog = { cat, event, level, detail ->
                                DiagnosticLogStore.recordGlobal(cat, event, level, detail)
                            },
                        )
                        true
                    }
                    if (completed == null) DiagnosticLogStore.recordGlobal("SCHED", "sys_resched_timeout", "WARN")
                } catch (ce: CancellationException) { throw ce }
                catch (ex: Throwable) {
                    DiagnosticLogStore.recordGlobal("SCHED", "sys_resched_error", "ERROR", "ex=${ex.javaClass.simpleName}")
                } finally { lifetime.close() }
            }
            job.invokeOnCompletion { lifetime.close() }
        } catch (_: Throwable) { lifetime.close() }
    }
    companion object {
        private val SUPPORTED_ACTIONS = setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_MY_PACKAGE_REPLACED)
    }
}

internal suspend fun executeSystemRescheduleWork(
    action: String,
    onEnvironmentChanged: (String) -> Unit,
    ensureSafetyNet: () -> Unit,
    rescheduleAll: suspend (source: String) -> Boolean,
    recordLog: (category: String, event: String, level: String, detail: String) -> Unit,
) {
    runCatching { onEnvironmentChanged(action) }
    ensureSafetyNet()
    val suffix = action.substringAfterLast('.')
    val hasWake = rescheduleAll("sys_${suffix.lowercase()}")
    recordLog("SCHED", "sys_resched", "INFO", "action=$suffix hasWake=$hasWake")
}
