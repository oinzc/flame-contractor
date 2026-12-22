package io.github.oinzc.flamecontractor.ui.today

import io.github.oinzc.flamecontractor.execution.AccountExecutionSnapshot
import io.github.oinzc.flamecontractor.execution.ExecutionCommandKind
import io.github.oinzc.flamecontractor.execution.ExecutionLiveState
import io.github.oinzc.flamecontractor.execution.ExecutionReceipt
import io.github.oinzc.flamecontractor.execution.ExecutionRequestPhase
import io.github.oinzc.flamecontractor.execution.QueuedTaskInfo
import io.github.oinzc.flamecontractor.ui.components.FlameTone
import org.junit.Assert.assertEquals
import org.junit.Test

class TodayHeroStripToneTest {

    @Test
    fun `running state always resolves to EMBER`() {
        val state = ExecutionLiveState(
            running = true,
            lastMessage = "发送失败 2",
            lastErrorSummary = "上次存在错误",
        )
        assertEquals(FlameTone.EMBER, resolveHeroLiveStripTone(state))
    }

    @Test
    fun `completed summary with zero skipped and zero failed resolves to HEALTHY`() {
        val state = ExecutionLiveState(
            running = false,
            lastMessage = "今日续火完成：成功 15 / 跳过 0 / 失败 0",
        )
        assertEquals(FlameTone.HEALTHY, resolveHeroLiveStripTone(state))
    }

    @Test
    fun `completed summary with non-zero skipped and zero failed resolves to WARNING`() {
        val state = ExecutionLiveState(
            running = false,
            lastMessage = "今日续火完成：成功 14 / 跳过 1 / 失败 0",
        )
        assertEquals(FlameTone.WARNING, resolveHeroLiveStripTone(state))
    }

    @Test
    fun `completed summary with non-zero failed resolves to DANGER`() {
        val failOnly = ExecutionLiveState(
            running = false,
            lastMessage = "今日续火完成：成功 13 / 跳过 0 / 失败 2",
        )
        assertEquals(FlameTone.DANGER, resolveHeroLiveStripTone(failOnly))

        val bothSkipAndFail = ExecutionLiveState(
            running = false,
            lastMessage = "今日续火完成：成功 10 / 跳过 2 / 失败 1",
        )
        assertEquals(FlameTone.DANGER, resolveHeroLiveStripTone(bothSkipAndFail))
    }

    @Test
    fun `explicit error keywords and error summary resolve to DANGER`() {
        listOf(
            "发送失败，请检查网络",
            "页面结构异常导致中止",
            "存在结果未明任务",
            "等待发送超时",
            "执行被系统中断",
            "安全风控拦截",
        ).forEach { msg ->
            assertEquals(
                "Expected DANGER for: $msg",
                FlameTone.DANGER,
                resolveHeroLiveStripTone(ExecutionLiveState(running = false, lastMessage = msg)),
            )
        }

        assertEquals(
            FlameTone.DANGER,
            resolveHeroLiveStripTone(
                ExecutionLiveState(
                    running = false,
                    lastMessage = "今日续火完成：成功 15 / 跳过 0 / 失败 0",
                    lastErrorSummary = "1 位好友发送超时",
                ),
            ),
        )
    }

    @Test
    fun `skip keywords and skip summary resolve to WARNING`() {
        assertEquals(
            FlameTone.WARNING,
            resolveHeroLiveStripTone(
                ExecutionLiveState(
                    running = false,
                    lastMessage = "部分好友未绑定模板",
                ),
            ),
        )
        assertEquals(
            FlameTone.WARNING,
            resolveHeroLiveStripTone(
                ExecutionLiveState(
                    running = false,
                    lastMessage = "已跳过未配置对象",
                ),
            ),
        )
        assertEquals(
            FlameTone.WARNING,
            resolveHeroLiveStripTone(
                ExecutionLiveState(
                    running = false,
                    lastMessage = "今日续火完成：成功 12 / 跳过 0 / 失败 0",
                    lastSkipSummary = "2 位未绑定模板",
                ),
            ),
        )
    }

