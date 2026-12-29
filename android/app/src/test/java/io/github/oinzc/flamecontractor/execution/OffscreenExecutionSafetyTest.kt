package io.github.oinzc.flamecontractor.execution

import io.github.oinzc.flamecontractor.core.identity.MatchStatus
import io.github.oinzc.flamecontractor.execution.login.LoginResourceFilter
import io.github.oinzc.flamecontractor.execution.login.LoginSubresourceAction
import io.github.oinzc.flamecontractor.execution.webview.DouyinNavigationPolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OffscreenExecutionSafetyTest {
    @Test
    fun rendererExitInterruptsInFlightPollBeforeItsTimeout() = runTest {
        val renderer = OffscreenRendererLifetime()
        val polling = CompletableDeferred<Unit>()
        val failure = async {
            runCatching {
                renderer.whileAlive {
                    polling.complete(Unit)
                    awaitCancellation()
                }
            }.exceptionOrNull()
        }

        polling.await()
        val beforeCrash = testScheduler.currentTime
        assertTrue(renderer.markGone())
        assertTrue(failure.await() is OffscreenRendererGoneException)
        assertEquals(beforeCrash, testScheduler.currentTime)
        assertFalse(renderer.markGone())
    }

    @Test
    fun allowsDouyinAndVerificationNavigationButRejectsUntrustedOrigins() {
        for (url in listOf(
            "https://www.douyin.com/chat",
            "https://sso.douyin.com/qr_code_login",
            "https://verify.snssdk.com/captcha/index.html",
            "https://security.zijieapi.com/verify/index.html",
            "https://www.amemv.com/passport/web/verify/login/",
        )) {
            assertTrue(url, DouyinNavigationPolicy.isAllowed(url))
        }
        for (url in listOf(
            "https://www.douyin.com.example.org/chat",
            "https://evil.example.org/passport/web/verify/login/",
            "https://fake.snssdk.com/chat",
            "https://www.douyin.com@evil.example.org/chat",
            "https://evil@www.douyin.com/chat",
            "https://www.douyin.com:8080/chat",
            "http://www.douyin.com/chat",
            "intent://douyin.com/chat",
        )) {
            assertFalse(url, DouyinNavigationPolicy.isAllowed(url))
        }
    }

    @Test
    fun executionFilterPreservesChatMediaAndVerificationWhileSuppressingHeavyFeedResources() {
        fun classify(url: String, method: String = "GET", mainFrame: Boolean = false) =
            LoginResourceFilter.classifyExecutionSubresource(url, mainFrame, method)

        assertEquals(LoginSubresourceAction.STUB_EMPTY_FEED, classify("https://www.douyin.com/aweme/v1/web/tab/feed/"))
        assertEquals(LoginSubresourceAction.ALLOW, classify("https://www.douyin.com/aweme/v1/web/tab/feed/", mainFrame = true))
        assertEquals(LoginSubresourceAction.BLOCK_EMPTY, classify("https://v3.douyinvod.com/video/tos/example"))
        assertEquals(LoginSubresourceAction.BLOCK_EMPTY, classify("https://static.douyin.com/app/font.woff2"))
        assertEquals(LoginSubresourceAction.BLOCK_EMPTY, classify("https://p3.douyinpic.com/feed/poster@1920x1080.jpeg"))
        assertEquals(LoginSubresourceAction.BLOCK_EMPTY, classify("https://mon.zijieapi.com/monitor_browser/collect/batch"))
        assertEquals(LoginSubresourceAction.ALLOW, classify("https://verify.snssdk.com/captcha/style.woff2"))
        assertEquals(LoginSubresourceAction.ALLOW, classify("https://p3.douyinpic.com/obj/flame_icon_on.webp"))
        assertEquals(LoginSubresourceAction.ALLOW, classify("https://p3.douyinpic.com/tos-cn-i-chat/chat-image@1920x1080.jpeg"))
        assertEquals(LoginSubresourceAction.ALLOW, classify("https://imapi.douyin.com/v1/message/get_message_by_init"))
        assertEquals(LoginSubresourceAction.ALLOW, classify("https://upload.douyinpic.com/api/upload/file.jpg", "PUT"))
        assertEquals(LoginSubresourceAction.ALLOW, classify("https://tos.douyin.com/api/asset", "POST"))
    }

    @Test
    fun unavailableTextBaselineCannotConfirmOrRetryAnUncertainClick() = runTest {
        val invalid = mapOf("outgoingTextMatched" to true, "editorEmpty" to true)
        assertFalse(SendConfirmer.textPollSample(null).outgoingTextMatched)
        assertFalse(SendConfirmer.textPollSample(invalid).outgoingTextMatched)
        assertFalse(SendConfirmer.textPollSample(invalid + ("failureMarkerHit" to "false")).outgoingTextMatched)
        assertEquals(
            TextPollSample(failureMarkerHit = false, outgoingTextMatched = true, editorEmpty = true),
            SendConfirmer.textPollSample(invalid + ("failureMarkerHit" to false)),
        )
        assertEquals(
            ConfirmOutcome.UNKNOWN_REQUIRES_REVIEW,
            SendConfirmer.confirmTextAfterClick(clickResult = null, baselineAvailable = false) {
                error("A poll without a baseline must not provide positive or negative send evidence")
            },
        )
        assertEquals(
            ConfirmOutcome.RETRYABLE_FAILURE,
            SendConfirmer.confirmTextAfterClick(clickResult = mapOf("clicked" to false), baselineAvailable = false) {
                error("No confirmation poll is required after a click explicitly reported as not dispatched")
            },
        )
    }

    @Test
    fun identityAliasesTrackMergesAndKeepSameNameAmbiguity() {
        val store = DouyinWebExecutor.IdentityStore()
        store.ingestIdentityJson("""[{"uid":"1","nickname":"同名","remark_name":"备注","unique_id":"handle"},{"uid":"2","nickname":"同名"}]""")
        assertEquals(MatchStatus.AMBIGUOUS, store.matchUser("同名").status)
        assertEquals("remark_name", store.matchUser("备注").source)
        store.ingestIdentityJson("""[{"uid":"1","nickname":"新名字"}]""")
        assertEquals(setOf("2"), store.userIdsForLabel("同名"))
        assertEquals("1", store.matchUser("新名字").platformUserId)
        assertEquals("1", store.matchUser("handle").platformUserId)
        assertTrue(store.ingestGroupRecord("123456789012345", "旧群名"))
        assertTrue(store.ingestGroupRecord("123456789012345", "新群名"))
        assertEquals(MatchStatus.NOT_OBSERVED, store.matchGroup("旧群名").status)
        assertEquals(setOf("123456789012345"), store.groupIdsForLabel("新群名"))
    }
}
