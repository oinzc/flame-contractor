package io.github.oinzc.flamecontractor.scheduler

internal object AutoScanAlarmPolicy {
    const val MIN_AUTO_SCAN_ALARM_LEAD_MS = 60_000L

    fun safeTriggerAt(nextAutoScanAt: Long, nowMs: Long): Long =
        maxOf(nextAutoScanAt, nowMs + MIN_AUTO_SCAN_ALARM_LEAD_MS)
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
    fun clear(kind: String) {
        recent.remove(kind)
    }

    private companion object {
        const val DEDUP_WINDOW_MS = 3_000L
    }
}
