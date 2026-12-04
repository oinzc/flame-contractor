package io.github.oinzc.flamecontractor.scheduler

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import io.github.oinzc.flamecontractor.app.ProcessSessionRuntime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class WakeSelfTestStatus {
    SCHEDULED, CANCELLED, INVALIDATED_ENV_CHANGE, FAILED_ALARM_DENIED, FAILED_FGS_DENIED,
    FAILED_HANDOFF_INCOMPLETE, FAILED_FORCE_STOPPED, FAILED_NOT_TRIGGERED,
    PASSED_COLD_START, PASSED_WARM_PROCESS,
}

data class WakeSelfTestRecord(
    val generationId: Long,
    val status: WakeSelfTestStatus,
    val scheduledAtEpochMs: Long,
    val targetTriggerAtEpochMs: Long,
    val scheduledProcessSessionId: String,
    val receiverArrivedAtEpochMs: Long? = null,
    val servicePromotedAtEpochMs: Long? = null,
    val notificationPosted: Boolean? = null,
    val reopenedInForegroundSessionId: String? = null,
) {
    /** Safe for reports: process session identifiers are deliberately excluded. */
    fun diagnosticSummary(): String = status.name
}

interface WakeSelfTestAlarm {
    fun schedule(targetAtEpochMs: Long, generationId: Long)
    fun cancel()
}

