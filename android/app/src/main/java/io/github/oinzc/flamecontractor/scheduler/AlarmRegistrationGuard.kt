package io.github.oinzc.flamecontractor.scheduler

internal object AutoScanAlarmPolicy {
    const val MIN_AUTO_SCAN_ALARM_LEAD_MS = 60_000L

    fun safeTriggerAt(nextAutoScanAt: Long, nowMs: Long): Long =
        maxOf(nextAutoScanAt, nowMs + MIN_AUTO_SCAN_ALARM_LEAD_MS)
}

internal fun installHandoffRetryAtMillis(now: Long, remainingMs: Long): Long =
    now + minOf(30_000L, remainingMs + 5_000L)

internal data class ExecutionHandoffRetry(val startedAt: Long, val attempts: Int, val triggerAt: Long)

private val executionHandoffRetryDelays = listOf(15_000L, 30_000L, 60_000L)
private const val EXECUTION_HANDOFF_RETRY_WINDOW_MS = 10 * 60_000L

internal fun planExecutionHandoffRetry(now: Long, previous: ExecutionHandoffRetry?): ExecutionHandoffRetry? {
    val episode = previous?.takeIf { now - it.startedAt in 0 until EXECUTION_HANDOFF_RETRY_WINDOW_MS }
    if (episode != null && now < episode.triggerAt) return null
    val attempts = episode?.attempts ?: 0
    val delay = executionHandoffRetryDelays.getOrNull(attempts) ?: return null
    return ExecutionHandoffRetry(episode?.startedAt ?: now, attempts + 1, now + delay)
}

/** Only successful identical registrations within the short window suppress an AlarmManager call. */
internal class AlarmRegistrationGuard {
    private data class Fingerprint(val triggerAt: Long, val mode: String, val registeredAtElapsedMs: Long)
    private val recent = mutableMapOf<String, Fingerprint>()

    @Synchronized
    fun register(kind: String, triggerAt: Long, mode: String, elapsedMs: Long, register: () -> Unit): Boolean {
        val previous = recent[kind]
        if (previous != null && previous.triggerAt == triggerAt && previous.mode == mode &&
            elapsedMs - previous.registeredAtElapsedMs in 0 until DEDUP_WINDOW_MS
        ) return false
        register()
        recent[kind] = Fingerprint(triggerAt, mode, elapsedMs)
        return true
    }

    @Synchronized
    fun nextTriggerAt(kind: String): Long? = recent[kind]?.triggerAt

    @Synchronized
    fun nextExactTriggerAt(now: Long): Long? = recent.values
        .filter { it.triggerAt >= now && (it.mode == "alarm_clock" || it.mode == "exact") }
        .minOfOrNull { it.triggerAt }

    @Synchronized
    fun clear(kind: String) {
        recent.remove(kind)
    }

    private companion object {
        const val DEDUP_WINDOW_MS = 3_000L
    }
}
