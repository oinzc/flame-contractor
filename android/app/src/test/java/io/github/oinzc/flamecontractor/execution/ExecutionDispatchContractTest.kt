package io.github.oinzc.flamecontractor.execution

import io.github.oinzc.flamecontractor.scheduler.ExecutionDispatchContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ExecutionDispatchContractTest {
    @Test
    fun notificationReportsAllRunningAndQueuedAccounts() {
        fun notification(running: Int, queued: Int): String = formatForegroundSummaryNotification(
            ExecutionSnapshot(summary = ExecutionSummary(runningAccountCount = running, queuedTaskCount = queued)),
        )

        assertEquals("2 个账号执行中 · 1 个排队中", notification(2, 1))
        assertEquals("1 个账号执行中 · 2 个排队中", notification(1, 2))
        assertEquals("1 个账号执行中", notification(1, 0))
        assertEquals("1 个任务排队中", notification(0, 1))
        assertEquals("正在准备执行任务…", notification(0, 0))
    }

    @Test
    fun dedupDistinguishesSendIntentTargetAndSelfTestGeneration() {
        val accountId = "account-a"
        fun key(action: String, kind: ExecutionCommandKind, target: String = "", generation: Long = -1L): String =
            serviceDedupKey(ExecutionForegroundService.commandKey(action, accountId, target, generation), kind)

        val resume = key(ExecutionForegroundService.ACTION_RUN_MANUAL_BATCH, ExecutionCommandKind.MANUAL_RESUME_BATCH)
        val force = key(ExecutionForegroundService.ACTION_MANUAL_BATCH_FORCE_ALL, ExecutionCommandKind.MANUAL_FORCE_BATCH)
        assertNotEquals(resume, force)
        assertNotEquals(
            key(ExecutionForegroundService.ACTION_RUN_SINGLE_SEND, ExecutionCommandKind.MANUAL_SINGLE_SEND, "first"),
            key(ExecutionForegroundService.ACTION_RUN_SINGLE_SEND, ExecutionCommandKind.MANUAL_SINGLE_SEND, "second"),
        )
        assertNotEquals(
            key(ExecutionForegroundService.ACTION_RUN_MANUAL_SCAN, ExecutionCommandKind.MANUAL_SCAN),
            key(ExecutionForegroundService.ACTION_REPAIR_IDENTITY, ExecutionCommandKind.MANUAL_SCAN, "first"),
        )
        assertEquals(
            "WAKE_SELF_TEST:21",
            key(ExecutionDispatchContract.ACTION_RUN_WAKE_SELF_TEST, ExecutionCommandKind.WAKE_SELF_TEST, generation = 21L),
        )
        assertNotEquals(
            key(ExecutionDispatchContract.ACTION_RUN_WAKE_SELF_TEST, ExecutionCommandKind.WAKE_SELF_TEST, generation = 21L),
            key(ExecutionDispatchContract.ACTION_RUN_WAKE_SELF_TEST, ExecutionCommandKind.WAKE_SELF_TEST, generation = 22L),
        )
    }
}