/** No account, Room or WebView dependency; a test is a one-shot alarm, never a waiting service. */
class WakeSelfTestManager(
    private val alarm: WakeSelfTestAlarm,
    initialRecord: WakeSelfTestRecord? = null,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val sessionId: () -> String = { ProcessSessionRuntime.processSessionId },
    private val onPersist: ((WakeSelfTestRecord) -> Unit)? = null,
) {
    private val mutableRecord = MutableStateFlow(initialRecord)
    val record: StateFlow<WakeSelfTestRecord?> = mutableRecord.asStateFlow()
    @Synchronized fun snapshot(): WakeSelfTestRecord? = mutableRecord.value

    @Synchronized fun scheduleWakeSelfTest(delaySeconds: Long = DEFAULT_DELAY_SECONDS): WakeSelfTestRecord {
        require(delaySeconds in 1..3_600) { "Self-test delay out of range" }
        runCatching { alarm.cancel() }
        val now = clockMillis()
        val next = WakeSelfTestRecord(
            generationId = (snapshot()?.generationId ?: 0) + 1,
            status = WakeSelfTestStatus.SCHEDULED, scheduledAtEpochMs = now,
            targetTriggerAtEpochMs = now + delaySeconds * 1_000, scheduledProcessSessionId = sessionId(),
        )
        return try {
            save(next) // generation is durable before its alarm can be delivered
            alarm.schedule(next.targetTriggerAtEpochMs, next.generationId)
            next
        } catch (_: Exception) {
            runCatching { alarm.cancel() }
            next.copy(status = WakeSelfTestStatus.FAILED_ALARM_DENIED).also { save(it) }
        }
    }

    @Synchronized fun scheduleTwoMinuteTest(delaySeconds: Long = DEFAULT_DELAY_SECONDS): WakeSelfTestRecord =
        scheduleWakeSelfTest(delaySeconds)

    @Synchronized fun cancelActiveTest() {
        try { alarm.cancel() } finally {
            snapshot()?.takeIf { it.status == WakeSelfTestStatus.SCHEDULED }?.let { save(it.copy(status = WakeSelfTestStatus.CANCELLED)) }
        }
    }

    /**
     * Records that the user manually brought the foreground UI into a new process before the
     * scheduled alarm arrived. That process session cannot later count as a background cold-start pass.
     */
    @Synchronized fun onForegroundObserved(
        currentProcessSessionId: String = sessionId(),
    ): WakeSelfTestRecord? {
        val old = snapshot() ?: return null
        if (old.status == WakeSelfTestStatus.SCHEDULED &&
            old.receiverArrivedAtEpochMs == null &&
            currentProcessSessionId != old.scheduledProcessSessionId &&
            old.reopenedInForegroundSessionId != currentProcessSessionId
        ) {
            save(old.copy(reopenedInForegroundSessionId = currentProcessSessionId))
        }
        return snapshot()
    }

    @Synchronized fun inspectAndReconcile(
        nowEpochMs: Long = clockMillis(),
        wasForceStopped: Boolean? = null,
        currentProcessSessionId: String = sessionId(),
        observedInForeground: Boolean = false,
    ): WakeSelfTestRecord? {
        var current = snapshot() ?: return null
        if (current.status == WakeSelfTestStatus.SCHEDULED) {
            if (observedInForeground &&
                current.receiverArrivedAtEpochMs == null &&
                currentProcessSessionId != current.scheduledProcessSessionId &&
                current.reopenedInForegroundSessionId != currentProcessSessionId
            ) {
                current = current.copy(reopenedInForegroundSessionId = currentProcessSessionId)
                save(current)
            }
            val arrivedAt = current.receiverArrivedAtEpochMs
            val restartedAfterSchedule = currentProcessSessionId != current.scheduledProcessSessionId
            val nextStatus = when {
                arrivedAt == null && nowEpochMs > current.targetTriggerAtEpochMs + UNRECEIVED_GRACE_MS ->
                    if (wasForceStopped == true && restartedAfterSchedule) {
                        WakeSelfTestStatus.FAILED_FORCE_STOPPED
                    } else {
                        WakeSelfTestStatus.FAILED_NOT_TRIGGERED
                    }
                arrivedAt != null && nowEpochMs > arrivedAt + HANDOFF_GRACE_MS ->
                    WakeSelfTestStatus.FAILED_HANDOFF_INCOMPLETE
                else -> null
            }
            if (nextStatus != null) {
                save(current.copy(status = nextStatus))
                runCatching { alarm.cancel() }
            }
        }
        return snapshot()
    }

    @Synchronized fun onEnvironmentChanged(action: String) {
        if (action !in ENVIRONMENT_ACTIONS) return
        snapshot()?.takeIf { it.status == WakeSelfTestStatus.SCHEDULED }?.let {
            save(it.copy(status = WakeSelfTestStatus.INVALIDATED_ENV_CHANGE))
            runCatching { alarm.cancel() }
        }
    }

    @Synchronized fun onReceiverArrived(generationId: Long, receiverArrivedAtMs: Long) {
        active(generationId)?.let { old ->
            if (old.receiverArrivedAtEpochMs == null) save(old.copy(receiverArrivedAtEpochMs = receiverArrivedAtMs))
        }
    }

    @Synchronized fun onFgsDenied(generationId: Long) {
        active(generationId)?.let { save(it.copy(status = WakeSelfTestStatus.FAILED_FGS_DENIED)) }
    }

    @Synchronized fun onSelfTestExecuted(
        generationId: Long, receiverArrivedAtMs: Long, servicePromotedAtMs: Long,
        currentProcessSessionId: String, notificationPosted: Boolean,
    ): Boolean {
        val old = active(generationId) ?: return false
        val isColdStart = isColdStartExecution(old, currentProcessSessionId)
        save(old.copy(
            status = if (isColdStart) WakeSelfTestStatus.PASSED_COLD_START else WakeSelfTestStatus.PASSED_WARM_PROCESS,
            receiverArrivedAtEpochMs = receiverArrivedAtMs, servicePromotedAtEpochMs = servicePromotedAtMs,
            notificationPosted = notificationPosted,
        ))
        return true
    }

    /** Validates before notification too, so stale generations have no visible side effects. */
    @Synchronized fun executeAndNotify(
        generationId: Long, receiverArrivedAtMs: Long, servicePromotedAtMs: Long, currentProcessSessionId: String,
        notify: (coldStart: Boolean, delaySeconds: Long) -> Boolean,
    ): Boolean {
        val old = active(generationId) ?: return false
        val isColdStart = isColdStartExecution(old, currentProcessSessionId)
        val posted = runCatching {
            notify(
                isColdStart,
                ((servicePromotedAtMs - old.targetTriggerAtEpochMs).coerceAtLeast(0)) / 1_000,
            )
        }.getOrDefault(false)
        return onSelfTestExecuted(generationId, receiverArrivedAtMs, servicePromotedAtMs, currentProcessSessionId, posted)
    }

    private fun isColdStartExecution(record: WakeSelfTestRecord, currentProcessSessionId: String): Boolean =
        record.scheduledProcessSessionId != currentProcessSessionId &&
            record.reopenedInForegroundSessionId != currentProcessSessionId

    private fun active(generationId: Long): WakeSelfTestRecord? = snapshot()?.takeIf {
        it.generationId == generationId && it.status == WakeSelfTestStatus.SCHEDULED
    }
    private fun save(next: WakeSelfTestRecord) { onPersist?.invoke(next); mutableRecord.value = next }

    private constructor(context: Context, prefs: SharedPreferences) : this(
        AndroidWakeSelfTestAlarm(context), readRecord(prefs), onPersist = { r ->
            check(prefs.edit().clear().putLong("generation", r.generationId).putString("status", r.status.name)
                .putLong("scheduled", r.scheduledAtEpochMs).putLong("target", r.targetTriggerAtEpochMs)
                .putString("session", r.scheduledProcessSessionId).apply {
                    r.receiverArrivedAtEpochMs?.let { putLong("receiver", it) }
                    r.servicePromotedAtEpochMs?.let { putLong("service", it) }
                    r.notificationPosted?.let { putBoolean("notification", it) }
                    r.reopenedInForegroundSessionId?.let { putString("reopened_session", it) }
                }.commit()) { "Self-test persistence failed" }
        },
    )

    companion object {
        const val DEFAULT_DELAY_SECONDS: Long = 30L
        const val UNRECEIVED_GRACE_MS: Long = 60_000L
        const val HANDOFF_GRACE_MS: Long = 120_000L
        const val PREFS_NAME = "flame_wake_self_test"
        const val REQUEST_CODE_WAKE_SELF_TEST = 4106
        private val ENVIRONMENT_ACTIONS = setOf("android.intent.action.BOOT_COMPLETED", "android.intent.action.TIME_SET",
            "android.intent.action.TIMEZONE_CHANGED", "android.intent.action.MY_PACKAGE_REPLACED")
        @Volatile private var global: WakeSelfTestManager? = null
        fun resolve(context: Context): WakeSelfTestManager = global ?: synchronized(this) {
            val app = context.applicationContext ?: context
            global ?: WakeSelfTestManager(app, app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)).also { global = it }
        }
        private fun readRecord(p: SharedPreferences): WakeSelfTestRecord? {
            if (!p.contains("generation")) return null
            val status = runCatching { WakeSelfTestStatus.valueOf(p.getString("status", "")!!) }.getOrNull() ?: return null
            return WakeSelfTestRecord(
                generationId = p.getLong("generation", 0),
                status = status,
                scheduledAtEpochMs = p.getLong("scheduled", 0),
                targetTriggerAtEpochMs = p.getLong("target", 0),
                scheduledProcessSessionId = p.getString("session", "").orEmpty(),
                receiverArrivedAtEpochMs = if (p.contains("receiver")) p.getLong("receiver", 0) else null,
                servicePromotedAtEpochMs = if (p.contains("service")) p.getLong("service", 0) else null,
                notificationPosted = if (p.contains("notification")) p.getBoolean("notification", false) else null,
                reopenedInForegroundSessionId = p.getString("reopened_session", null)?.takeIf { it.isNotBlank() },
            )
        }
    }
}

