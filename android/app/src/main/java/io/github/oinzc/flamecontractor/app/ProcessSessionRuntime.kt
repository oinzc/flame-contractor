package io.github.oinzc.flamecontractor.app

import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** A timed-out/failed recovery never authorizes business execution. Completion is signalled in finally. */
class ColdStartRecoveryGate {
    private val completed = CompletableDeferred<Unit>()
    @Volatile private var recoverySucceeded = true

    fun complete(success: Boolean = true) {
        if (!success) recoverySucceeded = false
        completed.complete(Unit)
    }

    suspend fun awaitColdStartRecovery(timeoutMs: Long = 5_000L): Boolean =
        withTimeoutOrNull(timeoutMs) { completed.await(); recoverySucceeded } ?: false
}

object ProcessSessionRuntime {
    val processSessionId: String = UUID.randomUUID().toString().replace("-", "").take(12)
    val coldStartRecoveryGate = ColdStartRecoveryGate()
    suspend fun awaitColdStartRecovery(timeoutMs: Long = 5_000L): Boolean =
        coldStartRecoveryGate.awaitColdStartRecovery(timeoutMs)
}
