package io.github.oinzc.flamecontractor.scheduler

import io.github.oinzc.flamecontractor.ui.settings.wakeSelfTestReconcileDeadlineMs
import org.junit.Assert.*
import org.junit.Test

class WakeSelfTestManagerTest {
    private class Alarm : WakeSelfTestAlarm {
        val registered = mutableListOf<Pair<Long, Long>>()
        var cancels = 0
        var denied = false
        override fun schedule(targetAtEpochMs: Long, generationId: Long) {
            if (denied) throw SecurityException("private credential must never be stored")
            registered += targetAtEpochMs to generationId
        }
        override fun cancel() { cancels++ }
    }

    @Test fun schedulesIndependentAlarmWithoutRunningAnythingAndPersistsGeneration() {
        val alarm = Alarm()
        var saved: WakeSelfTestRecord? = null
        val manager = WakeSelfTestManager(alarm, clockMillis = { 1_000 }, sessionId = { "first" }, onPersist = { saved = it })
        val record = manager.scheduleWakeSelfTest()
        assertEquals(31_000L, record.targetTriggerAtEpochMs)
        assertEquals(listOf(31_000L to 1L), alarm.registered)
        assertEquals(WakeSelfTestStatus.SCHEDULED, saved!!.status)
        val restored = WakeSelfTestManager(alarm, initialRecord = saved, clockMillis = { 2_000 })
        val compatible = restored.scheduleTwoMinuteTest()
        assertEquals(2L, compatible.generationId)
        assertEquals(32_000L, compatible.targetTriggerAtEpochMs)
    }

    @Test fun supportsCustomDelayThroughBothSchedulingEntryPoints() {
        val manager = WakeSelfTestManager(Alarm(), clockMillis = { 1_000 })
        assertEquals(121_000L, manager.scheduleWakeSelfTest(120L).targetTriggerAtEpochMs)
        assertEquals(121_000L, manager.scheduleTwoMinuteTest(120L).targetTriggerAtEpochMs)
    }

    @Test fun oldGenerationsCancellationAndEnvironmentChangesCannotBecomePasses() {
        val alarm = Alarm()
        val manager = WakeSelfTestManager(alarm, clockMillis = { 0 })
        val old = manager.scheduleTwoMinuteTest()
        val active = manager.scheduleTwoMinuteTest()
        assertFalse(manager.onSelfTestExecuted(old.generationId, 120_000, 120_100, "cold", true))
        assertEquals(active, manager.snapshot())
        manager.cancelActiveTest()
        assertFalse(manager.onSelfTestExecuted(active.generationId, 120_000, 120_100, "cold", true))
        assertEquals(WakeSelfTestStatus.CANCELLED, manager.snapshot()!!.status)
        val next = manager.scheduleTwoMinuteTest()
        manager.onEnvironmentChanged("android.intent.action.TIME_SET")
        assertEquals(WakeSelfTestStatus.INVALIDATED_ENV_CHANGE, manager.snapshot()!!.status)
        assertFalse(manager.onSelfTestExecuted(next.generationId, 120_000, 120_100, "cold", true))
        assertTrue(alarm.cancels >= 2)
    }

    @Test fun reportsWarmOrColdAndNotificationPermissionSeparately() {
        for ((session, expected) in listOf("first" to WakeSelfTestStatus.PASSED_WARM_PROCESS, "second" to WakeSelfTestStatus.PASSED_COLD_START)) {
            val manager = WakeSelfTestManager(Alarm(), sessionId = { "first" }, clockMillis = { 0 })
            val record = manager.scheduleTwoMinuteTest()
            assertTrue(manager.onSelfTestExecuted(record.generationId, 120_010, 120_020, session, false))
            assertEquals(expected, manager.snapshot()!!.status)
            assertEquals(false, manager.snapshot()!!.notificationPosted)
            assertEquals(120_010L, manager.snapshot()!!.receiverArrivedAtEpochMs)
        }
    }

    @Test fun reconcileNeverReplaysMissedAlarmAndScopesForceStopToRestartedProcess() {
        for ((forceStopped, status) in listOf(
            true to WakeSelfTestStatus.FAILED_FORCE_STOPPED,
            false to WakeSelfTestStatus.FAILED_NOT_TRIGGERED,
            null to WakeSelfTestStatus.FAILED_NOT_TRIGGERED,
        )) {
            val alarm = Alarm()
            var currentSession = "session-1"
            val manager = WakeSelfTestManager(alarm, clockMillis = { 0 }, sessionId = { currentSession })
            manager.scheduleTwoMinuteTest()
            // Simulate process death & restart into a new process session before reconcile
            currentSession = "session-2"
            assertEquals(WakeSelfTestStatus.SCHEDULED, manager.inspectAndReconcile(90_000, forceStopped)!!.status)
            assertEquals(status, manager.inspectAndReconcile(90_001, forceStopped)!!.status)
            assertEquals(1, alarm.registered.size)
        }

        // Historical wasForceStopped=true from BEFORE scheduling in the SAME process session must NOT poison this drill.
        val sameProcessAlarm = Alarm()
        val sameProcessManager = WakeSelfTestManager(sameProcessAlarm, clockMillis = { 0 }, sessionId = { "session-same" })
        sameProcessManager.scheduleTwoMinuteTest()
        assertEquals(
            WakeSelfTestStatus.FAILED_NOT_TRIGGERED,
            sameProcessManager.inspectAndReconcile(90_001, wasForceStopped = true)!!.status,
        )
    }

