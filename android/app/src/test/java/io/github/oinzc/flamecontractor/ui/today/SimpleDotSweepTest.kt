package io.github.oinzc.flamecontractor.ui.today

import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.execution.AccountExecutionSnapshot
import io.github.oinzc.flamecontractor.execution.ActiveRunSummary
import io.github.oinzc.flamecontractor.execution.ExecutionCommandKind
import io.github.oinzc.flamecontractor.execution.ExecutionLiveState
import io.github.oinzc.flamecontractor.execution.ExecutionReceipt
import io.github.oinzc.flamecontractor.execution.ExecutionRequestPhase
import io.github.oinzc.flamecontractor.execution.QueuedTaskInfo
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SimpleDotSweepTest {
    // 上海为次日，不能用设备默认时区或 UTC 日期解释执行回执。
    private val now = Instant.parse("2026-12-30T16:01:00Z").toEpochMilli()
    private val account = AccountEntity(
        id = "a", displayName = "离线", status = AccountStatus.HEALTHY, enabled = true,
        timezone = "Asia/Shanghai", sendWindowStart = "08:00", sendWindowEnd = "22:00", updatedAt = now,
    )
    private val run = ActiveRunSummary(
        "send", account.id, ExecutionCommandKind.MANUAL_RESUME_BATCH,
        progressCurrent = 2, progressTotal = 3, startedAtEpochMs = now - 5_000,
    )
    private val receipt = ExecutionReceipt(
        run.requestId, account.id, run.kind, ExecutionRequestPhase.COMPLETED,
        successCount = 3, finishedAtEpochMs = now - 100,
    )
    private val done = TodayUiState(
        isLoading = false, businessDate = "2026-12-31", account = account,
        enabledTargetCount = 16, boundEnabledTargetCount = 16, localSucceededTodayCount = 16,
        succeededTodayCount = 16, accountExecution = AccountExecutionSnapshot(account.id, lastReceipt = receipt),
    )
    private val running = done.copy(
        accountExecution = AccountExecutionSnapshot(account.id, active = run),
        succeededTodayCount = 15, localSucceededTodayCount = 15, progressLocalSucceededTodayCount = 15,
        pendingTargetCount = 1,
    )

    private fun observe(
        active: ActiveRunSummary = run,
        result: ExecutionReceipt = receipt,
        final: TodayUiState = done,
    ): String? {
        val tracker = SimpleCompletionTracker(now - 6_000)
        assertNull(tracker.confirmedRequest(running.copy(accountExecution = AccountExecutionSnapshot("a", active = active)), now - 500))
        return tracker.confirmedRequest(final.copy(accountExecution = AccountExecutionSnapshot("a", lastReceipt = result)), now)
    }

    @Test
    fun receiptAndRoomCanConvergeInEitherOrderWithoutWaitingForTheLastProgressFrame() {
        val tracker = SimpleCompletionTracker(now - 6_000)
        assertNull(tracker.confirmedRequest(running, now - 500))
        assertNull(tracker.confirmedRequest(done.copy(accountExecution = done.accountExecution.copy(active = run)), now))
        assertNull(tracker.confirmedRequest(running.copy(accountExecution = done.accountExecution), now))
        assertEquals(run.requestId, tracker.confirmedRequest(done, now))

        val dbFirst = SimpleCompletionTracker(now - 6_000)
        assertNull(dbFirst.confirmedRequest(done.copy(accountExecution = running.accountExecution), now - 500))
        assertNull(dbFirst.confirmedRequest(done.copy(accountExecution = AccountExecutionSnapshot("a")), now))
        assertEquals(run.requestId, dbFirst.confirmedRequest(done, now))
    }

    @Test
    fun singleFriendCanConfirmOnlyAfterTheMatchingReceiptArrives() {
        val single = done.copy(
            enabledTargetCount = 1, boundEnabledTargetCount = 1, localSucceededTodayCount = 1,
            progressLocalSucceededTodayCount = 1, succeededTodayCount = 1,
        )
        val active = run.copy(progressCurrent = 0, progressTotal = 1)
        val result = receipt.copy(successCount = 1)
        val tracker = SimpleCompletionTracker(now - 6_000)
        assertNull(tracker.confirmedRequest(single.copy(accountExecution = AccountExecutionSnapshot("a", active = active)), now - 500))
        assertNull(tracker.confirmedRequest(single.copy(accountExecution = AccountExecutionSnapshot("a")), now))
        val other = result.copy(requestId = "other")
        assertNull(tracker.confirmedRequest(single.copy(accountExecution = AccountExecutionSnapshot("a", lastReceipt = other)), now))
        val late = AccountExecutionSnapshot("a", lastReceipt = other, recentReceipts = mapOf(active.requestId to result))
        assertEquals(active.requestId, tracker.confirmedRequest(single.copy(accountExecution = late), now))
    }

    @Test
    fun aNewRunSupersedesAnOlderUnconfirmedReceipt() {
        val tracker = SimpleCompletionTracker(now - 6_000)
        assertNull(tracker.confirmedRequest(running, now - 500))
        val next = run.copy(requestId = "next")
        assertNull(tracker.confirmedRequest(running.copy(accountExecution = running.accountExecution.copy(active = next)), now - 400))
        assertNull(tracker.confirmedRequest(done, now))
        val failed = receipt.copy(requestId = next.requestId, successCount = 2, failedCount = 1)
        assertNull(tracker.confirmedRequest(done.copy(accountExecution = done.accountExecution.copy(lastReceipt = failed)), now))
        assertNull(tracker.confirmedRequest(done, now))
    }

    @Test
    fun oldSuccessSubmittingQueueAndGenericRunningDoNotArmCompletion() {
        val task = QueuedTaskInfo(run.requestId, account.id, run.kind)
        for (initial in listOf(
            done, done.copy(isLoading = true), done.copy(showForceAllConfirmDialog = true),
            done.copy(account = account.copy(status = AccountStatus.RUNNING)),
            done.copy(executionState = ExecutionLiveState(running = true, activeAccountId = "a")),
            done.copy(accountExecution = AccountExecutionSnapshot("a", submitting = task)),
            done.copy(accountExecution = AccountExecutionSnapshot("a", queued = listOf(task))),
            done.copy(accountExecution = done.accountExecution.copy(active = run)),
        )) {
            val tracker = SimpleCompletionTracker(now - 6_000)
            assertNull(tracker.confirmedRequest(initial, now))
            assertNull(tracker.confirmedRequest(done, now))
        }
    }

    @Test
    fun batchKindAndActualRoundSizeMustMatchEvenWithSixteenOldSuccesses() {
        for (kind in ExecutionCommandKind.entries) {
            val full = run.copy(kind = kind, progressTotal = 16)
            val result = receipt.copy(kind = kind, successCount = 16)
            val expected = if (kind.isSend && kind != ExecutionCommandKind.MANUAL_SINGLE_SEND) run.requestId else null
            assertEquals(kind.name, expected, observe(full, result))
        }
        val force = ExecutionCommandKind.MANUAL_FORCE_BATCH
        assertNull(observe(run.copy(kind = force), receipt.copy(kind = force)))
        val auth = ExecutionCommandKind.AUTH_RECHECK
        assertEquals(run.requestId, observe(run.copy(kind = auth), receipt.copy(kind = auth, batchMode = "scheduled")))
        assertNull(observe(run.copy(progressTotal = 0), receipt.copy(successCount = 0)))
    }

    @Test
    fun missingOrWrongIdentityFailurePartialSkipAndReviewAreNeverSuccess() {
        val invalid = listOf(
            receipt.copy(requestId = "other"), receipt.copy(accountId = "b"),
            receipt.copy(kind = ExecutionCommandKind.SCHEDULED_SEND),
            receipt.copy(finishedAtEpochMs = run.startedAtEpochMs - 1),
            receipt.copy(successCount = 0), receipt.copy(successCount = 2),
            receipt.copy(skippedCount = 1), receipt.copy(skipSummary = "跳过"),
            receipt.copy(failedCount = 1), receipt.copy(errorSummary = "失败"),
            receipt.copy(unknownReviewCount = 1),
        ) + ExecutionRequestPhase.entries.filter { it != ExecutionRequestPhase.COMPLETED }.map { receipt.copy(phase = it) }
        invalid.forEach { assertNull(it.toString(), observe(result = it)) }
        assertNull(observe(run.copy(accountId = "b")))
    }

    @Test
    fun onlyLocallyConfirmedTargetsCountAndReviewCannotBeClearedIntoASuccessAnimation() {
        for (state in listOf(
            done.copy(officialLitOnlyTodayCount = 16, localSucceededTodayCount = 0),
            done.copy(progressOfficialLitOnlyTodayCount = 1, progressLocalSucceededTodayCount = 15),
            done.copy(succeededTodayCount = 15), done.copy(pendingTargetCount = 1),
            done.copy(progressUnknownTodayCount = 1), done.copy(hasBlockingTodayJob = true),
            done.copy(executionState = ExecutionLiveState(running = true)),
            done.copy(account = account.copy(id = "b")), done.copy(isLoading = true),
            done.copy(showForceAllConfirmDialog = true), done.copy(isResolvingAction = true),
        )) assertNull(observe(final = state))
        val tracker = SimpleCompletionTracker(now - 6_000)
        tracker.confirmedRequest(running, now - 500)
        assertNull(tracker.confirmedRequest(done.copy(progressUnknownTodayCount = 1), now))
        assertNull(tracker.confirmedRequest(done, now))
    }

    @Test
    fun staleForegroundSnapshotOrCrossingAccountMidnightInvalidatesTheRun() {
        assertNull(observe(run.copy(startedAtEpochMs = now - 90_000)))
        assertNull(observe(final = done.copy(businessDate = "2026-12-30")))
        val resumed = SimpleCompletionTracker(now)
        assertNull(resumed.confirmedRequest(running, now))
        assertNull(resumed.confirmedRequest(done, now))
    }

    @Test
    fun highlightsPeakInReadingOrderAndFadeFullyWithinTheBoundedDuration() {
        for (count in 2..SIMPLE_MAX_VISIBLE_DOTS) {
            val sweep = SimpleDotSweep(count)
            val peaks = FloatArray(count)
            val peakTimes = IntArray(count)
            assertTrue(sweep.durationMs <= 700)
            for (ms in 0..sweep.durationMs) {
                sweep.elapsedMs = ms.toFloat()
                repeat(count) { index ->
                    val level = sweep.intensity(index)
                    assertTrue(level in 0f..1f)
                    if (ms == 0 || ms == sweep.durationMs) assertEquals(0f, level)
                    if (level > peaks[index]) {
                        peaks[index] = level
                        peakTimes[index] = ms
                    }
                }
            }
            assertTrue(peaks.all { it > 0.99f })
            assertTrue(peakTimes.asList().zipWithNext().all { (a, b) -> b > a })
        }
        assertEquals(620, SimpleDotSweep(16).durationMs)
        assertEquals(SimpleDotSweep(24).durationMs, SimpleDotSweep(1_000).durationMs)
    }
}
