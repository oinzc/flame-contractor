package io.github.oinzc.flamecontractor.execution

import org.junit.Assert.*
import org.junit.Test

class ForegroundNotificationGuardTest {
    @Test
    fun promotesOnceAndOnlyNotifiesWhileForeground() {
        val guard = ForegroundNotificationGuard()
        var starts = 0
        var notifications = 0
        guard.update { notifications++ }
        assertEquals(0, notifications)
        repeat(3) {
            assertTrue(guard.ensurePromoted({ starts++ }, { notifications++ }, { throw AssertionError(it) }))
        }
        guard.update { notifications++ }
        assertEquals(1, starts)
        assertEquals(3, notifications)
        guard.stop { }
        guard.update { notifications++ }
        assertFalse(guard.isInForeground)
        assertEquals(3, notifications)
        assertTrue(guard.ensurePromoted({ starts++ }, {}, {}))
        assertEquals(2, starts)
    }

    @Test
    fun deniedPromotionNeverBecomesForegroundAndCanRetry() {
        for (failure in listOf(IllegalStateException(), SecurityException())) {
            val guard = ForegroundNotificationGuard()
            var denied: Exception? = null
            assertFalse(guard.ensurePromoted({ throw failure }, { fail() }, { denied = it }))
            assertSame(failure, denied)
            assertFalse(guard.isInForeground)
            assertTrue(guard.ensurePromoted({}, {}, {}))
        }
    }

    @Test
    fun failedNotificationAndStopCannotCrashOrLeaveForegroundState() {
        val guard = ForegroundNotificationGuard()
        guard.ensurePromoted({}, {}, {})
        guard.update { throw SecurityException() }
        assertTrue(guard.ensurePromoted({ fail() }, { throw IllegalStateException() }, { fail() }))
        guard.stop { throw IllegalStateException() }
        assertFalse(guard.isInForeground)
    }
}
