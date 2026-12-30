package io.github.oinzc.flamecontractor.ui.today

import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.data.db.JobStatus
import io.github.oinzc.flamecontractor.data.db.SendJobEntity
import io.github.oinzc.flamecontractor.domain.SendGuard
import io.github.oinzc.flamecontractor.execution.ExecutionLiveState
import io.github.oinzc.flamecontractor.ui.components.FlameFormFactor
import java.time.Instant
import java.time.ZonedDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SimpleTodayActionStateTest {

    @Test
    fun onlyOfficialCompletionCanClaimAllTargetsAreLit() {
        val completed = SimpleActionState.AllCompletedToday(8, 8, true)
        assertEquals("本机已确认", completed.statusLabel(0))
        assertEquals("今日已完成", completed.statusLabel(3))
        assertEquals("抖音已点亮", completed.statusLabel(8))
        assertEquals("已处理", completed.copy(allSucceeded = false).statusLabel(0))
    }

    @Test
    fun `resolves Executing state when execution is running or account status is RUNNING`() {
        val runningState = baseHealthyState().copy(
            executionState = ExecutionLiveState(
                running = true,
                currentTask = "正在给小红续火",
                progressCurrent = 2,
                progressTotal = 5,
            ),
        )
        val result = resolveSimpleActionState(runningState)
        assertEquals(
            SimpleActionState.Executing(
                progressCurrent = 2,
                progressTotal = 5,
                progressText = "2 / 5",
            ),
            result,
        )

        val accountRunningFallback = baseHealthyState().copy(
            account = baseAccount(status = AccountStatus.RUNNING),
            executionState = ExecutionLiveState(running = false, currentTask = "准备打开会话"),
        )
        assertEquals(
            SimpleActionState.Executing(
                progressCurrent = 0,
                progressTotal = 0,
                progressText = "准备打开会话",
            ),
            resolveSimpleActionState(accountRunningFallback),
        )

        val inflightBlockingState = baseHealthyState().copy(
            hasBlockingTodayJob = true,
            unknownReviewJobs = emptyList(),
        )
        val inflightResult = resolveSimpleActionState(inflightBlockingState)
        assertTrue(inflightResult is SimpleActionState.Executing)
    }

    @Test
    fun `resolves NeedsUnknownReview before any send or guided action to preserve safety invariant`() {
        val unknownJob = UnknownJobReviewItem(
            job = SendJobEntity(
                id = "job_unknown_1",
                accountId = "default",
                targetId = "t1",
                businessDate = "2026-04-12",
                messageSlotId = SendGuard.DAILY_SLOT_ID,
                templateId = "tpl_1",
                status = JobStatus.UNKNOWN_REQUIRES_REVIEW,
                attemptCount = 1,
                failureClass = null,
                summaryDetail = "未观测到明确回执",
                confirmedAt = null,
                createdAt = 1000L,
                updatedAt = 2000L,
            ),
            targetName = "测试好友",
            templateLabel = "续火花（表情）",
            isDailySlot = true,
        )
        val state = baseHealthyState().copy(
            unknownReviewJobs = listOf(unknownJob),
            pendingTargetCount = 3,
            enabledTargetCount = 5,
            boundEnabledTargetCount = 5,
        )

        val result = resolveSimpleActionState(state)
        assertEquals(
            SimpleActionState.NeedsUnknownReview(
                unknownCount = 1,
                firstJobId = "job_unknown_1",
            ),
            result,
        )
    }

    @Test
    fun `resolves Guided actions for login, verification, cooldown, dom broken, paused, and missing targets`() {
        assertEquals(
            SimpleGuidedAction.LOGIN,
            (resolveSimpleActionState(TodayUiState(isLoading = false, account = null)) as SimpleActionState.Guided).action,
        )
        assertEquals(
            SimpleGuidedAction.LOGIN,
            (resolveSimpleActionState(baseHealthyState(AccountStatus.PENDING_LOGIN)) as SimpleActionState.Guided).action,
        )
        assertEquals(
            SimpleGuidedAction.LOGIN,
            (resolveSimpleActionState(baseHealthyState(AccountStatus.AUTH_EXPIRED)) as SimpleActionState.Guided).action,
        )
        assertEquals(
            SimpleGuidedAction.LOGIN,
            (resolveSimpleActionState(baseHealthyState(AccountStatus.VERIFICATION_REQUIRED)) as SimpleActionState.Guided).action,
        )
        assertEquals(
            SimpleGuidedAction.RECOVER_COOLDOWN,
            (resolveSimpleActionState(baseHealthyState(AccountStatus.COOLDOWN)) as SimpleActionState.Guided).action,
        )
        assertEquals(
            SimpleGuidedAction.OPEN_DIAGNOSTICS,
            (resolveSimpleActionState(baseHealthyState(AccountStatus.DOM_BROKEN)) as SimpleActionState.Guided).action,
        )
        assertEquals(
            SimpleGuidedAction.OPEN_SCHEDULE,
            (resolveSimpleActionState(baseHealthyState(AccountStatus.PAUSED)) as SimpleActionState.Guided).action,
        )
        assertEquals(
            SimpleGuidedAction.OPEN_SCHEDULE,
            (
                resolveSimpleActionState(
                    baseHealthyState().copy(account = baseAccount(enabled = false)),
                ) as SimpleActionState.Guided
                ).action,
        )
        assertEquals(
            SimpleGuidedAction.SELECT_TARGETS,
            (
                resolveSimpleActionState(
                    baseHealthyState().copy(
                        enabledTargetCount = 0,
                        boundEnabledTargetCount = 0,
                        pendingTargetCount = 0,
                    ),
                ) as SimpleActionState.Guided
                ).action,
        )
        assertEquals(
            SimpleGuidedAction.SELECT_TARGETS,
            (
                resolveSimpleActionState(
                    baseHealthyState().copy(
                        enabledTargetCount = 3,
                        boundEnabledTargetCount = 0,
                        pendingTargetCount = 3,
                    ),
                ) as SimpleActionState.Guided
                ).action,
        )
    }

    @Test
    fun `resolves ReadyToSend when healthy account has pending targets today`() {
        val state = baseHealthyState().copy(
            enabledTargetCount = 6,
            boundEnabledTargetCount = 6,
            succeededTodayCount = 2,
            pendingTargetCount = 4,
        )
        assertEquals(
            SimpleActionState.ReadyToSend(
                succeededCount = 2,
                totalCount = 6,
                pendingCount = 4,
            ),
            resolveSimpleActionState(state),
        )
    }

    @Test
    fun `resolves AllCompletedToday when no pending targets remain today`() {
        val allLitState = baseHealthyState().copy(
            enabledTargetCount = 4,
            boundEnabledTargetCount = 4,
            localSucceededTodayCount = 2,
            officialLitOnlyTodayCount = 2,
            succeededTodayCount = 4,
            pendingTargetCount = 0,
        )
        val allLitResult = resolveSimpleActionState(allLitState) as SimpleActionState.AllCompletedToday
        assertEquals(4, allLitResult.succeededCount)
        assertEquals(4, allLitResult.totalCount)
        assertTrue(allLitResult.allSucceeded)

        val someCancelledState = baseHealthyState().copy(
            enabledTargetCount = 4,
            boundEnabledTargetCount = 4,
            succeededTodayCount = 3,
            pendingTargetCount = 0,
        )
        val cancelledResult = resolveSimpleActionState(someCancelledState) as SimpleActionState.AllCompletedToday
        assertEquals(3, cancelledResult.succeededCount)
        assertEquals(4, cancelledResult.totalCount)
        assertFalse(cancelledResult.allSucceeded)
    }

    @Test
    fun `formatSimpleScheduleLine renders clear schedule text for evening, daytime, tomorrow, and paused`() {
        val zone = ZoneId.of("Asia/Shanghai")
        val now: Instant = ZonedDateTime.of(2026, 4, 12, 10, 0, 0, 0, zone).toInstant()
        val tonightMs = ZonedDateTime.of(2026, 4, 12, 20, 32, 0, 0, zone).toInstant().toEpochMilli()
        val todayNoonMs = ZonedDateTime.of(2026, 4, 12, 14, 15, 0, 0, zone).toInstant().toEpochMilli()
        val tomorrowMorningMs = ZonedDateTime.of(2026, 4, 13, 8, 5, 0, 0, zone).toInstant().toEpochMilli()

        assertEquals(
            "今晚 20:32 自动续火 · 已开启",
            formatSimpleScheduleLine(baseHealthyState().copy(nextAutoTriggerAtEpochMs = tonightMs), now),
        )
        assertEquals(
            "今日 14:15 自动续火 · 已开启",
            formatSimpleScheduleLine(baseHealthyState().copy(nextAutoTriggerAtEpochMs = todayNoonMs), now),
        )
        assertEquals(
            "明日 08:05 自动续火 · 已开启",
            formatSimpleScheduleLine(baseHealthyState().copy(nextAutoTriggerAtEpochMs = tomorrowMorningMs), now),
        )
        assertEquals(
            "自动续火已暂停 · 点此开启",
            formatSimpleScheduleLine(baseHealthyState().copy(account = baseAccount(enabled = false)), now),
        )
        assertEquals(
            "自动续火已暂停 · 请先登录抖音",
            formatSimpleScheduleLine(baseHealthyState(AccountStatus.AUTH_EXPIRED), now),
        )
    }

    @Test
    fun `buildSimpleProgressDots maps ember, healthy, danger, pending and overflow cleanly`() {
        val empty = buildSimpleProgressDots(totalCount = 0, succeededCount = 0, unknownCount = 0, allCompleted = false)
        assertTrue(empty.dots.isEmpty())
        assertEquals(0, empty.overflowCount)

        val inProgress = buildSimpleProgressDots(totalCount = 5, succeededCount = 3, unknownCount = 0, allCompleted = false)
        assertEquals(
            listOf(
                SimpleProgressDotKind.DONE_EMBER,
                SimpleProgressDotKind.DONE_EMBER,
                SimpleProgressDotKind.DONE_EMBER,
                SimpleProgressDotKind.PENDING,
                SimpleProgressDotKind.PENDING,
            ),
            inProgress.dots,
        )
        assertEquals(0, inProgress.overflowCount)

        val doneAll = buildSimpleProgressDots(totalCount = 3, succeededCount = 3, unknownCount = 0, allCompleted = true)
        assertEquals(
            listOf(
                SimpleProgressDotKind.DONE_HEALTHY,
                SimpleProgressDotKind.DONE_HEALTHY,
                SimpleProgressDotKind.DONE_HEALTHY,
            ),
            doneAll.dots,
        )

        val withUnknown = buildSimpleProgressDots(totalCount = 4, succeededCount = 2, unknownCount = 1, allCompleted = false)
        assertEquals(
            listOf(
                SimpleProgressDotKind.DONE_EMBER,
                SimpleProgressDotKind.DONE_EMBER,
                SimpleProgressDotKind.PENDING,
                SimpleProgressDotKind.UNKNOWN_DANGER,
            ),
            withUnknown.dots,
        )

        val overflowed = buildSimpleProgressDots(totalCount = 30, succeededCount = 10, unknownCount = 0, allCompleted = false)
        assertEquals(SIMPLE_MAX_VISIBLE_DOTS, overflowed.dots.size)
        assertEquals(30 - SIMPLE_MAX_VISIBLE_DOTS, overflowed.overflowCount)
        assertTrue(overflowed.dots.any { it == SimpleProgressDotKind.DONE_EMBER })
        assertTrue(overflowed.dots.any { it == SimpleProgressDotKind.PENDING })
    }

    @Test
    fun `layoutSimpleProgressDotRows balances multi-row counts without orphan dots`() {
        fun dotsOf(n: Int) = List(n) { SimpleProgressDotKind.DONE_HEALTHY }

        assertTrue(layoutSimpleProgressDotRows(emptyList()).isEmpty())
        assertEquals(listOf(1), layoutSimpleProgressDotRows(dotsOf(1)).map { it.size })
        assertEquals(listOf(12), layoutSimpleProgressDotRows(dotsOf(12)).map { it.size })
        assertEquals(listOf(7, 6), layoutSimpleProgressDotRows(dotsOf(13)).map { it.size })
        assertEquals(listOf(8, 7), layoutSimpleProgressDotRows(dotsOf(15)).map { it.size })
        assertEquals(listOf(8, 8), layoutSimpleProgressDotRows(dotsOf(16)).map { it.size })
        assertEquals(listOf(9, 9), layoutSimpleProgressDotRows(dotsOf(18)).map { it.size })
        assertEquals(listOf(12, 12), layoutSimpleProgressDotRows(dotsOf(24)).map { it.size })

        // 1..24 任意数量都不得出现前后行相差超过 1 个点的孤行
        for (n in 1..SIMPLE_MAX_VISIBLE_DOTS) {
            val rows = layoutSimpleProgressDotRows(dotsOf(n))
            assertEquals(n, rows.sumOf { it.size })
            assertTrue(rows.all { it.size <= SIMPLE_MAX_SINGLE_ROW_DOTS })
            assertTrue((rows.maxOf { it.size } - rows.minOf { it.size }) <= 1)
        }
    }

    @Test
    fun `resolveSimplePrimaryCtaLabel matches every state clearly without jargon`() {
        val readyState = baseHealthyState().copy(enabledTargetCount = 15, boundEnabledTargetCount = 15, succeededTodayCount = 12, pendingTargetCount = 3)
        assertEquals(
            "滑动续火 · 还差 3 位",
            resolveSimplePrimaryCtaLabel(resolveSimpleActionState(readyState), readyState),
        )

        val doneState = baseHealthyState().copy(enabledTargetCount = 15, boundEnabledTargetCount = 15, succeededTodayCount = 15, pendingTargetCount = 0)
        assertEquals(
            "今日已续完 · 滑动重发",
            resolveSimplePrimaryCtaLabel(resolveSimpleActionState(doneState), doneState),
        )

        val processedState = doneState.copy(succeededTodayCount = 14)
        assertEquals(
            "今日已处理 · 滑动重发",
            resolveSimplePrimaryCtaLabel(resolveSimpleActionState(processedState), processedState),
        )

        val expiredState = baseHealthyState(AccountStatus.AUTH_EXPIRED)
        assertEquals(
            "重新登录抖音",
            resolveSimplePrimaryCtaLabel(resolveSimpleActionState(expiredState), expiredState),
        )

        val emptyTargets = baseHealthyState().copy(enabledTargetCount = 0, boundEnabledTargetCount = 0, pendingTargetCount = 0)
        assertEquals(
            "去扫描并挑选好友",
            resolveSimplePrimaryCtaLabel(resolveSimpleActionState(emptyTargets), emptyTargets),
        )
    }

    @Test
    fun `resolveSimpleLayoutMetrics adapts columns, scale, and button bounds across form factors`() {
        val phonePortrait = resolveSimpleLayoutMetrics(FlameFormFactor.COMPACT_PORTRAIT, fontScale = 1f)
        assertFalse(phonePortrait.isTwoColumn)
        assertEquals(460, phonePortrait.containerMaxWidthDp)
        assertEquals(68, phonePortrait.heroNumberSp)
        assertEquals(64, phonePortrait.primaryButtonMinHeightDp)
        assertEquals(null, phonePortrait.primaryButtonMaxWidthDp)

        val tabletPortrait = resolveSimpleLayoutMetrics(FlameFormFactor.TABLET_PORTRAIT, fontScale = 1f)
        assertFalse(tabletPortrait.isTwoColumn)
        assertEquals(560, tabletPortrait.containerMaxWidthDp)
        assertEquals(84, tabletPortrait.heroNumberSp)
        assertEquals(11, tabletPortrait.singleRowDotSizeDp)
        assertEquals(400, tabletPortrait.primaryButtonMaxWidthDp)
        assertEquals(72, tabletPortrait.primaryButtonMinHeightDp)

        val tabletLandscape = resolveSimpleLayoutMetrics(FlameFormFactor.TABLET_LANDSCAPE, fontScale = 1f)
        assertTrue(tabletLandscape.isTwoColumn)
        assertEquals(960, tabletLandscape.containerMaxWidthDp)
        assertEquals(92, tabletLandscape.heroNumberSp)
        assertEquals(12, tabletLandscape.singleRowDotSizeDp)
        assertEquals(56, tabletLandscape.primaryButtonMinHeightDp)

        val phoneLandscape = resolveSimpleLayoutMetrics(FlameFormFactor.COMPACT_HEIGHT_LANDSCAPE, fontScale = 1f)
        assertTrue(phoneLandscape.isTwoColumn)
        assertEquals(780, phoneLandscape.containerMaxWidthDp)
        assertEquals(56, phoneLandscape.heroNumberSp)
        assertEquals(48, phoneLandscape.primaryButtonMinHeightDp)

        val largeFontLandscape = resolveSimpleLayoutMetrics(FlameFormFactor.TABLET_LANDSCAPE, fontScale = 1.4f)
        assertEquals(70, largeFontLandscape.heroNumberSp)
        assertEquals(28, largeFontLandscape.heroDenomSp)
    }

    @Test
    fun `resolves Submitting and Queued states with honest queue reason and cancel label`() {
        val submittingState = baseHealthyState().copy(
            accountExecution = io.github.oinzc.flamecontractor.execution.AccountExecutionSnapshot(
                accountId = "default",
                submitting = io.github.oinzc.flamecontractor.execution.QueuedTaskInfo(
                    requestId = "req-sub",
                    accountId = "default",
                    kind = io.github.oinzc.flamecontractor.execution.ExecutionCommandKind.MANUAL_RESUME_BATCH,
                    phase = io.github.oinzc.flamecontractor.execution.ExecutionRequestPhase.SUBMITTING,
                ),
            ),
        )
        val subAction = resolveSimpleActionState(submittingState)
        assertTrue(subAction is SimpleActionState.Submitting)
        assertEquals("正在提交…", resolveSimplePrimaryCtaLabel(subAction, submittingState))

        val queuedState = baseHealthyState().copy(
            accountExecution = io.github.oinzc.flamecontractor.execution.AccountExecutionSnapshot(
                accountId = "default",
                queued = listOf(
                    io.github.oinzc.flamecontractor.execution.QueuedTaskInfo(
                        requestId = "req-q1",
                        accountId = "default",
                        kind = io.github.oinzc.flamecontractor.execution.ExecutionCommandKind.MANUAL_RESUME_BATCH,
                        queueReason = io.github.oinzc.flamecontractor.execution.QueueReason.LOW_MEMORY,
                        aheadCount = 1,
                    ),
                ),
            ),
        )
        val qAction = resolveSimpleActionState(queuedState) as SimpleActionState.Queued
        assertEquals("req-q1", qAction.requestId)
        assertEquals(io.github.oinzc.flamecontractor.execution.QueueReason.LOW_MEMORY.userMessage, qAction.reasonText)
        assertEquals(1, qAction.aheadCount)
        assertEquals("取消排队", resolveSimplePrimaryCtaLabel(qAction, queuedState))
    }

    @Test
    fun `historical unknown review does not block today ReadyToSend while today unknown still blocks`() {
        val yesterdayUnknown = UnknownJobReviewItem(
            job = SendJobEntity(
                id = "job_hist_unknown",
                accountId = "default",
                targetId = "t1",
                businessDate = "2026-04-11",
                messageSlotId = SendGuard.DAILY_SLOT_ID,
                templateId = "tpl_1",
                status = JobStatus.UNKNOWN_REQUIRES_REVIEW,
                attemptCount = 1,
                failureClass = null,
                summaryDetail = "昨日结果未明",
                confirmedAt = null,
                createdAt = 1000L,
                updatedAt = 2000L,
            ),
            targetName = "旧日好友",
            templateLabel = "续火花",
            isDailySlot = true,
        )
        val stateWithHistoricalOnly = baseHealthyState().copy(
            unknownReviewJobs = listOf(yesterdayUnknown),
            pendingTargetCount = 2,
            succeededTodayCount = 1,
            enabledTargetCount = 3,
            boundEnabledTargetCount = 3,
        )
        val action = resolveSimpleActionState(stateWithHistoricalOnly)
        assertTrue(action is SimpleActionState.ReadyToSend)
        assertEquals(1, stateWithHistoricalOnly.historicalUnknownReviewJobs.size)
        assertTrue(stateWithHistoricalOnly.todayUnknownReviewJobs.isEmpty())
    }

    @Test
    fun `buildSimpleProgressDots splits local succeeded and official lit only dots`() {
        val model = buildSimpleProgressDots(
            totalCount = 6,
            succeededCount = 4,
            unknownCount = 1,
            allCompleted = false,
            officialLitOnlyCount = 1,
        )
        assertEquals(
            listOf(
                SimpleProgressDotKind.DONE_EMBER,
                SimpleProgressDotKind.DONE_EMBER,
                SimpleProgressDotKind.DONE_EMBER,
                SimpleProgressDotKind.DONE_OFFICIAL,
                SimpleProgressDotKind.PENDING,
                SimpleProgressDotKind.UNKNOWN_DANGER,
            ),
            model.dots,
        )
        assertEquals(0, model.overflowCount)
    }

    @Test
    fun `buildSimpleProgressDots preserves local succeeded dot when official lit overlaps with unknown`() {
        // 2 enabled targets: A = local succeeded, B = official lit + unknown after force resend
        val overlappedDirect = buildSimpleProgressDots(
            totalCount = 2,
            succeededCount = 2,
            unknownCount = 1,
            allCompleted = false,
            officialLitOnlyCount = 1,
        )
        assertEquals(
            listOf(
                SimpleProgressDotKind.DONE_EMBER,
                SimpleProgressDotKind.UNKNOWN_DANGER,
            ),
            overlappedDirect.dots,
        )

        // When ViewModel deduplicates target A = local+unknown, target B = official-lit-only
        val disjointOfficial = buildSimpleProgressDots(
            totalCount = 2,
            succeededCount = 1,
            unknownCount = 1,
            allCompleted = false,
            officialLitOnlyCount = 1,
        )
        assertEquals(
            listOf(
                SimpleProgressDotKind.DONE_OFFICIAL,
                SimpleProgressDotKind.UNKNOWN_DANGER,
            ),
            disjointOfficial.dots,
        )
    }

    @Test
    fun `resolveSimpleUnreadFeedbackIndicator shows settings dot in compact portrait and clears on read`() {
        val compactZero = resolveSimpleUnreadFeedbackIndicator(0, FlameFormFactor.COMPACT_PORTRAIT)
        assertFalse(compactZero.showSettingsUnreadDot)
        assertFalse(compactZero.showInlineReminder)
        assertEquals("设置", compactZero.settingsContentDescription)
        assertEquals(null, compactZero.reminderLabel)

        val compactNegative = resolveSimpleUnreadFeedbackIndicator(-3, FlameFormFactor.COMPACT_PORTRAIT)
        assertEquals(0, compactNegative.unreadCount)
        assertFalse(compactNegative.showSettingsUnreadDot)
        assertFalse(compactNegative.showInlineReminder)

        val compactUnread = resolveSimpleUnreadFeedbackIndicator(2, FlameFormFactor.COMPACT_PORTRAIT)
        assertEquals(2, compactUnread.unreadCount)
        assertTrue(compactUnread.showSettingsUnreadDot)
        assertTrue(compactUnread.showInlineReminder)
        assertEquals("设置，有 2 条反馈新回复", compactUnread.settingsContentDescription)
        assertEquals("反馈有 2 条新回复 · 查看", compactUnread.reminderLabel)

        val compactOverflow = resolveSimpleUnreadFeedbackIndicator(120, FlameFormFactor.COMPACT_PORTRAIT)
        assertEquals("反馈有 99+ 条新回复 · 查看", compactOverflow.reminderLabel)

        // 横屏与平板顶栏已展示独立反馈按钮，设置按钮不重复挂红点，但页内提醒保持一致
        for (factor in listOf(
            FlameFormFactor.TABLET_PORTRAIT,
            FlameFormFactor.TABLET_LANDSCAPE,
            FlameFormFactor.COMPACT_HEIGHT_LANDSCAPE,
        )) {
            val wideUnread = resolveSimpleUnreadFeedbackIndicator(1, factor)
            assertFalse(wideUnread.showSettingsUnreadDot)
            assertTrue(wideUnread.showInlineReminder)
            assertEquals("设置", wideUnread.settingsContentDescription)
            assertEquals("反馈有 1 条新回复 · 查看", wideUnread.reminderLabel)
        }
    }

    private fun baseAccount(
        status: AccountStatus = AccountStatus.HEALTHY,
        enabled: Boolean = true,
    ): AccountEntity = AccountEntity(
        id = "default",
        displayName = "主力号",
        status = status,
        enabled = enabled,
        timezone = "Asia/Shanghai",
        sendWindowStart = "08:00",
        sendWindowEnd = "22:00",
        updatedAt = 1000L,
    )

    private fun baseHealthyState(status: AccountStatus = AccountStatus.HEALTHY): TodayUiState =
        TodayUiState(
            isLoading = false,
            businessDate = "2026-04-12",
            account = baseAccount(status = status),
            enabledTargetCount = 3,
            boundEnabledTargetCount = 3,
            pendingTargetCount = 2,
            succeededTodayCount = 1,
        )
}
