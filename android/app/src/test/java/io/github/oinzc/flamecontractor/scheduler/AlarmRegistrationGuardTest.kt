package io.github.oinzc.flamecontractor.scheduler

import org.junit.Assert.*
import org.junit.Test

class AlarmRegistrationGuardTest {
    @Test
    fun identicalRegistrationsAreDeduplicatedOnlyWithinShortWindow() {
        val guard = AlarmRegistrationGuard()
        var registrations = 0
        fun register(at: Long, mode: String, elapsed: Long, kind: String = "auto_scan") =
            guard.register(kind, at, mode, elapsed) { registrations++ }
        assertTrue(register(100_000, "exact", 0))
        assertFalse(register(100_000, "exact", 2_999))
        assertTrue(register(100_000, "exact", 3_000))
        assertTrue(register(100_001, "exact", 3_001))
        assertTrue(register(100_001, "inexact", 3_002))
        assertTrue(register(100_001, "inexact", 3_003, "scheduled_wake"))
        guard.clear("auto_scan")
        assertTrue(register(100_001, "inexact", 3_004))
        assertEquals(6, registrations)
    }

    @Test
    fun failedRegistrationDoesNotSuppressRetry() {
        val guard = AlarmRegistrationGuard()
        try {
            guard.register("auto_scan", 100_000, "exact", 0) { throw SecurityException() }
            fail()
        } catch (_: SecurityException) { }
        assertTrue(guard.register("auto_scan", 100_000, "exact", 1) {})
    }

    @Test
    fun autoScanAlarmAlwaysHasOneMinuteLeadEvenWhenOverdue() {
        assertEquals(160_000L, AutoScanAlarmPolicy.safeTriggerAt(50_000, 100_000))
        assertEquals(160_000L, AutoScanAlarmPolicy.safeTriggerAt(100_000, 100_000))
        assertEquals(200_000L, AutoScanAlarmPolicy.safeTriggerAt(200_000, 100_000))
    }
}