private class AndroidWakeSelfTestAlarm(private val context: Context) : WakeSelfTestAlarm {
    private fun pending(flags: Int, generationId: Long = 0): PendingIntent? = PendingIntent.getBroadcast(
        context, WakeSelfTestManager.REQUEST_CODE_WAKE_SELF_TEST,
        Intent(context, AlarmWakeReceiver::class.java).apply {
            action = ScheduleCoordinator.ACTION_ALARM_WAKE
            putExtra(ExecutionDispatchContract.EXTRA_ALARM_KIND, ScheduleCoordinator.KIND_WAKE_SELF_TEST)
            putExtra(ExecutionDispatchContract.EXTRA_SELF_TEST_GENERATION, generationId)
        }, flags or PendingIntent.FLAG_IMMUTABLE)

    override fun schedule(targetAtEpochMs: Long, generationId: Long) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: error("AlarmManager unavailable")
        val operation = pending(PendingIntent.FLAG_UPDATE_CURRENT, generationId) ?: error("Alarm intent unavailable")
        val show = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, WakeSelfTestManager.REQUEST_CODE_WAKE_SELF_TEST, it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        manager.setAlarmClock(AlarmManager.AlarmClockInfo(targetAtEpochMs, show), operation)
    }
    override fun cancel() {
        val operation = pending(PendingIntent.FLAG_NO_CREATE) ?: return
        try { context.getSystemService(AlarmManager::class.java)?.cancel(operation) } finally { operation.cancel() }
    }
}
