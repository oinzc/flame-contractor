package io.github.oinzc.flamecontractor.scheduler

import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.data.db.ContractTargetEntity
import io.github.oinzc.flamecontractor.data.db.DEFAULT_ACCOUNT_ID
import io.github.oinzc.flamecontractor.data.db.FailureClass
import io.github.oinzc.flamecontractor.data.db.JobStatus
import io.github.oinzc.flamecontractor.data.db.SendJobEntity
import io.github.oinzc.flamecontractor.domain.AccountHealthReducer
import io.github.oinzc.flamecontractor.domain.AuthProbeOutcome
import io.github.oinzc.flamecontractor.domain.SendGuard
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DailySchedulePlannerTest {

    private fun offlineProofsFor(
        businessDate: LocalDate,
        acc: AccountEntity,
        allTargets: List<ContractTargetEntity>,
        proofTargets: List<ContractTargetEntity> = allTargets,
    ): Map<String, OfflineTargetProof> {
        val windowCount = allTargets.count { it.sendTimeHhmm.isNullOrBlank() && acc.sendTimeHhmm.isNullOrBlank() }
        return proofTargets.associate { t ->
            t.id to OfflineTargetProof.fromSchedule(
                DailySchedulePlanner.computeTargetDueTime(businessDate, acc, t, zoneId, windowCount),
            )
        }
    }

    @Test fun accountNetworkBackoffCannotBeCoalescedByAnotherDueTarget() {
        val now = instantAt("2026-11-21T06:05:00")
        val retryAt = instantAt("2026-11-21T06:09:00")
        val acc = account()
        val blocked = target("offline", sendTimeHhmm = "06:00")
        val ordinary = target("ordinary", sendTimeHhmm = "06:10")
        val state = AccountNetworkDeferState(
            nextRetryAtEpochMs = retryAt.toEpochMilli(),
            offlineProofs = offlineProofsFor(LocalDate.parse("2026-11-21"), acc, listOf(blocked, ordinary), listOf(blocked)),
        )
        // The ordinary target has a due retry and a future base slot; it must not pull the offline target with it.
        val result = DailySchedulePlanner.evaluateNow(
            now, acc, listOf(blocked, ordinary), listOf(
                job(targetId = ordinary.id, status = JobStatus.FAILED_RETRYABLE, attemptCount = 1,
                    updatedAt = now.minusSeconds(300).toEpochMilli()),
            ), zoneId, accountNetworkDefer = state,
        )
        assertEquals(listOf(ordinary.id), result.dueTargets.map { it.target.id })
        assertEquals(retryAt, result.pendingTargets.single().effectiveDueAt)
    }

    @Test fun catchupRequiresOfflineProofAndNeverBypassesDailySendGuard() {
        val now = instantAt("2026-11-21T07:19:00")
        val account = account(windowStart = "05:00", windowEnd = "07:00")
        val protected = listOf(JobStatus.UNKNOWN_REQUIRES_REVIEW, JobStatus.SUCCEEDED,
            JobStatus.FAILED_TERMINAL, JobStatus.OPENING_CHAT, JobStatus.FAILED_RETRYABLE)
        val blocked = protected.map { target(it.name) }
        val jobs = protected.map {
            job(id = "job-$it", targetId = it.name, status = it, attemptCount = 3)
        }
        val eligible = target("offline")
        val missed = target("never-attempted")
        val lit = target("lit")
        val allTargets = blocked + eligible + missed + lit
        val state = AccountNetworkDeferState(
            offlineProofs = offlineProofsFor(LocalDate.parse("2026-11-21"), account, allTargets, blocked + eligible + lit),
        )
        val result = DailySchedulePlanner.evaluateNow(
            now, account, allTargets, jobs, zoneId,
            skipOfficialLitTargetIds = setOf(lit.id), accountNetworkDefer = state,
        )
        assertTrue(result.dueTargets.single().isOfflineCatchup)
        assertEquals(eligible.id, result.dueTargets.single().target.id)
        assertEquals(missed.id, result.expiredTargets.single().target.id)
    }

    @Test fun liveCatchupRejectsNewFutureScheduleAndCrossingMidnight() {
        val now = instantAt("2026-11-21T23:59:50")
        val account = account(windowStart = "05:00", windowEnd = "07:00")
        val target = target()
        val original = DailySchedulePlanner.evaluateNow(
            now, account, listOf(target), emptyList(), zoneId,
            accountNetworkDefer = AccountNetworkDeferState(
                offlineProofs = offlineProofsFor(LocalDate.parse("2026-11-21"), account, listOf(target)),
            ),
        ).dueTargets.single()
        fun live(at: Instant, current: AccountEntity = account, configured: ContractTargetEntity = target) =
            DailySchedulePlanner.verifyLiveScheduledBoundary(
                at, original.schedule.businessDate, original, current, listOf(configured),
            )
        assertTrue(live(now).allowed)
        assertEquals(LiveScheduledBoundaryFailure.CROSSED_MIDNIGHT, live(now.plusSeconds(11)).failure)
        val morning = instantAt("2026-11-21T07:19:00")
        assertEquals(LiveScheduledBoundaryFailure.WINDOW_NOT_STARTED,
            live(morning, account.copy(sendWindowStart = "08:00", sendWindowEnd = "09:00")).failure)
        assertEquals(LiveScheduledBoundaryFailure.RESCHEDULED_FUTURE,
            live(morning, configured = target.copy(sendTimeHhmm = "21:00")).failure)
    }

    @Test fun backsOffTo2358WhenRetryWouldCrossMidnight() {
        val now = instantAt("2026-11-21T23:55:00")
        val acc = account()
        val target = target(sendTimeHhmm = "23:30")
        val expected = instantAt("2026-11-21T23:58:00")
        val state = AccountNetworkDeferStore().recordScheduledNetworkDefer(
            "2026-11-21",
            DEFAULT_ACCOUNT_ID,
            offlineProofsFor(LocalDate.parse("2026-11-21"), acc, listOf(target)),
            now.toEpochMilli(),
        )
        fun evaluate(at: Instant) = DailySchedulePlanner.evaluateNow(
            at, acc, listOf(target), emptyList(), zoneId, accountNetworkDefer = state,
        )
        assertEquals(expected, evaluate(now).nextWakeAt)
        assertTrue(evaluate(expected).dueTargets.single().isOfflineCatchup)
        assertTrue(evaluate(expected.plusSeconds(20)).dueTargets.single().isOfflineCatchup)
    }

    private val zoneId: ZoneId = ZoneId.of("Asia/Shanghai")

    @Test fun fixed2359HasOneMinuteBeforeExclusiveMidnightCutoff() {
        val account = account(sendTimeHhmm = "23:59")
        val targets = listOf(target())
        val before = DailySchedulePlanner.evaluateNow(instantAt("2026-12-03T23:58:00"), account, targets, emptyList(), zoneId)
        assertEquals(instantAt("2026-12-03T23:59:00"), before.nextWakeAt)
        for (time in listOf("23:59:00", "23:59:59")) {
            val due = DailySchedulePlanner.evaluateNow(instantAt("2026-12-03T$time"), account, targets, emptyList(), zoneId)
            assertEquals(1, due.dueTargets.size)
            assertEquals(instantAt("2026-12-04T00:00:00"), due.earliestDueCutoffAt)
        }
        val midnight = DailySchedulePlanner.evaluateNow(instantAt("2026-12-04T00:00:00"), account, targets, emptyList(), zoneId)
        assertTrue(midnight.dueTargets.isEmpty())
        assertEquals(instantAt("2026-12-04T23:59:00"), midnight.nextWakeAt)
    }

    @Test fun recoveryAggregationFallsBackToFutureInsuranceWhenCurrentCutoffIsTooClose() {
        val now = instantAt("2026-12-03T20:58:00")
        val evaluation = DailySchedulePlanner.evaluateNow(now, account(sendTimeHhmm = "20:00"),
            listOf(target()), emptyList(), zoneId)
        val snapshot = ScheduleReadSnapshot(DEFAULT_ACCOUNT_ID, true, AccountStatus.HEALTHY, 0, evaluation, timezone = zoneId.id)
        assertEquals(instantAt("2026-12-04T20:10:00"), MultiAccountSchedulePlanner.aggregate(listOf(snapshot)).earliestWindowRecoveryAt)
    }

    @Test fun exhaustedTodaysRecoveryBudgetStillPrearmsTomorrowsIndependentWindow() {
        val now = instantAt("2026-12-03T20:10:00")
        val evaluation = DailySchedulePlanner.evaluateNow(now, account(sendTimeHhmm = "20:00"),
            listOf(target()), emptyList(), zoneId)
        val snapshot = ScheduleReadSnapshot(DEFAULT_ACCOUNT_ID, true, AccountStatus.HEALTHY, 0, evaluation, timezone = zoneId.id)
        val budget = WindowRecoveryBudgetStore(mapOf("2026-12-03/$DEFAULT_ACCOUNT_ID" to WindowRecoveryBudget(attempts = 3)))
        val candidates = WindowRecoveryPolicy.candidates(snapshot, now, budget)
        assertEquals(listOf("2026-12-04/$DEFAULT_ACCOUNT_ID" to instantAt("2026-12-04T20:10:00")), candidates)
    }

    @Test fun exposesDueAndNextWakeBatchCutoffsIncludingTomorrow() {
        val account = account(sendTimeHhmm = "20:00")
        val targets = listOf(target("first"), target("later", sendTimeHhmm = "21:00"))
        val before = DailySchedulePlanner.evaluateNow(instantAt("2026-12-03T19:00:00"), account, targets, emptyList(), zoneId)
        assertEquals(instantAt("2026-12-03T21:00:00"), before.nextWakeCutoffAt)
        assertNull(before.earliestDueCutoffAt)
        val due = DailySchedulePlanner.evaluateNow(instantAt("2026-12-03T20:10:00"), account, targets, emptyList(), zoneId)
        assertEquals(instantAt("2026-12-03T21:00:00"), due.earliestDueCutoffAt)
        assertEquals(instantAt("2026-12-03T22:00:00"), due.nextWakeCutoffAt)
        val tomorrow = DailySchedulePlanner.evaluateNow(instantAt("2026-12-03T23:30:00"), account, targets, emptyList(), zoneId)
        assertEquals(instantAt("2026-12-04T21:00:00"), tomorrow.nextWakeCutoffAt)
    }

    private fun instantAt(date: LocalDate, time: LocalTime): Instant =
        ZonedDateTime.of(date, time, zoneId).toInstant()

    private fun instantAt(dateTime: String): Instant =
        ZonedDateTime.of(LocalDateTime.parse(dateTime), zoneId).toInstant()

    private fun account(
        status: AccountStatus = AccountStatus.HEALTHY,
        enabled: Boolean = true,
        windowStart: String = "20:00",
        windowEnd: String = "22:00",
        sendTimeHhmm: String? = null,
        jitterMaxMinutes: Int = 15,
        authFailCount: Int = 0,
        updatedAt: Long = 1_000L,
    ): AccountEntity = AccountEntity(
        id = DEFAULT_ACCOUNT_ID,
        displayName = "测试账号",
        status = status,
        enabled = enabled,
        timezone = zoneId.id,
        sendWindowStart = windowStart,
        sendWindowEnd = windowEnd,
        sendTimeHhmm = sendTimeHhmm,
        jitterMaxMinutes = jitterMaxMinutes,
        authFailCount = authFailCount,
        createdAt = 1_000L,
        updatedAt = updatedAt,
    )

    private fun target(
        id: String = "target-1",
        enabled: Boolean = true,
        sendTimeHhmm: String? = null,
        deletedAt: Long? = null,
    ): ContractTargetEntity = ContractTargetEntity(
        id = id,
        accountId = DEFAULT_ACCOUNT_ID,
        nicknameSnapshot = "测试对象-$id",
        enabled = enabled,
        sendTimeHhmm = sendTimeHhmm,
        deletedAt = deletedAt,
        createdAt = 1_000L,
        updatedAt = 1_000L,
    )

    private fun job(
        id: String = "job-1",
        targetId: String = "target-1",
        businessDate: String = "2026-11-21",
        slotId: String = SendGuard.DAILY_SLOT_ID,
        status: JobStatus = JobStatus.SCHEDULED,
        attemptCount: Int = 0,
        failureClass: FailureClass? = null,
        updatedAt: Long = 1_000L,
    ): SendJobEntity = SendJobEntity(
        id = id,
        accountId = DEFAULT_ACCOUNT_ID,
        targetId = targetId,
        templateId = "tpl-1",
        businessDate = businessDate,
        messageSlotId = slotId,
        status = status,
        attemptCount = attemptCount,
        failureClass = failureClass,
        createdAt = 1_000L,
        updatedAt = updatedAt,
    )

    @Test
    fun rejectsCrossMidnightWindowInV1() {
        // 合法同日窗口
        assertTrue(DailySchedulePlanner.validateWindow("00:00", "23:55"))
        assertTrue(DailySchedulePlanner.validateWindow("20:00", "22:00"))
        assertTrue(DailySchedulePlanner.validateWindow("23:54", "23:55"))

        // 跨午夜、相等、超 23:55 与格式非法均必须拒绝
        assertFalse(DailySchedulePlanner.validateWindow("23:00", "01:00"))
        assertFalse(DailySchedulePlanner.validateWindow("22:00", "00:00"))
        assertFalse(DailySchedulePlanner.validateWindow("20:00", "20:00"))
        assertFalse(DailySchedulePlanner.validateWindow("20:00", "23:56"))
        assertFalse(DailySchedulePlanner.validateWindow("20:00", "23:59"))
        assertFalse(DailySchedulePlanner.validateWindow("8:00", "10:00"))
        assertFalse(DailySchedulePlanner.validateWindow("24:00", "23:55"))
        assertFalse(DailySchedulePlanner.validateWindow("20:60", "21:00"))
        assertFalse(DailySchedulePlanner.validateWindow("invalid", "21:00"))

        // 即使落库窗口跨午夜，computeTargetDueTime 也必须回退到同日合法窗口内
        val day = LocalDate.of(2026, 11, 21)
        val crossMidnightAcc = account(windowStart = "23:00", windowEnd = "02:00")
        val schedule = DailySchedulePlanner.computeTargetDueTime(
            businessDate = day,
            account = crossMidnightAcc,
            target = target(),
            zoneId = zoneId,
        )
        assertEquals(day, ZonedDateTime.ofInstant(schedule.dueAt, zoneId).toLocalDate())
        assertEquals(day, ZonedDateTime.ofInstant(schedule.cutoffAt, zoneId).toLocalDate())
        assertTrue(schedule.dueAt.isBefore(schedule.cutoffAt))
    }

    @Test
    fun clampsWindowJitterBeforeWindowEndMinus2Minutes() {
        val day = LocalDate.of(2026, 11, 21)
        val narrowAccount = account(
            windowStart = "21:45",
            windowEnd = "22:00",
            jitterMaxMinutes = 15,
        )
        val windowStart = instantAt(day, LocalTime.of(21, 45))
        val windowEnd = instantAt(day, LocalTime.of(22, 0))
        val maxAllowedDue = windowEnd.minus(Duration.ofMinutes(DailySchedulePlanner.WINDOW_END_SAFETY_MARGIN_MINUTES))

        // 覆盖 60 个不同日期与多账号样本：全部抖动后都必须严格在 [windowStart, windowEnd - 2m]，
        // 且不再因为 base + jitter 截断而大量堆积在 windowEnd - 2m。
        val distinctDueOffsets = mutableSetOf<Long>()
        var pinnedAtCeilingCount = 0
        for (i in 0 until 60) {
            val sampleDay = day.plusDays(i.toLong())
            val sampleAccount = narrowAccount.copy(id = if (i % 2 == 0) DEFAULT_ACCOUNT_ID else "acct-${i % 5}")
            val sampleStart = instantAt(sampleDay, LocalTime.of(21, 45))
            val sampleEnd = instantAt(sampleDay, LocalTime.of(22, 0))
            val sampleMaxAllowedDue = sampleEnd.minus(Duration.ofMinutes(DailySchedulePlanner.WINDOW_END_SAFETY_MARGIN_MINUTES))
            val schedule = DailySchedulePlanner.computeTargetDueTime(
                businessDate = sampleDay,
                account = sampleAccount,
                target = target(id = "target-$i"),
                zoneId = zoneId,
            )
            assertFalse("dueAt must not be before windowStart", schedule.dueAt.isBefore(sampleStart))
            assertFalse("dueAt must not be before baseDueAt", schedule.dueAt.isBefore(schedule.baseDueAt))
            assertFalse("dueAt must be <= windowEnd - 2m", schedule.dueAt.isAfter(sampleMaxAllowedDue))
            assertEquals(sampleEnd, schedule.cutoffAt)
            distinctDueOffsets += Duration.between(sampleStart, schedule.dueAt).seconds
            if (schedule.dueAt == sampleMaxAllowedDue) pinnedAtCeilingCount++
        }
        assertTrue("window offsets should disperse across days/accounts, got=${distinctDueOffsets.size}", distinctDueOffsets.size >= 20)
        assertTrue("must not pile up at windowEnd - 2m, pinned=$pinnedAtCeilingCount/60", pinnedAtCeilingCount <= 6)

        // jitterMaxMinutes = 0 时 baseDueAt 与 dueAt 一致，且依然受 windowEnd - 2m 安全边距保护
        val zeroJitterAccount = narrowAccount.copy(jitterMaxMinutes = 0)
        val zeroJitterSchedule = DailySchedulePlanner.computeTargetDueTime(day, zeroJitterAccount, target("zero-jitter"), zoneId)
        assertEquals(zeroJitterSchedule.baseDueAt, zeroJitterSchedule.dueAt)
        assertFalse(zeroJitterSchedule.dueAt.isBefore(windowStart))
        assertFalse(zeroJitterSchedule.dueAt.isAfter(maxAllowedDue))

        // 超短窗口 (< 2 分钟，例如 21:59..22:00)：钳制至不早于 start 且 < cutoffAt
        val tinyAccount = account(windowStart = "21:59", windowEnd = "22:00", jitterMaxMinutes = 15)
        val tinySchedule = DailySchedulePlanner.computeTargetDueTime(
            businessDate = day,
            account = tinyAccount,
            target = target(id = "tiny-target"),
            zoneId = zoneId,
        )
        assertEquals(instantAt(day, LocalTime.of(21, 59)), tinySchedule.dueAt)
        assertEquals(windowEnd, tinySchedule.cutoffAt)
    }

    @Test
    fun grants60MinuteGraceForFixedSendTimeAndSkipsAfterGrace() {
        val day = LocalDate.of(2026, 11, 21)
        val acc = account(sendTimeHhmm = "20:00")
        val targetWithOverride = target(id = "t-override", sendTimeHhmm = "20:30")
        val targetInheritsAccount = target(id = "t-account", sendTimeHhmm = null)

        val overrideSched = DailySchedulePlanner.computeTargetDueTime(day, acc, targetWithOverride, zoneId)
        assertTrue(overrideSched.isFixedTime)
        assertEquals(instantAt(day, LocalTime.of(20, 30)), overrideSched.dueAt)
        assertEquals(instantAt(day, LocalTime.of(21, 30)), overrideSched.cutoffAt)

        // 在 20:59:59 评估：账号固定 20:00 尚在 60m 宽限内，目标 20:30 也已到期
        val withinGrace = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T20:59:59"),
            account = acc,
            targets = listOf(targetWithOverride, targetInheritsAccount),
            todayJobs = emptyList(),
            zoneId = zoneId,
        )
        assertEquals(setOf("t-override", "t-account"), withinGrace.dueTargets.map { it.target.id }.toSet())
        assertTrue(withinGrace.expiredTargets.isEmpty())

        // 到 21:00:00 整：账号 20:00 目标宽限已过，仅剩 20:30 目标（宽限至 21:30）
        val atAccountCutoff = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T21:00:00"),
            account = acc,
            targets = listOf(targetWithOverride, targetInheritsAccount),
            todayJobs = emptyList(),
            zoneId = zoneId,
        )
        assertEquals(listOf("t-override"), atAccountCutoff.dueTargets.map { it.target.id })
        assertEquals(listOf("t-account"), atAccountCutoff.expiredTargets.map { it.target.id })

        // 到 21:30:00 整：两个固定目标均已过 60 分钟宽限，全部跳过并安排次日唤醒
        val afterAllGrace = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T21:30:00"),
            account = acc,
            targets = listOf(targetWithOverride, targetInheritsAccount),
            todayJobs = emptyList(),
            zoneId = zoneId,
        )
        assertTrue(afterAllGrace.dueTargets.isEmpty())
        assertEquals(setOf("t-override", "t-account"), afterAllGrace.expiredTargets.map { it.target.id }.toSet())
        assertEquals(instantAt(day.plusDays(1), LocalTime.of(20, 0)), afterAllGrace.nextWakeAt)

        // 晚间固定时刻 23:30 的宽限上限截断到次日零点（排他）
        val lateTarget = target(id = "t-late", sendTimeHhmm = "23:30")
        val lateSched = DailySchedulePlanner.computeTargetDueTime(day, acc, lateTarget, zoneId)
        assertEquals(instantAt(day.plusDays(1), LocalTime.MIDNIGHT), lateSched.cutoffAt)
    }

    @Test
    fun neverDispatchesPreviousBusinessDateAfterMidnight() {
        val yesterday = "2026-11-20"
        val today = LocalDate.of(2026, 11, 21)
        val acc = account(windowStart = "20:00", windowEnd = "22:00")
        val t1 = target(id = "t-1")
        val t2 = target(id = "t-2")

        // 昨日遗留 SCHEDULED、FAILED_RETRYABLE 与 UNKNOWN_REQUIRES_REVIEW 不得触发今日凌晨补发或阻塞今日新任务
        val yesterdayJobs = listOf(
            job(
                id = "old-sched",
                targetId = "t-1",
                businessDate = yesterday,
                status = JobStatus.SCHEDULED,
                updatedAt = instantAt("2026-11-20T21:55:00").toEpochMilli(),
            ),
            job(
                id = "old-retry",
                targetId = "t-2",
                businessDate = yesterday,
                status = JobStatus.FAILED_RETRYABLE,
                attemptCount = 1,
                updatedAt = instantAt("2026-11-20T23:58:00").toEpochMilli(),
            ),
        )

        val afterMidnightEval = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T00:05:00"),
            account = acc,
            targets = listOf(t1, t2),
            todayJobs = yesterdayJobs,
            zoneId = zoneId,
        )
        assertEquals(today, afterMidnightEval.businessDate)
        assertTrue(afterMidnightEval.dueTargets.isEmpty())
        assertTrue(afterMidnightEval.expiredTargets.isEmpty())
        assertEquals(2, afterMidnightEval.pendingTargets.size)
        val todayWake = afterMidnightEval.nextWakeAt
        assertNotNull(todayWake)
        assertEquals(today, ZonedDateTime.ofInstant(todayWake, zoneId).toLocalDate())
        assertFalse(todayWake!!.isBefore(instantAt(today, LocalTime.of(20, 0))))
    }

    @Test
    fun computesDeterministicWindowTimeAndBatchesNearbyTargets() {
        val day = LocalDate.of(2026, 11, 21)
        val acc = account(windowStart = "20:00", windowEnd = "22:00", jitterMaxMinutes = 15)
        val wTarget = target(id = "window-deterministic")

        val s1 = DailySchedulePlanner.computeTargetDueTime(day, acc, wTarget, zoneId)
        val s2 = DailySchedulePlanner.computeTargetDueTime(day, acc, wTarget, zoneId)
        assertEquals(s1.baseDueAt, s2.baseDueAt)
        assertEquals(s1.dueAt, s2.dueAt)
        assertEquals(s1.cutoffAt, s2.cutoffAt)

        // 使用确定性固定时刻验证 5 分钟邻近合批行为
        val tDueNow = target(id = "t-due-now", sendTimeHhmm = "20:00")
        val tWithin5Min = target(id = "t-within-5m", sendTimeHhmm = "20:04")
        val tExact5Min = target(id = "t-exact-5m", sendTimeHhmm = "20:05")
        val tOutside5Min = target(id = "t-outside-5m", sendTimeHhmm = "20:10")
        val allTargets = listOf(tDueNow, tWithin5Min, tExact5Min, tOutside5Min)

        // 19:58 时无任何到期目标，绝不提前把 20:00 合并进来
        val beforeFirstDue = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T19:58:00"),
            account = acc,
            targets = allTargets,
            todayJobs = emptyList(),
            zoneId = zoneId,
        )
        assertTrue(beforeFirstDue.dueTargets.isEmpty())
        assertEquals(instantAt(day, LocalTime.of(20, 0)), beforeFirstDue.nextWakeAt)

        // 20:00 时 t-due-now 到期，将 <= 20:05 的 t-within-5m 与 t-exact-5m 一并合批，t-outside-5m 留在 pending 并预约 20:10
        val atFirstDue = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T20:00:00"),
            account = acc,
            targets = allTargets,
            todayJobs = emptyList(),
            zoneId = zoneId,
        )
        assertEquals(
            listOf("t-due-now", "t-within-5m", "t-exact-5m"),
            atFirstDue.dueTargets.map { it.target.id },
        )
        assertEquals(listOf("t-outside-5m"), atFirstDue.pendingTargets.map { it.target.id })
        assertEquals(instantAt(day, LocalTime.of(20, 10)), atFirstDue.nextWakeAt)
    }

    @Test
    fun backsOff5mThen15mAndStopsAtRetryMax2() {
        assertEquals(listOf(5L, 15L), DailySchedulePlanner.RETRY_BACKOFF_MINUTES)

        val day = LocalDate.of(2026, 11, 21)
        val acc = account(windowStart = "20:00", windowEnd = "22:00")
        val t1 = target(id = "t-retry", sendTimeHhmm = "20:00") // cutoff = 21:00

        // 第 1 次可重试失败 (attemptCount = 1, updatedAt = 20:02) -> 退避 5 分钟到 20:07
        val attempt1FailTime = instantAt("2026-11-21T20:02:00")
        val jobAfterFail1 = job(
            targetId = "t-retry",
            businessDate = day.toString(),
            status = JobStatus.FAILED_RETRYABLE,
            attemptCount = 1,
            failureClass = FailureClass.OTHER,
            updatedAt = attempt1FailTime.toEpochMilli(),
        )
        val wait1 = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T20:06:59"),
            account = acc,
            targets = listOf(t1),
            todayJobs = listOf(jobAfterFail1),
            zoneId = zoneId,
        )
        assertTrue(wait1.dueTargets.isEmpty())
        assertEquals(instantAt("2026-11-21T20:07:00"), wait1.nextWakeAt)

        val ready1 = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T20:07:00"),
            account = acc,
            targets = listOf(t1),
            todayJobs = listOf(jobAfterFail1),
            zoneId = zoneId,
        )
        assertEquals(listOf("t-retry"), ready1.dueTargets.map { it.target.id })
        assertTrue(ready1.dueTargets.single().isRetry)

        // 第 2 次可重试失败 (attemptCount = 2, updatedAt = 20:08) -> 退避 15 分钟到 20:23
        val attempt2FailTime = instantAt("2026-11-21T20:08:00")
        val jobAfterFail2 = jobAfterFail1.copy(
            attemptCount = 2,
            updatedAt = attempt2FailTime.toEpochMilli(),
        )
        val wait2 = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T20:22:59"),
            account = acc,
            targets = listOf(t1),
            todayJobs = listOf(jobAfterFail2),
            zoneId = zoneId,
        )
        assertTrue(wait2.dueTargets.isEmpty())
        assertEquals(instantAt("2026-11-21T20:23:00"), wait2.nextWakeAt)

        val ready2 = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T20:23:00"),
            account = acc,
            targets = listOf(t1),
            todayJobs = listOf(jobAfterFail2),
            zoneId = zoneId,
        )
        assertEquals(listOf("t-retry"), ready2.dueTargets.map { it.target.id })

        // 第 3 次耗尽 (attemptCount = 3 > RETRY_MAX_COUNT = 2) -> 今日不再排班，转次日唤醒
        val exhausted = jobAfterFail2.copy(
            attemptCount = 3,
            updatedAt = instantAt("2026-11-21T20:24:00").toEpochMilli(),
        )
        val afterExhausted = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T20:45:00"),
            account = acc,
            targets = listOf(t1),
            todayJobs = listOf(exhausted),
            zoneId = zoneId,
        )
        assertTrue(afterExhausted.dueTargets.isEmpty())
        assertTrue(afterExhausted.pendingTargets.isEmpty())
        assertEquals(instantAt(day.plusDays(1), LocalTime.of(20, 0)), afterExhausted.nextWakeAt)

        // 若退避后超过 cutoffAt（20:50 + 15m = 21:05 >= 21:00）：不再预约今日无效退避闹钟
        val pastCutoffRetry = jobAfterFail1.copy(
            attemptCount = 2,
            updatedAt = instantAt("2026-11-21T20:50:00").toEpochMilli(),
        )
        val afterCutoffRetry = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T20:55:00"),
            account = acc,
            targets = listOf(t1),
            todayJobs = listOf(pastCutoffRetry),
            zoneId = zoneId,
        )
        assertTrue(afterCutoffRetry.dueTargets.isEmpty())
        assertTrue(afterCutoffRetry.pendingTargets.isEmpty())
        assertEquals(listOf("t-retry"), afterCutoffRetry.expiredTargets.map { it.target.id })
        assertEquals(instantAt(day.plusDays(1), LocalTime.of(20, 0)), afterCutoffRetry.nextWakeAt)
    }

    @Test
    fun delayedChatRecheckUsesItsOwnDeadlineAndNeverDispatchesUntilReady() {
        val at = instantAt("2026-11-21T20:20:00")
        val pending = account(status = AccountStatus.HEALTHY, updatedAt = at.minusSeconds(60).toEpochMilli())
            .copy(pageLoadFailures = 2, pageRecheckAt = at.toEpochMilli())
        fun evaluate(now: Instant, acc: AccountEntity) = DailySchedulePlanner.evaluateNow(
            now, acc, listOf(target(id = "t", sendTimeHhmm = "20:00")), emptyList(), zoneId,
        )
        val before = evaluate(at.minusSeconds(1), pending)
        assertEquals(at, before.nextWakeAt)
        assertFalse(before.shouldTriggerAuthRecheck)
        assertTrue(before.dueTargets.isEmpty())
        val due = evaluate(at, pending)
        assertTrue(due.shouldTriggerAuthRecheck)
        assertTrue(due.dueTargets.isEmpty())
        assertFalse(evaluate(at, pending.copy(enabled = false)).shouldTriggerAuthRecheck)
        assertFalse(evaluate(at, pending.copy(status = AccountStatus.PAUSED)).shouldTriggerAuthRecheck)
    }

    @Test
    fun networkTimeoutDuringARecheckPreservesTheGateAndSurvivesAlarmRebuild() {
        val at = instantAt("2026-11-21T20:20:00")
        val slow = account().copy(pageLoadFailures = 3, pageRecheckAt = at.toEpochMilli())
        val login = account(authFailCount = 1, updatedAt = at.minusSeconds(600).toEpochMilli())
        fun defer(acc: AccountEntity) = AccountHealthReducer.onAuthProbeResult(
            acc, AuthProbeOutcome.NETWORK_ERROR, at.toEpochMilli(), deferNetworkRecheck = true,
        ).account
        for (pending in listOf(slow, login)) {
            val next = defer(pending)
            assertEquals(pending.authFailCount, next.authFailCount)
            assertEquals(pending.pageLoadFailures, next.pageLoadFailures)
            assertEquals(pending.pageRecheckAt == null, next.pageRecheckAt == null)
            val checkAt = at.plusSeconds(600)
            val schedule = DailySchedulePlanner.evaluateNow(at, next, listOf(target()), emptyList(), zoneId)
            assertEquals(checkAt, schedule.nextWakeAt)
            assertFalse(schedule.shouldTriggerAuthRecheck)
            assertTrue(schedule.dueTargets.isEmpty())
            assertTrue(DailySchedulePlanner.evaluateNow(checkAt, next, listOf(target()), emptyList(), zoneId).shouldTriggerAuthRecheck)
        }
        assertEquals(account(), defer(account()))
        val paused = slow.copy(status = AccountStatus.PAUSED)
        assertEquals(paused, defer(paused))
    }

    @Test
    fun chatRecoveryReevaluatesTodayWithoutResendingOrOverrunningTheWindow() {
        val at = instantAt("2026-11-21T20:20:00")
        val pending = account(jitterMaxMinutes = 0).copy(pageLoadFailures = 2, pageRecheckAt = at.toEpochMilli())
        val recovered = AccountHealthReducer.onAuthProbeResult(pending, AuthProbeOutcome.AUTHENTICATED, at.toEpochMilli()).account
        val targets = listOf("due", "sent", "unknown", "failed").map { target(it, sendTimeHhmm = "20:00") }
        val jobs = listOf(
            job("s", "sent", status = JobStatus.SUCCEEDED),
            job("u", "unknown", status = JobStatus.UNKNOWN_REQUIRES_REVIEW),
            job("f", "failed", status = JobStatus.FAILED_TERMINAL, failureClass = FailureClass.TARGET_UNCERTAIN),
        )
        fun evaluate(now: Instant, acc: AccountEntity) = DailySchedulePlanner.evaluateNow(now, acc, targets, jobs, zoneId)
        assertTrue(evaluate(at, pending).dueTargets.isEmpty())
        assertEquals(listOf("due"), evaluate(at, recovered).dueTargets.map { it.target.id })
        assertTrue(evaluate(instantAt("2026-11-21T23:59:59"), recovered).dueTargets.isEmpty())
        assertTrue(evaluate(at, recovered.copy(status = AccountStatus.PAUSED)).dueTargets.isEmpty())
    }

    @Test
    fun schedules10MinuteAuthRecheckWhenFailCountIs1() {
        val failAt = instantAt("2026-11-21T20:00:00")
        val acc = account(
            status = AccountStatus.HEALTHY,
            authFailCount = 1,
            updatedAt = failAt.toEpochMilli(),
        )
        val t1 = target(id = "t-normal", sendTimeHhmm = "20:00")

        // 5 分钟后：尚未到 10 分钟复判时间，暂停普通派发且 nextWakeAt 指向 20:10
        val beforeRecheck = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T20:05:00"),
            account = acc,
            targets = listOf(t1),
            todayJobs = emptyList(),
            zoneId = zoneId,
        )
        assertFalse(beforeRecheck.shouldTriggerAuthRecheck)
        assertEquals(instantAt("2026-11-21T20:10:00"), beforeRecheck.authRecheckAt)
        assertEquals(instantAt("2026-11-21T20:10:00"), beforeRecheck.nextWakeAt)
        assertTrue(beforeRecheck.dueTargets.isEmpty())
        assertTrue(beforeRecheck.pendingTargets.isEmpty())

        // 10 分钟整：立即触发 AUTH_RECHECK，且不与普通派发混发
        val atRecheck = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T20:10:00"),
            account = acc,
            targets = listOf(t1),
            todayJobs = emptyList(),
            zoneId = zoneId,
        )
        assertTrue(atRecheck.shouldTriggerAuthRecheck)
        assertEquals(instantAt("2026-11-21T20:10:00"), atRecheck.authRecheckAt)
        assertTrue(atRecheck.dueTargets.isEmpty())
    }

    @Test
    fun stopsNetworkDeferAfterMaxCount5() {
        assertEquals(10L, DailySchedulePlanner.NETWORK_DEFER_INTERVAL_MINUTES)
        assertEquals(5, DailySchedulePlanner.NETWORK_DEFER_MAX_COUNT)

        val day = LocalDate.of(2026, 11, 21)
        val acc = account(windowStart = "20:00", windowEnd = "22:00")
        val t1 = target(id = "t-net", sendTimeHhmm = "20:00")
        val networkJob = job(
            targetId = "t-net",
            businessDate = day.toString(),
            status = JobStatus.FAILED_RETRYABLE,
            attemptCount = 1,
            failureClass = FailureClass.NETWORK,
            updatedAt = instantAt("2026-11-21T20:00:00").toEpochMilli(),
        )

        // networkDeferCountToday = 4 (< 5)：+10m 后可再次检查
        val waiting = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T20:09:00"),
            account = acc,
            targets = listOf(t1),
            todayJobs = listOf(networkJob),
            zoneId = zoneId,
            networkDeferCountToday = 4,
        )
        assertTrue(waiting.dueTargets.isEmpty())
        assertEquals(instantAt("2026-11-21T20:10:00"), waiting.nextWakeAt)

        val ready = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T20:10:00"),
            account = acc,
            targets = listOf(t1),
            todayJobs = listOf(networkJob),
            zoneId = zoneId,
            networkDeferCountToday = 4,
        )
        assertEquals(listOf("t-net"), ready.dueTargets.map { it.target.id })
        assertTrue(ready.dueTargets.single().isNetworkRetry)

        // networkDeferCountToday = 5 (>= 5)：当日停摆不排班
        val maxedOut = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T20:15:00"),
            account = acc,
            targets = listOf(t1),
            todayJobs = listOf(networkJob),
            zoneId = zoneId,
            networkDeferCountToday = 5,
        )
        assertTrue(maxedOut.dueTargets.isEmpty())
        assertTrue(maxedOut.pendingTargets.isEmpty())
        assertEquals(instantAt(day.plusDays(1), LocalTime.of(20, 0)), maxedOut.nextWakeAt)
    }

    @Test
    fun skipsWindowTargetOncePastWindowEndAndPlansNextDayWake() {
        val day = LocalDate.of(2026, 11, 21)
        val acc = account(windowStart = "20:00", windowEnd = "22:00", jitterMaxMinutes = 15)
        val t1 = target(id = "t-win")

        // 22:00:00 到达 windowEnd，过窗跳过并计划次日唤醒
        val atEnd = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T22:00:00"),
            account = acc,
            targets = listOf(t1),
            todayJobs = emptyList(),
            zoneId = zoneId,
        )
        assertTrue(atEnd.dueTargets.isEmpty())
        assertTrue(atEnd.pendingTargets.isEmpty())
        assertEquals(listOf("t-win"), atEnd.expiredTargets.map { it.target.id })

        val nextDaySchedule = DailySchedulePlanner.computeTargetDueTime(day.plusDays(1), acc, t1, zoneId)
        assertEquals(nextDaySchedule.dueAt, atEnd.nextWakeAt)
        assertEquals(day.plusDays(1), ZonedDateTime.ofInstant(atEnd.nextWakeAt, zoneId).toLocalDate())

        // 账号未启用或非 HEALTHY 状态均不得排班或泄露次日闹钟
        val disabledEval = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T20:00:00"),
            account = account(enabled = false),
            targets = listOf(t1),
            todayJobs = emptyList(),
            zoneId = zoneId,
        )
        assertTrue(disabledEval.dueTargets.isEmpty())
        assertNull(disabledEval.nextWakeAt)

        for (nonHealthy in AccountStatus.entries.filter { it != AccountStatus.HEALTHY }) {
            val nonHealthyEval = DailySchedulePlanner.evaluateNow(
                now = instantAt("2026-11-21T20:00:00"),
                account = account(status = nonHealthy),
                targets = listOf(t1),
                todayJobs = emptyList(),
                zoneId = zoneId,
            )
            assertTrue("status=$nonHealthy must not dispatch", nonHealthyEval.dueTargets.isEmpty())
            assertNull("status=$nonHealthy must not schedule nextWakeAt", nonHealthyEval.nextWakeAt)
        }
    }

    @Test
    fun ignoresDeletedOrDisabledTargetsAndSucceededOrBlockedTodayJobs() {
        val day = LocalDate.of(2026, 11, 21)
        val acc = account(windowStart = "20:00", windowEnd = "22:00")
        val tDeleted = target(id = "t-del", enabled = true, sendTimeHhmm = "20:00", deletedAt = 5_000L)
        val tDisabled = target(id = "t-dis", enabled = false, sendTimeHhmm = "20:00")
        val tUnknown = target(id = "t-unk", enabled = true, sendTimeHhmm = "20:00")
        val tSucceeded = target(id = "t-ok", enabled = true, sendTimeHhmm = "20:00")
        val tActivePending = target(id = "t-pending", enabled = true, sendTimeHhmm = "21:00")

        val jobs = listOf(
            job(
                id = "j-unk",
                targetId = "t-unk",
                businessDate = day.toString(),
                slotId = SendGuard.manualSlotId(1700000000000L),
                status = JobStatus.UNKNOWN_REQUIRES_REVIEW,
            ),
            job(
                id = "j-ok",
                targetId = "t-ok",
                businessDate = day.toString(),
                slotId = SendGuard.DAILY_SLOT_ID,
                status = JobStatus.SUCCEEDED,
            ),
        )

        val eval = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T20:00:00"),
            account = acc,
            targets = listOf(tDeleted, tDisabled, tUnknown, tSucceeded, tActivePending),
            todayJobs = jobs,
            zoneId = zoneId,
        )
        assertTrue(eval.dueTargets.isEmpty())
        assertEquals(listOf("t-pending"), eval.pendingTargets.map { it.target.id })
        assertEquals(instantAt("2026-11-21T21:00:00"), eval.nextWakeAt)
    }

    @Test
    fun skipsOfficiallyLitTargetsWhenOptInIdsProvidedToPreventRewakeLoop() {
        val acc = account(windowStart = "20:00", windowEnd = "22:00")
        val tLit = target(id = "t-lit", enabled = true, sendTimeHhmm = "20:00")
        val tGray = target(id = "t-gray", enabled = true, sendTimeHhmm = "20:00")

        // 默认不传 skipOfficialLitTargetIds：两者均到期派发
        val defaultEval = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T20:00:00"),
            account = acc,
            targets = listOf(tLit, tGray),
            todayJobs = emptyList(),
            zoneId = zoneId,
        )
        assertEquals(setOf("t-lit", "t-gray"), defaultEval.dueTargets.map { it.target.id }.toSet())

        // 开启开关且 t-lit 已记录今日抖音已亮：仅 t-gray 派发，t-lit 不再触发重复唤醒
        val optInEval = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T20:00:00"),
            account = acc,
            targets = listOf(tLit, tGray),
            todayJobs = emptyList(),
            zoneId = zoneId,
            skipOfficialLitTargetIds = setOf("t-lit"),
        )
        assertEquals(listOf("t-gray"), optInEval.dueTargets.map { it.target.id })
        assertTrue(optInEval.pendingTargets.isEmpty())

        // 全部已亮时当日无 due 也无 pending，直接顺排到次日闹钟，绝不在当日循环唤醒
        val allLitEval = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T20:00:00"),
            account = acc,
            targets = listOf(tLit),
            todayJobs = emptyList(),
            zoneId = zoneId,
            skipOfficialLitTargetIds = setOf("t-lit"),
        )
        assertTrue(allLitEval.dueTargets.isEmpty())
        assertTrue(allLitEval.pendingTargets.isEmpty())
        assertEquals(instantAt("2026-11-22T20:00:00"), allLitEval.nextWakeAt)
    }

    @Test
    fun filtersTargetsWithoutValidBoundTemplateWhenValidTemplateIdsProvided() {
        val acc = account(windowStart = "20:00", windowEnd = "22:00")
        val boundTarget = target(id = "t-bound", enabled = true, sendTimeHhmm = "20:00").copy(templateId = "tpl-ok")
        val unboundTarget = target(id = "t-unbound", enabled = true, sendTimeHhmm = "20:00").copy(templateId = null)
        val disabledTplTarget = target(id = "t-disabled", enabled = true, sendTimeHhmm = "20:00").copy(templateId = "tpl-off")

        val eval = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T20:00:00"),
            account = acc,
            targets = listOf(boundTarget, unboundTarget, disabledTplTarget),
            todayJobs = emptyList(),
            zoneId = zoneId,
            validTemplateIds = setOf("tpl-ok"),
        )
        assertEquals(listOf("t-bound"), eval.dueTargets.map { it.target.id })
        assertTrue(eval.pendingTargets.isEmpty())

        // 全部未绑定有效模板时，当天与次日都不应触发无意义闹钟唤醒
        val noneBoundEval = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-11-21T20:00:00"),
            account = acc,
            targets = listOf(unboundTarget, disabledTplTarget),
            todayJobs = emptyList(),
            zoneId = zoneId,
            validTemplateIds = setOf("tpl-ok"),
        )
        assertTrue(noneBoundEval.dueTargets.isEmpty())
        assertTrue(noneBoundEval.pendingTargets.isEmpty())
        assertNull(noneBoundEval.nextWakeAt)
    }

    @Test
    fun sharesSingleAccountWindowTimeAcrossTargetsAndDispersesAcrossDaysAndAccounts() {
        val day = LocalDate.of(2026, 12, 7)
        val acc = account(windowStart = "08:00", windowEnd = "10:00", jitterMaxMinutes = 15)
        val t1 = target(id = "t-1").copy(createdAt = 1_000L)
        val t2 = target(id = "t-2").copy(createdAt = 2_000L)
        val t3 = target(id = "t-3").copy(createdAt = 3_000L)
        val t4 = target(id = "t-4").copy(createdAt = 4_000L)
        val tFixedLater = target(id = "t-fixed", sendTimeHhmm = "11:30").copy(createdAt = 5_000L)

        // 同账号未单独设固定时刻的好友在同一天必须共享完全一致的窗口触发时刻
        val schedules = listOf(t1, t2, t3, t4).map {
            DailySchedulePlanner.computeTargetDueTime(day, acc, it, zoneId)
        }
        val sharedBase = schedules.first().baseDueAt
        val sharedDue = schedules.first().dueAt
        val sharedCutoff = schedules.first().cutoffAt
        schedules.forEach { sched ->
            assertEquals(sharedBase, sched.baseDueAt)
            assertEquals(sharedDue, sched.dueAt)
            assertEquals(sharedCutoff, sched.cutoffAt)
        }

        // 到点前 1 秒：无人到期，且 nextWakeAt 指向该账号当日唯一窗口时刻
        val beforeDue = DailySchedulePlanner.evaluateNow(
            now = sharedDue.minusSeconds(1),
            account = acc,
            targets = listOf(t4, t2, t1, t3, tFixedLater),
            todayJobs = emptyList(),
            zoneId = zoneId,
        )
        assertTrue(beforeDue.dueTargets.isEmpty())
        assertEquals(5, beforeDue.pendingTargets.size)
        assertEquals(sharedDue, beforeDue.nextWakeAt)

        // 到点整：4 位窗口好友一次性全部到期（按 createdAt 稳定排序），独立固定时刻好友仍在 pending
        val atDue = DailySchedulePlanner.evaluateNow(
            now = sharedDue,
            account = acc,
            targets = listOf(t4, t2, t1, t3, tFixedLater),
            todayJobs = emptyList(),
            zoneId = zoneId,
        )
        assertEquals(listOf("t-1", "t-2", "t-3", "t-4"), atDue.dueTargets.map { it.target.id })
        assertEquals(listOf("t-fixed"), atDue.pendingTargets.map { it.target.id })
        assertEquals(instantAt(day, LocalTime.of(11, 30)), atDue.nextWakeAt)

        // 不同日期与不同账号之间保持分散，不会固化在同一秒
        val acrossDaysOffsets = (0L until 14L).map { offset ->
            val sampleDay = day.plusDays(offset)
            val start = instantAt(sampleDay, LocalTime.of(8, 0))
            Duration.between(start, DailySchedulePlanner.computeTargetDueTime(sampleDay, acc, t1, zoneId).dueAt).seconds
        }.toSet()
        assertTrue("expected daily dispersion, got=${acrossDaysOffsets.size}", acrossDaysOffsets.size >= 8)

        val acrossAccountOffsets = (1..8).map { idx ->
            val otherAcc = acc.copy(id = "acct-$idx")
            val start = instantAt(day, LocalTime.of(8, 0))
            Duration.between(start, DailySchedulePlanner.computeTargetDueTime(day, otherAcc, t1, zoneId).dueAt).seconds
        }.toSet()
        assertTrue("expected cross-account dispersion, got=${acrossAccountOffsets.size}", acrossAccountOffsets.size >= 5)
    }

    @Test
    fun isolatesPartialBatchSucceededReviewAndRetryUnderSharedAccountWindow() {
        val day = LocalDate.of(2026, 12, 7)
        // 选择较宽窗口确保退避时间（+6m / +12m）均在 cutoffAt 之前
        val acc = account(windowStart = "08:00", windowEnd = "12:00", jitterMaxMinutes = 15)
        val tOk = target(id = "t-ok")
        val tUnknown = target(id = "t-unk")
        val tRetry = target(id = "t-retry")
        val tNet = target(id = "t-net")

        val sharedDue = DailySchedulePlanner.computeTargetDueTime(day, acc, tOk, zoneId).dueAt
        val windowCutoff = instantAt(day, LocalTime.of(12, 0))
        // 若示例日期碰巧离窗口结束不足 15 分钟则平移一天，保证退避测试焦点稳定落在窗内
        val effectiveDay = if (sharedDue.plus(Duration.ofMinutes(15)).isBefore(windowCutoff)) day else day.plusDays(1)
        val effectiveDue = DailySchedulePlanner.computeTargetDueTime(effectiveDay, acc, tOk, zoneId).dueAt
        assertTrue(effectiveDue.plus(Duration.ofMinutes(15)).isBefore(instantAt(effectiveDay, LocalTime.of(12, 0))))

        val jobs = listOf(
            job(
                id = "j-ok",
                targetId = "t-ok",
                businessDate = effectiveDay.toString(),
                status = JobStatus.SUCCEEDED,
                attemptCount = 1,
                updatedAt = effectiveDue.plusSeconds(10).toEpochMilli(),
            ),
            job(
                id = "j-unk",
                targetId = "t-unk",
                businessDate = effectiveDay.toString(),
                status = JobStatus.UNKNOWN_REQUIRES_REVIEW,
                attemptCount = 1,
                updatedAt = effectiveDue.plusSeconds(20).toEpochMilli(),
            ),
            job(
                id = "j-retry",
                targetId = "t-retry",
                businessDate = effectiveDay.toString(),
                status = JobStatus.FAILED_RETRYABLE,
                attemptCount = 1,
                failureClass = FailureClass.OTHER,
                updatedAt = effectiveDue.plus(Duration.ofMinutes(1)).toEpochMilli(),
            ),
            job(
                id = "j-net",
                targetId = "t-net",
                businessDate = effectiveDay.toString(),
                status = JobStatus.FAILED_RETRYABLE,
                attemptCount = 1,
                failureClass = FailureClass.NETWORK,
                updatedAt = effectiveDue.plus(Duration.ofMinutes(2)).toEpochMilli(),
            ),
        )

        // 失败 3 分钟后：无人到期，下一次唤醒指向 t-retry 的 5 分钟退避点 (effectiveDue + 6m)
        val waiting = DailySchedulePlanner.evaluateNow(
            now = effectiveDue.plus(Duration.ofMinutes(3)),
            account = acc,
            targets = listOf(tOk, tUnknown, tRetry, tNet),
            todayJobs = jobs,
            zoneId = zoneId,
            networkDeferCountToday = 1,
        )
        assertTrue(waiting.dueTargets.isEmpty())
        assertEquals(listOf("t-retry", "t-net"), waiting.pendingTargets.map { it.target.id })
        assertEquals(effectiveDue.plus(Duration.ofMinutes(6)), waiting.nextWakeAt)

        // 到 effectiveDue + 6m：仅 t-retry 到期重试，t-net 留在 pending 等 effectiveDue + 12m；t-ok / t-unk 绝不重发
        val retryDue = DailySchedulePlanner.evaluateNow(
            now = effectiveDue.plus(Duration.ofMinutes(6)),
            account = acc,
            targets = listOf(tOk, tUnknown, tRetry, tNet),
            todayJobs = jobs,
            zoneId = zoneId,
            networkDeferCountToday = 1,
        )
        assertEquals(listOf("t-retry"), retryDue.dueTargets.map { it.target.id })
        assertEquals(listOf("t-net"), retryDue.pendingTargets.map { it.target.id })
        assertEquals(effectiveDue.plus(Duration.ofMinutes(12)), retryDue.nextWakeAt)

        // 校验 5 分钟合批精确边界：相差恰好 5m 合并、相差 5m+1s 不合并
        val exact5MinJobs = jobs.map { item ->
            if (item.id == "j-net") item.copy(updatedAt = effectiveDue.plus(Duration.ofMinutes(1)).toEpochMilli()) else item
        }
        val exact5MinEval = DailySchedulePlanner.evaluateNow(
            now = effectiveDue.plus(Duration.ofMinutes(6)),
            account = acc,
            targets = listOf(tOk, tUnknown, tRetry, tNet),
            todayJobs = exact5MinJobs,
            zoneId = zoneId,
            networkDeferCountToday = 1,
        )
        assertEquals(listOf("t-retry", "t-net"), exact5MinEval.dueTargets.map { it.target.id })

        val over5MinJobs = jobs.map { item ->
            if (item.id == "j-net") item.copy(updatedAt = effectiveDue.plus(Duration.ofMinutes(1)).plusSeconds(1).toEpochMilli()) else item
        }
        val over5MinEval = DailySchedulePlanner.evaluateNow(
            now = effectiveDue.plus(Duration.ofMinutes(6)),
            account = acc,
            targets = listOf(tOk, tUnknown, tRetry, tNet),
            todayJobs = over5MinJobs,
            zoneId = zoneId,
            networkDeferCountToday = 1,
        )
        assertEquals(listOf("t-retry"), over5MinEval.dueTargets.map { it.target.id })
        assertEquals(listOf("t-net"), over5MinEval.pendingTargets.map { it.target.id })
    }

    @Test
    fun neverCoalescesWindowTargetsBeforeWindowStartWhenEarlierFixedTargetIsDue() {
        // 2026-12-02 default 账号在 08:00-08:15 窗口内的取点落在 08:01 附近，距 07:57 不足 5 分钟
        val day = LocalDate.of(2026, 12, 2)
        val acc = account(windowStart = "08:00", windowEnd = "08:15", jitterMaxMinutes = 15)
        val tEarlyFixed = target(id = "t-fixed-early", sendTimeHhmm = "07:57")
        val tWin1 = target(id = "t-win-1")
        val tWin2 = target(id = "t-win-2")
        val targets = listOf(tEarlyFixed, tWin1, tWin2)

        val winSchedule = DailySchedulePlanner.computeTargetDueTime(day, acc, tWin1, zoneId, windowBatchTargetCount = 2)
        assertEquals(instantAt(day, LocalTime.of(8, 0)), winSchedule.windowStartAt)
        assertFalse(winSchedule.dueAt.isAfter(instantAt(day, LocalTime.of(8, 2))))

        // 07:57 固定好友到期时，虽然窗口好友距 now 不足 5 分钟，但尚未进入 08:00 窗口，绝不得提前合批发出
        val atFixedDue = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-12-02T07:57:00"),
            account = acc,
            targets = targets,
            todayJobs = emptyList(),
            zoneId = zoneId,
        )
        assertEquals(listOf("t-fixed-early"), atFixedDue.dueTargets.map { it.target.id })
        assertEquals(listOf("t-win-1", "t-win-2"), atFixedDue.pendingTargets.map { it.target.id })
        assertEquals(winSchedule.dueAt, atFixedDue.nextWakeAt)

        // 进入窗口起点 08:00 后，若同窗有固定好友 08:00 到期，则窗口内 5 分钟邻近目标仍可正常合批
        val tInWindowFixed = target(id = "t-fixed-in-win", sendTimeHhmm = "08:00")
        val atWindowStart = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-12-02T08:00:00"),
            account = acc,
            targets = listOf(tInWindowFixed, tWin1, tWin2),
            todayJobs = emptyList(),
            zoneId = zoneId,
        )
        assertEquals(setOf("t-fixed-in-win", "t-win-1", "t-win-2"), atWindowStart.dueTargets.map { it.target.id }.toSet())
    }

    @Test
    fun reservesDynamicSafetyMarginForMultiTargetHighCooldownBatches() {
        val day = LocalDate.of(2026, 12, 17)
        val highCooldownAcc = account(windowStart = "21:45", windowEnd = "22:00", jitterMaxMinutes = 15)
            .copy(cooldownMinSec = 60, cooldownMaxSec = 60)
        val fourTargets = (1..4).map { target(id = "t-$it") }

        // 4 位好友 + 60s 冷却估算耗时 = 30 + 4*10 + 3*60 = 250s (4m10s)，必须留足余量不撞 22:00 cutoff
        val expectedMarginSec = DailySchedulePlanner.computeWindowSafetyMarginSeconds(highCooldownAcc, 4)
        assertEquals(250L, expectedMarginSec)

        val windowEnd = instantAt(day, LocalTime.of(22, 0))
        val eval = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-12-17T21:00:00"),
            account = highCooldownAcc,
            targets = fourTargets,
            todayJobs = emptyList(),
            zoneId = zoneId,
        )
        val plannedDue = eval.nextWakeAt!!
        assertFalse(
            "4 targets with 60s cooldown must start <= windowEnd - 250s, got=$plannedDue",
            plannedDue.isAfter(windowEnd.minusSeconds(expectedMarginSec)),
        )
        // 即使第 1 位已发送成功，只要启用窗口目标总数未变，当日共享窗口时刻保持稳定不漂移
        val afterOneDone = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-12-17T21:00:00"),
            account = highCooldownAcc,
            targets = fourTargets,
            todayJobs = listOf(job(targetId = "t-1", businessDate = day.toString(), status = JobStatus.SUCCEEDED)),
            zoneId = zoneId,
        )
        assertEquals(plannedDue, afterOneDone.nextWakeAt)
    }

    @Test
    fun verifiesLiveScheduledBoundaryAgainstInFlightConfigShorteningAndRescheduling() {
        val day = LocalDate.of(2026, 12, 7)
        val acc = account(status = AccountStatus.RUNNING, windowStart = "21:45", windowEnd = "22:00")
        val t1 = target(id = "t-1")
        val t2 = target(id = "t-2")
        val targets = listOf(t1, t2)
        val origSchedule = DailySchedulePlanner.computeTargetDueTime(day, acc, t1, zoneId, windowBatchTargetCount = 2)
        val original = ScheduledTarget(
            target = t1,
            schedule = origSchedule,
            effectiveDueAt = origSchedule.dueAt,
            cutoffAt = origSchedule.cutoffAt,
        )
        val nowInWindow = maxOf(origSchedule.dueAt.plusSeconds(30), instantAt("2026-12-07T21:52:00"))

        // 1) 配置未变且在窗口内：放行
        val ok = DailySchedulePlanner.verifyLiveScheduledBoundary(
            now = nowInWindow,
            expectedBusinessDate = day,
            original = original,
            liveAccount = acc,
            liveEnabledTargets = targets,
        )
        assertTrue(ok.allowed)
        assertEquals(origSchedule.cutoffAt, ok.effectiveCutoffAt)

        // 2) 定位期间用户将窗口结束从 22:00 缩短为 21:51（现已 21:52+）：必须拦截
        val shortened = DailySchedulePlanner.verifyLiveScheduledBoundary(
            now = nowInWindow,
            expectedBusinessDate = day,
            original = original,
            liveAccount = acc.copy(sendWindowEnd = "21:51"),
            liveEnabledTargets = targets,
        )
        assertFalse(shortened.allowed)
        assertEquals(LiveScheduledBoundaryFailure.WINDOW_EXPIRED, shortened.failure)

        // 3) 定位期间用户将窗口推迟到 21:55 开始（现为 21:52）：必须拦截
        val pushedStart = DailySchedulePlanner.verifyLiveScheduledBoundary(
            now = instantAt("2026-12-07T21:52:00"),
            expectedBusinessDate = day,
            original = original.copy(
                schedule = origSchedule.copy(dueAt = instantAt("2026-12-07T21:48:00")),
                effectiveDueAt = instantAt("2026-12-07T21:48:00"),
            ),
            liveAccount = acc.copy(sendWindowStart = "21:55"),
            liveEnabledTargets = targets,
        )
        assertFalse(pushedStart.allowed)
        assertEquals(LiveScheduledBoundaryFailure.WINDOW_NOT_STARTED, pushedStart.failure)

        // 4) 定位期间用户改为 23:00 固定时刻：必须拦截
        val switchedToFutureFixed = DailySchedulePlanner.verifyLiveScheduledBoundary(
            now = nowInWindow,
            expectedBusinessDate = day,
            original = original,
            liveAccount = acc.copy(sendTimeHhmm = "23:00"),
            liveEnabledTargets = targets,
        )
        assertFalse(switchedToFutureFixed.allowed)
        assertEquals(LiveScheduledBoundaryFailure.RESCHEDULED_FUTURE, switchedToFutureFixed.failure)

        // 5) 定位期间好友被禁用或账号关闭：必须拦截
        val disabledTarget = DailySchedulePlanner.verifyLiveScheduledBoundary(
            now = nowInWindow,
            expectedBusinessDate = day,
            original = original,
            liveAccount = acc,
            liveEnabledTargets = listOf(t1.copy(enabled = false), t2),
        )
        assertFalse(disabledTarget.allowed)
        assertEquals(LiveScheduledBoundaryFailure.CONFIG_DISABLED, disabledTarget.failure)

        // 6) 跨午夜：必须拦截
        val crossedMidnight = DailySchedulePlanner.verifyLiveScheduledBoundary(
            now = instantAt("2026-12-08T00:00:00"),
            expectedBusinessDate = day,
            original = original,
            liveAccount = acc,
            liveEnabledTargets = targets,
        )
        assertFalse(crossedMidnight.allowed)
        assertEquals(LiveScheduledBoundaryFailure.CROSSED_MIDNIGHT, crossedMidnight.failure)
    }

    @Test
    fun clampsRetryAndNetworkBackoffToPostponedWindowStart() {
        val day = LocalDate.of(2026, 12, 7)
        // 20:05 失败后，用户把当天发送窗口推迟为 21:00-21:02
        val postponedAcc = account(windowStart = "21:00", windowEnd = "21:02", jitterMaxMinutes = 15)
        val tRetry = target(id = "t-retry")
        val tNet = target(id = "t-net")
        val jobs = listOf(
            job(
                id = "j-retry",
                targetId = "t-retry",
                businessDate = day.toString(),
                status = JobStatus.FAILED_RETRYABLE,
                attemptCount = 1,
                failureClass = FailureClass.OTHER,
                updatedAt = instantAt("2026-12-07T20:05:00").toEpochMilli(),
            ),
            job(
                id = "j-net",
                targetId = "t-net",
                businessDate = day.toString(),
                status = JobStatus.FAILED_RETRYABLE,
                attemptCount = 1,
                failureClass = FailureClass.NETWORK,
                updatedAt = instantAt("2026-12-07T20:05:00").toEpochMilli(),
            ),
        )

        // 20:10 与 20:15 虽已超过原退避点，但尚未进入新窗口 21:00：绝不误判到期，主闹钟必须指向当日 21:00 而非次日
        for (checkTime in listOf("2026-12-07T20:10:00", "2026-12-07T20:15:00")) {
            val eval = DailySchedulePlanner.evaluateNow(
                now = instantAt(checkTime),
                account = postponedAcc,
                targets = listOf(tRetry, tNet),
                todayJobs = jobs,
                zoneId = zoneId,
                networkDeferCountToday = 1,
            )
            assertTrue("must not be due before postponed window start at $checkTime", eval.dueTargets.isEmpty())
            assertEquals(setOf("t-retry", "t-net"), eval.pendingTargets.map { it.target.id }.toSet())
            assertEquals(instantAt("2026-12-07T21:00:00"), eval.nextWakeAt)
        }

        // 21:00 窗口开启：两条退避任务准时到期
        val atPostponedStart = DailySchedulePlanner.evaluateNow(
            now = instantAt("2026-12-07T21:00:00"),
            account = postponedAcc,
            targets = listOf(tRetry, tNet),
            todayJobs = jobs,
            zoneId = zoneId,
            networkDeferCountToday = 1,
        )
        assertEquals(setOf("t-retry", "t-net"), atPostponedStart.dueTargets.map { it.target.id }.toSet())
    }
}
