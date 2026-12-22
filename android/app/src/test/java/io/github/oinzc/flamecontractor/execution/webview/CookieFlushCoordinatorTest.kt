package io.github.oinzc.flamecontractor.execution.webview

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CookieFlushCoordinatorTest {

    @Test
    fun coalescesDuplicateQueuedFlushesAndRunsTrailingFlushWhenEnqueuedInFlight() = runBlocking {
        val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-cookie-flush").apply { isDaemon = true } }
        val dispatcher = executor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val firstStarted = CountDownLatch(1)
            val allowFirstDone = CountDownLatch(1)
            val flushCount = AtomicInteger(0)
            val flushedProfiles = CopyOnWriteArrayList<String>()

            val coalescer = ProfileCookieFlushCoalescer<String>(
                scope = scope,
                flushDispatcher = dispatcher,
                resolveOnMain = { profile -> "cm:$profile" },
                performFlush = { profile, _ ->
                    val n = flushCount.incrementAndGet()
                    flushedProfiles.add(profile)
                    if (n == 1) {
                        firstStarted.countDown()
                        allowFirstDone.await(3, TimeUnit.SECONDS)
                    }
                },
            )

            val first = coalescer.enqueue("acct_a", preResolved = "cm:acct_a")
            assertTrue(firstStarted.await(3, TimeUnit.SECONDS))

            // 在 acct_a 正在 flush 时，连续塞入 3 次 acct_a 与 2 次 acct_b，应合并为各 1 次
            val a1 = coalescer.enqueue("acct_a")
            val a2 = coalescer.enqueue("acct_a")
            val a3 = coalescer.enqueue("acct_a")
            val b1 = coalescer.enqueue("acct_b")
            val b2 = coalescer.enqueue("acct_b")

            allowFirstDone.countDown()
            first.await()
            a1.await()
            a2.await()
            a3.await()
            b1.await()
            b2.await()

            assertEquals(listOf("acct_a", "acct_a", "acct_b"), flushedProfiles)
        } finally {
            scope.cancel()
            executor.shutdownNow()
        }
    }
}
