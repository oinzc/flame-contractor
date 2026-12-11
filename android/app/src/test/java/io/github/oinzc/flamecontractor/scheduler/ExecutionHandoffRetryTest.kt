package io.github.oinzc.flamecontractor.scheduler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExecutionHandoffRetryTest {
    @Test
    fun pendingAlarmCoalescesConcurrentRequests() {
        val first = planExecutionHandoffRetry(now = 1_000L, previous = null)!!
        assertEquals(16_000L, first.triggerAt)
        assertNull(planExecutionHandoffRetry(now = 15_999L, previous = first))
    }

    @Test
    fun retriesBackOffAndStopAfterThreeAlarms() {
        val first = planExecutionHandoffRetry(now = 1_000L, previous = null)!!
        val second = planExecutionHandoffRetry(now = first.triggerAt, previous = first)!!
        val third = planExecutionHandoffRetry(now = second.triggerAt, previous = second)!!

        assertEquals(46_000L, second.triggerAt)
        assertEquals(106_000L, third.triggerAt)
        assertNull(planExecutionHandoffRetry(now = third.triggerAt, previous = third))
        assertEquals(1, planExecutionHandoffRetry(now = 601_000L, previous = third)?.attempts)
    }
}
