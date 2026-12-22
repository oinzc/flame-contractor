package io.github.oinzc.flamecontractor.scheduler

import io.github.oinzc.flamecontractor.app.FlameApplication
import io.github.oinzc.flamecontractor.core.notify.LocalNotifier
import io.github.oinzc.flamecontractor.core.notify.UrgentCategory
import io.github.oinzc.flamecontractor.data.db.AccountDao
import io.github.oinzc.flamecontractor.data.db.AccountCountRow
import io.github.oinzc.flamecontractor.data.db.AccountDailyHeatmapRow
import io.github.oinzc.flamecontractor.data.db.AccountEnabledTargetRow
import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.data.db.AccountTargetDateRow
import io.github.oinzc.flamecontractor.data.db.AttemptStatus
import io.github.oinzc.flamecontractor.data.db.ContractTargetEntity
import io.github.oinzc.flamecontractor.data.db.DEFAULT_ACCOUNT_ID
import io.github.oinzc.flamecontractor.data.db.FailureClass
import io.github.oinzc.flamecontractor.data.db.JobStatus
import io.github.oinzc.flamecontractor.data.db.ScanRunDao
import io.github.oinzc.flamecontractor.data.db.ScanRunEntity
import io.github.oinzc.flamecontractor.data.db.ScanRunStatus
import io.github.oinzc.flamecontractor.data.db.SendAttemptEntity
import io.github.oinzc.flamecontractor.data.db.SendJobDao
import io.github.oinzc.flamecontractor.data.db.SendJobEntity
import io.github.oinzc.flamecontractor.data.db.TargetDao
import io.github.oinzc.flamecontractor.data.db.TargetSucceededJobCounts
import io.github.oinzc.flamecontractor.domain.SendGuard
import io.github.oinzc.flamecontractor.execution.DeduplicatingCommandQueue
import io.github.oinzc.flamecontractor.execution.ExecutionForegroundService
import io.github.oinzc.flamecontractor.execution.ExecutionServiceStoreOps
import io.github.oinzc.flamecontractor.execution.PendingCommandKey
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiAccountScheduleTest {

    @Test fun networkRestoredDispatchOnlyBypassesBackoffForSameDayAndPhysicallyOfflineAccount() = runTest {
        val targets = FakeTargetDao()
        val jobs = FakeSendJobDao()
        val scans = FakeScanRunDao()
        val previousDay = "2026-12-10"
        val physical = account("physical", sendTimeHhmm = "05:00")
        val web = account("web", sendTimeHhmm = "05:00")
        val physicalFriend = target("physical-friend", physical.id)
        val webFriend = target("web-friend", web.id)
        targets.upsert(physicalFriend)
        targets.upsert(webFriend)
        val store = AccountNetworkDeferStore()
        val reconnect = instantAt("2026-12-10T07:19:00")
        val physicalProof = OfflineTargetProof.fromSchedule(
            DailySchedulePlanner.computeTargetDueTime(
                java.time.LocalDate.parse(previousDay),
                physical,
                physicalFriend,
                DailySchedulePlanner.resolveZoneId(physical.timezone),
            ),
        )
        val webProof = OfflineTargetProof.fromSchedule(
            DailySchedulePlanner.computeTargetDueTime(
                java.time.LocalDate.parse(previousDay),
                web,
                webFriend,
                DailySchedulePlanner.resolveZoneId(web.timezone),
            ),
        )
        store.recordScheduledNetworkDefer(
            previousDay, physical.id, mapOf("physical-friend" to physicalProof), reconnect.minusSeconds(60).toEpochMilli(),
        )
        store.recordScheduledNetworkDefer(
            previousDay, web.id, mapOf("web-friend" to webProof), reconnect.minusSeconds(60).toEpochMilli(),
            waitingForConnectivity = false,
        )
        suspend fun evaluate(account: AccountEntity, now: Instant, restored: Boolean) =
            MultiAccountSchedulePlanner.evaluateAccount(
                account, targets, jobs, scans, now,
                accountNetworkDeferStore = store, networkRestored = restored,
            ).evaluation
        assertTrue(evaluate(physical, reconnect, false).dueTargets.isEmpty())
        assertTrue(evaluate(physical, reconnect, true).dueTargets.single().isOfflineCatchup)
        assertTrue(evaluate(web, reconnect, true).dueTargets.isEmpty())
        val tomorrow = evaluate(physical, instantAt("2026-12-11T00:01:00"), true)
        assertTrue(tomorrow.dueTargets.isEmpty())
        assertFalse(tomorrow.pendingTargets.single().isOfflineCatchup)
        assertEquals(instantAt("2026-12-11T05:00:00"), tomorrow.nextWakeAt)
        assertTrue(jobs.listJobsForDate(physical.id, previousDay).isEmpty())
    }

    @Test fun nextScheduledWakeIsScopedToRequestedHealthyEnabledAccount() = runTest {
        val accounts = FakeAccountDao()
        val targets = FakeTargetDao()
        val jobs = FakeSendJobDao()
        val scans = FakeScanRunDao()
        accounts.upsert(account(id = "early", sendTimeHhmm = "19:00"))
        accounts.upsert(account(id = "current", sendTimeHhmm = "21:45"))
        targets.upsert(target(id = "e", accountId = "early"))
        targets.upsert(target(id = "c", accountId = "current"))
        val now = instantAt("2026-12-02T18:00:00")
        assertEquals(instantAt("2026-12-02T21:45:00"), MultiAccountSchedulePlanner.inspectNextScheduledWakeAt(
            accounts, targets, jobs, scans, "current", now))
        assertEquals(instantAt("2026-12-02T19:00:00"), MultiAccountSchedulePlanner.inspectNextScheduledWakeAt(
            accounts, targets, jobs, scans, "early", now))
        accounts.upsert(accounts.getAccount("current")!!.copy(enabled = false))
        assertNull(MultiAccountSchedulePlanner.inspectNextScheduledWakeAt(accounts, targets, jobs, scans, "current", now))
        for (status in AccountStatus.entries.filter { it != AccountStatus.HEALTHY }) {
            accounts.upsert(accounts.getAccount("current")!!.copy(enabled = true, status = status))
            assertNull(MultiAccountSchedulePlanner.inspectNextScheduledWakeAt(accounts, targets, jobs, scans, "current", now))
        }
        assertNull(MultiAccountSchedulePlanner.inspectNextScheduledWakeAt(accounts, targets, jobs, scans, "missing", now))
    }

    @Test fun runningAccountAndRecoveryWakeAreVisibleEvenAlongsideHealthyAccounts() {
        val now = Instant.parse("2026-12-03T12:10:00Z")
        val due = ScheduleEvaluation(java.time.LocalDate.parse("2026-12-03"), now,
            earliestDueCutoffAt = now.plusSeconds(3600))
        val running = ScheduleReadSnapshot("running", true, AccountStatus.RUNNING, 0, due)
        val aggregation = MultiAccountSchedulePlanner.aggregate(listOf(running))
        assertTrue(aggregation.hasRunningAccount)
        assertFalse(aggregation.hasAnySchedulableAccount)
        assertTrue(aggregation.dispatchPlans.isEmpty())
    }

    @Test
    fun windowRecoveryPlansEarlierSiblingWhilePreservingRunningAccountAlarm() = runTest {
        val now = instantAt("2026-12-06T20:00:00")
        val accounts = FakeAccountDao()
        val targets = FakeTargetDao()
        accounts.upsert(
            account(id = "acct_running", sendTimeHhmm = "20:00")
                .copy(status = AccountStatus.RUNNING, sendWindowStart = "20:00", sendWindowEnd = "22:00"),
        )
        accounts.upsert(
            account(id = "acct_b", sendTimeHhmm = "20:00")
                .copy(status = AccountStatus.HEALTHY, sendWindowStart = "20:00", sendWindowEnd = "21:00"),
        )
        targets.upsert(target(id = "tb", accountId = "acct_b", sendTimeHhmm = "20:00"))

        val agg = MultiAccountSchedulePlanner.evaluateAllAccounts(
            accounts, targets, FakeSendJobDao(), FakeScanRunDao(), now,
        )
        assertTrue(agg.hasRunningAccount)

        // 1) acct_running 已预武装 20:15 保险闹钟，但 acct_b 在 20:05 需要更早补救 -> 必须选 20:05 且保留 acct_running 的预武装记录
        val storeEarlierSibling = WindowRecoveryBudgetStore()
        storeEarlierSibling.arm(setOf("2026-12-06/acct_running"), instantAt("2026-12-06T20:15:00").toEpochMilli())
        val planSibling = WindowRecoveryPolicy.planNextRecovery(agg, now, storeEarlierSibling)!!
        assertEquals(instantAt("2026-12-06T20:05:00"), planSibling.triggerAt)
        assertEquals(setOf("2026-12-06/acct_b"), planSibling.armedKeys)
        assertEquals(setOf("2026-12-06/acct_running"), planSibling.preservedRunningKeys)
        val genB = storeEarlierSibling.arm(
            keys = planSibling.armedKeys,
            recoveryAtEpochMs = planSibling.triggerAt.toEpochMilli(),
            preserveKeys = planSibling.preservedRunningKeys,
        )
        assertTrue(storeEarlierSibling.budget("2026-12-06/acct_running").armed)
        assertTrue(storeEarlierSibling.recordAlarmReceived(instantAt("2026-12-06T20:05:00").toEpochMilli(), genB))
        assertEquals(1, storeEarlierSibling.budget("2026-12-06/acct_b").attempts)
        assertEquals(0, storeEarlierSibling.budget("2026-12-06/acct_running").attempts)
        assertTrue(storeEarlierSibling.budget("2026-12-06/acct_running").armed)

        // 2) acct_running 已预武装 20:02 保险闹钟（早于 acct_b 的 20:05）-> 必须保留 20:02 保护运行中账号
        val storeEarlierRunning = WindowRecoveryBudgetStore()
        storeEarlierRunning.arm(setOf("2026-12-06/acct_running"), instantAt("2026-12-06T20:02:00").toEpochMilli())
        val planRunning = WindowRecoveryPolicy.planNextRecovery(agg, now, storeEarlierRunning)
        assertEquals(instantAt("2026-12-06T20:02:00"), planRunning?.triggerAt)
        assertEquals(setOf("2026-12-06/acct_running"), planRunning?.armedKeys)
    }

    @Test
    fun autoScanClaimIsWrittenBeforeDispatchAndRejectsConcurrentStalePlans() = runTest {
        val now = instantAt("2026-12-02T14:00:00")
        val accounts = FakeAccountDao()
        val targets = FakeTargetDao()
        accounts.upsert(account(id = "a", sendTimeHhmm = "06:30"))
        targets.upsert(target(id = "t", accountId = "a"))
        val plan = MultiAccountSchedulePlanner.evaluateAllAccounts(
            accounts, targets, FakeSendJobDao(), FakeScanRunDao(), now,
        ).dispatchPlans.single()
        var dispatchCount = 0
        val tasks = List(8) {
            launch {
                MultiAccountSchedulePlanner.dispatchWithAutoScanCooldown(plan, accounts, now) {
                    assertEquals(now.toEpochMilli(), accounts.getAccount("a")!!.lastAutoScanAttemptAt)
                    dispatchCount++
                    kotlinx.coroutines.yield()
                }
            }
        }
        tasks.forEach { it.join() }
        assertEquals(1, dispatchCount)
    }

    @Test
    fun repeatedAutoScanHandoffDenialsBackOffByCooldownPerAccountWithoutAffectingSendWindowRecovery() = runTest {
        val accounts = FakeAccountDao()
        val targets = FakeTargetDao()
        val jobs = FakeSendJobDao()
        val scans = FakeScanRunDao()
        val recoveryStore = WindowRecoveryBudgetStore()

        // acct-scan: overdue auto-scan outside send window (20:00-22:00)
        accounts.upsert(account(id = "acct-scan", sendTimeHhmm = null, autoScanEnabled = true))
        targets.upsert(target(id = "t-scan", accountId = "acct-scan"))

        // acct-send: active send window (13:30-14:30) with due target at 14:00; auto-scan is blocked by window
        accounts.upsert(
            account(id = "acct-send", sendTimeHhmm = "13:50", autoScanEnabled = true)
                .copy(sendWindowStart = "13:30", sendWindowEnd = "14:30"),
        )
        targets.upsert(target(id = "t-send", accountId = "acct-send", sendTimeHhmm = "13:50"))

        val refusals = listOf(
            Triple(instantAt("2026-12-02T14:00:00"), DispatchStartResult.DENIED, WakeHandoffResult.CONFIRMED),
            Triple(instantAt("2026-12-02T15:00:00"), DispatchStartResult.SUBMITTED, WakeHandoffResult.FAILED),
            Triple(instantAt("2026-12-02T16:00:00"), DispatchStartResult.SUBMITTED, WakeHandoffResult.TIMED_OUT),
        )
        val expectedNextScans = listOf(
            instantAt("2026-12-02T15:00:00"),
            instantAt("2026-12-02T16:00:00"),
            instantAt("2026-12-02T17:00:00"),
        )

        refusals.forEachIndexed { idx, (now, startResult, handoffResult) ->
            var cooledAccounts = emptyList<String>()
            handleAlarmWakeHandoff(
                kind = ScheduleCoordinator.KIND_AUTO_SCAN,
                receivedAt = now.toEpochMilli(),
                selfTestGeneration = -1L,
                recoveryGeneration = null,
                nowMillis = { now.toEpochMilli() },
                recordLog = { _, _, _, _ -> },
                recordWindowRecoveryReceived = { _, _ -> false },
                registerHandoff = { "h-$idx" },
                startFgs = { _, _ -> startResult },
                awaitHandoff = { handoffResult },
                removeHandoff = {},
                onSelfTestReceiverArrived = { _, _ -> },
                onSelfTestFgsDenied = {},
                rescheduleOnHandoffFailure = {
                    cooledAccounts = MultiAccountSchedulePlanner.recordAutoScanHandoffFailureCooldown(
                        accountDao = accounts,
                        targetDao = targets,
                        sendJobDao = jobs,
                        scanRunDao = scans,
                        now = now,
                    )
                },
            )
            // Only accounts with a due auto-scan get cooled down (per-account isolation).
            assertTrue("acct-scan" in cooledAccounts)
            assertEquals(now.toEpochMilli(), accounts.getAccount("acct-scan")?.lastAutoScanAttemptAt)
            if (idx == 0) {
                assertFalse("acct-send" in cooledAccounts)
                assertNull(accounts.getAccount("acct-send")?.lastAutoScanAttemptAt)
            }

            val after = MultiAccountSchedulePlanner.evaluateAllAccounts(accounts, targets, jobs, scans, now)
            assertFalse(after.dispatchPlans.any {
                it.snapshot.accountId == "acct-scan" && it.action == ExecutionDispatchContract.ACTION_RUN_AUTO_SCAN
            })
            val scanSnapshot = after.schedulableSnapshots.first { it.accountId == "acct-scan" }
            val nextAutoScanAt = scanSnapshot.autoScanEvaluation!!.nextAutoScanAt!!
            assertEquals(expectedNextScans[idx], nextAutoScanAt)
            // Must NOT collapse into the 1-minute safeTriggerAt loop.
            assertEquals(
                expectedNextScans[idx].toEpochMilli(),
                AutoScanAlarmPolicy.safeTriggerAt(nextAutoScanAt.toEpochMilli(), now.toEpochMilli()),
            )

            // At 14:00, acct-send's active send window still keeps its independent 5-minute window recovery candidate.
            if (idx == 0) {
                val sendSnapshot = after.schedulableSnapshots.first { it.accountId == "acct-send" }
                val recoveryCandidates = WindowRecoveryPolicy.candidates(sendSnapshot, now, recoveryStore)
                assertEquals(
                    "2026-12-02/acct-send" to now.plusSeconds(300),
                    recoveryCandidates.minBy { it.second },
                )
            }
        }
    }

    @Test
    fun autoScanDispatchRecordsCooldownEvenWhenServiceStartIsDenied() = runTest {
        for (denied in listOf(false, true)) {
            val now = instantAt("2026-12-02T14:00:00")
            val accounts = FakeAccountDao()
            val targets = FakeTargetDao()
            val jobs = FakeSendJobDao()
            val scans = FakeScanRunDao()
            accounts.upsert(account(id = "a", sendTimeHhmm = "06:30"))
            targets.upsert(target(id = "t", accountId = "a"))
            val before = MultiAccountSchedulePlanner.evaluateAllAccounts(accounts, targets, jobs, scans, now)
            val plan = before.dispatchPlans.single()
            assertEquals(ExecutionDispatchContract.ACTION_RUN_AUTO_SCAN, plan.action)
            try {
                MultiAccountSchedulePlanner.dispatchWithAutoScanCooldown(plan, accounts, now) {
                    if (denied) throw IllegalStateException("denied")
                }
            } catch (_: IllegalStateException) {
                assertTrue(denied)
            }
            assertEquals(now.toEpochMilli(), accounts.getAccount("a")?.lastAutoScanAttemptAt)
            val after = MultiAccountSchedulePlanner.evaluateAllAccounts(accounts, targets, jobs, scans, now)
            assertFalse(after.dispatchPlans.any { it.action == ExecutionDispatchContract.ACTION_RUN_AUTO_SCAN })
            assertEquals(instantAt("2026-12-02T15:00:00"), after.earliestNextAutoScanAt)
        }
    }

    @Test
    fun coldAndServiceRecoveryInterruptOnlyRunningScansInTheirAccounts() = runTest {
        val accounts = FakeAccountDao()
        val jobs = FakeSendJobDao()
        val scans = FakeScanRunDao()
        accounts.upsert(account(id = "a"))
        accounts.upsert(account(id = "b"))
        val at = instantAt("2026-12-02T14:00:00")
        val completed = scanRun("done", "a", at)
        val failed = scanRun("failed", "a", at, ScanRunStatus.FAILED)
        for (row in listOf(completed, failed,
            scanRun("running-a", "a", at, ScanRunStatus.RUNNING).copy(finishedAt = null),
            scanRun("running-b", "b", at, ScanRunStatus.RUNNING).copy(finishedAt = null),
        )) scans.insert(row)
        ExecutionServiceStoreOps.recoverInterruptedAccountAndJobs("a", accounts, jobs, 2000L, true, scans)
        assertEquals(ScanRunStatus.RUNNING, scans.getById("running-a")?.status)
        ExecutionServiceStoreOps.recoverInterruptedAccountAndJobs("a", accounts, jobs, 3000L, false, scans)
        assertEquals(ScanRunStatus.INTERRUPTED, scans.getById("running-a")?.status)
        assertEquals(3000L, scans.getById("running-a")?.finishedAt)
        assertEquals(ScanRunStatus.RUNNING, scans.getById("running-b")?.status)
        FlameApplication.performColdStartRecovery(accounts, jobs, 4000L, scans)
        assertEquals(ScanRunStatus.INTERRUPTED, scans.getById("running-b")?.status)
        assertEquals(4000L, scans.getById("running-b")?.finishedAt)
        assertEquals(3000L, scans.getById("running-a")?.finishedAt)
        assertEquals(completed, scans.getById("done"))
        assertEquals(failed, scans.getById("failed"))
    }

    @Test
    fun scanRecoveryCoversPreparationResultHandlingAndCancellationWithoutOverwritingTerminalRows() = runTest {
        val scans = FakeScanRunDao()
        val at = instantAt("2026-12-02T14:00:00")
        for (failure in listOf(IllegalStateException(), kotlinx.coroutines.CancellationException())) {
            for (completeFirst in listOf(false, true)) {
                val row = scanRun("scan", "a", at, ScanRunStatus.RUNNING).copy(finishedAt = null)
                scans.insert(row)
                try {
                    ExecutionServiceStoreOps.runWithScanRecovery(row, scans, { 5000L }) {
                        if (completeFirst) scans.update(row.copy(status = ScanRunStatus.COMPLETED, finishedAt = 4500L))
                        throw failure
                    }
                    org.junit.Assert.fail("Must propagate failure")
                } catch (ex: Exception) {
                    assertTrue(ex === failure)
                }
                val stored = scans.getById("scan")!!
                assertEquals(if (completeFirst) ScanRunStatus.COMPLETED else if (failure is kotlinx.coroutines.CancellationException)
                    ScanRunStatus.INTERRUPTED else ScanRunStatus.FAILED, stored.status)
                assertEquals(if (completeFirst) 4500L else 5000L, stored.finishedAt)
            }
        }
    }

    @Test
    fun cancelledScanCanPersistInterruptedStateFromCancelledCoroutine() = runTest {
        val scans = FakeScanRunDao()
        val cancellationAwareDao = object : ScanRunDao by scans {
            override suspend fun getById(id: String): ScanRunEntity? {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                return scans.getById(id)
            }
            override suspend fun update(scanRun: ScanRunEntity) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                scans.update(scanRun)
            }
        }
        val row = scanRun("cancelled", "a", instantAt("2026-12-02T14:00:00"), ScanRunStatus.RUNNING)
            .copy(finishedAt = null)
        scans.insert(row)
        val child = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            ExecutionServiceStoreOps.runWithScanRecovery(row, cancellationAwareDao, { 6000L }) {
                kotlinx.coroutines.awaitCancellation()
            }
        }
        child.cancelAndJoin()
        assertEquals(ScanRunStatus.INTERRUPTED, scans.getById(row.id)?.status)
        assertEquals(6000L, scans.getById(row.id)?.finishedAt)
    }

    private val zoneId: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun instantAt(dateTime: String): Instant =
        ZonedDateTime.of(LocalDateTime.parse(dateTime), zoneId).toInstant()

    private fun account(
        id: String,
        displayName: String = "账号-$id",
        enabled: Boolean = true,
        status: AccountStatus = AccountStatus.HEALTHY,
        authFailCount: Int = 0,
        updatedAt: Long = 1_000L,
        autoScanEnabled: Boolean = true,
        autoScanIntervalHours: Int = 24,
        lastAutoScanAttemptAt: Long? = null,
        sendTimeHhmm: String? = null,
    ): AccountEntity = AccountEntity(
        id = id,
        displayName = displayName,
        status = status,
        enabled = enabled,
        timezone = zoneId.id,
        sendWindowStart = "20:00",
        sendWindowEnd = "22:00",
        sendTimeHhmm = sendTimeHhmm,
        authFailCount = authFailCount,
        autoScanEnabled = autoScanEnabled,
        autoScanIntervalHours = autoScanIntervalHours,
        lastAutoScanAttemptAt = lastAutoScanAttemptAt,
        createdAt = 1_000L,
        updatedAt = updatedAt,
    )

    private fun target(
        id: String,
        accountId: String,
        sendTimeHhmm: String? = null,
        enabled: Boolean = true,
    ): ContractTargetEntity = ContractTargetEntity(
        id = id,
        accountId = accountId,
        nicknameSnapshot = "测试好友-$id",
        sendTimeHhmm = sendTimeHhmm,
        enabled = enabled,
        createdAt = 1_000L,
        updatedAt = 1_000L,
    )

    private fun scanRun(
        id: String,
        accountId: String,
        finishedAt: Instant,
        status: ScanRunStatus = ScanRunStatus.COMPLETED,
    ): ScanRunEntity = ScanRunEntity(
        id = id,
        accountId = accountId,
        source = "automatic",
        status = status,
        startedAt = finishedAt.toEpochMilli() - 10_000L,
        finishedAt = finishedAt.toEpochMilli(),
    )

    @Test
    fun aggregatesEarliestNextWakeAndEarliestAutoScanAcrossMultipleAccounts() = runTest {
        val now = instantAt("2026-11-23T12:00:00")
        val accountDao = FakeAccountDao()
        val targetDao = FakeTargetDao()
        val sendJobDao = FakeSendJobDao()
        val scanRunDao = FakeScanRunDao()

        // default: 发送在 21:00, 下次自动扫描在 14:00 (2026-11-22T14:00 + 24h)
        accountDao.upsert(account(id = DEFAULT_ACCOUNT_ID, displayName = "默认号", autoScanIntervalHours = 24))
        targetDao.upsert(target(id = "t-def", accountId = DEFAULT_ACCOUNT_ID, sendTimeHhmm = "21:00"))
        scanRunDao.insert(scanRun(id = "scan-def", accountId = DEFAULT_ACCOUNT_ID, finishedAt = instantAt("2026-11-22T14:00:00")))

        // acct-b: 发送更早 (20:15), 下次自动扫描更晚 (16:00)
        accountDao.upsert(account(id = "acct-b", displayName = "副号B", autoScanIntervalHours = 24))
        targetDao.upsert(target(id = "t-b", accountId = "acct-b", sendTimeHhmm = "20:15"))
        scanRunDao.insert(scanRun(id = "scan-b", accountId = "acct-b", finishedAt = instantAt("2026-11-22T16:00:00")))

        // acct-paused: 发送更早 (19:00) 但处于 PAUSED，不得影响聚合结果
        accountDao.upsert(account(id = "acct-paused", status = AccountStatus.PAUSED))
        targetDao.upsert(target(id = "t-p", accountId = "acct-paused", sendTimeHhmm = "19:00"))

        val aggregation = MultiAccountSchedulePlanner.evaluateAllAccounts(
            accountDao = accountDao,
            targetDao = targetDao,
            sendJobDao = sendJobDao,
            scanRunDao = scanRunDao,
            now = now,
        )

        assertTrue(aggregation.hasAnySchedulableAccount)
        assertEquals(3, aggregation.snapshots.size)
        assertEquals(2, aggregation.schedulableSnapshots.size)
        assertEquals(instantAt("2026-11-23T20:15:00"), aggregation.earliestNextWakeAt)
        assertEquals(instantAt("2026-11-23T14:00:00"), aggregation.earliestNextAutoScanAt)
        assertTrue(aggregation.dispatchPlans.isEmpty())
    }

    @Test
    fun keepsHealthyAccountAlarmsWhenDefaultAccountDisabledOrPaused() = runTest {
        val now = instantAt("2026-11-23T12:00:00")
        val accountDao = FakeAccountDao()
        val targetDao = FakeTargetDao()
        val sendJobDao = FakeSendJobDao()
        val scanRunDao = FakeScanRunDao()

        accountDao.upsert(account(id = DEFAULT_ACCOUNT_ID, enabled = false))
        targetDao.upsert(target(id = "t-def", accountId = DEFAULT_ACCOUNT_ID, sendTimeHhmm = "20:00"))

        accountDao.upsert(account(id = "acct-b", enabled = true, status = AccountStatus.HEALTHY))
        targetDao.upsert(target(id = "t-b", accountId = "acct-b", sendTimeHhmm = "20:30"))
        scanRunDao.insert(scanRun(id = "scan-b", accountId = "acct-b", finishedAt = instantAt("2026-11-22T15:00:00")))

        val partialAggregation = MultiAccountSchedulePlanner.evaluateAllAccounts(
            accountDao = accountDao,
            targetDao = targetDao,
            sendJobDao = sendJobDao,
            scanRunDao = scanRunDao,
            now = now,
        )
        assertTrue(partialAggregation.hasAnySchedulableAccount)
        assertEquals(instantAt("2026-11-23T20:30:00"), partialAggregation.earliestNextWakeAt)
        assertEquals(instantAt("2026-11-23T15:00:00"), partialAggregation.earliestNextAutoScanAt)

        // 当全部账号都停用或异常时，hasAnySchedulableAccount 才转为 false 取消全部闹钟
        accountDao.upsert(account(id = "acct-b", enabled = true, status = AccountStatus.AUTH_EXPIRED))
        val noneSchedulable = MultiAccountSchedulePlanner.evaluateAllAccounts(
            accountDao = accountDao,
            targetDao = targetDao,
            sendJobDao = sendJobDao,
            scanRunDao = scanRunDao,
            now = now,
        )
        assertFalse(noneSchedulable.hasAnySchedulableAccount)
        assertNull(noneSchedulable.earliestNextWakeAt)
        assertNull(noneSchedulable.earliestNextAutoScanAt)
    }

    @Test
    fun dispatchesDueSendAutoScanAndAuthRecheckPerAccountIndependently() = runTest {
        val now = instantAt("2026-11-23T20:10:00")
        val accountDao = FakeAccountDao()
        val targetDao = FakeTargetDao()
        val sendJobDao = FakeSendJobDao()
        val scanRunDao = FakeScanRunDao()

        // 1) default 到期发送
        accountDao.upsert(account(id = DEFAULT_ACCOUNT_ID, displayName = "主号"))
        targetDao.upsert(target(id = "t-def", accountId = DEFAULT_ACCOUNT_ID, sendTimeHhmm = "20:05"))
        scanRunDao.insert(scanRun(id = "scan-def", accountId = DEFAULT_ACCOUNT_ID, finishedAt = now.minusSeconds(3600)))

        // 2) acct-send 同样到期发送（验证同类型任务多账号同时派发不互相吞掉）
        accountDao.upsert(account(id = "acct-send", displayName = "副号发"))
        targetDao.upsert(target(id = "t-send", accountId = "acct-send", sendTimeHhmm = "20:08"))
        scanRunDao.insert(scanRun(id = "scan-s", accountId = "acct-send", finishedAt = now.minusSeconds(3600)))

        // 3) acct-recheck 达到 10 分钟鉴权复判时间
        accountDao.upsert(
            account(
                id = "acct-recheck",
                displayName = "副号复判",
                authFailCount = 1,
                updatedAt = instantAt("2026-11-23T20:00:00").toEpochMilli(),
            ),
        )
        targetDao.upsert(target(id = "t-rec", accountId = "acct-recheck", sendTimeHhmm = "20:00"))

        // 4) acct-scan 昨日已发送完成无到期发送，但从未自动扫描且不在其避让发送窗口 (23:00-23:30)
        accountDao.upsert(
            account(
                id = "acct-scan",
                displayName = "副号扫",
                autoScanEnabled = true,
            ).copy(sendWindowStart = "23:00", sendWindowEnd = "23:30"),
        )
        targetDao.upsert(target(id = "t-scan", accountId = "acct-scan", sendTimeHhmm = "23:10"))

        // 5) acct-disabled 停用不得派发
        accountDao.upsert(account(id = "acct-disabled", enabled = false))
        targetDao.upsert(target(id = "t-dis", accountId = "acct-disabled", sendTimeHhmm = "20:00"))

        // 慢加载账号独立复查，不能吞掉别的账号的发送、登录复查或自动扫描。
        for (id in listOf("page-now", "page-later")) {
            val due = if (id == "page-now") now else now.plusSeconds(720)
            accountDao.upsert(account(id = id, autoScanEnabled = true).copy(
                pageLoadFailures = 2, pageRecheckAt = due.toEpochMilli(),
            ))
            targetDao.upsert(target(id = "t-$id", accountId = id, sendTimeHhmm = "20:00"))
        }

        val aggregation = MultiAccountSchedulePlanner.evaluateAllAccounts(
            accountDao = accountDao,
            targetDao = targetDao,
            sendJobDao = sendJobDao,
            scanRunDao = scanRunDao,
            now = now,
        )

        val actionsByAccount = aggregation.dispatchPlans.associate {
            it.snapshot.accountId to it.action
        }
        assertEquals(5, actionsByAccount.size)
        assertEquals(ExecutionDispatchContract.ACTION_AUTH_RECHECK, actionsByAccount["page-now"])
        assertFalse(actionsByAccount.containsKey("page-later"))
        assertEquals(now.plusSeconds(720), aggregation.earliestNextWakeAt)
        assertEquals(ExecutionDispatchContract.ACTION_RUN_SCHEDULED, actionsByAccount[DEFAULT_ACCOUNT_ID])
        assertEquals(ExecutionDispatchContract.ACTION_RUN_SCHEDULED, actionsByAccount["acct-send"])
        assertEquals(ExecutionDispatchContract.ACTION_AUTH_RECHECK, actionsByAccount["acct-recheck"])
        assertEquals(ExecutionDispatchContract.ACTION_RUN_AUTO_SCAN, actionsByAccount["acct-scan"])
        assertFalse(actionsByAccount.containsKey("acct-disabled"))
    }

    @Test
    fun inspectNextAutoScanAtTargetsRequestedAccountIdOnly() = runTest {
        val now = instantAt("2026-11-23T12:00:00")
        val accountDao = FakeAccountDao()
        val targetDao = FakeTargetDao()
        val sendJobDao = FakeSendJobDao()
        val scanRunDao = FakeScanRunDao()

        accountDao.upsert(account(id = DEFAULT_ACCOUNT_ID, autoScanIntervalHours = 24))
        targetDao.upsert(target(id = "t-def", accountId = DEFAULT_ACCOUNT_ID))
        scanRunDao.insert(scanRun(id = "s-def", accountId = DEFAULT_ACCOUNT_ID, finishedAt = instantAt("2026-11-23T10:00:00")))

        accountDao.upsert(account(id = "acct-b", autoScanIntervalHours = 6))
        targetDao.upsert(target(id = "t-b", accountId = "acct-b"))
        scanRunDao.insert(scanRun(id = "s-b", accountId = "acct-b", finishedAt = instantAt("2026-11-23T08:00:00")))

        accountDao.upsert(account(id = "acct-off", autoScanEnabled = false))
        targetDao.upsert(target(id = "t-off", accountId = "acct-off"))

        val nextDefault = MultiAccountSchedulePlanner.inspectNextAutoScanAt(
            accountDao = accountDao,
            targetDao = targetDao,
            sendJobDao = sendJobDao,
            scanRunDao = scanRunDao,
            now = now,
            accountId = DEFAULT_ACCOUNT_ID,
        )
        val nextB = MultiAccountSchedulePlanner.inspectNextAutoScanAt(
            accountDao = accountDao,
            targetDao = targetDao,
            sendJobDao = sendJobDao,
            scanRunDao = scanRunDao,
            now = now,
            accountId = "acct-b",
        )
        val nextOff = MultiAccountSchedulePlanner.inspectNextAutoScanAt(
            accountDao = accountDao,
            targetDao = targetDao,
            sendJobDao = sendJobDao,
            scanRunDao = scanRunDao,
            now = now,
            accountId = "acct-off",
        )
        val nextMissing = MultiAccountSchedulePlanner.inspectNextAutoScanAt(
            accountDao = accountDao,
            targetDao = targetDao,
            sendJobDao = sendJobDao,
            scanRunDao = scanRunDao,
            now = now,
            accountId = "non-existent",
        )

        assertEquals(instantAt("2026-11-24T10:00:00"), nextDefault)
        assertEquals(instantAt("2026-11-23T14:00:00"), nextB)
        assertNull(nextOff)
        assertNull(nextMissing)
    }

    @Test
    fun isolatesNotificationIdsAndRequestCodesWhilePreservingDefaultAccountIds() {
        // 默认账号保持既有固定常量（3001 与 3101..3106）
        assertEquals(3001, LocalNotifier.dailySummaryNotificationIdFor(DEFAULT_ACCOUNT_ID))
        assertEquals(3001, LocalNotifier.dailySummaryNotificationIdFor("  "))
        assertEquals(3001, LocalNotifier.launchRequestCodeFor(null, DEFAULT_ACCOUNT_ID))
        assertEquals(3101, LocalNotifier.notificationIdFor(UrgentCategory.AUTH_EXPIRED, DEFAULT_ACCOUNT_ID))
        assertEquals(3102, LocalNotifier.notificationIdFor(UrgentCategory.VERIFICATION_REQUIRED, DEFAULT_ACCOUNT_ID))
        assertEquals(3103, LocalNotifier.notificationIdFor(UrgentCategory.DOM_BROKEN, DEFAULT_ACCOUNT_ID))
        assertEquals(3104, LocalNotifier.notificationIdFor(UrgentCategory.COOLDOWN, DEFAULT_ACCOUNT_ID))
        assertEquals(3105, LocalNotifier.notificationIdFor(UrgentCategory.UNKNOWN_REQUIRES_REVIEW, DEFAULT_ACCOUNT_ID))
        assertEquals(3106, LocalNotifier.notificationIdFor(UrgentCategory.SPARK_DETERIORATING, DEFAULT_ACCOUNT_ID))

        val accounts = listOf(DEFAULT_ACCOUNT_ID, "acct-alpha", "acct-beta")
        val allCategories: List<UrgentCategory?> = listOf(null) + UrgentCategory.entries

        val notifIds = mutableListOf<Int>()
        val reqCodes = mutableListOf<Int>()
        for (accId in accounts) {
            for (cat in allCategories) {
                val nId = if (cat == null) {
                    LocalNotifier.dailySummaryNotificationIdFor(accId)
                } else {
                    LocalNotifier.notificationIdFor(cat, accId)
                }
                val rCode = LocalNotifier.launchRequestCodeFor(cat, accId)
                notifIds += nId
                reqCodes += rCode
                // 不与前台服务常驻通知 2002 或闹钟 requestCode 4101..4104 碰撞
                assertNotEquals(2002, nId)
                assertFalse(rCode in 4101..4104)
                assertTrue(nId > 0)
                assertTrue(rCode > 0)
            }
        }

        assertEquals(accounts.size * allCategories.size, notifIds.toSet().size)
        assertEquals(accounts.size * allCategories.size, reqCodes.toSet().size)

        // 确定性：同输入多次调用完全一致
        assertEquals(
            LocalNotifier.notificationIdFor(UrgentCategory.AUTH_EXPIRED, "acct-alpha"),
            LocalNotifier.notificationIdFor(UrgentCategory.AUTH_EXPIRED, "acct-alpha"),
        )
        assertEquals(
            LocalNotifier.launchRequestCodeFor(null, "acct-alpha"),
            LocalNotifier.launchRequestCodeFor(null, "acct-alpha"),
        )
    }

    @Test
    fun formatsMultiAccountNotificationPrefixOnlyWhenMultiAccountOrNonDefault() {
        assertFalse(ExecutionServiceStoreOps.isMultiAccountMode(DEFAULT_ACCOUNT_ID, totalAccounts = 1))
        assertTrue(ExecutionServiceStoreOps.isMultiAccountMode(DEFAULT_ACCOUNT_ID, totalAccounts = 2))
        assertTrue(ExecutionServiceStoreOps.isMultiAccountMode("acct-2", totalAccounts = 1))

        assertEquals(
            "发现未确认的发送任务",
            LocalNotifier.formatWithAccountPrefix(
                text = "发现未确认的发送任务",
                accountDisplayName = "默认抖音号",
                isMultiAccount = false,
            ),
        )
        val prefixed = LocalNotifier.formatWithAccountPrefix(
            text = "发现未确认的发送任务",
            accountDisplayName = "副号测试",
            isMultiAccount = true,
        )
        assertEquals("[副号测试] 发现未确认的发送任务", prefixed)
        // 幂等不重复加前缀
        assertEquals(
            prefixed,
            LocalNotifier.formatWithAccountPrefix(
                text = prefixed,
                accountDisplayName = "副号测试",
                isMultiAccount = true,
            ),
        )
    }

    @Test
    fun deduplicatesPendingCommandsByTripleActionAccountIdAndTargetId() {
        data class FakeCommand(
            val action: String,
            val accountId: String,
            val targetId: String = "",
            val seq: Int,
        )

        val queue = DeduplicatingCommandQueue<FakeCommand> { cmd ->
            PendingCommandKey(
                action = cmd.action,
                accountId = cmd.accountId,
                targetId = cmd.targetId,
            )
        }

        // 同三元组排队中重复入队被去重
        assertTrue(queue.enqueue(FakeCommand(ExecutionDispatchContract.ACTION_RUN_SCHEDULED, DEFAULT_ACCOUNT_ID, "", 1)))
        assertFalse(queue.enqueue(FakeCommand(ExecutionDispatchContract.ACTION_RUN_SCHEDULED, DEFAULT_ACCOUNT_ID, "", 2)))

        // 不同账号同类任务不互相吞掉，保持 FIFO
        assertTrue(queue.enqueue(FakeCommand(ExecutionDispatchContract.ACTION_RUN_SCHEDULED, "acct-2", "", 3)))

        // 同账号同单发动作不同 targetId 不互相吞掉
        assertTrue(queue.enqueue(FakeCommand(ExecutionForegroundService.ACTION_RUN_SINGLE_SEND, DEFAULT_ACCOUNT_ID, "t-1", 4)))
        assertTrue(queue.enqueue(FakeCommand(ExecutionForegroundService.ACTION_RUN_SINGLE_SEND, DEFAULT_ACCOUNT_ID, "t-2", 5)))
        assertFalse(queue.enqueue(FakeCommand(ExecutionForegroundService.ACTION_RUN_SINGLE_SEND, DEFAULT_ACCOUNT_ID, "t-1", 6)))

        // 同账号不同 action 不互相吞掉
        assertTrue(queue.enqueue(FakeCommand(ExecutionForegroundService.ACTION_RUN_MANUAL_SCAN, DEFAULT_ACCOUNT_ID, "", 7)))

        assertEquals(5, queue.size())
        assertEquals(1, queue.dequeue()?.seq)
        assertEquals(3, queue.dequeue()?.seq)

        // 已出队执行后，同三元组允许重新入队
        assertTrue(queue.enqueue(FakeCommand(ExecutionDispatchContract.ACTION_RUN_SCHEDULED, DEFAULT_ACCOUNT_ID, "", 8)))
        assertEquals(4, queue.dequeue()?.seq)
        assertEquals(5, queue.dequeue()?.seq)
        assertEquals(7, queue.dequeue()?.seq)
        assertEquals(8, queue.dequeue()?.seq)
        assertNull(queue.dequeue())
        assertTrue(queue.isEmpty())
    }

    @Test
    fun coldStartRecoveryTracksPerAccountUnknownAlertsAndResetsRunningStatus() = runTest {
        val accountDao = FakeAccountDao()
        val sendJobDao = FakeSendJobDao()
        val nowMs = 2_000_000L

        accountDao.upsert(account(id = DEFAULT_ACCOUNT_ID, displayName = "主号", status = AccountStatus.HEALTHY))
        accountDao.upsert(account(id = "acct-b", displayName = "副号B", status = AccountStatus.RUNNING))
        accountDao.upsert(account(id = "acct-c", displayName = "副号C", status = AccountStatus.HEALTHY))

        // 仅 acct-b 存在进入 CONFIRMING 的崩溃任务，acct-c 为 OPENING_CHAT（可重试，不应发待核对告警）
        val confirmingJob = SendJobEntity(
            id = "job-b",
            accountId = "acct-b",
            targetId = "t-b",
            businessDate = "2026-11-23",
            messageSlotId = SendGuard.DAILY_SLOT_ID,
            status = JobStatus.CONFIRMING,
            attemptCount = 1,
            createdAt = 1_000L,
            updatedAt = 1_000L,
        )
        sendJobDao.upsertJob(confirmingJob)
        sendJobDao.insertAttempt(
            SendAttemptEntity(
                id = "att-b",
                jobId = "job-b",
                attemptNo = 1,
                stage = "confirming",
                status = AttemptStatus.RUNNING,
                startedAt = 1_000L,
            ),
        )

        val openingJob = SendJobEntity(
            id = "job-c",
            accountId = "acct-c",
            targetId = "t-c",
            businessDate = "2026-11-23",
            messageSlotId = SendGuard.DAILY_SLOT_ID,
            status = JobStatus.OPENING_CHAT,
            attemptCount = 1,
            createdAt = 1_000L,
            updatedAt = 1_000L,
        )
        sendJobDao.upsertJob(openingJob)

        val report = FlameApplication.performColdStartRecovery(
            accountDao = accountDao,
            sendJobDao = sendJobDao,
            nowMs = nowMs,
        )

        assertTrue(report.hasUnknown)
        assertEquals(3, report.totalAccountCount)
        assertEquals(1, report.unknownAlerts.size)
        assertEquals("acct-b", report.unknownAlerts.single().accountId)
        assertEquals("副号B", report.unknownAlerts.single().displayName)
        assertEquals(JobStatus.UNKNOWN_REQUIRES_REVIEW, sendJobDao.getJobById("job-b")?.status)
        assertEquals(JobStatus.FAILED_RETRYABLE, sendJobDao.getJobById("job-c")?.status)
        assertEquals(AccountStatus.HEALTHY, accountDao.getAccount("acct-b")?.status)

        val missingImgRes = ExecutionServiceStoreOps.missingTemplateImageResult()
        assertEquals(JobStatus.FAILED_TERMINAL, missingImgRes.jobStatus)
        assertEquals(FailureClass.OTHER, missingImgRes.failureClass)
        assertEquals("image_upload", missingImgRes.inputMethodUsed)
        assertTrue(missingImgRes.summaryDetail?.contains("模板") == true)
    }

    @Test
    fun dispatchesAllWindowTargetsTogetherPerAccountWhenTwoAccountsAreDue() = runTest {
        val day = LocalDate.of(2026, 12, 7)
        val accountDao = FakeAccountDao()
        val targetDao = FakeTargetDao()
        val sendJobDao = FakeSendJobDao()
        val scanRunDao = FakeScanRunDao()

        val accA = account(id = DEFAULT_ACCOUNT_ID, displayName = "主号").copy(
            sendWindowStart = "08:00",
            sendWindowEnd = "10:00",
            sendTimeHhmm = null,
        )
        val accB = account(id = "acct-b", displayName = "副号").copy(
            sendWindowStart = "08:00",
            sendWindowEnd = "10:00",
            sendTimeHhmm = null,
        )
        accountDao.upsert(accA)
        accountDao.upsert(accB)

        val targetsA = listOf(
            target(id = "a-1", accountId = DEFAULT_ACCOUNT_ID, sendTimeHhmm = null),
            target(id = "a-2", accountId = DEFAULT_ACCOUNT_ID, sendTimeHhmm = null),
            target(id = "a-3", accountId = DEFAULT_ACCOUNT_ID, sendTimeHhmm = null),
        )
        val targetsB = listOf(
            target(id = "b-1", accountId = "acct-b", sendTimeHhmm = null),
            target(id = "b-2", accountId = "acct-b", sendTimeHhmm = null),
            target(id = "b-3", accountId = "acct-b", sendTimeHhmm = null),
        )
        (targetsA + targetsB).forEach { targetDao.upsert(it) }

        val dueA = DailySchedulePlanner.computeTargetDueTime(day, accA, targetsA.first(), zoneId, targetsA.size).dueAt
        val dueB = DailySchedulePlanner.computeTargetDueTime(day, accB, targetsB.first(), zoneId, targetsB.size).dueAt
        val now = maxOf(dueA, dueB)
        scanRunDao.insert(scanRun(id = "scan-a", accountId = DEFAULT_ACCOUNT_ID, finishedAt = now.minusSeconds(3600)))
        scanRunDao.insert(scanRun(id = "scan-b", accountId = "acct-b", finishedAt = now.minusSeconds(3600)))

        val aggregation = MultiAccountSchedulePlanner.evaluateAllAccounts(
            accountDao = accountDao,
            targetDao = targetDao,
            sendJobDao = sendJobDao,
            scanRunDao = scanRunDao,
            now = now,
        )

        assertEquals(2, aggregation.dispatchPlans.size)
        val plansByAccount = aggregation.dispatchPlans.associateBy { it.snapshot.accountId }
        assertEquals(ExecutionDispatchContract.ACTION_RUN_SCHEDULED, plansByAccount[DEFAULT_ACCOUNT_ID]?.action)
        assertEquals(ExecutionDispatchContract.ACTION_RUN_SCHEDULED, plansByAccount["acct-b"]?.action)
        assertEquals(
            setOf("a-1", "a-2", "a-3"),
            plansByAccount[DEFAULT_ACCOUNT_ID]?.snapshot?.evaluation?.dueTargets?.map { it.target.id }?.toSet(),
        )
        assertEquals(
            setOf("b-1", "b-2", "b-3"),
            plansByAccount["acct-b"]?.snapshot?.evaluation?.dueTargets?.map { it.target.id }?.toSet(),
        )
    }

    @Test
    fun deferJobAndAttemptCasRestoresSchedulableStateWithoutConsumingRetryCount() = runTest {
        val sendJobDao = FakeSendJobDao()
        val tgt = target(id = "t-defer", accountId = DEFAULT_ACCOUNT_ID, sendTimeHhmm = null)
        val businessDate = "2026-12-07"

        // 1) 首次尝试在点击前因窗口推迟被顺延：恢复为 SCHEDULED 且 attemptCount=0，不写死 CANCELLED
        val firstAlloc = ExecutionServiceStoreOps.allocateJobAndAttemptForSend(
            accountId = DEFAULT_ACCOUNT_ID,
            target = tgt,
            templateId = "tpl-1",
            businessDate = businessDate,
            slotId = SendGuard.DAILY_SLOT_ID,
            sendJobDao = sendJobDao,
            nowMs = 10_000L,
        )!!
        assertEquals(JobStatus.SCHEDULED, firstAlloc.previousStatus)
        assertEquals(0, firstAlloc.previousAttemptCount)

        assertTrue(
            sendJobDao.deferJobAndAttemptCas(
                accountId = DEFAULT_ACCOUNT_ID,
                jobId = firstAlloc.job.id,
                attemptNo = firstAlloc.nextAttemptRowNo,
                expectedStatuses = listOf(JobStatus.OPENING_CHAT, JobStatus.SENDING, JobStatus.CONFIRMING),
                restoreStatus = firstAlloc.previousStatus,
                restoreAttemptCount = firstAlloc.previousAttemptCount,
                restoreFailureClass = firstAlloc.previousFailureClass,
                restoreUpdatedAt = firstAlloc.previousUpdatedAt ?: 12_000L,
                summaryDetail = "尚未进入今日定时发送窗口，未触发发送",
                errorCode = "window_not_started",
                finishedAt = 12_000L,
            ),
        )
        val restoredFirst = sendJobDao.getJobById(firstAlloc.job.id)!!
        assertEquals(JobStatus.SCHEDULED, restoredFirst.status)
        assertEquals(0, restoredFirst.attemptCount)
        assertTrue(SendGuard.canDispatchDaily(listOf(restoredFirst)))
        assertEquals(AttemptStatus.FAILED, sendJobDao.listAttemptsForJob(firstAlloc.job.id).single().status)

        // 2) 重试尝试（已有 attemptCount=1, FAILED_RETRYABLE）在点击前因改窗口被顺延：恢复原失败态、重试计数与时间戳
        sendJobDao.updateJob(
            restoredFirst.copy(
                status = JobStatus.FAILED_RETRYABLE,
                attemptCount = 1,
                failureClass = FailureClass.OTHER,
                updatedAt = 20_000L,
            ),
        )
        val retryAlloc = ExecutionServiceStoreOps.allocateJobAndAttemptForSend(
            accountId = DEFAULT_ACCOUNT_ID,
            target = tgt,
            templateId = "tpl-1",
            businessDate = businessDate,
            slotId = SendGuard.DAILY_SLOT_ID,
            sendJobDao = sendJobDao,
            nowMs = 30_000L,
        )!!
        assertEquals(JobStatus.FAILED_RETRYABLE, retryAlloc.previousStatus)
        assertEquals(1, retryAlloc.previousAttemptCount)
        assertEquals(FailureClass.OTHER, retryAlloc.previousFailureClass)
        assertEquals(20_000L, retryAlloc.previousUpdatedAt)

        assertTrue(
            sendJobDao.deferJobAndAttemptCas(
                accountId = DEFAULT_ACCOUNT_ID,
                jobId = retryAlloc.job.id,
                attemptNo = retryAlloc.nextAttemptRowNo,
                expectedStatuses = listOf(JobStatus.OPENING_CHAT, JobStatus.SENDING, JobStatus.CONFIRMING),
                restoreStatus = retryAlloc.previousStatus,
                restoreAttemptCount = retryAlloc.previousAttemptCount,
                restoreFailureClass = retryAlloc.previousFailureClass,
                restoreUpdatedAt = retryAlloc.previousUpdatedAt ?: 32_000L,
                summaryDetail = "定时发送时间已顺延调整，未触发发送",
                errorCode = "window_expired",
                finishedAt = 32_000L,
            ),
        )
        val restoredRetry = sendJobDao.getJobById(retryAlloc.job.id)!!
        assertEquals(JobStatus.FAILED_RETRYABLE, restoredRetry.status)
        assertEquals(1, restoredRetry.attemptCount)
        assertEquals(FailureClass.OTHER, restoredRetry.failureClass)
        assertEquals(20_000L, restoredRetry.updatedAt)
        assertTrue(SendGuard.canDispatchDaily(listOf(restoredRetry)))
    }

    private class FakeAccountDao : io.github.oinzc.flamecontractor.data.db.TargetedAccountDaoFake() {
        private val accounts = LinkedHashMap<String, AccountEntity>()

        override fun observeAccount(accountId: String): Flow<AccountEntity?> = emptyFlow()
        override suspend fun getAccount(accountId: String): AccountEntity? = accounts[accountId]
        override fun observeAll(): Flow<List<AccountEntity>> = emptyFlow()
        override suspend fun listAll(): List<AccountEntity> = accounts.values.sortedBy { it.createdAt }
        override suspend fun deleteById(accountId: String) {
            accounts.remove(accountId)
        }
        override suspend fun upsert(account: AccountEntity) {
            accounts[account.id] = account
        }
        override suspend fun update(account: AccountEntity) {
            accounts[account.id] = account
        }
        override suspend fun updateHealthState(
            accountId: String,
            status: AccountStatus,
            authFailCount: Int,
            failureStreak: Int,
            updatedAt: Long,
        ) {
            accounts[accountId]?.let {
                accounts[accountId] = it.copy(
                    status = status,
                    authFailCount = authFailCount,
                    failureStreak = failureStreak,
                    updatedAt = updatedAt,
                )
            }
        }
        override suspend fun updateLoginIdentity(
            accountId: String,
            selfUid: String?,
            douyinNickname: String?,
            verifiedAt: Long,
        ) {
            accounts[accountId]?.let {
                accounts[accountId] = it.copy(
                    selfUid = selfUid,
                    douyinNickname = douyinNickname,
                    lastVerifiedAt = verifiedAt,
                    updatedAt = verifiedAt,
                )
            }
        }
        override suspend fun updateLastSuccessAt(accountId: String, successAt: Long) {
            accounts[accountId]?.let {
                accounts[accountId] = it.copy(lastSuccessAt = successAt, updatedAt = successAt)
            }
        }
        override suspend fun updateLastAutoScanAttemptAt(accountId: String, attemptAt: Long, updatedAt: Long) {
            accounts[accountId]?.let {
                accounts[accountId] = it.copy(lastAutoScanAttemptAt = attemptAt, updatedAt = updatedAt)
            }
        }
    }

    private class FakeTargetDao : TargetDao {
        override fun observeEnabledTargetsByAccount(): Flow<List<AccountEnabledTargetRow>> = flowOf(emptyList())

        private val targets = LinkedHashMap<String, ContractTargetEntity>()

        override fun observeActiveTargets(accountId: String): Flow<List<ContractTargetEntity>> = emptyFlow()
        override suspend fun listActiveTargets(accountId: String): List<ContractTargetEntity> =
            targets.values.filter { it.accountId == accountId && it.deletedAt == null }
        override suspend fun listAllTargetsIncludingDeleted(accountId: String): List<ContractTargetEntity> =
            targets.values.filter { it.accountId == accountId }
        override suspend fun listEnabledTargets(accountId: String): List<ContractTargetEntity> =
            targets.values.filter { it.accountId == accountId && it.enabled && it.deletedAt == null }
        override suspend fun getById(id: String): ContractTargetEntity? = targets[id]
        override suspend fun findByNicknameIncludingDeleted(accountId: String, nickname: String): ContractTargetEntity? =
            targets.values.firstOrNull { it.accountId == accountId && it.nicknameSnapshot == nickname }
        override suspend fun findByPlatformUserIdIncludingDeleted(accountId: String, platformUserId: String): ContractTargetEntity? =
            targets.values.firstOrNull { it.accountId == accountId && it.platformUserId == platformUserId }
        override suspend fun findByPlatformConversationIdIncludingDeleted(accountId: String, platformConversationId: String): ContractTargetEntity? =
            targets.values.firstOrNull { it.accountId == accountId && it.platformConversationId == platformConversationId }
        override suspend fun countActiveTargets(accountId: String): Int = listActiveTargets(accountId).size
        override suspend fun countActiveByTemplate(templateId: String): Int =
            targets.values.count { it.templateId == templateId && it.deletedAt == null }
        override suspend fun upsert(target: ContractTargetEntity) {
            targets[target.id] = target
        }
        override suspend fun insert(target: ContractTargetEntity) {
            targets[target.id] = target
        }
        override suspend fun update(target: ContractTargetEntity) {
            targets[target.id] = target
        }
        override suspend fun softDelete(id: String, deletedAt: Long) {
            targets[id]?.let { targets[id] = it.copy(deletedAt = deletedAt, enabled = false, updatedAt = deletedAt) }
        }
        override suspend fun reviveTarget(
            id: String,
            nicknameSnapshot: String,
            platformUserId: String?,
            platformHandle: String?,
            platformConversationId: String?,
            conversationType: String?,
            enabled: Boolean,
            updatedAt: Long,
        ) = Unit
        override suspend fun updateOfficialSparkSnapshot(
            id: String,
            sparkDays: Int?,
            sparkKind: String?,
            sparkLabel: String?,
            scannedAt: Long,
        ) = Unit
        override suspend fun recordSendConfirmed(id: String, confirmedAt: Long) = Unit
        override suspend fun touchSendConfirmedTimestampsOnly(id: String, confirmedAt: Long) = Unit
        override suspend fun updateStreakDays(id: String, streakDays: Int, updatedAt: Long) = Unit
        override suspend fun unbindIdentitiesAndDisableAll(accountId: String, updatedAt: Long) = Unit
        override suspend fun deleteAllByAccount(accountId: String) {
            targets.values.removeAll { it.accountId == accountId }
        }
    }

    private class FakeSendJobDao : SendJobDao {
        override suspend fun listJobsSince(accountId: String, sinceDate: String): List<SendJobEntity> = error("Not needed")
        override suspend fun countJobsByStatus(accountId: String, status: JobStatus): Int = error("Not needed")
        override suspend fun listRecentAttemptsByAccount(accountId: String, recentJobLimit: Int, limit: Int): List<SendAttemptEntity> = error("Not needed")

        override suspend fun countNetworkDefersForDate(accountId: String, businessDate: String): Int =
            listJobsForDate(accountId, businessDate).sumOf { job ->
                val attemptCount = attempts.count {
                    it.jobId == job.id && it.status == AttemptStatus.FAILED && it.failureClass == FailureClass.NETWORK
                }
                if (attemptCount > 0) attemptCount
                else if (job.status == JobStatus.FAILED_RETRYABLE && job.failureClass == FailureClass.NETWORK) 1
                else 0
            }

        override fun observeUnknownCountsByAccount(): Flow<List<AccountCountRow>> = flowOf(emptyList())

        override fun observeDailyHeatmapAggregatesSince(sinceDate: String): Flow<List<AccountDailyHeatmapRow>> =
            flowOf(emptyList())

        override fun observeSucceededTargetsSince(sinceDate: String): Flow<List<AccountTargetDateRow>> =
            flowOf(emptyList())

        private val jobs = LinkedHashMap<String, SendJobEntity>()
        private val attempts = mutableListOf<SendAttemptEntity>()

        override fun observeJobsForDate(accountId: String, businessDate: String): Flow<List<SendJobEntity>> = emptyFlow()
        override suspend fun listJobsForDate(accountId: String, businessDate: String): List<SendJobEntity> =
            jobs.values.filter { it.accountId == accountId && it.businessDate == businessDate }
        override suspend fun listJobsForTargetDate(accountId: String, targetId: String, businessDate: String): List<SendJobEntity> =
            jobs.values.filter { it.accountId == accountId && it.targetId == targetId && it.businessDate == businessDate }
        override suspend fun getJobBySlot(accountId: String, targetId: String, businessDate: String, slotId: String): SendJobEntity? =
            jobs.values.firstOrNull {
                it.accountId == accountId && it.targetId == targetId && it.businessDate == businessDate && it.messageSlotId == slotId
            }
        override suspend fun getJobById(id: String): SendJobEntity? = jobs[id]
        override fun observeJobsByStatus(accountId: String, status: JobStatus): Flow<List<SendJobEntity>> = emptyFlow()
        override suspend fun listJobsByStatuses(accountId: String, statuses: List<JobStatus>): List<SendJobEntity> =
            jobs.values.filter { it.accountId == accountId && it.status in statuses }
        override fun observeRecentJobs(accountId: String, limit: Int): Flow<List<SendJobEntity>> = emptyFlow()
        override fun observeJobsSince(accountId: String, sinceDate: String): Flow<List<SendJobEntity>> = emptyFlow()
        override suspend fun listAllJobs(accountId: String): List<SendJobEntity> =
            jobs.values.filter { it.accountId == accountId }
        override suspend fun listAllAttemptsForAccount(accountId: String): List<SendAttemptEntity> {
            val ids = jobs.values.filter { it.accountId == accountId }.mapTo(HashSet()) { it.id }
            return attempts.filter { it.jobId in ids }
        }
        override suspend fun upsertJob(job: SendJobEntity) {
            jobs[job.id] = job
        }
        override suspend fun upsertAttempt(attempt: SendAttemptEntity) {
            val idx = attempts.indexOfFirst { it.id == attempt.id }
            if (idx >= 0) attempts[idx] = attempt else attempts.add(attempt)
        }
        override suspend fun insertIgnore(job: SendJobEntity): Long {
            if (jobs.containsKey(job.id)) return -1L
            jobs[job.id] = job
            return 1L
        }
        override suspend fun updateJob(job: SendJobEntity) {
            jobs[job.id] = job
        }
        override suspend fun updateJobOutcome(
            id: String,
            status: JobStatus,
            failureClass: FailureClass?,
            summaryDetail: String?,
            confirmedAt: Long?,
            updatedAt: Long,
        ) {
            jobs[id]?.let {
                jobs[id] = it.copy(
                    status = status,
                    failureClass = failureClass,
                    summaryDetail = summaryDetail,
                    confirmedAt = confirmedAt,
                    updatedAt = updatedAt,
                )
            }
        }
        override suspend fun deleteAllByAccount(accountId: String) {
            val ids = jobs.values.filter { it.accountId == accountId }.map { it.id }
            ids.forEach { id ->
                jobs.remove(id)
                attempts.removeAll { it.jobId == id }
            }
        }
        override suspend fun insertAttempt(attempt: SendAttemptEntity) {
            attempts.add(attempt)
        }
        override suspend fun updateAttempt(attempt: SendAttemptEntity) {
            val idx = attempts.indexOfFirst { it.id == attempt.id }
            if (idx >= 0) attempts[idx] = attempt
        }
        override suspend fun listAttemptsForJob(jobId: String): List<SendAttemptEntity> =
            attempts.filter { it.jobId == jobId }.sortedBy { it.attemptNo }
        override fun observeAttemptsForJob(jobId: String): Flow<List<SendAttemptEntity>> = emptyFlow()
        override suspend fun listSucceededJobCountsByTarget(status: JobStatus): List<TargetSucceededJobCounts> =
            jobs.values.filter { it.status == status }
                .groupBy { it.targetId }
                .map { (tid, list) ->
                    TargetSucceededJobCounts(
                        targetId = tid,
                        totalSucceeded = list.size,
                        distinctBusinessDates = list.map { it.businessDate }.distinct().size,
                    )
                }
    }

    private class FakeScanRunDao : ScanRunDao {
        private val runs = LinkedHashMap<String, ScanRunEntity>()

        override fun observeLatestScanRun(accountId: String): Flow<ScanRunEntity?> = emptyFlow()
        override suspend fun getLatestScanRun(accountId: String): ScanRunEntity? =
            runs.values.filter { it.accountId == accountId }.maxByOrNull { it.startedAt }
        override suspend fun getLatestCompletedScanRun(accountId: String): ScanRunEntity? =
            runs.values
                .filter { it.accountId == accountId && it.status == ScanRunStatus.COMPLETED }
                .maxByOrNull { it.finishedAt ?: it.startedAt }
        override suspend fun getLatestAutoScanRun(accountId: String): ScanRunEntity? =
            runs.values
                .filter { it.accountId == accountId && it.source == "automatic" }
                .maxByOrNull { it.startedAt }
        override fun observeLatestAutoScanRun(accountId: String): Flow<ScanRunEntity?> = emptyFlow()
        override suspend fun getById(id: String): ScanRunEntity? = runs[id]
        override suspend fun listRecent(accountId: String, limit: Int): List<ScanRunEntity> =
            runs.values.filter { it.accountId == accountId }.sortedByDescending { it.startedAt }.take(limit)
        override suspend fun insert(scanRun: ScanRunEntity) {
            runs[scanRun.id] = scanRun
        }
        override suspend fun update(scanRun: ScanRunEntity) {
            runs[scanRun.id] = scanRun
        }
        override suspend fun markRunningScansInterrupted(accountId: String, finishedAt: Long): Int {
            val running = runs.values.filter { it.accountId == accountId && it.status == ScanRunStatus.RUNNING }
            running.forEach { runs[it.id] = it.copy(status = ScanRunStatus.INTERRUPTED, finishedAt = finishedAt) }
            return running.size
        }
        override suspend fun deleteAllByAccount(accountId: String) {
            runs.values.removeAll { it.accountId == accountId }
        }
    }
}
