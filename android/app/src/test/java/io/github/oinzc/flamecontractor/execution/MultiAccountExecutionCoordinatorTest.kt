package io.github.oinzc.flamecontractor.execution

import io.github.oinzc.flamecontractor.data.db.DEFAULT_ACCOUNT_ID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiAccountExecutionCoordinatorTest {
    private val clock = TestClock()
    private val healthy = CapacitySignals()

    @Test
    fun sameAccountKeepsFifoAndDeduplicatesQueuedAndRunningRequests() {
        val coordinator = coordinator()
        val scan = request("scan", "a", ExecutionCommandKind.MANUAL_SCAN)
        val send = request("send", "a")
        assertEquals(EnqueueOutcome.ENQUEUED, coordinator.enqueue(scan))
        assertEquals(EnqueueOutcome.DEDUPLICATED("scan", false), coordinator.enqueue(scan.copy(requestId = "scan-2")))
        assertEquals(EnqueueOutcome.ENQUEUED, coordinator.enqueue(send))

        val first = coordinator.tryDispatchNext(healthy)!!
        assertEquals(scan, first.request)
        assertEquals(EnqueueOutcome.DEDUPLICATED("scan", true), coordinator.enqueue(scan.copy(requestId = "scan-3")))
        assertNull(coordinator.tryDispatchNext(healthy))
        assertEquals(QueueReason.SAME_ACCOUNT_BUSY, coordinator.buildSnapshot(healthy).account("a").primaryQueued?.queueReason)
        assertTrue(coordinator.completeRun("a", "scan", first.generation))
        assertEquals(send, coordinator.tryDispatchNext(healthy)?.request)
    }

    @Test
    fun twoAccountsRunAndAnyCompletionAdmitsThirdAccount() {
        for (completedAccount in listOf("a", "b")) {
            val coordinator = coordinator()
            listOf("a", "b", "c", "d").forEach { coordinator.enqueue(request(it, it)) }
            val first = coordinator.tryDispatchNext(healthy)!!
            val second = coordinator.tryDispatchNext(healthy)!!
            assertNull(coordinator.tryDispatchNext(healthy))
            val snapshot = coordinator.buildSnapshot(healthy)
            assertEquals(2, snapshot.summary.runningAccountCount)
            assertEquals(2, snapshot.summary.queuedTaskCount)
            assertEquals(QueueReason.SLOTS_FULL, snapshot.account("c").primaryQueued?.queueReason)
            assertEquals(0, snapshot.account("c").primaryQueued?.aheadCount)
            assertEquals(1, snapshot.account("d").primaryQueued?.aheadCount)
            val completed = listOf(first, second).first { it.request.accountId == completedAccount }
            assertFalse(coordinator.completeRun(completedAccount, completed.request.requestId, completed.generation + 10))
            assertTrue(coordinator.completeRun(completedAccount, completed.request.requestId, completed.generation))
            assertEquals("c", coordinator.tryDispatchNext(healthy)?.request?.accountId)
        }
    }

    @Test
    fun configuredSingleSlotSerializesDistinctAccounts() {
        val coordinator = coordinator(CoordinatorConfig(maxConcurrency = 1))
        coordinator.enqueue(request("a1", "a"))
        coordinator.enqueue(request("b1", "b"))
        val first = coordinator.tryDispatchNext(healthy)!!
        assertEquals(1, coordinator.buildSnapshot(healthy).summary.effectiveCapacity)
        assertNull(coordinator.tryDispatchNext(healthy))
        coordinator.completeRun("a", "a1", first.generation)
        assertEquals("b1", coordinator.tryDispatchNext(healthy)?.request?.requestId)
    }

    @Test
    fun cancellationAndDispatchUseTheSameOwnershipBoundary() {
        val coordinator = coordinator()
        val pending = request("pending", "a")
        coordinator.enqueue(pending)
        assertEquals(CancelQueuedOutcome.CANCELLED(pending), coordinator.cancelQueued("pending"))
        assertNull(coordinator.tryDispatchNext(healthy))
        assertEquals(CancelQueuedOutcome.NOT_FOUND, coordinator.cancelQueued("late"))
        assertEquals(EnqueueOutcome.REJECTED_STALE, coordinator.enqueue(request("late", "c")))
        val running = request("running", "b")
        coordinator.enqueue(running)
        assertEquals(running, coordinator.tryDispatchNext(healthy)?.request)
        assertEquals(CancelQueuedOutcome.ALREADY_RUNNING, coordinator.cancelQueued("running"))
    }

    @Test
    fun cancellationCannotTakeOwnershipWhileDispatchClaimsTheProfileToken() {
        val coordinator = coordinator()
        coordinator.enqueue(request("a", "a"))
        val acquiring = CountDownLatch(1)
        val continueClaim = CountDownLatch(1)
        val cancelling = CountDownLatch(1)
        var dispatched: DispatchedRun<String>? = null
        var cancelled: CancelQueuedOutcome<String>? = null
        val dispatch = thread(isDaemon = true) {
            dispatched = coordinator.tryDispatchNext(healthy, onBeforeAcquireToken = {
                acquiring.countDown()
                continueClaim.await(5, TimeUnit.SECONDS)
            })
        }
        val cancel = thread(isDaemon = true) {
            if (acquiring.await(5, TimeUnit.SECONDS)) {
                cancelling.countDown()
                cancelled = coordinator.cancelQueued("a")
            }
        }
        try {
            assertTrue(cancelling.await(5, TimeUnit.SECONDS))
        } finally {
            continueClaim.countDown()
            dispatch.join(5_000L)
            cancel.join(5_000L)
        }
        assertFalse(dispatch.isAlive)
        assertFalse(cancel.isAlive)
        assertEquals("a", dispatched?.request?.requestId)
        assertEquals(CancelQueuedOutcome.ALREADY_RUNNING, cancelled)
    }

    @Test
    fun serviceAcceptanceWinsOverLaterSubmissionTimeoutWithoutAProjectionGap() {
        val bus = ExecutionRuntimeBus
        bus.resetForTest()
        try {
            val coordinator = coordinator()
            val accepted = request("accepted", "a")
            bus.markSubmitting("a", "accepted", accepted.kind)
            assertEquals(EnqueueOutcome.ENQUEUED, coordinator.enqueue(accepted))
            assertTrue(bus.currentAccount("a").isSubmitting)
            assertFalse(bus.rejectSubmitting("a", "accepted", "超时", clock.wall))
            bus.applyCoordinatorState(coordinator.buildSnapshot(healthy))
            assertFalse(bus.currentAccount("a").isSubmitting)
            assertTrue(bus.currentAccount("a").isQueued)

            val late = request("late", "b")
            bus.markSubmitting("b", "late", late.kind)
            assertTrue(bus.rejectSubmitting("b", "late", "超时", clock.wall))
            assertEquals(EnqueueOutcome.REJECTED_STALE, coordinator.enqueue(late))
        } finally {
            bus.resetForTest()
        }
    }

    @Test
    fun automaticLimitLeavesASecondSlotForManualWork() {
        val coordinator = coordinator()
        val send = ExecutionCommandKind.SCHEDULED_SEND
        coordinator.enqueue(request("a", "a", send))
        coordinator.enqueue(request("b", "b", send))
        coordinator.tryDispatchNext(healthy)!!
        assertEquals(QueueReason.AUTO_SLOT_LIMIT, coordinator.buildSnapshot(healthy).account("b").primaryQueued?.queueReason)
        assertNull(coordinator.tryDispatchNext(healthy))
        coordinator.enqueue(request("c", "c", ExecutionCommandKind.MANUAL_SCAN))
        assertEquals("c", coordinator.tryDispatchNext(healthy)?.request?.requestId)
    }

    @Test
    fun urgencyBeatsManualAndOrdinarySchedulesSortByDeadline() {
        val coordinator = coordinator(CoordinatorConfig(maxConcurrency = 1))
        val scheduled = ExecutionCommandKind.SCHEDULED_SEND
        coordinator.enqueue(request("auto", "auto", ExecutionCommandKind.AUTO_SCAN))
        coordinator.enqueue(request("scan", "scan", ExecutionCommandKind.MANUAL_SCAN))
        coordinator.enqueue(request("later", "later", scheduled, deadline = clock.wall + 500_000L))
        coordinator.enqueue(request("earlier", "earlier", scheduled, deadline = clock.wall + 400_000L))
        coordinator.enqueue(request("manual", "manual"))
        coordinator.enqueue(request("urgent", "urgent", scheduled, deadline = clock.wall + 300_000L))

        val order = List(6) {
            val run = coordinator.tryDispatchNext(healthy)!!
            assertTrue(coordinator.completeRun(run.request.accountId, run.request.requestId, run.generation))
            run.request.requestId
        }
        assertEquals(listOf("urgent", "manual", "earlier", "later", "scan", "auto"), order)
    }

    @Test
    fun loginClaimsNextSlotAndSharesBudgetAcrossServiceLifetimes() {
        val registry = ProcessWebViewSlotRegistry(elapsedMs = { clock.elapsed })
        assertTrue(registry.registerLoginWaiter("visible", "visible"))
        assertTrue(registry.tryClaimLoginSlot("visible", "visible", healthy))
        val coordinator = MultiAccountExecutionCoordinator<String>(slotRegistry = registry, wallMs = { clock.wall })
        coordinator.enqueue(request("a", "a"))
        coordinator.enqueue(request("b", "b"))
        val first = coordinator.tryDispatchNext(healthy)!!
        assertNull(coordinator.tryDispatchNext(healthy))
        assertTrue(registry.registerLoginWaiter("next", "next"))
        assertFalse(registry.tryClaimLoginSlot("next", "next", healthy))
        val beforeRelease = registry.changes.value
        assertTrue(registry.releaseLoginSlot("visible"))
        assertTrue(registry.changes.value > beforeRelease)

        assertNull(coordinator.tryDispatchNext(healthy))
        assertEquals(QueueReason.LOGIN_WAITING_PRIORITY, coordinator.buildSnapshot(healthy).account("b").primaryQueued?.queueReason)
        assertTrue(registry.tryClaimLoginSlot("next", "next", healthy))
        assertEquals(first.request.requestId, coordinator.buildSnapshot(healthy).account("a").active?.requestId)
        assertTrue(registry.releaseLoginSlot("next"))
        assertEquals("b", coordinator.tryDispatchNext(healthy)?.request?.requestId)
    }

    @Test
    fun loginOnRunningAccountDoesNotReserveOtherAccountsSlot() {
        val coordinator = coordinator()
        coordinator.enqueue(request("a", "a"))
        val running = coordinator.tryDispatchNext(healthy)!!
        coordinator.registerLoginWaiter("wait-a", "a")
        coordinator.enqueue(request("locked", "locked"))
        coordinator.enqueue(request("b", "b"))
        val locked = { accountId: String -> accountId == "locked" }
        assertEquals(QueueReason.ACCOUNT_LOGIN_ACTIVE, coordinator.buildSnapshot(healthy, locked).account("locked").primaryQueued?.queueReason)
        assertEquals("b", coordinator.tryDispatchNext(healthy, locked)?.request?.requestId)
        assertFalse(coordinator.tryClaimLoginSlot("wait-a", "a", healthy))
        coordinator.completeRun("a", "a", running.generation)
        assertTrue(coordinator.tryClaimLoginSlot("wait-a", "a", healthy))
    }

    @Test
    fun unsuccessfulProfileTokenClaimKeepsHeadQueuedAndAdmitsSibling() {
        val coordinator = coordinator(CoordinatorConfig(maxConcurrency = 1))
        coordinator.enqueue(request("a", "a"))
        coordinator.enqueue(request("b", "b"))
        val run = coordinator.tryDispatchNext(healthy, onBeforeAcquireToken = { it.accountId != "a" })!!
        assertEquals("b", run.request.accountId)
        assertEquals(0L, run.webViewColdStartDelayMs)
        assertEquals("a", coordinator.buildSnapshot(healthy).account("a").primaryQueued?.requestId)
        assertTrue(coordinator.completeRun("b", "b", run.generation))
        assertEquals("a", coordinator.tryDispatchNext(healthy)?.request?.requestId)
    }

    @Test
    fun newServiceKeepsOldServiceSlotReservedUntilMatchingCleanup() {
        val registry = ProcessWebViewSlotRegistry(CoordinatorConfig(maxConcurrency = 1), elapsedMs = { clock.elapsed })
        val old = MultiAccountExecutionCoordinator<String>(registry)
        val fresh = MultiAccountExecutionCoordinator<String>(registry)
        old.enqueue(request("old", "a"))
        val oldRun = old.tryDispatchNext(healthy)!!
        old.closeAdmissionAndDrainPending()
        fresh.enqueue(request("fresh", "a"))
        assertNull(fresh.tryDispatchNext(healthy))
        assertFalse(fresh.completeRun("a", "old", oldRun.generation))
        assertTrue(old.completeRun("a", "old", oldRun.generation))
        val newRun = fresh.tryDispatchNext(healthy)!!
        assertTrue(newRun.generation > oldRun.generation)
        assertFalse(old.completeRun("a", "old", oldRun.generation))
        assertEquals("fresh", fresh.buildSnapshot(healthy).account("a").active?.requestId)
    }

    @Test
    fun duplicateAndMissingIdentitiesAreSerializedWhileVerifiedSiblingCanRun() {
        val coordinator = coordinator()
        coordinator.enqueue(request("a", "a", uid = "same"))
        coordinator.enqueue(request("b", "b", uid = "same"))
        coordinator.enqueue(request("c", "c", uid = " "))
        coordinator.enqueue(request("d", "d"))
        coordinator.tryDispatchNext(healthy)!!
        val snapshot = coordinator.buildSnapshot(healthy)
        assertEquals(QueueReason.DUPLICATE_SELF_UID, snapshot.account("b").primaryQueued?.queueReason)
        assertEquals(QueueReason.DUPLICATE_SELF_UID.userMessage, snapshot.account("b").duplicateSelfUidWarning)
        assertEquals(QueueReason.IDENTITY_UNVERIFIED, snapshot.account("c").primaryQueued?.queueReason)
        assertEquals("d", coordinator.tryDispatchNext(healthy)?.request?.requestId)
    }

    @Test
    fun wakeSelfTestIsExemptFromIdentityCheck() {
        val coordinator = coordinator()
        coordinator.enqueue(request("a", "a", uid = null))
        coordinator.tryDispatchNext(healthy)!!
        coordinator.enqueue(request("wake", "wake", ExecutionCommandKind.WAKE_SELF_TEST, uid = null))
        assertEquals("wake", coordinator.tryDispatchNext(healthy)?.request?.requestId)
    }

    @Test
    fun eachLowMemorySignalRestrictsNewAdmissionsWithoutEvictingRuns() {
        val signals = listOf(
            healthy.copy(isLowRamDevice = true),
            healthy.copy(lowMemory = true),
            healthy.copy(availMemBytes = 300_000_000L, thresholdBytes = 100_000_000L),
        )
        for (signal in signals) {
            val coordinator = coordinator()
            coordinator.enqueue(request("a", "a"))
            coordinator.enqueue(request("b", "b"))
            assertEquals("a", coordinator.tryDispatchNext(healthy)?.request?.requestId)
            assertNull(coordinator.tryDispatchNext(signal))
            val snapshot = coordinator.buildSnapshot(signal)
            assertEquals(1, snapshot.summary.effectiveCapacity)
            assertEquals(1, snapshot.summary.runningAccountCount)
            assertEquals(QueueReason.LOW_MEMORY, snapshot.account("b").primaryQueued?.queueReason)
        }
    }

    @Test
    fun rendererCooldownExpiresUsingElapsedTimeAndNoProfileRejectsExtraAccounts() {
        val coordinator = coordinator()
        coordinator.enqueue(request("default", DEFAULT_ACCOUNT_ID))
        coordinator.enqueue(request("b", "b"))
        coordinator.recordRenderProcessGone(clock.elapsed)
        coordinator.tryDispatchNext(healthy)!!
        clock.elapsed += 179_999L
        clock.wall += 900_000L
        assertEquals(QueueReason.RENDERER_COOLDOWN, coordinator.buildSnapshot(healthy).account("b").primaryQueued?.queueReason)
        assertNull(coordinator.tryDispatchNext(healthy))
        clock.elapsed++
        assertEquals(2, coordinator.buildSnapshot(healthy).summary.effectiveCapacity)
        assertEquals("b", coordinator.tryDispatchNext(healthy)?.request?.requestId)

        val legacy = coordinator()
        val unsupported = healthy.copy(multiProfileSupported = false)
        assertEquals(EnqueueOutcome.REJECTED_NO_MULTI_PROFILE, legacy.enqueue(request("extra", "extra"), unsupported))
        assertEquals(EnqueueOutcome.ENQUEUED, legacy.enqueue(request("supported", DEFAULT_ACCOUNT_ID), unsupported))
        assertEquals(QueueReason.NO_MULTI_PROFILE, legacy.buildSnapshot(unsupported).summary.capacityDegradedReason)
        assertEquals("supported", legacy.tryDispatchNext(unsupported)?.request?.requestId)
    }

    @Test
    fun coldStartsReserveRemainingDelayAndCloseDrainsOnlyPendingRequests() {
        val coordinator = coordinator()
        coordinator.enqueue(request("a", "a"))
        coordinator.enqueue(request("b", "b"))
        val a = coordinator.tryDispatchNext(healthy)!!
        assertEquals(0L, a.webViewColdStartDelayMs)
        clock.elapsed += 300L
        val b = coordinator.tryDispatchNext(healthy)!!
        assertEquals(500L, b.webViewColdStartDelayMs)
        clock.elapsed += 1_300L
        coordinator.completeRun("a", "a", a.generation)
        coordinator.enqueue(request("c", "c"))
        val c = coordinator.tryDispatchNext(healthy)!!
        assertEquals(0L, c.webViewColdStartDelayMs)
        val pending = request("d", "d")
        coordinator.enqueue(pending)
        val beforeClose = coordinator.currentGeneration()
        assertEquals(listOf(pending), coordinator.closeAdmissionAndDrainPending())
        assertTrue(coordinator.currentGeneration() > beforeClose)
        assertEquals(EnqueueOutcome.REJECTED_CLOSED, coordinator.enqueue(request("e", "e")))
        assertNull(coordinator.tryDispatchNext(healthy))
        assertFalse(coordinator.isIdle())
        coordinator.completeRun("b", "b", b.generation)
        coordinator.completeRun("c", "c", c.generation)
        assertTrue(coordinator.isIdle())
    }

    private fun coordinator(config: CoordinatorConfig = CoordinatorConfig()) =
        MultiAccountExecutionCoordinator<String>(config, { clock.elapsed }, { clock.wall })

    private fun request(
        id: String,
        account: String,
        kind: ExecutionCommandKind = ExecutionCommandKind.MANUAL_RESUME_BATCH,
        uid: String? = "uid-$account",
        deadline: Long? = null,
    ) = CoordinatorRequest(id, account, kind, payload = id, selfUid = uid, windowEndEpochMs = deadline, enqueuedAtEpochMs = clock.wall)

    private class TestClock(var elapsed: Long = 0L, var wall: Long = 1_000_000L)
}
