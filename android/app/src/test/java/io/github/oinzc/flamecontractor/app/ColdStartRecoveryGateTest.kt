package io.github.oinzc.flamecontractor.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ColdStartRecoveryGateTest {
    @Test fun successfulLaterRecoveryCanOpenTheGateAfterFailedCompletion() = runTest {
        val gate = ColdStartRecoveryGate()
        gate.complete(false)
        assertFalse(gate.awaitColdStartRecovery(10))

        gate.complete(true)

        assertTrue(gate.awaitColdStartRecovery(10))
        gate.complete(false)
        assertTrue(gate.awaitColdStartRecovery(10))
    }

    @Test fun recoveryRetriesBeforeReleasingBusinessExecution() = runTest {
        val gate = ColdStartRecoveryGate()
        val allowRetry = CompletableDeferred<Unit>()
        var attempts = 0
        val recovery = async {
            gate.recover(retryDelaysMs = listOf(0L), onFailure = {}) {
                if (++attempts == 1) throw IllegalStateException("transient")
                allowRetry.await()
                Unit
            }
        }
        assertFalse(gate.awaitColdStartRecovery(10))
        allowRetry.complete(Unit)
        recovery.await()
        assertTrue(gate.awaitColdStartRecovery(10))
    }
}
