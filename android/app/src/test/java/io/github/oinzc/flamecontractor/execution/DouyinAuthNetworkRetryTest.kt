package io.github.oinzc.flamecontractor.execution

import io.github.oinzc.flamecontractor.domain.AuthProbeOutcome
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class DouyinAuthNetworkRetryTest {
    @Test fun givesReloadTimeToReplaceStaleErrorDocument() {
        val staleError = mapOf("isErrorPage" to true)
        fun decision(elapsed: Long, mainError: Pair<Int, String>? = null) =
            DouyinWebExecutor.evaluateAuthPollDecision(
                staleError, mainError, false, elapsed, 0, 0, reloadedNetworkErrorOnce = true,
            )
        assertEquals(DouyinWebExecutor.AuthPollDecision.CONTINUE, decision(100L))
        assertEquals(DouyinWebExecutor.AuthPollDecision.NETWORK_ERROR, decision(100L, -2 to "host lookup"))
        assertEquals(DouyinWebExecutor.AuthPollDecision.NETWORK_ERROR, decision(1_500L))
    }

    @Test fun reloadsOnceAndAuthenticatesAfterMainFrameOrErrorPageFailure() = runTest {
        for (errorPage in listOf(false, true)) {
            val deadlines = mutableListOf<Long>()
            var error = true
            var reloads = 0
            val result = DouyinWebExecutor.retryAuthNetworkErrorOnce(
                timeoutMs = 18_000L,
                poll = { timeout, _ ->
                    deadlines += timeout
                    val decision = DouyinWebExecutor.evaluateAuthPollDecision(
                        probe = if (error) mapOf("isErrorPage" to errorPage) else mapOf("loggedIn" to true),
                        mainErr = if (error && !errorPage) -2 to "host lookup" else null,
                        pageFinished = true,
                        elapsedMs = 0L,
                        consecutiveVerificationSignals = 0,
                        consecutiveLoginSignals = 0,
                    )
                    AuthCheckResult(
                        outcome = AuthProbeOutcome.valueOf(decision.name), webViewVersion = "test",
                    )
                },
                reload = { reloads++; error = false },
            )
            assertEquals(AuthProbeOutcome.AUTHENTICATED, result.outcome)
            assertEquals(1, reloads)
            assertEquals(listOf(18_000L, 12_000L), deadlines)
        }
    }

    @Test fun returnsNetworkErrorAfterOneReloadWhenBothAttemptsTimeOut() = runTest {
        var polls = 0
        var reloads = 0
        val result = DouyinWebExecutor.retryAuthNetworkErrorOnce(
            timeoutMs = 18_000L,
            poll = { _, _ ->
                polls++
                DouyinWebExecutor.classifyAuthTimeout(null, null, null, "test")
            },
            reload = { reloads++ },
        )
        assertEquals(AuthProbeOutcome.NETWORK_ERROR, result.outcome)
        assertEquals(2, polls)
        assertEquals(1, reloads)
    }

    @Test fun wifiDisabledAndNoCellularStopsAfter1500Ms() = runTest {
        var waited = 0L
        val result = DeviceNetworkReadiness.awaitUsableNetwork(
            probe = { DeviceNetworkSnapshot(usable = false, wifiDisabled = true) },
            wait = { waited += it },
        )
        assertEquals(NetworkReadinessResult.Offline(wifiDisabled = true, waitedMs = 1_500L), result)
        assertEquals(1_500L, waited)
    }

    @Test fun readyAtEntryReturnsImmediatelyAndRecoveryWhileWaitingGetsRoutingBuffer() = runTest {
        var waited = 0L
        val ready = DeviceNetworkReadiness.awaitUsableNetwork(
            probe = { DeviceNetworkSnapshot(usable = true, wifiDisabled = false) },
            wait = { waited += it },
        )
        assertEquals(NetworkReadinessResult.Ready, ready)
        assertEquals(0L, waited)

        val recovered = DeviceNetworkReadiness.awaitUsableNetwork(
            probe = { DeviceNetworkSnapshot(usable = waited >= 400L, wifiDisabled = false) },
            wait = { waited += it },
        )
        assertEquals(NetworkReadinessResult.Ready, recovered)
        assertEquals(1_200L, waited)
    }

    @Test fun wifiEnabledWithoutUsableTransportWaitsAtMostSixSeconds() = runTest {
        val result = DeviceNetworkReadiness.awaitUsableNetwork(
            probe = { DeviceNetworkSnapshot(usable = false, wifiDisabled = false) },
            wait = {},
        )
        assertEquals(NetworkReadinessResult.Offline(wifiDisabled = false, waitedMs = 6_000L), result)
    }
}
