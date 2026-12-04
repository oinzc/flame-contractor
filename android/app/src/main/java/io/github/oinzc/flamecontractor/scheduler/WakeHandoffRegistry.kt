package io.github.oinzc.flamecontractor.scheduler

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

enum class WakeHandoffResult { CONFIRMED, CONFIRMED_WITHOUT_WAKELOCK, FAILED, TIMED_OUT }

class WakeHandoffTracker {
    private val entries = ConcurrentHashMap<String, CompletableDeferred<WakeHandoffResult>>()
    fun register(): String = UUID.randomUUID().toString().also { entries[it] = CompletableDeferred() }
    fun confirmHandoff(handoffId: String) { entries[handoffId]?.complete(WakeHandoffResult.CONFIRMED) }
    fun confirmWithoutWakeLock(handoffId: String) {
        entries[handoffId]?.complete(WakeHandoffResult.CONFIRMED_WITHOUT_WAKELOCK)
    }
    fun failHandoff(handoffId: String) { entries[handoffId]?.complete(WakeHandoffResult.FAILED) }
    suspend fun awaitHandoff(handoffId: String, timeoutMs: Long = 4_000L): Boolean =
        awaitHandoffResult(handoffId, timeoutMs) == WakeHandoffResult.CONFIRMED
    suspend fun awaitHandoffResult(handoffId: String, timeoutMs: Long = 4_000L): WakeHandoffResult {
        val deferred = entries[handoffId] ?: return WakeHandoffResult.TIMED_OUT
        return try {
            withTimeoutOrNull(timeoutMs) { deferred.await() } ?: WakeHandoffResult.TIMED_OUT
        } finally { entries.remove(handoffId, deferred) }
    }
    fun remove(handoffId: String) { entries.remove(handoffId) }
    fun pendingCount(): Int = entries.size
}

object WakeHandoffRegistry {
    private val tracker = WakeHandoffTracker()
    fun register(): String = tracker.register()
    fun confirmHandoff(handoffId: String) = tracker.confirmHandoff(handoffId)
    fun confirmWithoutWakeLock(handoffId: String) = tracker.confirmWithoutWakeLock(handoffId)
    fun failHandoff(handoffId: String) = tracker.failHandoff(handoffId)
    suspend fun awaitHandoff(handoffId: String, timeoutMs: Long = 4_000L): Boolean = tracker.awaitHandoff(handoffId, timeoutMs)
    suspend fun awaitHandoffResult(handoffId: String, timeoutMs: Long = 4_000L): WakeHandoffResult = tracker.awaitHandoffResult(handoffId, timeoutMs)
    fun remove(handoffId: String) = tracker.remove(handoffId)
}

/** Non-suspending cleanup used by normal completion, cancellation and launch failure alike. */
internal class ReceiverHandoffLifetime(private val release: () -> Unit, private val finish: () -> Unit) {
    private val closed = AtomicBoolean(false)
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        try { runCatching(release) } finally { finish() }
    }
}
