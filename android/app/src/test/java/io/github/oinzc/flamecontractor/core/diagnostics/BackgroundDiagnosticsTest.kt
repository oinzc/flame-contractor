package io.github.oinzc.flamecontractor.core.diagnostics

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest

class BackgroundDiagnosticsTest {
    @Test fun apiGatesAndIndependentFailuresDoNotHideOtherSystemEvidence() {
        for (sdk in listOf(26, 28, 30, 35)) {
            var restrictedReads = 0
            var bucketReads = 0
            var exitReads = 0
            val result = SystemBackgroundDiagnosticsCollector.collectSnapshot(sdk, 100,
                backgroundRestricted = { restrictedReads++; throw SecurityException() },
                standbyBucket = { bucketReads++; 40 },
                processExits = { exitReads++; List(8) { SanitizedProcessExitRecord(it.toLong(), "CRASH", "CACHED") } },
                forceStopped = true)
            assertNull(result.isBackgroundRestricted)
            assertEquals(if (sdk >= 28) "RARE" else null, result.appStandbyBucket)
            assertEquals(if (sdk >= 28) 1 else 0, restrictedReads)
            assertEquals(if (sdk >= 28) 1 else 0, bucketReads)
            assertEquals(if (sdk >= 30) 1 else 0, exitReads)
            assertEquals(if (sdk >= 30) 5 else 0, result.recentProcessExits.size)
            assertEquals(if (sdk >= 35) true else null, result.wasForceStoppedOnLastStart)
        }
    }

    @Test fun heartbeatRunTracksWallClockSeparatelyFromMonotonicDurationAndRethrowsCancellation() = runTest {
        for (kind in listOf("ok", "error", "cancelled")) {
            val store = SafetyNetHeartbeatStore()
            var wall = 50_000L
            var elapsed = 200L
            try {
                store.trackRun(7, { wall }, { elapsed }) {
                    wall = 1_000L // system clock was turned back
                    elapsed = 215L
                    when (kind) {
                        "cancelled" -> throw CancellationException()
                        "error" -> throw IllegalStateException()
                    }
                }
                assertEquals("ok", kind)
            } catch (_: CancellationException) { assertEquals("cancelled", kind) }
            catch (_: IllegalStateException) { assertEquals("error", kind) }
            assertEquals(kind, store.snapshot().lastOutcome)
            assertEquals(15L, store.snapshot().lastDurationMs)
            assertEquals(1_000L, store.snapshot().lastFinishedAtEpochMs)
        }
    }
    @Test fun heartbeatRetainsPreviousGapAndSanitizesOutcomeAndDuration() {
        var persisted = SafetyNetHeartbeatSnapshot()
        val store = SafetyNetHeartbeatStore(onPersist = { persisted = it })
        store.recordStarted(1_000, 1)
        store.recordFinished(2_000, "ok", 35)
        store.recordStarted(90_000, 2)
        store.recordFinished(91_000, "cookie=secret", -10)
        assertEquals(1_000L, store.snapshot().previousStartedAtEpochMs)
        assertEquals(90_000L, store.snapshot().lastStartedAtEpochMs)
        assertEquals(2L, store.snapshot().totalRunCount)
        assertEquals("error", store.snapshot().lastOutcome)
        assertEquals(0L, store.snapshot().lastDurationMs)
        assertEquals(store.snapshot(), SafetyNetHeartbeatStore(persisted).snapshot())
        for (outcome in listOf("ok", "error", "cancelled")) {
            store.recordFinished(0, outcome, 25)
            assertEquals(outcome, store.snapshot().lastOutcome)
        }
    }

    @Test fun systemCodesUseClosedWhitelistsIncludingUnknownValues() {
        val reasons = listOf("UNKNOWN", "EXIT_SELF", "SIGNALED", "LOW_MEMORY", "CRASH", "CRASH_NATIVE", "ANR", "INITIALIZATION_FAILURE", "PERMISSION_CHANGE", "EXCESSIVE_RESOURCE_USAGE", "USER_REQUESTED", "USER_STOPPED", "DEPENDENCY_DIED", "OTHER", "FREEZER", "PACKAGE_STATE_CHANGE", "PACKAGE_UPDATED")
        reasons.forEachIndexed { index, expected -> assertEquals(expected, SystemBackgroundDiagnosticsCollector.mapExitReason(index)) }
        assertEquals("UNKNOWN", SystemBackgroundDiagnosticsCollector.mapExitReason(999))
        assertEquals("UNKNOWN", SystemBackgroundDiagnosticsCollector.mapExitReason(-1))
        mapOf(100 to "FOREGROUND", 125 to "FOREGROUND_SERVICE", 130 to "PERCEPTIBLE", 150 to "TOP_SLEEPING", 200 to "VISIBLE", 230 to "PERCEPTIBLE", 300 to "SERVICE", 325 to "TOP_SLEEPING", 350 to "CANT_SAVE_STATE", 400 to "CACHED", 500 to "EMPTY", 1000 to "GONE").forEach { (code, expected) ->
            assertEquals(expected, SystemBackgroundDiagnosticsCollector.mapImportance(code))
        }
        assertEquals("UNKNOWN", SystemBackgroundDiagnosticsCollector.mapImportance(777))
        mapOf(5 to "EXEMPTED", 10 to "ACTIVE", 20 to "WORKING_SET", 30 to "FREQUENT", 40 to "RARE", 45 to "RESTRICTED", 50 to "NEVER").forEach { (code, expected) ->
            assertEquals(expected, SystemBackgroundDiagnosticsCollector.mapStandbyBucket(code))
        }
        assertEquals("UNKNOWN", SystemBackgroundDiagnosticsCollector.mapStandbyBucket(-1))
    }
}