    @Test fun reopeningAppInForegroundBeforeTriggerDisqualifiesColdStartProof() {
        var currentSession = "session-1"
        val manager = WakeSelfTestManager(Alarm(), clockMillis = { 0 }, sessionId = { currentSession })
        val record = manager.scheduleTwoMinuteTest()

        // User swiped away session-1, then manually opened the app (session-2) before alarm arrived.
        currentSession = "session-2"
        manager.onForegroundObserved()
        var notifiedColdStart: Boolean? = null
        assertTrue(manager.executeAndNotify(record.generationId, 120_000, 120_100, "session-2") { cold, _ ->
            notifiedColdStart = cold
            true
        })
        assertEquals(false, notifiedColdStart)
        assertEquals(WakeSelfTestStatus.PASSED_WARM_PROCESS, manager.snapshot()!!.status)
        assertFalse(manager.snapshot()!!.diagnosticSummary().contains("session-2"))

        // If user swiped away session-2 too and the alarm actually cold-starts session-3, cold-start proof succeeds.
        currentSession = "session-1"
        val second = manager.scheduleTwoMinuteTest()
        currentSession = "session-2"
        manager.onForegroundObserved()
        assertTrue(manager.onSelfTestExecuted(second.generationId, 120_000, 120_100, "session-3", true))
        assertEquals(WakeSelfTestStatus.PASSED_COLD_START, manager.snapshot()!!.status)

        // If the alarm ALREADY arrived in cold session-2 before UI was opened, foreground observation must not downgrade it.
        currentSession = "session-1"
        val third = manager.scheduleTwoMinuteTest()
        manager.onReceiverArrived(third.generationId, 120_000)
        currentSession = "session-2"
        manager.onForegroundObserved()
        assertTrue(manager.onSelfTestExecuted(third.generationId, 120_000, 120_200, "session-2", true))
        assertEquals(WakeSelfTestStatus.PASSED_COLD_START, manager.snapshot()!!.status)
    }

    @Test fun receivedAlarmIsNotMisclassifiedAsMissingAndTimeoutIsDistinctFromFgsDenied() {
        val manager = WakeSelfTestManager(Alarm(), clockMillis = { 0 })
        val record = manager.scheduleTwoMinuteTest()
        assertEquals(90_000L, wakeSelfTestReconcileDeadlineMs(record))
        manager.onReceiverArrived(record.generationId, 30_001)
        assertEquals(150_001L, wakeSelfTestReconcileDeadlineMs(manager.snapshot()!!))
        assertEquals(WakeSelfTestStatus.SCHEDULED, manager.inspectAndReconcile(100_000)!!.status)
        manager.onFgsDenied(record.generationId)
        assertEquals(WakeSelfTestStatus.FAILED_FGS_DENIED, manager.snapshot()!!.status)
        assertFalse(manager.onSelfTestExecuted(record.generationId, 30_001, 30_002, "cold", true))

        // If receiver arrived but service never completed past the 120s handoff grace period,
        // reconcile converges to FAILED_HANDOFF_INCOMPLETE (distinct from explicit FAILED_FGS_DENIED).
        val stalled = WakeSelfTestManager(Alarm(), clockMillis = { 0 })
        val r2 = stalled.scheduleTwoMinuteTest()
        stalled.onReceiverArrived(r2.generationId, 30_000)
        assertEquals(150_000L, wakeSelfTestReconcileDeadlineMs(stalled.snapshot()!!))
        assertEquals(WakeSelfTestStatus.SCHEDULED, stalled.inspectAndReconcile(150_000)!!.status)
        assertEquals(WakeSelfTestStatus.FAILED_HANDOFF_INCOMPLETE, stalled.inspectAndReconcile(150_001)!!.status)
    }

    @Test fun alarmPermissionFailureAndStaleNotificationHaveNoBusinessSideEffects() {
        val alarm = Alarm().apply { denied = true }
        val manager = WakeSelfTestManager(alarm)
        assertEquals(WakeSelfTestStatus.FAILED_ALARM_DENIED, manager.scheduleTwoMinuteTest().status)
        var notifications = 0
        assertFalse(manager.executeAndNotify(0, 0, 0, "cold") { _, _ -> notifications++; true })
        assertEquals(0, notifications)
    }

    @Test fun deliveredTestNotifiesOnceAndReportsNonnegativeTriggerDelay() {
        val manager = WakeSelfTestManager(Alarm(), clockMillis = { 0 }, sessionId = { "first" })
        val record = manager.scheduleTwoMinuteTest()
        var count = 0
        assertTrue(manager.executeAndNotify(record.generationId, 30_000, 33_000, "second") { cold, delay ->
            assertTrue(cold)
            assertEquals(3L, delay)
            count++
            false
        })
        assertFalse(manager.executeAndNotify(record.generationId, 30_000, 33_000, "second") { _, _ -> count++; true })
        assertEquals(1, count)
        assertEquals(false, manager.snapshot()!!.notificationPosted)
        assertEquals("PASSED_COLD_START", manager.snapshot()!!.diagnosticSummary())
        assertFalse(manager.snapshot()!!.diagnosticSummary().contains("first"))
    }

    @Test fun unsupportedEnvironmentActionDoesNotInvalidateAndInvalidDelayDoesNotReplaceAlarm() {
        val manager = WakeSelfTestManager(Alarm(), clockMillis = { 0 })
        val before = manager.scheduleTwoMinuteTest()
        manager.onEnvironmentChanged("arbitrary")
        for (delay in listOf(0L, -1L, Long.MAX_VALUE)) {
            try { manager.scheduleTwoMinuteTest(delay); fail("invalid delay") } catch (_: IllegalArgumentException) { }
        }
        assertEquals(before, manager.snapshot())
    }
}
