package io.github.oinzc.flamecontractor.execution

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CommandQueueDrainTest {
    @Test fun commandEnqueuedDuringRescheduleRunsBeforeServiceStops() = runTest {
        val queue = ArrayDeque(listOf("scheduled-a"))
        val handled = mutableListOf<String>()
        var reschedules = 0
        var stops = 0
        drainCommandQueue(
            dequeue = { queue.removeFirstOrNull() },
            handle = { handled += it },
            reschedule = { if (++reschedules == 1) queue.addLast("manual-b") },
            finishIfEmpty = { if (queue.isEmpty()) { stops++; true } else false },
        )
        assertEquals(listOf("scheduled-a", "manual-b"), handled)
        assertEquals(2, reschedules)
        assertEquals(1, stops)
    }

    @Test fun cancellationNeverTakesNormalSuccessShutdownPath() = runTest {
        var stops = 0
        try {
            drainCommandQueue<String>(dequeue = { "scheduled" }, handle = { throw CancellationException() },
                reschedule = { fail("cancelled work must use interruption convergence") },
                finishIfEmpty = { stops++; true })
            fail("cancellation was swallowed")
        } catch (_: CancellationException) { }
        assertEquals(0, stops)
    }
}
