package io.github.oinzc.flamecontractor.execution

import io.github.oinzc.flamecontractor.domain.AuthProbeOutcome
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DouyinAuthNetworkRetryTest {
    private val readyChat = mapOf(
        "loggedIn" to true, "isDouyinHost" to true, "isChatRoute" to true, "conversationCount" to 1,
    )

    @Test fun aVisibleListCannotOverrideMissingRouteOrAnActiveChallenge() {
        fun decision(probe: Map<String, Any?>, requireRows: Boolean = true) =
            DouyinWebExecutor.evaluateAuthPollDecision(
                probe, null, true, 5_000L, 2, 0, requireConversations = requireRows,
            )
        val wait = DouyinWebExecutor.AuthPollDecision.CONTINUE
        val ready = DouyinWebExecutor.AuthPollDecision.AUTHENTICATED
        assertEquals(ready, decision(readyChat))
        assertEquals(wait, decision(mapOf("loggedIn" to true)))
        assertEquals(wait, decision(readyChat + ("isChatRoute" to false)))
        assertEquals(wait, decision(readyChat + ("isDouyinHost" to false)))
        assertEquals(wait, decision(readyChat + ("loginOverlay" to true)))
        assertEquals(wait, decision(readyChat + ("conversationCount" to 0)))
        assertEquals(ready, decision(readyChat + ("conversationCount" to 0), requireRows = false))
        for (signal in listOf("dom_captcha", "iframe_verify")) {
            assertEquals(
                DouyinWebExecutor.AuthPollDecision.VERIFICATION_REQUIRED,
                decision(readyChat + ("verificationSignal" to signal)),
            )
        }
    }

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
                        probe = if (error) mapOf("isErrorPage" to errorPage) else readyChat,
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

    @Test fun doesNotReloadTooEarlyBeforeSkeletonHydrationWindow() {
        assertTrue(DouyinWebExecutor.AUTH_WAIT_TIMEOUT_MS >= 30_000L)

        // 真机亮屏常态约 5.5~6.0s，6s 或 11.9s 时绝不能过早 reload 打断水合
        assertFalse(
            DouyinWebExecutor.shouldReloadForMissingSkeleton(
                hasUserInfo = true,
                isChatRoute = true,
                pageFinished = true,
                elapsedMs = 6_000L,
                remainingMs = 24_000L,
                reloadedSkeletonOnce = false,
                reloadedNetworkErrorOnce = false,
            ),
        )
        assertFalse(
            DouyinWebExecutor.shouldReloadForMissingSkeleton(
                hasUserInfo = true,
                isChatRoute = true,
                pageFinished = true,
                elapsedMs = 11_999L,
                remainingMs = 18_001L,
                reloadedSkeletonOnce = false,
                reloadedNetworkErrorOnce = false,
            ),
        )

        // pageFinished 且达到 12s，且剩余窗口充足时允许兜底重刷一次
        assertTrue(
            DouyinWebExecutor.shouldReloadForMissingSkeleton(
                hasUserInfo = true,
                isChatRoute = true,
                pageFinished = true,
                elapsedMs = 12_000L,
                remainingMs = 18_000L,
                reloadedSkeletonOnce = false,
                reloadedNetworkErrorOnce = false,
            ),
        )

        // 页面尚未 pageFinished 时，12s 仍继续等待；满 16s 才重刷
        assertFalse(
            DouyinWebExecutor.shouldReloadForMissingSkeleton(
                hasUserInfo = true,
                isChatRoute = true,
                pageFinished = false,
                elapsedMs = 12_000L,
                remainingMs = 18_000L,
                reloadedSkeletonOnce = false,
                reloadedNetworkErrorOnce = false,
            ),
        )
        assertTrue(
            DouyinWebExecutor.shouldReloadForMissingSkeleton(
                hasUserInfo = true,
                isChatRoute = true,
                pageFinished = false,
                elapsedMs = 16_000L,
                remainingMs = 14_000L,
                reloadedSkeletonOnce = false,
                reloadedNetworkErrorOnce = false,
            ),
        )

        // 已重刷过或剩余时间不足时不重复打断
        assertFalse(
            DouyinWebExecutor.shouldReloadForMissingSkeleton(
                hasUserInfo = true,
                isChatRoute = true,
                pageFinished = true,
                elapsedMs = 15_000L,
                remainingMs = 5_000L,
                reloadedSkeletonOnce = false,
                reloadedNetworkErrorOnce = false,
            ),
        )
        assertFalse(
            DouyinWebExecutor.shouldReloadForMissingSkeleton(
                hasUserInfo = true,
                isChatRoute = true,
                pageFinished = true,
                elapsedMs = 15_000L,
                remainingMs = 15_000L,
                reloadedSkeletonOnce = true,
                reloadedNetworkErrorOnce = false,
            ),
        )
    }

    @Test fun classifiesAuthTimeoutAsNetworkErrorWhenDeviceOfflineOrDocumentStillLoading() {
        val cachedChatShell = mapOf<String, Any?>(
            "isDouyinHost" to true,
            "isBlankPage" to false,
            "isErrorPage" to false,
            "isChatRoute" to true,
            "readyState" to "complete",
            "verificationRequired" to false,
            "hasLocalStorageUserInfo" to true,
            "hasQrOrLoginSignal" to false,
        )

        // 超时瞬间设备已无可用网络：不得误判为骨架缺失或登录失效
        val offlineTimeout = DouyinWebExecutor.classifyAuthTimeout(
            probe = cachedChatShell,
            mainErr = null,
            httpErr = null,
            webViewVersion = "157.0.8103.50",
            pageFinished = true,
            deviceNetworkUsable = false,
        )
        assertEquals(AuthProbeOutcome.NETWORK_ERROR, offlineTimeout.outcome)
        assertFalse(offlineTimeout.skeletonMissingDespiteSession)

        // 主文档仍在 loading 且未 pageFinished：属于网络/加载阻塞，不得判为 DOM 改版
        val loadingTimeout = DouyinWebExecutor.classifyAuthTimeout(
            probe = cachedChatShell + ("readyState" to "loading"),
            mainErr = null,
            httpErr = null,
            webViewVersion = "157.0.8103.50",
            pageFinished = false,
            deviceNetworkUsable = true,
        )
        assertEquals(AuthProbeOutcome.NETWORK_ERROR, loadingTimeout.outcome)
        assertFalse(loadingTimeout.skeletonMissingDespiteSession)

        // 网络正常且页面已加载完成但仍无会话列表骨架：保留 skeletonMissingDespiteSession = true 交给二次复判门禁
        val completedSkeletonMissing = DouyinWebExecutor.classifyAuthTimeout(
            probe = cachedChatShell,
            mainErr = null,
            httpErr = null,
            webViewVersion = "157.0.8103.50",
            pageFinished = true,
            deviceNetworkUsable = true,
        )
        assertEquals(AuthProbeOutcome.UNAUTHENTICATED, completedSkeletonMissing.outcome)
        assertTrue(completedSkeletonMissing.skeletonMissingDespiteSession)

        // 即使网络瞬断，如果已明确渲染验证码弹窗仍优先返回 VERIFICATION_REQUIRED
        val verifyWhileOffline = DouyinWebExecutor.classifyAuthTimeout(
            probe = cachedChatShell + ("verificationRequired" to true),
            mainErr = null,
            httpErr = null,
            webViewVersion = "157.0.8103.50",
            pageFinished = true,
            deviceNetworkUsable = false,
        )
        assertEquals(AuthProbeOutcome.VERIFICATION_REQUIRED, verifyWhileOffline.outcome)
    }
}
