package io.github.oinzc.flamecontractor.core.diagnostics

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException

data class SafetyNetHeartbeatSnapshot(
    val previousStartedAtEpochMs: Long? = null,
    val lastStartedAtEpochMs: Long? = null,
    val lastFinishedAtEpochMs: Long? = null,
    val totalRunCount: Long = 0,
    val lastVersionCode: Long? = null,
    val lastOutcome: String? = null,
    val lastDurationMs: Long? = null,
)

/** Independent of the bounded diagnostic log, so quiet worker runs cannot erase evidence of a gap. */
class SafetyNetHeartbeatStore(
    initialSnapshot: SafetyNetHeartbeatSnapshot = SafetyNetHeartbeatSnapshot(),
    private val onPersist: ((SafetyNetHeartbeatSnapshot) -> Unit)? = null,
) {
    private var state = initialSnapshot
    @Synchronized fun recordStarted(startedAtEpochMs: Long, versionCode: Long) {
        state = state.copy(previousStartedAtEpochMs = state.lastStartedAtEpochMs,
            lastStartedAtEpochMs = startedAtEpochMs, totalRunCount = state.totalRunCount + 1,
            lastVersionCode = versionCode)
        onPersist?.invoke(state)
    }

    /** durationMs comes exclusively from elapsedRealtime deltas in SafetyNetWorker. */
    @Synchronized fun recordFinished(finishedAtEpochMs: Long, outcome: String, durationMs: Long) {
        state = state.copy(lastFinishedAtEpochMs = finishedAtEpochMs,
            lastOutcome = outcome.takeIf { it in OUTCOMES } ?: "error",
            lastDurationMs = durationMs.coerceAtLeast(0))
        onPersist?.invoke(state)
    }
    @Synchronized fun snapshot(): SafetyNetHeartbeatSnapshot = state

    internal suspend fun <T> trackRun(
        versionCode: Long, clockMillis: () -> Long, elapsedMillis: () -> Long, block: suspend () -> T,
    ): T {
        val startedElapsed = elapsedMillis()
        recordStarted(clockMillis(), versionCode)
        var outcome = "ok"
        try { return block() }
        catch (ce: CancellationException) { outcome = "cancelled"; throw ce }
        catch (ex: Throwable) { outcome = "error"; throw ex }
        finally { recordFinished(clockMillis(), outcome, (elapsedMillis() - startedElapsed).coerceAtLeast(0)) }
    }

    constructor(context: Context) : this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
    private constructor(prefs: SharedPreferences) : this(
        SafetyNetHeartbeatSnapshot(
            previousStartedAtEpochMs = prefs.optionalLong("previous"), lastStartedAtEpochMs = prefs.optionalLong("started"),
            lastFinishedAtEpochMs = prefs.optionalLong("finished"), totalRunCount = prefs.getLong("count", 0),
            lastVersionCode = prefs.optionalLong("version"), lastOutcome = prefs.getString("outcome", null)?.takeIf { it in OUTCOMES },
            lastDurationMs = prefs.optionalLong("duration")?.coerceAtLeast(0)),
        { s -> prefs.edit().apply {
            s.previousStartedAtEpochMs?.let { putLong("previous", it) }
            s.lastStartedAtEpochMs?.let { putLong("started", it) }
            s.lastFinishedAtEpochMs?.let { putLong("finished", it) }
            putLong("count", s.totalRunCount)
            s.lastVersionCode?.let { putLong("version", it) }
            putString("outcome", s.lastOutcome)
            s.lastDurationMs?.let { putLong("duration", it) }
        }.apply() },
    )

    companion object {
        const val PREFS_NAME = "flame_safety_net_heartbeat"
        private val OUTCOMES = setOf("ok", "error", "cancelled")
        @Volatile private var global: SafetyNetHeartbeatStore? = null
        fun resolve(context: Context): SafetyNetHeartbeatStore = global ?: synchronized(this) {
            global ?: SafetyNetHeartbeatStore(context.applicationContext ?: context).also { global = it }
        }
        private fun SharedPreferences.optionalLong(key: String): Long? = if (contains(key)) getLong(key, 0) else null
    }
}
