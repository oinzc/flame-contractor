package io.github.oinzc.flamecontractor.execution

import android.annotation.SuppressLint
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.platform.app.InstrumentationRegistry
import io.github.oinzc.flamecontractor.core.selectors.SelectorBundle
import io.github.oinzc.flamecontractor.data.db.ContractTargetEntity
import io.github.oinzc.flamecontractor.data.db.JobStatus
import io.github.oinzc.flamecontractor.data.db.StickerObservation
import io.github.oinzc.flamecontractor.domain.AuthProbeOutcome
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 仅加载本地 HTML，禁止网络。所有聊天、点击和回执均为离线模拟。 */
class ChatLookupWebViewTest {
    private val bundle = SelectorBundle.defaults()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val target = ContractTargetEntity(nicknameSnapshot = "原名", platformUserId = "u1")

    @SuppressLint("SetJavaScriptEnabled")
    private fun fixture(html: String, test: suspend (DouyinWebExecutor.SessionHandle) -> Unit) = runBlocking {
        val ready = CompletableDeferred<Unit>()
        val view = withContext(Dispatchers.Main) {
            WebView(context).apply {
                settings.blockNetworkLoads = true
                settings.javaScriptEnabled = true
                layout(0, 0, 1080, 1600)
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        if (request.url.path !in setOf("/same.png", "/other.png", "/draft.png")) return null
                        val image = """<svg xmlns="http://www.w3.org/2000/svg" width="20" height="20"><circle r="8" cx="10" cy="10"/></svg>"""
                        return WebResourceResponse("image/svg+xml", "UTF-8", image.byteInputStream())
                    }

                    override fun onPageFinished(view: WebView, url: String) { ready.complete(Unit) }
                }
                loadDataWithBaseURL(
                    "https://offline-fixture.douyin.com/chat",
                    """<!doctype html><meta charset="utf-8"><style>
                        .conversationConversationListwrapper { height:200px; overflow-y:auto }
                        .conversationConversationItemwrapper { height:40px }
                    </style><body>$html</body>""",
                    "text/html", "UTF-8", null,
                )
            }
        }
        val store = DouyinWebExecutor.IdentityStore()
        val bridge = DouyinWebExecutor.FlameBridge(store, this)
        try {
            withTimeout(60_000) {
                ready.await()
                val session = DouyinWebExecutor.SessionHandle(
                    view, store, bridge, AtomicReference(null), AtomicReference(null), true, "fixture",
                )
                session.cachedIdentitiesLoaded = true
                session.warmedUp = true
                session.pageFinished.set(true)
                store.ingestIdentityJson("""[{"uid":"u1","remark_name":"甲","nickname":"新名"}]""")
                test(session)
            }
        } finally {
            bridge.clearAll()
            withContext(Dispatchers.Main) { view.destroy() }
        }
    }

    private suspend fun WebView.eval(script: String): String {
        val result = CompletableDeferred<String>()
        withContext(Dispatchers.Main) { evaluateJavascript(script) { result.complete(it) } }
        return result.await()
    }

    private fun row(title: String) = """<div class="conversationConversationItemwrapper">
        <span class="conversationConversationItemtitle" onclick="openChat(this)">$title</span></div>"""

    private val header = """
        <div class="RightPanelHeadertitleContainer" id="header">旧面板</div>
        <script>
        window.clicks=0;
        function openChat(el) {
          window.clicks++;
          document.getElementById('header').textContent=el.textContent;
        }
        </script>
    """

    private val textFixture = """
        <div id="rows">
          <div class="messageMessageBoxmessageBox" id="old">
            <span class="timeLayout" id="stamp"></span><div class="contentBox isFromMe">甲乙</div>
          </div>
          <div class="messageMessageBoxmessageBox" hidden id="hiddenRow">
            <div class="contentBox isFromMe">甲乙</div>
          </div>
        </div>
        <div data-slate-editor="true" contenteditable="true" id="draft" style="min-height:30px">甲乙</div>
        <button class="e2e-send-msg-bt" onclick="window.clicks++; draft.innerText=''">发送</button>
        <script>
          window.clicks=0;
          function appendRow(text, own=true) {
            var div=document.createElement('div');
            div.className='messageMessageBoxmessageBox';
            div.innerHTML='<div class="contentBox '+(own ? 'isFromMe' : '')+'">'+text+'</div>';
            rows.appendChild(div);
          }
        </script>
    """

    @Test fun textConfirmationRejectsHistoryPartialMatchesAndHiddenRows() = fixture(header + textFixture) { session ->
        val view = session.webView
        val check = DouyinJsScripts.buildSampleTextConfirmJs(bundle, "甲乙")
        suspend fun sample() = JSONObject(view.eval(check))
        suspend fun matched() = sample().getBoolean("outgoingTextMatched")

        view.eval("old.dataset.messageId='prior'; old.insertAdjacentHTML('beforeend','<span class=sendFailed>历史提示</span>')")
        assertTrue(JSONObject(view.eval(DouyinJsScripts.buildSampleTextConfirmJs(bundle, "甲乙", true))).getBoolean("baselineReady"))
        view.eval("appendRow('甲乙')")
        assertTrue(JSONObject(view.eval(DouyinJsScripts.buildClickSendButtonJs(bundle, "甲乙"))).getBoolean("clicked"))
        assertFalse(sample().getBoolean("failureMarkerHit"))
        assertTrue(sample().getBoolean("editorEmpty"))
        assertFalse(matched())
        view.eval("stamp.innerText='10:00'; hiddenRow.hidden=false")
        assertFalse(matched())
        view.eval("old.querySelector('.sendFailed').remove(); rows.prepend(old.cloneNode(true))")
        assertFalse(matched())
        view.eval("appendRow('甲乙'); rows.lastChild.dataset.messageId='prior'")
        assertFalse(matched())
        view.eval("appendRow('甲乙', false); appendRow('前缀甲乙')")
        assertFalse(matched())
        view.eval("appendRow('甲乙'); rows.lastChild.style.opacity='0'")
        assertFalse(matched())
        view.eval("appendRow('甲 乙&#8203;'); rows.lastChild.setAttribute('aria-busy','true')")
        assertFalse(matched())
        view.eval("rows.lastChild.removeAttribute('aria-busy')")
        assertTrue(matched())
        view.eval("window.__flameNetEvents=[{t:Date.now(), path:'/v1/message/send', status:0}]")
        assertFalse(matched())
        view.eval("window.__flameNetEvents[0].status=200")
        assertTrue(matched())
        view.eval("window.__flameNetEvents[0].status=-1")
        assertTrue(sample().getBoolean("failureMarkerHit"))
        view.eval("window.__flameNetEvents=[]; rows.lastChild.innerHTML+='<span class=sendFailed>失败</span>'")
        assertTrue(sample().getBoolean("failureMarkerHit"))
        view.eval("document.getElementById('header').innerText='切换会话'")
        assertEquals("null", view.eval(check))
        assertEquals("1", view.eval("window.clicks"))
    }

    @Test fun editedDraftBlocksTextClickEvenAfterSuccessfulPreflight() = fixture(header + textFixture) { session ->
        val view = session.webView
        val verify = DouyinJsScripts.buildVerifyEditorTextAndSendReadyJs(bundle, "甲乙")
        assertTrue(JSONObject(view.eval(verify)).getBoolean("textMatched"))
        assertTrue(JSONObject(view.eval(DouyinJsScripts.buildSampleTextConfirmJs(bundle, "甲乙", true))).getBoolean("baselineReady"))
        view.eval("draft.innerText='前缀甲乙'")
        assertFalse(JSONObject(view.eval(verify)).getBoolean("textMatched"))
        assertFalse(JSONObject(view.eval(DouyinJsScripts.buildClickSendButtonJs(bundle, "甲乙"))).getBoolean("clicked"))
        view.eval("draft.innerText='甲乙'; document.getElementById('header').innerText='切换会话'")
        assertFalse(JSONObject(view.eval(DouyinJsScripts.buildClickSendButtonJs(bundle, "甲乙"))).getBoolean("clicked"))
        assertEquals("0", view.eval("window.clicks"))
    }

    @Test fun offscreenTextFlowDoesNotPromoteAClearedDraftToSuccess() =
        runTextFlow(renderBubble = false, expected = JobStatus.UNKNOWN_REQUIRES_REVIEW)

    @Test fun offscreenTextFlowAcceptsAStableNewOutgoingBubble() =
        runTextFlow(renderBubble = true, expected = JobStatus.SUCCEEDED)

    private fun runTextFlow(renderBubble: Boolean, expected: JobStatus) = fixture(
        header + """<div class="conversationConversationListwrapper">${row("甲")}</div>""" +
            textFixture + """
            <script>
              draft.innerText='';
              window.dispatches=0;
              document.querySelector('button').onclick=function() {
                window.dispatches++;
                draft.innerText='';
                stamp.innerText='刚刚';
                window.__flameNetEvents=[{t:Date.now(), path:'/v1/message/send', status:200}];
                if ($renderBubble) appendRow('甲乙');
              };
            </script>
            """,
    ) { session ->
        val executor = DouyinWebExecutor(context)
        val stages = mutableListOf<String>()
        val result = executor.sendTextInSession(
            session, target, "甲乙",
            onStageSending = { stages += "sending" },
            onStageConfirming = {
                assertEquals("0", session.webView.eval("window.dispatches"))
                stages += "confirming"
            },
        )
        assertEquals(result.summaryDetail, expected, result.jobStatus)
        assertNull(result.stickerObservation)
        assertEquals("1", session.webView.eval("window.dispatches"))
        assertEquals(listOf("sending", "confirming"), stages)
    }

    @Test fun historyTimeAndHiddenMediaCannotCreateOutgoingEvidence() = fixture(
        header + """
        <div id="history">
          <div class="messageMessageBoxmessageBox">
            <span id="clock" class="timeLayout"></span>
            <div class="contentBox isFromMe"><img width="20" height="20" src="old.png"></div>
          </div>
        </div>
        <script>
          function mediaRow(name) {
            var row = document.createElement('div');
            row.className = 'messageMessageBoxmessageBox';
            row.innerHTML = '<div class="contentBox isFromMe"><img width="20" height="20" src="'+name+'.png"></div>';
            return row;
          }
        </script>
        """,
    ) { session ->
        val view = session.webView
        val script = DouyinJsScripts.buildSampleOutgoingMediaMultisetJs(bundle, captureBaseline = true)
        val afterClick = DouyinJsScripts.buildSampleOutgoingMediaMultisetJs(bundle, netSinceEpochMs = 1L)
        suspend fun signatures(source: String = afterClick): Map<String, Int> {
            val raw = JSONObject(view.eval(source)).getJSONArray("signatures")
            return SendConfirmer.toMultiset(List(raw.length()) { raw.getString(it) })
        }
        val before = signatures(script)
        assertEquals(1, before.values.sum())
        view.eval("document.getElementById('clock').innerText='刚刚'")
        assertEquals(0, SendConfirmer.diffMediaMultiset(before, signatures()))
        view.eval("var ghost=mediaRow('hidden'); ghost.style.opacity='0'; document.getElementById('history').append(ghost)")
        assertEquals(0, SendConfirmer.diffMediaMultiset(before, signatures()))
        view.eval("document.getElementById('history').prepend(mediaRow('loaded'))")
        assertEquals(0, SendConfirmer.diffMediaMultiset(before, signatures()))
        view.eval("document.getElementById('history').append(mediaRow('old'))")
        assertEquals(1, SendConfirmer.diffMediaMultiset(before, signatures()))
        view.eval("document.getElementById('history').lastChild.style.visibility='hidden'")
        assertEquals(0, SendConfirmer.diffMediaMultiset(before, signatures()))
        view.eval("document.getElementById('header').innerText='切换会话'")
        assertEquals("null", view.eval(afterClick))
        assertFalse(JSONObject(view.eval(DouyinJsScripts.buildClickSendButtonJs(bundle))).getBoolean("clicked"))
        view.eval("delete window.__flameMediaBefore")
        assertEquals("null", view.eval(afterClick))
    }

    @Test fun imageModalRespectsChatChangesEvenIfItsBackgroundIsHidden() = fixture(
        """<section id="chat" aria-hidden="true">""" + header + """
            <div class="messageMessageBoxmessageBox" id="photo">
              <div class="contentBox isFromMe"><img width="20" height="20" src="first.png"></div>
            </div>
          </section>
          <div class="semi-modal"><button class="primary" onclick="postPhoto(this)">发送</button></div>
          <script>
            function postPhoto(button) {
              window.clicks++;
              button.parentElement.remove();
              chat.removeAttribute('aria-hidden');
              var copy=photo.cloneNode(true);
              copy.removeAttribute('id');
              copy.querySelector('img').src='second.png';
              chat.append(copy);
            }
          </script>
        """,
    ) { session ->
        val view = session.webView
        val baseline = DouyinJsScripts.buildSampleOutgoingMediaMultisetJs(bundle, captureBaseline = true)
        val click = DouyinJsScripts.buildClickImageModalSendJs(bundle)
        val after = DouyinJsScripts.buildSampleOutgoingMediaMultisetJs(bundle, netSinceEpochMs = 1L)
        assertTrue(JSONObject(view.eval(baseline)).getBoolean("modalVisible"))
        view.eval("document.getElementById('header').innerText='其他会话'")
        assertFalse(JSONObject(view.eval(click)).getBoolean("clicked"))
        assertEquals("0", view.eval("window.clicks"))
        view.eval("document.getElementById('header').innerText='旧面板'")
        assertTrue(JSONObject(view.eval(baseline)).getBoolean("modalVisible"))
        assertTrue(JSONObject(view.eval(click)).getBoolean("clicked"))
        assertEquals("1", view.eval("window.clicks"))
        val sample = JSONObject(view.eval(after))
        assertFalse(sample.getBoolean("modalVisible"))
        assertEquals(1, sample.getJSONArray("remoteSignatures").length())
        assertEquals("second.png", sample.getJSONArray("remoteSignatures").getString(0))
    }

    @Test fun repeatedStickerConfirmsOnlyTheNewBubble() =
        runStickerFlow("addBubble()", JobStatus.SUCCEEDED, expectedPublishClicks = 0)

    @Test fun recycledIdenticalStickerRowHasNoNetGrowth() = runStickerFlow(
        "addBubble(); oldMedia.remove();",
        JobStatus.UNKNOWN_REQUIRES_REVIEW,
        expectedPublishClicks = 0,
        expectedObservation = StickerObservation.NO_GROWTH,
    )

    // 模拟页面在本次点击内创建本地消息，随后给同一 clientId 分配服务端身份。
    // 不向页面写入真实登录态。标题节点保持不变，以便单独验证同名会话切换。
    private val stickerIdentityFixture = """
        <script>
        Object.defineProperty(window, 'localStorage', {
          value: {getItem: key => key === 'user_info' ? '{"uid":"101","sec_uid":"fixture-self"}' : null}
        });
        const chat = {
          id:'0:1:101:202', type:1, toParticipantUserId:'202',
          userInfo:{userId:'101', secUid:'fixture-self'},
          lastMessage:{clientId:'earlier', serverId:'501', conversationId:'0:1:101:202', flightStatus:4}
        };
        const panelTitle = document.getElementById('header');
        panelTitle['__reactProps' + String.fromCharCode(36) + 'fixture'] = {conversation:chat};
        oldMedia.dataset.messageId = 'earlier';
        function createLocal() {
          chat.lastMessage = {
            clientId:'current', serverId:'0', conversationId:chat.id, conversationType:chat.type,
            sender:'101', secSender:'fixture-self', isFromMe:true, source:5, createdAt:new Date(),
            flightStatus:2, serverStatus:0, visible:true, isRecalled:false
          };
        }
        function acceptLocal() {
          chat.lastMessage.flightStatus=3;
          chat.lastMessage.serverId='502';
        }
        function showLocal(acceptLater=true) {
          addBubble();
          const bubble = oldMedia.nextElementSibling;
          bubble.dataset.messageId = chat.lastMessage.clientId;
          oldMedia.remove();
          if (acceptLater) setTimeout(acceptLocal, 100);
          window.__flameNetEvents=[{t:Date.now(),path:'/v1/message/send',status:200}];
        }
        </script>
    """

    @Test fun repeatedStickerSurvivesOldRowRemovalWhenClickAndServerIdentityAgree() = runStickerFlow(
        "createLocal(); showLocal();",
        JobStatus.SUCCEEDED,
        expectedPublishClicks = 0,
        identified = true,
    )

    @Test fun wrongAccountOrDifferentRecipientBeforeDispatchNeverClicksTheSticker() =
        fixture(stickerPage("createLocal(); showLocal()")) { session ->
            val executor = DouyinWebExecutor(context)
            val wrongAccount = executor.sendStickerInSession(session, target.copy(accountId = "other"), "测试表情")
            assertEquals(JobStatus.FAILED_TERMINAL, wrongAccount.jobStatus)
            assertEquals("0", session.webView.eval("window.clicks"))
            session.identityStore.ingestIdentityJson("""[{"sec_uid":"u1","uid":"202","remark_name":"甲"}]""")
            assertEquals("fixture-self", executor.checkAuthAndIdentity(session, timeoutMs = 4_000L).selfUid)
            val switched = executor.sendStickerInSession(
                session, target, "测试表情",
                onStageConfirming = { session.webView.eval("chat.id='0:1:101:303'; chat.toParticipantUserId='303'") },
            )
            assertEquals(JobStatus.FAILED_TERMINAL, switched.jobStatus)
            assertEquals("0", session.webView.eval("pickClicks + publishClicks"))
        }

    private fun checkStickerEvidence(
        before: String = "",
        onPick: String = "createLocal(); showLocal(false)",
        after: String = "acceptLocal()",
        groupId: String? = null,
        selfUid: String? = "fixture-self",
        historySettled: Boolean = true,
        verify: (StickerPollSample) -> Unit,
    ) = fixture(stickerPage(onPick)) { session ->
        val view = session.webView
        view.eval("$before; true")
        val peer = if (groupId == null) "202" else null
        val baseline = view.eval(DouyinJsScripts.buildStickerBaselineJs(bundle, selfUid, peer, groupId, historySettled))
        assertEquals("m1", JSONObject(baseline).getJSONArray("signatures").getString(0))
        val stamp = System.currentTimeMillis()
        val click = view.eval(DouyinJsScripts.buildClickStickerJs(bundle, "测试表情", clickWallMs = stamp))
        assertTrue(JSONObject(click).getBoolean("clicked"))
        view.eval("$after; true")
        assertEquals("null", view.eval(DouyinJsScripts.buildStickerPollJs(bundle, stamp - 1)))
        val poll = view.eval(DouyinJsScripts.buildStickerPollJs(bundle, stamp))
        for (data in listOf(baseline, poll)) {
            assertFalse(listOf("same.png", "fixture-self", "0:1:", "earlier", "current", "501", "502").any { it in data })
        }
        val sample = SendConfirmer.stickerPollSample(ExecJson.parseObjectOrNull(poll))
        assertFalse(sample.sampleMissing)
        assertTrue(sample.blocksDraftPublish)
        verify(sample)
        assertEquals("1", view.eval("pickClicks"))
        assertEquals("0", view.eval("publishClicks"))
    }

    @Test fun groupIdentityAndServerAckAreCheckedAgainstTheClickedMessage() {
        checkStickerEvidence(
            before = "chat.id='0:2:707'; chat.type=2; chat.shortId='707'; chat.lastMessage.conversationId=chat.id",
            groupId = "707",
        ) { assertTrue(it.verifiedReplacement) }
        checkStickerEvidence(after = "") { assertTrue(it.pending) }
        checkStickerEvidence(after = "chat.lastMessage.flightStatus=-2") { assertTrue(it.failureMarkerHit) }
        checkStickerEvidence(after = "acceptLocal(); chat.lastMessage.serverId='501'") { assertFalse(it.verifiedReplacement) }
    }

    @Test fun historyRedrawsUnboundAndMismatchedMessagesNeverSupplyReplacementEvidence() {
        checkStickerEvidence(historySettled = false) { assertFalse(it.verifiedReplacement) }
        // chat 存在但 selfUid 缺失时，基线与点击护栏必须在点击前拦截（零点击）
        fixture(stickerPage("createLocal(); showLocal(false)")) { session ->
            val view = session.webView
            val baseline = JSONObject(view.eval(DouyinJsScripts.buildStickerBaselineJs(bundle, null, "202", null, true)))
            assertTrue(baseline.getBoolean("identityMismatch"))
            val click = JSONObject(view.eval(DouyinJsScripts.buildClickStickerJs(bundle, "测试表情", clickWallMs = System.currentTimeMillis())))
            assertFalse(click.getBoolean("clicked"))
            assertEquals("0", view.eval("pickClicks"))
        }
        checkStickerEvidence(before = "oldMedia.removeAttribute('data-message-id')") { assertFalse(it.verifiedReplacement) }
        checkStickerEvidence(onPick = "createLocal(); oldMedia.dataset.messageId='current'") {
            assertFalse(it.verifiedReplacement)
        }
        checkStickerEvidence(onPick = "", after = "createLocal(); showLocal(false); acceptLocal()") {
            assertFalse(it.verifiedReplacement)
        }
        for (change in listOf("source=2", "createdAt=new Date(1)", "sender='303'", "toUserId='404'", "isFromMe=false")) {
            checkStickerEvidence(onPick = "createLocal(); chat.lastMessage.$change; showLocal(false)") {
                assertFalse(it.verifiedReplacement)
            }
        }
        checkStickerEvidence(after = "acceptLocal(); document.querySelector('[data-message-id] img').src='other.png'") {
            assertTrue(it.afterMultiset.isEmpty())
        }
    }

    @Test fun syncedOrStaleOutgoingMessagesCannotSupplyNetGrowth() {
        val add = "addBubble(); oldMedia.nextElementSibling.dataset.messageId='current';"
        for (change in listOf("source=1", "source=3", "createdAt=new Date(1)")) {
            checkStickerEvidence(
                onPick = "createLocal(); chat.lastMessage.$change; $add",
            ) { assertTrue(change, it.afterMultiset.isEmpty()) }
        }
        checkStickerEvidence(onPick = "createLocal(); $add", after = "acceptLocal(); chat.lastMessage.serverId='501'") {
            assertTrue(it.afterMultiset.isEmpty())
        }
        checkStickerEvidence(onPick = "createLocal(); $add", after = "acceptLocal(); chat.lastMessage.source=1") {
            assertEquals(mapOf("m1" to 2), it.afterMultiset)
        }
    }

    @Test fun differentSameNameConversationCannotConfirmEvenWithGrowth() = runStickerFlow(
        """
            chat.id='0:1:101:303'; chat.toParticipantUserId='303';
            createLocal(); addBubble(); oldMedia.nextElementSibling.dataset.messageId='other';
        """,
        JobStatus.UNKNOWN_REQUIRES_REVIEW,
        expectedPublishClicks = 0,
        expectedObservation = StickerObservation.SAMPLE_MISSING,
        identified = true,
    )

    @Test fun rotatingMessageIdsCannotConfirmOneStableSignature() = runStickerFlow(
        """
            addBubble();
            var sequence=0, bubble=oldMedia.nextElementSibling;
            bubble.dataset.messageId='first';
            setInterval(function() { bubble.dataset.messageId='next'+(++sequence); }, 100);
        """,
        JobStatus.UNKNOWN_REQUIRES_REVIEW,
        expectedPublishClicks = 0,
        expectedObservation = StickerObservation.UNSTABLE,
    )

    @Test fun unverifiedReplacementAlsoBlocksPublishingAnEmbeddedDraft() = runStickerFlow(
        """addBubble(); oldMedia.remove(); draft.innerHTML='<img width="20" height="20" src="same.png">';""",
        JobStatus.UNKNOWN_REQUIRES_REVIEW,
        expectedPublishClicks = 0,
        expectedObservation = StickerObservation.NO_GROWTH,
        onPublish = "window.__flameNetEvents=[{t:Date.now(),path:'/v1/message/send',status:503}]",
    )

    @Test fun disappearingBubbleBeforeFirstPollCannotTurnIntoADraftPublish() = runStickerFlow(
        """
            addBubble(); oldMedia.nextElementSibling.remove();
            draft.innerHTML='<img width="20" height="20" src="same.png">';
        """,
        JobStatus.UNKNOWN_REQUIRES_REVIEW,
        expectedPublishClicks = 0,
        expectedObservation = StickerObservation.NO_CANDIDATE,
        onPublish = "window.__flameNetEvents=[{t:Date.now(),path:'/v1/message/send',status:503}]",
    )

    @Test fun immediateIncomingRowLeavesNoOutgoingTailCandidate() = runStickerFlow(
        """
            addBubble();
            var incoming = document.createElement('div');
            incoming.className = 'messageMessageBoxmessageBox';
            incoming.textContent = '入站';
            oldMedia.nextElementSibling.after(incoming);
        """,
        JobStatus.UNKNOWN_REQUIRES_REVIEW,
        expectedPublishClicks = 0,
        expectedObservation = StickerObservation.NO_CANDIDATE,
    )

    @Test fun rebuiltHeaderInterruptsSamplingAndBlocksDraftPublish() = runStickerFlow(
        """
            draft.innerHTML='<img width="20" height="20" src="draft.png">';
            var title = document.getElementById('header');
            title.replaceWith(title.cloneNode(true));
        """,
        JobStatus.UNKNOWN_REQUIRES_REVIEW,
        expectedPublishClicks = 0,
        expectedObservation = StickerObservation.SAMPLE_MISSING,
    )

    @Test fun delayedFailureAfterStickerBubbleRemainsUnknown() = runStickerFlow(
        """
            addBubble();
            setTimeout(function () {
                window.__flameNetEvents=[{t:Date.now(),path:'/v1/message/send',status:503}];
            }, 1200);
        """,
        JobStatus.UNKNOWN_REQUIRES_REVIEW,
        expectedPublishClicks = 0,
        expectedObservation = StickerObservation.FAILURE_SIGNAL,
    )

    @Test fun stickerWithAnInFlightRequestCannotClickPublishAgain() = runStickerFlow(
        """
            draft.innerHTML='<img width="20" height="20" src="draft.png">';
            window.__flameNetEvents=[{t:Date.now(),path:'/v1/message/send',status:0}];
            addBubble();
        """,
        JobStatus.UNKNOWN_REQUIRES_REVIEW,
        expectedPublishClicks = 0,
        expectedObservation = StickerObservation.PENDING,
    )

    @Test fun successfulHttpResponseAloneCannotConfirmOrPublishAgain() = runStickerFlow(
        """
            draft.innerHTML='<img width="20" height="20" src="draft.png">';
            window.__flameNetEvents=[{t:Date.now(),path:'/v1/message/send',status:200}];
        """,
        JobStatus.UNKNOWN_REQUIRES_REVIEW,
        expectedPublishClicks = 0,
        expectedObservation = StickerObservation.SEND_HTTP_2XX,
    )

    @Test fun stickerInsertedOnlyAsADraftCanBePublishedOnce() = runStickerFlow(
        """draft.innerHTML='<img width="20" height="20" src="same.png">';""",
        JobStatus.SUCCEEDED,
        expectedPublishClicks = 1,
    )

    @Test fun failedDraftPublishReportsOnlyTheSecondConfirmation() = runStickerFlow(
        """draft.innerHTML='<img width="20" height="20" src="same.png">';""",
        JobStatus.UNKNOWN_REQUIRES_REVIEW,
        expectedPublishClicks = 1,
        expectedObservation = StickerObservation.FAILURE_SIGNAL,
        onPublish = """window.__flameNetEvents=[{t:Date.now(),path:'/v1/message/send',status:503}];""",
    )

    @Test fun expiredConfirmationWindowPreventsDraftPublish() = runStickerFlow(
        """draft.innerHTML='<img width="20" height="20" src="same.png">';""",
        JobStatus.UNKNOWN_REQUIRES_REVIEW,
        expectedPublishClicks = 0,
        expectedObservation = StickerObservation.NO_CANDIDATE,
        canDispatchFallbackClick = { false },
    )

    @Test fun preexistingDraftWrongDraftImageAndCanvasNeverPublish() {
        // 首击前已有草稿立即停止点击并转终态，零点击
        fixture(stickerPage("addBubble()", identified = false)) { session ->
            session.webView.eval("draft.innerText='未发出的草稿'")
            val res = DouyinWebExecutor(context).sendStickerInSession(session, target, "测试表情")
            assertEquals(JobStatus.FAILED_TERMINAL, res.jobStatus)
            assertEquals("0", session.webView.eval("pickClicks + publishClicks"))
        }
        // 首击放入无关图片或 canvas 时，补点发布必须拒绝
        runStickerFlow(
            """draft.innerHTML='<img width="20" height="20" src="other.png">';""",
            JobStatus.UNKNOWN_REQUIRES_REVIEW,
            expectedPublishClicks = 0,
            expectedObservation = StickerObservation.NO_CANDIDATE,
        )
        runStickerFlow(
            """draft.innerHTML='<canvas width="20" height="20"></canvas>';""",
            JobStatus.UNKNOWN_REQUIRES_REVIEW,
            expectedPublishClicks = 0,
            expectedObservation = StickerObservation.NO_CANDIDATE,
        )
    }

    @Test fun serverIdSwitchBackReferenceAndModelFailureAlwaysVetoConfirmation() {
        // P1-3: 同一 clientId 从正 serverId 502 变为另一正 serverId 503，即使后续稳定也整次锁死
        checkStickerEvidence(
            onPick = "createLocal(); showLocal(false)",
            after = "acceptLocal()",
        ) { assertTrue(it.verifiedReplacement) }

        fixture(stickerPage("createLocal(); showLocal(false)")) { session ->
            val view = session.webView
            val baseline = view.eval(DouyinJsScripts.buildStickerBaselineJs(bundle, "fixture-self", "202", null, true))
            assertEquals("m1", JSONObject(baseline).getJSONArray("signatures").getString(0))
            val stamp = System.currentTimeMillis()
            assertTrue(JSONObject(view.eval(DouyinJsScripts.buildClickStickerJs(bundle, "测试表情", clickWallMs = stamp))).getBoolean("clicked"))
            view.eval("acceptLocal()")
            val frame1 = SendConfirmer.stickerPollSample(ExecJson.parseObjectOrNull(view.eval(DouyinJsScripts.buildStickerPollJs(bundle, stamp))))
            assertTrue(frame1.verifiedReplacement)
            assertFalse(frame1.identityConflict)
            // 切换为另一互斥正 serverId 503
            view.eval("chat.lastMessage.serverId='503'; document.querySelector('[data-message-id]').dataset.messageId='503'")
            val frame2 = SendConfirmer.stickerPollSample(ExecJson.parseObjectOrNull(view.eval(DouyinJsScripts.buildStickerPollJs(bundle, stamp))))
            assertFalse(frame2.verifiedReplacement)
            assertTrue(frame2.identityConflict)
            assertTrue(frame2.afterMultiset.isEmpty())
            // 即使再恢复到 502 也保持整次锁定
            view.eval("chat.lastMessage.serverId='502'; document.querySelector('[data-message-id]').dataset.messageId='502'")
            val frame3 = SendConfirmer.stickerPollSample(ExecJson.parseObjectOrNull(view.eval(DouyinJsScripts.buildStickerPollJs(bundle, stamp))))
            assertFalse(frame3.verifiedReplacement)
            assertTrue(frame3.identityConflict)
        }

        // 新 P1-2: chat 存在但缺少实时 peerUid（如仅缓存识别）时，无论错友或正友均在点击前拦截（零点击）
        fixture(stickerPage("createLocal(); addBubble();", identified = true)) { session ->
            val executor = DouyinWebExecutor(context)
            session.identityStore.ingestIdentityJson(
                """[{"sec_uid":"u1","uid":"202","remark_name":"甲"}]""",
                fromCache = true,
            )
            assertEquals("fixture-self", executor.checkAuthAndIdentity(session, timeoutMs = 4_000L).selfUid)
            // 1) 同名错友 999：零点击，终态
            session.webView.eval("chat.id='0:1:101:999'; chat.toParticipantUserId='999';")
            val wrongPeerRes = executor.sendStickerInSession(session, target, "测试表情")
            assertEquals(JobStatus.FAILED_TERMINAL, wrongPeerRes.jobStatus)
            assertEquals("0", session.webView.eval("pickClicks + publishClicks"))
            // 2) 正确好友 202 但无实时 peerUid：同样在点击前拦截，不出现“先点击后必待核对”
            session.webView.eval("chat.id='0:1:101:202'; chat.toParticipantUserId='202';")
            val missingLiveRes = executor.sendStickerInSession(session, target, "测试表情")
            assertEquals(JobStatus.FAILED_TERMINAL, missingLiveRes.jobStatus)
            assertEquals("0", session.webView.eval("pickClicks + publishClicks"))
        }

        // 新 P1-2: 缺少 toParticipantUserId 但 chat.id 完整匹配实时身份时允许 exact 确认；
        // 微任务异步创建 lastMessage：1->2 净增成功，1->1 替换保持待核对，source=1 跨端同步与 Date(NaN) 均拒绝
        runStickerFlow(
            onPick = """
                Promise.resolve().then(function () {
                  createLocal();
                  addBubble();
                  oldMedia.nextElementSibling.dataset.messageId = 'current';
                  setTimeout(acceptLocal, 80);
                });
            """,
            expected = JobStatus.SUCCEEDED,
            expectedPublishClicks = 0,
            identified = true,
        )
        runStickerFlow(
            onPick = """
                Promise.resolve().then(function () {
                  createLocal();
                  showLocal(true);
                });
            """,
            expected = JobStatus.UNKNOWN_REQUIRES_REVIEW,
            expectedPublishClicks = 0,
            // showLocal 同时模拟了发送接口返回 200。只记下回执，不能靠它确认这次替换。
            expectedObservation = StickerObservation.SEND_HTTP_2XX,
            identified = true,
        )
        checkStickerEvidence(
            before = "delete chat.toParticipantUserId;",
            onPick = "createLocal(); showLocal(false);",
            after = "acceptLocal();",
        ) { assertTrue(it.verifiedReplacement) }
        checkStickerEvidence(
            onPick = "createLocal(); addBubble(); oldMedia.nextElementSibling.dataset.messageId='current';",
            after = "acceptLocal(); chat.lastMessage.createdAt = new Date(NaN);",
        ) {
            assertTrue(it.identityConflict)
            assertTrue(it.afterMultiset.isEmpty())
        }
        checkStickerEvidence(
            onPick = "createLocal(); addBubble(); oldMedia.nextElementSibling.dataset.messageId='current';",
            after = "acceptLocal(); chat.lastMessage.serverStatus=1;",
        ) {
            assertTrue(it.failureMarkerHit)
            assertFalse(it.verifiedReplacement)
            assertTrue(it.afterMultiset.isEmpty())
        }
    }

    @Test fun stickerCategoryNeverClicksStickerItemsAndBlocksRetryAfterTabClick() =
        fixture(stickerPage("addBubble()", identified = false)) { session ->
            val executor = DouyinWebExecutor(context)
            // 分类名与表情项同名但无真实分类标签控件时，只点一次表情，不双点
            val sameNameRes = executor.sendStickerInSession(
                session, target, stickerName = "测试表情", stickerCategory = "测试表情",
            )
            assertEquals(JobStatus.SUCCEEDED, sameNameRes.jobStatus)
            assertEquals("1", session.webView.eval("pickClicks"))

            // 存在真实分类 tab，但目标表情缺失时，因已点击面板控件，绝不返回 FAILED_RETRYABLE
            session.webView.eval("""
                pickClicks = 0;
                document.querySelector('.componentsemojiemojiPanel').insertAdjacentHTML(
                  'afterbegin',
                  '<div role="tablist"><button role="tab" id="catTab" onclick="window.tabClicks=(window.tabClicks||0)+1">收藏</button></div>'
                );
            """)
            val missAfterTab = executor.sendStickerInSession(
                session, target, stickerName = "不存在的表情", stickerCategory = "收藏",
            )
            assertEquals(JobStatus.UNKNOWN_REQUIRES_REVIEW, missAfterTab.jobStatus)
            assertEquals("1", session.webView.eval("window.tabClicks"))
            assertEquals("0", session.webView.eval("pickClicks"))
        }

    @Test fun multiRowRecyclingPureDraftReplacementAndQueryParamUrlsSucceedSafely() {
        // P1-6: 纯草稿首击 -> 补点发布绑定本地消息 -> 同款旧行回收确认成功
        runStickerFlow(
            onPick = """draft.innerHTML='<img width="20" height="20" src="same.png">';""",
            expected = JobStatus.SUCCEEDED,
            expectedPublishClicks = 1,
            onPublish = "createLocal(); showLocal();",
            identified = true,
        )

        // P2: 仅 CDN 查询参数不同时仍可规范化比对成功
        checkStickerEvidence(
            onPick = "createLocal(); showLocal(false); document.querySelector('[data-message-id] img').src='same.png?sig=v2';",
            after = "acceptLocal()",
        ) { assertTrue(it.verifiedReplacement) }

        // P2-8: 引用回复子树中的 isFromMe 与 data-message-id 不得误认为本人消息
        checkStickerEvidence(
            onPick = """
                createLocal();
                var inbound = document.createElement('div');
                inbound.className = 'messageMessageBoxmessageBox';
                inbound.dataset.messageId = 'inbound-row';
                inbound.innerHTML = '<div class="contentBox"><div class="quoteReply" data-message-id="current"><div class="contentBox isFromMe"><img width="20" height="20" src="same.png"></div></div><span>入站回复</span></div>';
                oldMedia.after(inbound);
            """,
            after = "acceptLocal()",
        ) {
            assertFalse(it.verifiedReplacement)
            assertTrue(it.afterMultiset.isEmpty())
        }
    }

    private fun stickerPage(
        onPick: String,
        onPublish: String = "addBubble()",
        identified: Boolean = true,
    ) = header + """
            <div class="conversationConversationListwrapper">${row("甲")}</div>
            <div class="messageMessageBoxmessageBox" id="oldMedia">
                <span class="sendFailed">历史失败</span>
                <div class="contentBox isFromMe"><img width="20" height="20" src="same.png"></div>
            </div>
            <div data-slate-editor="true" contenteditable="true" id="draft" style="min-height:30px"></div>
            <div class="componentsemojiemojiPanel">
              <button class="emojiEmojiItememojiItem" id="pick">
                <img width="20" height="20" src="same.png">
                <span class="emojiEmojiItememojiItemDesc">测试表情</span>
              </button>
            </div>
            <button class="e2e-send-msg-bt" onclick="publishClicks++; draft.innerText=''; $onPublish">发送</button>
            <script>
              var pickClicks=0, publishClicks=0;
              function addBubble() {
                var copy=oldMedia.cloneNode(true);
                copy.removeAttribute('id');
                copy.querySelector('.sendFailed').remove();
                oldMedia.after(copy);
              }
              pick.onclick=function() { pickClicks++; $onPick };
            </script>
        """ + if (identified) stickerIdentityFixture else ""

    private fun runStickerFlow(
        onPick: String,
        expected: JobStatus,
        expectedPublishClicks: Int,
        expectedObservation: StickerObservation? = null,
        onPublish: String = "addBubble()",
        identified: Boolean = false,
        canDispatchFallbackClick: (() -> Boolean)? = null,
    ) = fixture(stickerPage(onPick, onPublish, identified)) { session ->
        val executor = DouyinWebExecutor(context)
        if (identified) {
            session.identityStore.ingestIdentityJson("""[{"sec_uid":"u1","uid":"202","remark_name":"甲"}]""")
            assertEquals("fixture-self", executor.checkAuthAndIdentity(session, timeoutMs = 4_000L).selfUid)
            assertEquals("true", session.webView.eval("pick.querySelector('img').naturalWidth > 0"))
        }
        val result = executor.sendStickerInSession(
            session, target, "测试表情", canDispatchFallbackClick = canDispatchFallbackClick,
        )
        assertEquals("1", session.webView.eval("pickClicks"))
        assertEquals(expectedPublishClicks.toString(), session.webView.eval("publishClicks"))
        assertEquals(result.summaryDetail, expected, result.jobStatus)
        assertEquals(expectedObservation, result.stickerObservation)
        assertEquals(if (expected == JobStatus.SUCCEEDED) null else "unknown_outcome", result.attemptErrorCode("130"))
    }

    @Test fun searchRetriesOneResetAndOnlyOpensAnExactFullTitle() = fixture(
        header + """
        <input id="hidden" style="display:none" class="semi-input" type="text" placeholder="搜索">
        <input id="search" class="semi-input" type="text" placeholder="搜索">
        <div id="rows"></div>
        <div class="conversationConversationListwrapper">${row("乙")}</div>
        <script>
        let calls = 0;
        document.getElementById('search').oninput = function() {
          if (!this.value) return;
          if (++calls===1) { this.value=''; return; }
          document.getElementById('rows').innerHTML =
            '<div class="SearchPanelitembox" onclick="openChat(this)"><div class="SearchPanelitemtitle"><span class="SearchPanelitemsearch_highlight">甲</span>乙</div></div>' +
            '<div class="SearchPanelitembox" onclick="openChat(this)"><div class="SearchPanelitemtitle">甲</div></div>';
        };
        </script>
        """,
    ) { session ->
        val result = DouyinWebExecutor(context).repairTargetIdentityInSession(session, target)
        assertTrue(result.detail, result.repaired)
        assertEquals("u1", result.platformUserId)
        assertEquals("1", session.webView.eval("window.clicks"))
        assertEquals("2", session.webView.eval("calls"))
        assertEquals("\"\"", session.webView.eval("document.getElementById('hidden').value"))
    }

    @Test fun hiddenInputStaleQueryAndDuplicateSearchResultsNeverClick() = fixture(
        header + """
        <input type="text" placeholder="搜索" hidden>
        <div>甲</div>
        <div class="SearchPanelitembox" onclick="openChat(this)">甲</div>
        <div class="SearchPanelitembox" onclick="openChat(this)">甲</div>
        """,
    ) { session ->
        val view = session.webView
        val fill = DouyinJsScripts.buildFillSearchInputJs(bundle, "甲")
        val search = DouyinJsScripts.buildSearchAndOpenJs(bundle, "甲")
        assertFalse(JSONObject(view.eval(fill)).getBoolean("found"))
        view.eval("document.querySelector('input').hidden=false")
        assertTrue(JSONObject(view.eval(fill)).getBoolean("retained"))
        assertEquals(2, JSONObject(view.eval(search)).getInt("totalMatches"))
        view.eval("document.querySelector('input').value='乙'")
        assertFalse(JSONObject(view.eval(search)).getBoolean("queryMatches"))
        assertEquals("0", view.eval("window.clicks"))
    }

    @Test fun hiddenOldChatCannotProvideRowsTitleOrSearchInput() = fixture(
        """
        <section style="opacity:0">
          <input class="semi-input" type="text" placeholder="搜索">
          <div class="conversationConversationListwrapper">${row("甲")}${row("乙")}</div>
          <div class="RightPanelHeadertitleContainer">甲</div>
        </section>
        """ + header + """<div id="visible" class="conversationConversationListwrapper">${row("甲")}</div>""",
    ) { session ->
        val view = session.webView
        val fill = DouyinJsScripts.buildFillSearchInputJs(bundle, "甲")
        assertFalse(JSONObject(view.eval(fill)).getBoolean("found"))
        val state = DouyinJsScripts.buildReadConversationSyncStateJs(bundle)
        assertEquals(1, JSONObject(view.eval(state)).getInt("visibleRowCount"))
        val title = DouyinJsScripts.buildReadRightTitleJs(bundle)
        assertEquals("旧面板", JSONObject(view.eval(title)).getString("rawTitle"))
        assertTrue(DouyinWebExecutor(context).repairTargetIdentityInSession(session, target).repaired)
        assertEquals("1", view.eval("window.clicks"))
        view.eval("document.querySelector('section').style.opacity=1")
        assertFalse(JSONObject(view.eval(title)).getBoolean("found"))
        assertFalse(JSONObject(view.eval(state)).getBoolean("listFound"))
    }

    @Test fun delayedPageAtBottomCanSupplyRenamedTarget() = fixture(
        header + """
        <div id="list" class="conversationConversationListwrapper">
          ${(1..10).joinToString("") { row("测试$it") }}
        </div>
        <script>
        var list = document.getElementById('list');
        list.onscroll=function() {
          if (list.scrollTop+list.clientHeight < list.scrollHeight) return;
          list.onscroll=null;
          setTimeout(function(){list.insertAdjacentHTML('beforeend', ${JSONObject.quote(row("新名"))})},600);
        };
        </script>
        """,
    ) { session ->
        val result = DouyinWebExecutor(context).repairTargetIdentityInSession(session, target)
        assertTrue(result.detail, result.repaired)
        assertEquals("u1", result.platformUserId)
        assertEquals("1", session.webView.eval("window.clicks"))
    }

    @Test fun duplicateVisibleNamesAndIdentityConflictsBlockLookup() = fixture(
        header + """<div class="conversationConversationListwrapper">${row("甲")}${row("甲")}</div>""",
    ) { session ->
        val executor = DouyinWebExecutor(context)
        val duplicate = executor.repairTargetIdentityInSession(session, target)
        assertFalse(duplicate.repaired)
        assertTrue(duplicate.ambiguous)
        assertEquals("0", session.webView.eval("window.clicks"))
        session.webView.eval("document.querySelector('.conversationConversationItemwrapper').remove()")
        val mismatch = executor.repairTargetIdentityInSession(session, target.copy(nicknameSnapshot = "甲", platformUserId = "u2"))
        assertFalse(mismatch.repaired)
        assertEquals("0", session.webView.eval("window.clicks"))
    }

    @Test fun aReusedOldNameCannotCompeteWithTheCurrentUniqueRemark() = fixture(
        header + """<div class="conversationConversationListwrapper">${row("原名")}${row("甲")}</div>""",
    ) { session ->
        session.identityStore.ingestIdentityJson("""[{"uid":"u2","nickname":"原名"}]""")
        val result = DouyinWebExecutor(context).repairTargetIdentityInSession(session, target)
        assertTrue(result.detail, result.repaired)
        assertEquals("u1", result.platformUserId)
        assertEquals("\"甲\"", session.webView.eval("document.getElementById('header').textContent"))
        assertEquals("1", session.webView.eval("window.clicks"))
    }

    @Test fun staleRightTitleCannotValidateAnotherConversation() = fixture(
        header + """
        <div class="conversationConversationListwrapper">${row("甲")}</div>
        <script>
        document.getElementById('header').textContent='甲';
        document.querySelector('.conversationConversationItemtitle').onclick=function(){
          window.clicks++;
          setTimeout(function(){document.getElementById('header').textContent='乙'},120);
        };
        </script>
        """,
    ) { session ->
        val result = DouyinWebExecutor(context).repairTargetIdentityInSession(session, target)
        assertFalse(result.repaired)
        assertEquals("1", session.webView.eval("window.clicks"))
    }

    @Test fun searchPanelCanUseConversationRowsAndNeverClearsUnrelatedData() = fixture(
        header + """
        <input type="text" placeholder="搜索">
        <button aria-label="清空聊天记录" onclick="window.clicks+=100">清空</button>
        <div class="SearchPanel-results"></div>
        <div class="conversationConversationListwrapper">${row("乙")}</div>
        <script>
        document.querySelector('input').oninput=function(){
          document.querySelector('.SearchPanel-results').innerHTML=this.value ? ${JSONObject.quote(row("甲"))} : '';
        };
        </script>
        """,
    ) { session ->
        val result = DouyinWebExecutor(context).repairTargetIdentityInSession(session, target)
        assertTrue(result.detail, result.repaired)
        val clear = DouyinJsScripts.buildClearSearchInputIfNonEmptyJs(bundle)
        assertTrue(JSONObject(session.webView.eval(clear)).getBoolean("cleared"))
        assertEquals("1", session.webView.eval("window.clicks"))
    }

    @Test fun virtualListRecyclesFiveRowsWithoutSkippingSmallViewports() = fixture(
        header + """
        <div id="list" class="conversationConversationListwrapper">
          <div id="space" style="position:relative"></div>
        </div>
        <script>
        function resetList(count, wanted) {
          const list = document.getElementById('list'), space = document.getElementById('space');
          window.clicks=0;
          document.getElementById('header').textContent='旧面板';
          list.scrollTop=0;
          space.style.height=(count*40)+'px';
          list.onscroll=function() {
            const start = Math.floor(list.scrollTop/40);
            space.replaceChildren();
            for (let i=start; i<Math.min(count, start+5); i++) {
              const row = document.createElement('div');
              row.className='conversationConversationItemwrapper';
              row.style.cssText='position:absolute;left:0;top:'+(i*40)+'px;width:100%';
              const title=document.createElement('span');
              title.className='conversationConversationItemtitle';
              title.textContent=i===wanted ? '甲' : '测试'+i;
              title.onclick=function(){openChat(this)};
              row.appendChild(title);
              space.appendChild(row);
            }
          };
          list.onscroll();
        }
        </script>
        """,
    ) { session ->
        val executor = DouyinWebExecutor(context)
        for ((count, index) in listOf(5 to 4, 20 to 5, 50 to 47, 100 to 99)) {
            session.webView.eval("resetList($count,$index)")
            val result = executor.repairTargetIdentityInSession(session, target)
            assertTrue("size=$count index=$index ${result.detail}", result.repaired)
            assertEquals("u1", result.platformUserId)
            assertEquals("1", session.webView.eval("window.clicks"))
        }
    }

    @Test fun verificationAppearingDuringHydrationPreventsSuccess() = fixture(
        """<div class="conversationConversationListwrapper">${row("甲")}</div>""",
    ) { session ->
        val view = session.webView
        val probe = DouyinJsScripts.buildAuthAndSelfIdentityProbeJs(bundle)
        assertTrue(JSONObject(view.eval(probe)).getBoolean("loggedIn"))
        view.eval("""setTimeout(function() {
            document.body.insertAdjacentHTML('beforeend','<div class="uc-ui-verify_sms-verify_button">身份验证</div>');
        },350)""")
        val auth = DouyinWebExecutor(context).checkAuthAndIdentity(session, timeoutMs = 4_000L)
        assertEquals(AuthProbeOutcome.VERIFICATION_REQUIRED, auth.outcome)
    }

    @Test fun emptyListCannotPassSendPreflightAndCanRecover() = fixture(
        """<div class="conversationConversationListwrapper"></div>""",
    ) { session ->
        val executor = DouyinWebExecutor(context)
        val probe = DouyinJsScripts.buildAuthAndSelfIdentityProbeJs(bundle)
        assertEquals(0, JSONObject(session.webView.eval(probe)).getInt("conversationCount"))
        session.webView.eval("""setTimeout(function() {
            document.querySelector('.conversationConversationListwrapper').innerHTML=${JSONObject.quote(row("甲"))};
        },1400)""")
        val auth = executor.checkAuthAndIdentity(session, timeoutMs = 5_000L)
        assertEquals(AuthProbeOutcome.AUTHENTICATED, auth.outcome)
        assertEquals(1, JSONObject(session.webView.eval(probe)).getInt("conversationCount"))
    }
}
