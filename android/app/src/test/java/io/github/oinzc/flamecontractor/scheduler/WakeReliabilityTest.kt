package io.github.oinzc.flamecontractor.scheduler

import io.github.oinzc.flamecontractor.app.ColdStartRecoveryGate
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.data.db.ContractTargetEntity
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import io.github.oinzc.flamecontractor.execution.DeduplicatingCommandQueue
import io.github.oinzc.flamecontractor.execution.ExecutionForegroundService
import io.github.oinzc.flamecontractor.execution.PendingCommandKey
import io.github.oinzc.flamecontractor.execution.acquireManagedWakeLock
import io.github.oinzc.flamecontractor.execution.reportPromotedHandoff

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class WakeReliabilityTest {
    @Test fun explicitHandoffFailureIsNotReportedAsATimeout() = runTest {
        val registry = WakeHandoffTracker()
        val denied = registry.register()
        registry.failHandoff(denied)
        assertEquals(WakeHandoffResult.FAILED, registry.awaitHandoffResult(denied, 100))
        val timeout = registry.register()
        assertEquals(WakeHandoffResult.TIMED_OUT, registry.awaitHandoffResult(timeout, 100))
        assertEquals(0, registry.pendingCount())
    }
    @Test fun swipeAwayOnlyRecordsDiagnosticAndKeepsActiveSendingMarkers() {
        val service = ExecutionForegroundService()
        val activeRunsField = ExecutionForegroundService::class.java.getDeclaredField("activeRuns").apply { isAccessible = true }
        val admissionClosedField = ExecutionForegroundService::class.java.getDeclaredField("admissionClosed").apply { isAccessible = true }
        val serviceJobField = ExecutionForegroundService::class.java.getDeclaredField("serviceJob").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val activeRuns = activeRunsField.get(service) as MutableMap<String, Any?>
        val sentinel = Any()
        activeRuns["acct-in-confirmation"] = sentinel
        service.onTaskRemoved(null)
        assertSame(sentinel, activeRuns["acct-in-confirmation"])
        assertEquals(false, admissionClosedField.getBoolean(service))
        assertTrue((serviceJobField.get(service) as kotlinx.coroutines.Job).isActive)
    }

    @Test fun selfTestGenerationsAndAggregateEvaluationDoNotSwallowPerAccountCommands() {
        val queue = DeduplicatingCommandQueue<PendingCommandKey> { it }
        val keys = listOf(
            ExecutionForegroundService.commandKey(ExecutionDispatchContract.ACTION_EVALUATE_SCHEDULE, "a"),
            ExecutionForegroundService.commandKey(ExecutionDispatchContract.ACTION_RUN_WAKE_SELF_TEST, "a", generationId = 1),
            ExecutionForegroundService.commandKey(ExecutionDispatchContract.ACTION_RUN_WAKE_SELF_TEST, "a", generationId = 2),
            ExecutionForegroundService.commandKey(ExecutionDispatchContract.ACTION_RUN_SCHEDULED, "a"),
            ExecutionForegroundService.commandKey(ExecutionDispatchContract.ACTION_RUN_SCHEDULED, "b"),
        )
        keys.forEach { assertTrue(queue.enqueue(it)) }
        keys.forEach { assertFalse(queue.enqueue(it)) }
        keys.forEach { assertEquals(it, queue.dequeue()) }
        assertTrue(queue.isEmpty())
    }
    @Test fun receiverCleanupAlwaysReleasesBeforeExactlyOneFinishEvenIfReleaseFails() {
        val calls = mutableListOf<String>()
        val lifetime = ReceiverHandoffLifetime({ calls += "release"; error("lock already expired") }, { calls += "finish" })
        lifetime.close()
        lifetime.close()
        assertEquals(listOf("release", "finish"), calls)
    }

    @Test fun failedRecoveryCompletionUnblocksButNeverAuthorizesSending() = runTest {
        val gate = ColdStartRecoveryGate()
        gate.complete(success = false)
        assertFalse(gate.awaitColdStartRecovery())
    }

    @Test fun schedulerSourceAndAlarmKindsCannotInjectDiagnosticData() {
        assertEquals("app_cold_start", WindowRecoveryPolicy.safeSource("app_cold_start"))
        listOf("", "UPPER", "name cookie=private", "a".repeat(25)).forEach {
            assertEquals("other", WindowRecoveryPolicy.safeSource(it))
            assertEquals("unknown", safeAlarmKind(it))
        }
    }
    @Test fun recoveryIsBoundedByCutoffAndIndependentBudget() {
        val now = Instant.parse("2026-12-03T12:00:00Z")
        assertEquals(now.plusSeconds(300), WindowRecoveryPolicy.nextRecoveryAt(now, now.plusSeconds(3600)))
        assertNull(WindowRecoveryPolicy.nextRecoveryAt(now, now.plusSeconds(360)))
        assertNull(WindowRecoveryPolicy.nextRecoveryAt(now, now.plusSeconds(3600), attempts = 3))
        assertEquals(now.plusSeconds(540), WindowRecoveryPolicy.nextRecoveryAt(
            now, now.plusSeconds(3600), lastAttemptAt = now.plusSeconds(240)))
        assertEquals(now.plusSeconds(1200), WindowRecoveryPolicy.prearmedRecoveryAt(
            now.plusSeconds(600), now.plusSeconds(3600)))
        assertNull(WindowRecoveryPolicy.prearmedRecoveryAt(now, now.plusSeconds(660)))
    }

    @Test fun recoveryBudgetSurvivesRecreationAndIsolatesAccountsAndDays() {
        var saved = emptyMap<String, WindowRecoveryBudget>()
        val store = WindowRecoveryBudgetStore(onPersist = { saved = it })
        val gen = store.arm(setOf("2026-12-03/a", "2026-12-03/b"))
        // Missing/invalid generation must NOT act as a wildcard against a versioned plan.
        assertFalse(store.recordAlarmReceived(500, null))
        assertFalse(store.recordAlarmReceived(600, 0L))
        assertTrue(store.recordAlarmReceived(1_000, gen))
        assertFalse(store.recordAlarmReceived(2_000, gen)) // duplicate delivery must not consume a second attempt
        val restored = WindowRecoveryBudgetStore(saved)
        assertEquals(1, restored.budget("2026-12-03/a").attempts)
        assertEquals(1, restored.budget("2026-12-03/b").attempts)
        assertEquals(0, restored.budget("2026-12-04/a").attempts)

        // Legacy unversioned pre-upgrade armed entry (armedGeneration == null) still matches null generation.
        val legacyStore = WindowRecoveryBudgetStore(
            initial = mapOf("2026-12-03/legacy" to WindowRecoveryBudget(attempts = 0, armed = true, armedGeneration = null)),
        )
        assertTrue(legacyStore.recordAlarmReceived(3_000, null))
        assertEquals(1, legacyStore.budget("2026-12-03/legacy").attempts)
    }

    @Test fun handoffRequiresPositiveConfirmationAndCleansUpAfterTimeout() = runTest {
        val registry = WakeHandoffTracker()
        val id = registry.register()
        val waiting = async { registry.awaitHandoff(id, 100) }
        runCurrent()
        assertFalse(waiting.isCompleted)
        registry.confirmHandoff(id)
        assertTrue(waiting.await())
        val failed = registry.register()
        registry.failHandoff(failed)
        assertFalse(registry.awaitHandoff(failed, 100))
        val timedOut = registry.register()
        assertFalse(registry.awaitHandoff(timedOut, 100))
        registry.confirmHandoff(timedOut) // late confirmation cannot resurrect an entry
        assertEquals(0, registry.pendingCount())
    }

    @Test fun recoveryGateTimesOutClosedAndCompletionUnblocksEveryWaiter() = runTest {
        val gate = ColdStartRecoveryGate()
        assertFalse(gate.awaitColdStartRecovery(10))
        val first = async { gate.awaitColdStartRecovery(100) }
        val second = async { gate.awaitColdStartRecovery(100) }
        gate.complete()
        gate.complete()
        assertTrue(first.await())
        assertTrue(second.await())
    }

    @Test fun alarmHandoffReschedulesFallbackOnDeniedFailedAndTimeoutForBusinessAlarmsOnly() = runTest {
        data class Case(
            val kind: String,
            val startResult: DispatchStartResult,
            val handoffResult: WakeHandoffResult,
            val expectReschedule: Boolean,
            val expectSelfTestDenied: Boolean,
            val expectEvent: String?,
        )
        val cases = listOf(
            Case(ScheduleCoordinator.KIND_WINDOW_RECOVERY, DispatchStartResult.DENIED, WakeHandoffResult.CONFIRMED, true, false, null),
            Case(ScheduleCoordinator.KIND_WINDOW_RECOVERY, DispatchStartResult.SUBMITTED, WakeHandoffResult.FAILED, true, false, null),
            Case(ScheduleCoordinator.KIND_SCHEDULED_WAKE, DispatchStartResult.SUBMITTED, WakeHandoffResult.TIMED_OUT, true, false, "fgs_handoff_timeout"),
            Case(ScheduleCoordinator.KIND_SCHEDULED_WAKE, DispatchStartResult.SUBMITTED, WakeHandoffResult.CONFIRMED, false, false, null),
            Case(ScheduleCoordinator.KIND_SCHEDULED_WAKE, DispatchStartResult.SUBMITTED, WakeHandoffResult.CONFIRMED_WITHOUT_WAKELOCK, false, false, "fgs_handoff_no_wakelock"),
            Case(ScheduleCoordinator.KIND_WAKE_SELF_TEST, DispatchStartResult.DENIED, WakeHandoffResult.CONFIRMED, false, true, null),
            Case(ScheduleCoordinator.KIND_WAKE_SELF_TEST, DispatchStartResult.SUBMITTED, WakeHandoffResult.FAILED, false, true, null),
            Case(ScheduleCoordinator.KIND_WAKE_SELF_TEST, DispatchStartResult.SUBMITTED, WakeHandoffResult.CONFIRMED_WITHOUT_WAKELOCK, false, false, "fgs_handoff_no_wakelock"),
        )
        for (c in cases) {
            val events = mutableListOf<String>()
            val rescheduleSources = mutableListOf<String>()
            var selfTestArrived = 0
            var selfTestDenied = 0
            var recoveryRecordedGen: Long? = -99L
            var removedId: String? = null
            handleAlarmWakeHandoff(
                kind = c.kind,
                receivedAt = 1_000L,
                selfTestGeneration = 7L,
                recoveryGeneration = 42L,
                nowMillis = { 1_005L },
                recordLog = { _, event, _, _ -> events += event },
                recordWindowRecoveryReceived = { _, gen -> recoveryRecordedGen = gen; true },
                registerHandoff = { "h-1" },
                startFgs = { _, _ -> c.startResult },
                awaitHandoff = { c.handoffResult },
                removeHandoff = { removedId = it },
                onSelfTestReceiverArrived = { _, _ -> selfTestArrived++ },
                onSelfTestFgsDenied = { selfTestDenied++ },
                rescheduleOnHandoffFailure = { rescheduleSources += it },
            )
            assertEquals("h-1", removedId)
            assertEquals(if (c.expectReschedule) listOf("alarm_handoff_retry") else emptyList(), rescheduleSources)
            assertEquals(if (c.expectSelfTestDenied) 1 else 0, selfTestDenied)
            assertEquals(if (c.kind == ScheduleCoordinator.KIND_WAKE_SELF_TEST) 1 else 0, selfTestArrived)
            if (c.kind == ScheduleCoordinator.KIND_WINDOW_RECOVERY) {
                assertEquals(42L, recoveryRecordedGen)
            }
            if (c.expectEvent != null) {
                assertTrue("Expected ${c.expectEvent} in $events", c.expectEvent in events)
            }
        }
    }

    private fun scheduledTarget(target: ContractTargetEntity, dueAt: Instant, cutoffAt: Instant): ScheduledTarget {
        val date = LocalDate.parse("2026-12-03")
        return ScheduledTarget(
            target = target,
            schedule = TargetDueSchedule(target.id, date, false, dueAt, dueAt, cutoffAt),
            effectiveDueAt = dueAt,
            cutoffAt = cutoffAt,
        )
    }

    @Test fun deniedRecoveryAlarmStillSchedulesNextAttemptWithinCutoffAndBudget() {
        val store = WindowRecoveryBudgetStore()
        val cutoff = Instant.parse("2026-12-03T13:00:00Z")
        val target = ContractTargetEntity(id = "t1", accountId = "a", nicknameSnapshot = "friend")
        fun dueSnapshot(now: Instant) = ScheduleReadSnapshot(
            accountId = "a",
            accountEnabled = true,
            accountStatus = AccountStatus.HEALTHY,
            crashInProgressCount = 0,
            evaluation = ScheduleEvaluation(
                businessDate = LocalDate.parse("2026-12-03"),
                evaluatedAt = now,
                dueTargets = listOf(scheduledTarget(target, now.minusSeconds(600), cutoff)),
                earliestDueCutoffAt = cutoff,
            ),
            timezone = "UTC",
        )

        // Prearmed recovery fires at 12:10 and is denied -> attempt 1 consumed, next attempt planned at 12:15
        val t1 = Instant.parse("2026-12-03T12:10:00Z")
        val gen1 = store.arm(setOf("2026-12-03/a"), t1.toEpochMilli())
        assertTrue(store.recordAlarmReceived(t1.toEpochMilli(), gen1))
        assertEquals(1, store.budget("2026-12-03/a").attempts)
        assertFalse(store.budget("2026-12-03/a").armed)

        val nextCandidates = WindowRecoveryPolicy.candidates(dueSnapshot(t1), t1, store)
        assertEquals(listOf("2026-12-03/a" to t1.plusSeconds(300)), nextCandidates)
    }

    @Test fun existingArmedWindowRecoveryIsPreservedNearCutoffAndPlanChangesDropObsoletePrearm() {
        val store = WindowRecoveryBudgetStore()
        val cutoff = Instant.parse("2026-12-03T13:00:00Z")
        val armedAt = Instant.parse("2026-12-03T12:55:00Z")
        val nearCutoffNow = Instant.parse("2026-12-03T12:54:30Z")
        val target = ContractTargetEntity(id = "t1", accountId = "a", nicknameSnapshot = "friend")
        store.arm(setOf("2026-12-03/a"), armedAt.toEpochMilli())

        // Rescheduling 30s before the armed recovery alarm must preserve 12:55 even though now+5m >= cutoff-60s.
        val activeDue = ScheduleReadSnapshot(
            accountId = "a",
            accountEnabled = true,
            accountStatus = AccountStatus.HEALTHY,
            crashInProgressCount = 0,
            evaluation = ScheduleEvaluation(
                businessDate = LocalDate.parse("2026-12-03"),
                evaluatedAt = nearCutoffNow,
                dueTargets = listOf(scheduledTarget(target, Instant.parse("2026-12-03T12:00:00Z"), cutoff)),
                earliestDueCutoffAt = cutoff,
            ),
            timezone = "UTC",
        )
        assertEquals(listOf("2026-12-03/a" to armedAt), WindowRecoveryPolicy.candidates(activeDue, nearCutoffNow, store))

        // If the user shortens the cutoff so the armed alarm is no longer before cutoff-60s, it must be dropped.
        val shortened = activeDue.copy(evaluation = activeDue.evaluation.copy(earliestDueCutoffAt = armedAt))
        assertTrue(WindowRecoveryPolicy.candidates(shortened, nearCutoffNow, store).isEmpty())

        // Prearmed future window (keepEarlier=false): plan change replaces obsolete prearm; shortened window drops it.
        val prearmStore = WindowRecoveryBudgetStore()
        val futureNow = Instant.parse("2026-12-03T11:00:00Z")
        prearmStore.arm(setOf("2026-12-03/a"), Instant.parse("2026-12-03T12:10:00Z").toEpochMilli())
        val shiftedFuture = ScheduleReadSnapshot(
            accountId = "a",
            accountEnabled = true,
            accountStatus = AccountStatus.HEALTHY,
            crashInProgressCount = 0,
            evaluation = ScheduleEvaluation(
                businessDate = LocalDate.parse("2026-12-03"),
                evaluatedAt = futureNow,
                nextWakeAt = Instant.parse("2026-12-03T12:30:00Z"),
                nextWakeCutoffAt = Instant.parse("2026-12-03T13:30:00Z"),
            ),
            timezone = "UTC",
        )
        assertEquals(
            listOf("2026-12-03/a" to Instant.parse("2026-12-03T12:40:00Z")),
            WindowRecoveryPolicy.candidates(shiftedFuture, futureNow, prearmStore),
        )
        val tooShortWindow = shiftedFuture.copy(
            evaluation = shiftedFuture.evaluation.copy(nextWakeCutoffAt = Instant.parse("2026-12-03T12:35:00Z")),
        )
        assertTrue(WindowRecoveryPolicy.candidates(tooShortWindow, futureNow, prearmStore).isEmpty())
    }

    @Test fun staleRecoveryGenerationDoesNotConsumeNewlyArmedPlanBudget() {
        var persistedMap = emptyMap<String, WindowRecoveryBudget>()
        var persistedGen = 0L
        val store = WindowRecoveryBudgetStore(
            onPersist = { map, gen -> persistedMap = map; persistedGen = gen },
        )
        val gen1 = store.arm(setOf("2026-12-03/a"), 10_000L)
        assertEquals(gen1, store.arm(setOf("2026-12-03/a"), 10_000L)) // idempotent re-arm keeps generation
        val gen2 = store.arm(setOf("2026-12-03/a"), 20_000L)
        assertTrue(gen2 > gen1)

        // Late delivery of gen1 must NOT consume gen2's budget or disarm gen2.
        assertFalse(store.recordAlarmReceived(15_000L, gen1))
        assertEquals(0, store.budget("2026-12-03/a").attempts)
        assertTrue(store.budget("2026-12-03/a").armed)

        // Restore across process death preserves generation counter and rejects stale gen1.
        val restored = WindowRecoveryBudgetStore(persistedMap, persistedGen)
        assertFalse(restored.recordAlarmReceived(16_000L, gen1))
        assertTrue(restored.recordAlarmReceived(20_000L, gen2))
        assertEquals(1, restored.budget("2026-12-03/a").attempts)
        assertFalse(restored.budget("2026-12-03/a").armed)
        assertTrue(restored.arm(setOf("2026-12-03/a"), 30_000L) > gen2)
    }

    @Test fun handoffDistinguishesConfirmedWithoutWakeLockAndManagedWakeLockHandlesFailures() = runTest {
        val registry = WakeHandoffTracker()
        val noLockId = registry.register()
        reportPromotedHandoff(noLockId, hasWakeLock = false, registry::confirmHandoff, registry::confirmWithoutWakeLock)
        assertEquals(WakeHandoffResult.CONFIRMED_WITHOUT_WAKELOCK, registry.awaitHandoffResult(noLockId, 100))

        val fullId = registry.register()
        reportPromotedHandoff(fullId, hasWakeLock = true, registry::confirmHandoff, registry::confirmWithoutWakeLock)
        assertEquals(WakeHandoffResult.CONFIRMED, registry.awaitHandoffResult(fullId, 100))

        // Managed WakeLock edge cases: missing PowerManager, throwing acquire, isHeld=false, and reuse.
        var storedLock: String? = "stale"
        assertFalse(acquireManagedWakeLock<String>(null, { true }, { null }, { storedLock = it }))
        assertNull(storedLock)
        assertFalse(acquireManagedWakeLock<String>(null, { true }, { throw SecurityException("denied") }, { storedLock = it }))
        assertNull(storedLock)
        assertFalse(acquireManagedWakeLock<String>(null, { false }, { "unheld" }, { storedLock = it }))
        assertNull(storedLock)
        assertTrue(acquireManagedWakeLock<String>(null, { true }, { "held-lock" }, { storedLock = it }))
        assertEquals("held-lock", storedLock)
        assertTrue(acquireManagedWakeLock<String>("existing", { true }, { error("should reuse") }, { storedLock = it }))
    }

    @Test fun systemRescheduleInvalidatesSelfTestInsideAsyncWorkBeforeRescheduling() = runTest {
        val order = mutableListOf<String>()
        executeSystemRescheduleWork(
            action = "android.intent.action.TIME_SET",
            onEnvironmentChanged = { act -> order += "env:$act" },
            ensureSafetyNet = { order += "safety" },
            rescheduleAll = { src -> order += "resched:$src"; true },
            recordLog = { _, ev, _, detail -> order += "log:$ev:$detail" },
        )
        assertEquals(
            listOf("env:android.intent.action.TIME_SET", "safety", "resched:sys_time_set", "log:sys_resched:action=TIME_SET hasWake=true"),
            order,
        )

        // Failure in environment invalidation must not block safety-net or alarm rescheduling.
        val afterFailure = mutableListOf<String>()
        executeSystemRescheduleWork(
            action = "android.intent.action.BOOT_COMPLETED",
            onEnvironmentChanged = { throw IllegalStateException("prefs fail") },
            ensureSafetyNet = { afterFailure += "safety" },
            rescheduleAll = { src -> afterFailure += "resched:$src"; false },
            recordLog = { _, _, _, _ -> afterFailure += "log" },
        )
        assertEquals(listOf("safety", "resched:sys_boot_completed", "log"), afterFailure)
    }
}