    @Test
    fun `accountExecution phase and queued state drive strip tone without green false positive`() {
        val queued = AccountExecutionSnapshot(
            accountId = "acct-1",
            queued = listOf(QueuedTaskInfo("q1", "acct-1", ExecutionCommandKind.MANUAL_RESUME_BATCH)),
            lastReceipt = ExecutionReceipt(
                requestId = "r0",
                accountId = "acct-1",
                kind = ExecutionCommandKind.MANUAL_RESUME_BATCH,
                phase = ExecutionRequestPhase.FAILED,
                message = "上次失败",
                finishedAtEpochMs = 1L,
            ),
        )
        assertEquals(FlameTone.NEUTRAL, resolveHeroLiveStripTone(ExecutionLiveState(lastMessage = "上次失败"), queued))

        val cancelled = AccountExecutionSnapshot(
            accountId = "acct-1",
            lastReceipt = ExecutionReceipt(
                requestId = "r1",
                accountId = "acct-1",
                kind = ExecutionCommandKind.MANUAL_SCAN,
                phase = ExecutionRequestPhase.CANCELLED,
                message = "已取消排队任务",
                finishedAtEpochMs = 2L,
            ),
        )
        assertEquals(FlameTone.NEUTRAL, resolveHeroLiveStripTone(ExecutionLiveState(lastMessage = "已取消排队任务"), cancelled))

        val failedLogin = AccountExecutionSnapshot(
            accountId = "acct-1",
            lastReceipt = ExecutionReceipt(
                requestId = "r2",
                accountId = "acct-1",
                kind = ExecutionCommandKind.MANUAL_PROBE,
                phase = ExecutionRequestPhase.FAILED,
                message = "页面存在扫码或登录提示，请重新扫码登录",
                finishedAtEpochMs = 3L,
            ),
        )
        assertEquals(
            FlameTone.DANGER,
            resolveHeroLiveStripTone(ExecutionLiveState(lastMessage = "页面存在扫码或登录提示，请重新扫码登录"), failedLogin),
        )

        val reloginCompleted = AccountExecutionSnapshot(
            accountId = "acct-1",
            lastReceipt = ExecutionReceipt(
                requestId = "r3",
                accountId = "acct-1",
                kind = ExecutionCommandKind.MANUAL_PROBE,
                phase = ExecutionRequestPhase.COMPLETED,
                message = "页面存在扫码或登录提示，请重新扫码登录",
                finishedAtEpochMs = 4L,
            ),
        )
        assertEquals(
            FlameTone.WARNING,
            resolveHeroLiveStripTone(ExecutionLiveState(lastMessage = "页面存在扫码或登录提示，请重新扫码登录"), reloginCompleted),
        )

        val expired = AccountExecutionSnapshot(
            accountId = "acct-1",
            lastReceipt = ExecutionReceipt(
                requestId = "r4",
                accountId = "acct-1",
                kind = ExecutionCommandKind.MANUAL_FORCE_BATCH,
                phase = ExecutionRequestPhase.EXPIRED,
                message = "已跨入新的一天，任务已失效",
                finishedAtEpochMs = 5L,
            ),
        )
        assertEquals(FlameTone.WARNING, resolveHeroLiveStripTone(ExecutionLiveState(lastMessage = "已跨入新的一天，任务已失效"), expired))

        val unknownReview = AccountExecutionSnapshot(
            accountId = "acct-1",
            lastReceipt = ExecutionReceipt(
                requestId = "r5",
                accountId = "acct-1",
                kind = ExecutionCommandKind.MANUAL_RESUME_BATCH,
                phase = ExecutionRequestPhase.COMPLETED,
                message = "执行结束",
                unknownReviewCount = 1,
                finishedAtEpochMs = 6L,
            ),
        )
        assertEquals(FlameTone.DANGER, resolveHeroLiveStripTone(ExecutionLiveState(lastMessage = "执行结束"), unknownReview))
    }
}
