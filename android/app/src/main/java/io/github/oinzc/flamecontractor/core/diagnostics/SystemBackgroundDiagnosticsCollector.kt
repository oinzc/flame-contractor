package io.github.oinzc.flamecontractor.core.diagnostics

import android.app.ActivityManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build

data class SanitizedProcessExitRecord(val timestampEpochMs: Long, val reason: String, val importance: String)
data class SystemBackgroundDiagnostics(
    val collectedAtEpochMs: Long,
    val isBackgroundRestricted: Boolean?,
    val appStandbyBucket: String?,
    val wasForceStoppedOnLastStart: Boolean?,
    val recentProcessExits: List<SanitizedProcessExitRecord>,
)

/** Reads only timestamp + numeric reason/importance; never materializes descriptive process data. */
object SystemBackgroundDiagnosticsCollector {
    @Volatile var wasForceStoppedOnLastStart: Boolean? = null
        private set
    @Volatile var processStartSnapshot: SystemBackgroundDiagnostics? = null
        private set

    fun captureProcessStartSnapshot(context: Context): SystemBackgroundDiagnostics {
        wasForceStoppedOnLastStart = if (Build.VERSION.SDK_INT >= 35) runCatching {
            context.getSystemService(ActivityManager::class.java)
                ?.getHistoricalProcessStartReasons(1)?.firstOrNull()?.wasForceStopped()
        }.getOrNull() else null
        return collect(context).also { processStartSnapshot = it }
    }

    fun collect(context: Context): SystemBackgroundDiagnostics {
        return collectSnapshot(Build.VERSION.SDK_INT, System.currentTimeMillis(), backgroundRestricted = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted
            } else {
                null
            }
        }, standbyBucket = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                context.getSystemService(UsageStatsManager::class.java)?.appStandbyBucket
            } else {
                null
            }
        }, processExits = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                context.getSystemService(ActivityManager::class.java)
                    ?.getHistoricalProcessExitReasons(context.packageName, 0, 5).orEmpty().take(5).mapNotNull { info ->
                        runCatching { SanitizedProcessExitRecord(info.timestamp, mapExitReason(info.reason), mapImportance(info.importance)) }.getOrNull()
                    }.sortedByDescending { it.timestampEpochMs }
            } else {
                emptyList()
            }
        }, forceStopped = wasForceStoppedOnLastStart)
    }

    internal fun collectSnapshot(
        sdkInt: Int, nowEpochMs: Long, backgroundRestricted: () -> Boolean?, standbyBucket: () -> Int?,
        processExits: () -> List<SanitizedProcessExitRecord>, forceStopped: Boolean?,
    ): SystemBackgroundDiagnostics = SystemBackgroundDiagnostics(
        nowEpochMs,
        if (sdkInt >= 28) runCatching(backgroundRestricted).getOrNull() else null,
        if (sdkInt >= 28) runCatching { standbyBucket()?.let(::mapStandbyBucket) }.getOrNull() else null,
        if (sdkInt >= 35) forceStopped else null,
        if (sdkInt >= 30) runCatching { processExits().sortedByDescending { it.timestampEpochMs }.take(5) }
            .getOrDefault(emptyList()) else emptyList(),
    )

    // Numeric maps intentionally run on the JVM without loading android framework constants.
    private val exitReasons = listOf("UNKNOWN", "EXIT_SELF", "SIGNALED", "LOW_MEMORY", "CRASH", "CRASH_NATIVE", "ANR",
        "INITIALIZATION_FAILURE", "PERMISSION_CHANGE", "EXCESSIVE_RESOURCE_USAGE", "USER_REQUESTED", "USER_STOPPED",
        "DEPENDENCY_DIED", "OTHER", "FREEZER", "PACKAGE_STATE_CHANGE", "PACKAGE_UPDATED")
    internal val VALID_EXIT_REASONS: Set<String> = exitReasons.toSet()
    internal val VALID_IMPORTANCES: Set<String> = setOf(
        "FOREGROUND", "FOREGROUND_SERVICE", "TOP_SLEEPING", "VISIBLE", "PERCEPTIBLE",
        "SERVICE", "CANT_SAVE_STATE", "CACHED", "EMPTY", "GONE", "UNKNOWN",
    )
    internal val VALID_STANDBY_BUCKETS: Set<String> = setOf(
        "EXEMPTED", "ACTIVE", "WORKING_SET", "FREQUENT", "RARE", "RESTRICTED", "NEVER", "UNKNOWN",
    )
    fun mapExitReason(code: Int): String = exitReasons.getOrNull(code) ?: "UNKNOWN"
    fun mapImportance(code: Int): String = when (code) {
        100 -> "FOREGROUND"; 125 -> "FOREGROUND_SERVICE"; 150, 325 -> "TOP_SLEEPING"
        200 -> "VISIBLE"; 130, 230 -> "PERCEPTIBLE"; 170 -> "CANT_SAVE_STATE"
        300 -> "SERVICE"; 350 -> "CANT_SAVE_STATE"; 400 -> "CACHED"; 500 -> "EMPTY"; 1000 -> "GONE"
        else -> "UNKNOWN"
    }
    fun mapStandbyBucket(bucket: Int): String = when (bucket) {
        5 -> "EXEMPTED"; 10 -> "ACTIVE"; 20 -> "WORKING_SET"; 30 -> "FREQUENT"
        40 -> "RARE"; 45 -> "RESTRICTED"; 50 -> "NEVER"; else -> "UNKNOWN"
    }

    fun safeExitReason(value: String): String = value.takeIf { it in VALID_EXIT_REASONS } ?: "UNKNOWN"
    fun safeImportance(value: String): String = value.takeIf { it in VALID_IMPORTANCES } ?: "UNKNOWN"
    fun safeStandbyBucket(value: String?): String? = value?.let { raw ->
        raw.takeIf { it in VALID_STANDBY_BUCKETS } ?: "UNKNOWN"
    }
}
