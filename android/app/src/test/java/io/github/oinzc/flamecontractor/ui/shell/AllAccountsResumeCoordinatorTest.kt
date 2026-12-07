package io.github.oinzc.flamecontractor.ui.shell

import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.data.db.DEFAULT_ACCOUNT_ID
import io.github.oinzc.flamecontractor.execution.AccountExecutionSnapshot
import io.github.oinzc.flamecontractor.execution.ActiveRunSummary
import io.github.oinzc.flamecontractor.execution.ExecutionCommandKind
import io.github.oinzc.flamecontractor.execution.QueuedTaskInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AllAccountsResumeCoordinatorTest {

    private fun healthyAccount(id: String, name: String) = AccountEntity(
        id = id,
        displayName = name,
        status = AccountStatus.HEALTHY,
        enabled = true,
    )

    @Test
    fun evaluatesEligibleAndSkipReasonsAccuratelyPerAccount() {
        val eligible = AllAccountsResumeCoordinator.evaluateAccount(
            account = healthyAccount("acct-1", "一号"),
            businessDate = "2026-12-06",
            enabledTargetCount = 5,
            boundEnabledTargetCount = 5,
            pendingTargetCount = 3,
            hasBlockingTodayJob = false,
            todayUnknownCount = 0,
            execution = AccountExecutionSnapshot("acct-1"),
            isMultiProfileSupported = true,
        )
        assertTrue(eligible.eligible)
        assertNull(eligible.skipReason)
        assertEquals(3, eligible.pendingCount)

        val done = AllAccountsResumeCoordinator.evaluateAccount(
            account = healthyAccount("acct-2", "二号"),
            businessDate = "2026-12-06",
            enabledTargetCount = 5,
            boundEnabledTargetCount = 5,
            pendingTargetCount = 0,
            hasBlockingTodayJob = false,
            todayUnknownCount = 0,
            execution = AccountExecutionSnapshot("acct-2"),
            isMultiProfileSupported = true,
        )
        assertFalse(done.eligible)
        assertEquals("今日已全部完成", done.skipReason)

        val running = AllAccountsResumeCoordinator.evaluateAccount(
            account = healthyAccount("acct-3", "三号"),
            businessDate = "2026-12-06",
            enabledTargetCount = 4,
            boundEnabledTargetCount = 4,
            pendingTargetCount = 2,
            hasBlockingTodayJob = false,
            todayUnknownCount = 0,
            execution = AccountExecutionSnapshot(
                accountId = "acct-3",
                active = ActiveRunSummary("r1", "acct-3", ExecutionCommandKind.MANUAL_RESUME_BATCH),
            ),
            isMultiProfileSupported = true,
        )
        assertFalse(running.eligible)
        assertEquals("正在执行中", running.skipReason)

        val queued = AllAccountsResumeCoordinator.evaluateAccount(
            account = healthyAccount("acct-4", "四号"),
            businessDate = "2026-12-06",
            enabledTargetCount = 4,
            boundEnabledTargetCount = 4,
            pendingTargetCount = 2,
            hasBlockingTodayJob = false,
            todayUnknownCount = 0,
            execution = AccountExecutionSnapshot(
                accountId = "acct-4",
                queued = listOf(QueuedTaskInfo("q1", "acct-4", ExecutionCommandKind.MANUAL_RESUME_BATCH)),
            ),
            isMultiProfileSupported = true,
        )
        assertFalse(queued.eligible)
        assertEquals("已在排队中", queued.skipReason)

        val unknown = AllAccountsResumeCoordinator.evaluateAccount(
            account = healthyAccount("acct-5", "五号"),
            businessDate = "2026-12-06",
            enabledTargetCount = 4,
            boundEnabledTargetCount = 4,
            pendingTargetCount = 2,
            hasBlockingTodayJob = true,
            todayUnknownCount = 1,
            execution = AccountExecutionSnapshot("acct-5"),
            isMultiProfileSupported = true,
        )
        assertFalse(unknown.eligible)
        assertEquals("1 位今日待核对", unknown.skipReason)

        val noMultiProfileExtra = AllAccountsResumeCoordinator.evaluateAccount(
            account = healthyAccount("acct-6", "六号"),
            businessDate = "2026-12-06",
            enabledTargetCount = 2,
            boundEnabledTargetCount = 2,
            pendingTargetCount = 2,
            hasBlockingTodayJob = false,
            todayUnknownCount = 0,
            execution = AccountExecutionSnapshot("acct-6"),
            isMultiProfileSupported = false,
        )
        assertFalse(noMultiProfileExtra.eligible)
        assertEquals("当前 WebView 不支持多账号隔离", noMultiProfileExtra.skipReason)

        val noMultiProfileDefault = AllAccountsResumeCoordinator.evaluateAccount(
            account = healthyAccount(DEFAULT_ACCOUNT_ID, "默认号"),
            businessDate = "2026-12-06",
            enabledTargetCount = 2,
            boundEnabledTargetCount = 2,
            pendingTargetCount = 2,
            hasBlockingTodayJob = false,
            todayUnknownCount = 0,
            execution = AccountExecutionSnapshot(DEFAULT_ACCOUNT_ID),
            isMultiProfileSupported = false,
        )
        assertTrue(noMultiProfileDefault.eligible)
    }

    @Test
    fun evaluateDistinguishesExpiredAndDisabledAndUnbound() {
        val expired = AllAccountsResumeCoordinator.evaluateAccount(
            account = healthyAccount("a", "A").copy(status = AccountStatus.AUTH_EXPIRED),
            businessDate = "2026-12-06",
            enabledTargetCount = 2,
            boundEnabledTargetCount = 2,
            pendingTargetCount = 2,
            hasBlockingTodayJob = false,
            todayUnknownCount = 0,
            execution = AccountExecutionSnapshot("a"),
            isMultiProfileSupported = true,
        )
        assertEquals("登录态已失效", expired.skipReason)

        val disabled = AllAccountsResumeCoordinator.evaluateAccount(
            account = healthyAccount("b", "B").copy(enabled = false),
            businessDate = "2026-12-06",
            enabledTargetCount = 2,
            boundEnabledTargetCount = 2,
            pendingTargetCount = 2,
            hasBlockingTodayJob = false,
            todayUnknownCount = 0,
            execution = AccountExecutionSnapshot("b"),
            isMultiProfileSupported = true,
        )
        assertEquals("续火总开关已关", disabled.skipReason)

        val unbound = AllAccountsResumeCoordinator.evaluateAccount(
            account = healthyAccount("c", "C"),
            businessDate = "2026-12-06",
            enabledTargetCount = 2,
            boundEnabledTargetCount = 0,
            pendingTargetCount = 0,
            hasBlockingTodayJob = false,
            todayUnknownCount = 0,
            execution = AccountExecutionSnapshot("c"),
            isMultiProfileSupported = true,
        )
        assertEquals("启用好友未绑模板", unbound.skipReason)
    }
}
