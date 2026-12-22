package io.github.oinzc.flamecontractor.execution

import android.annotation.SuppressLint
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.platform.app.InstrumentationRegistry
import io.github.oinzc.flamecontractor.core.selectors.SelectorBundle
import io.github.oinzc.flamecontractor.data.db.ContractTargetEntity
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
import org.junit.Assert.assertTrue
import org.junit.Test

/** 只读的本地 HTML。禁用所有网络加载，既不登录也不调用发送入口。 */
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
