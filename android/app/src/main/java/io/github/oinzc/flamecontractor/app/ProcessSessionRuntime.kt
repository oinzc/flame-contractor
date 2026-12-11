package io.github.oinzc.flamecontractor.app

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** Only a successful recovery authorizes business execution. */
class ColdStartRecoveryGate {
    private val result = MutableStateFlow<Boolean?>(null)
    val isReady: Boolean get() = result.value == true

    fun complete(success: Boolean = true) {
        result.update { if (it == true) true else success }
    }

    internal fun beginRetry() { result.compareAndSet(false, null) }

    suspend fun awaitColdStartRecovery(timeoutMs: Long = 5_000L): Boolean =
        result.value ?: withTimeoutOrNull(timeoutMs) { result.filterNotNull().first() } ?: false

    internal suspend fun <T : Any> recover(
        retryDelaysMs: List<Long>,
        onFailure: (Exception) -> Unit,
        attempt: suspend () -> T,
    ): T? {
        try {
            for (delayMs in listOf(0L) + retryDelaysMs) {
                delay(delayMs)
                try {
                    return attempt().also { complete() }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (ex: Exception) {
                    onFailure(ex)
                }
            }
            return null
        } finally {
            if (!isReady) complete(false)
        }
    }
}

object ProcessSessionRuntime {
    val processSessionId: String = UUID.randomUUID().toString().replace("-", "").take(12)
    val coldStartRecoveryGate = ColdStartRecoveryGate()
    suspend fun awaitColdStartRecovery(timeoutMs: Long = 5_000L): Boolean =
        coldStartRecoveryGate.awaitColdStartRecovery(timeoutMs)
}
