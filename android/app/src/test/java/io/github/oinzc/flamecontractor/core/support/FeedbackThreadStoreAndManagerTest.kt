package io.github.oinzc.flamecontractor.core.support

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedbackThreadStoreAndManagerTest {

    @Test
    fun onlyDroppedThreadsClearTheirOwnDrafts() {
        val removed = mutableListOf<Int>()
        val store = FeedbackThreadStore(InMemoryFeedbackStorage(), onThreadRemoved = { removed += it })
        fun add(number: Int) {
            store.recordSubmitted(number, null, "测试", FeedbackKind.BUG, null, "same")
        }
        for (number in 1..FeedbackThreadStore.MAX_STORED_THREADS) add(number)
        add(2)
        assertTrue(removed.isEmpty())
        add(FeedbackThreadStore.MAX_STORED_THREADS + 1)
        assertEquals(listOf(1), removed)
        store.removeThread(2)
        store.removeThread(2)
        assertEquals(listOf(1, 2), removed)
    }

    private class InMemoryFeedbackStorage : FeedbackDraftStorage {
        private val strings = LinkedHashMap<String, String>()
        private val booleans = LinkedHashMap<String, Boolean>()

        override fun getString(key: String): String? = strings[key]

        override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
            booleans[key] ?: defaultValue

        override fun contains(key: String): Boolean =
            strings.containsKey(key) || booleans.containsKey(key)

        override fun edit(block: FeedbackDraftStorage.Editor.() -> Unit) {
            object : FeedbackDraftStorage.Editor {
                override fun putString(key: String, value: String) {
                    strings[key] = value
                }

                override fun putBoolean(key: String, value: Boolean) {
                    booleans[key] = value
                }

                override fun remove(key: String) {
                    strings.remove(key)
                    booleans.remove(key)
                }

                override fun clear() {
                    strings.clear()
                    booleans.clear()
                }
            }.apply(block)
        }
    }

    @Test
    fun `persists threads computes unread counts and prevents duplicate notifications`() {
        val storage = InMemoryFeedbackStorage()
        var nowMs = 1_000_000L
        val store = FeedbackThreadStore(storage = storage, clockMs = { nowMs })

        store.recordSubmitted(
            issueNumber = 30,
            threadToken = "tok-30",
            title = "[Bug] 续火问题",
            kind = FeedbackKind.BUG,
            issueUrl = "https://github.com/oinzc/flame-contractor/issues/30",
            createdAt = "2026-11-30T10:00:00Z",
        )
        assertEquals(1, store.currentThreads().size)
        assertEquals(0, store.unreadCount.value)

        // 只有用户自己追评（latestOtherCommentId=null）不得产生未读或通知
        val ownReplyNotifs = store.applySyncSummaries(
            listOf(
                FeedbackSyncSummary(
                    issueNumber = 30,
                    title = "[Bug] 续火问题",
                    state = "open",
                    locked = false,
                    commentCount = 1,
                    latestCommentId = 100L,
                    latestCommentRole = FeedbackAuthorRole.USER,
                    latestOtherCommentId = null,
                ),
            ),
            syncedAtEpochMs = nowMs + 1000L,
        )
        assertTrue(ownReplyNotifs.isEmpty())
        assertEquals(0, store.unreadCount.value)

        // 作者首次回复（id=201）：产生未读 1 且触发通知 1 次
        val firstNotifs = store.applySyncSummaries(
            listOf(
                FeedbackSyncSummary(
                    issueNumber = 30,
                    title = "[Bug] 续火问题",
                    state = "open",
                    locked = false,
                    commentCount = 2,
                    latestCommentId = 201L,
                    latestCommentRole = FeedbackAuthorRole.MAINTAINER,
                    latestOtherCommentId = 201L,
                    latestOtherCommentRole = FeedbackAuthorRole.MAINTAINER,
                    latestOtherCommentPreview = "请绑定续火花模板",
                    latestOtherCommentAt = "2026-11-30T10:15:00Z",
                ),
            ),
            syncedAtEpochMs = nowMs + 2000L,
        )
        assertEquals(1, firstNotifs.size)
        assertEquals(1, store.unreadCount.value)
        assertTrue(store.findThread(30)!!.hasUnread)

        // 相同 latestOtherCommentId 再次同步不得重复触发通知
        val repeatNotifs = store.applySyncSummaries(
            listOf(
                FeedbackSyncSummary(
                    issueNumber = 30,
                    title = "[Bug] 续火问题",
                    state = "open",
                    locked = false,
                    commentCount = 2,
                    latestCommentId = 201L,
                    latestCommentRole = FeedbackAuthorRole.MAINTAINER,
                    latestOtherCommentId = 201L,
                    latestOtherCommentRole = FeedbackAuthorRole.MAINTAINER,
                    latestOtherCommentPreview = "请绑定续火花模板",
                ),
            ),
            syncedAtEpochMs = nowMs + 3000L,
        )
        assertTrue(repeatNotifs.isEmpty())

        // 重新实例化 Store 验证持久化与未读状态不丢失
        val reloaded = FeedbackThreadStore(storage = storage, clockMs = { nowMs })
        assertEquals(1, reloaded.unreadCount.value)
        val thread = reloaded.findThread(30)
        assertNotNull(thread)
        assertEquals("tok-30", thread!!.threadToken)
        assertEquals("请绑定续火花模板", thread.latestOtherCommentPreview)

        // 标记已读后未读归零
        reloaded.markThreadRead(30)
        assertEquals(0, reloaded.unreadCount.value)
        assertFalse(reloaded.findThread(30)!!.hasUnread)
    }

    @Test
    fun `manager respects shortened throttle supports force sync and readonly follow`() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"ok":true,"items":[{"issueNumber":40,"title":"[Feature] 桌面组件","state":"open","locked":false,"commentCount":1,"latestCommentId":301,"latestCommentAt":"2026-11-30T11:00:00Z","latestCommentRole":"maintainer","latestCommentPreview":"已经内置在设置-外观里","latestOtherCommentId":301,"latestOtherCommentAt":"2026-11-30T11:00:00Z","latestOtherCommentRole":"maintainer","latestOtherCommentPreview":"已经内置在设置-外观里"}]}""",
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"ok":true,"items":[{"issueNumber":40,"title":"[Feature] 桌面组件","state":"open","locked":false,"commentCount":1,"latestCommentId":301,"latestCommentAt":"2026-11-30T11:00:00Z","latestCommentRole":"maintainer","latestCommentPreview":"已经内置在设置-外观里","latestOtherCommentId":301,"latestOtherCommentAt":"2026-11-30T11:00:00Z","latestOtherCommentRole":"maintainer","latestOtherCommentPreview":"已经内置在设置-外观里"}]}""",
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"ok":true,"issue":{"issueNumber":29,"issueUrl":"https://github.com/oinzc/flame-contractor/issues/29","title":"[Bug] 不自动续","kind":"bug","state":"open","locked":false,"canReply":false,"bodyText":"零点不自动续","images":[],"hasDiagnosticLog":true,"createdAt":"2026-11-28T08:15:28Z","updatedAt":"2026-11-30T11:05:00Z"},"comments":[{"id":401,"authorRole":"maintainer","authorLabel":"作者","bodyText":"下版本修复","images":[],"createdAt":"2026-11-30T11:05:00Z"}]}""",
                ),
        )
        server.start()
        try {
            var nowMs = 10_000_000L
            val notifications = mutableListOf<Triple<Int, String, String>>()
            val storage = InMemoryFeedbackStorage()
            val store = FeedbackThreadStore(storage = storage, clockMs = { nowMs })
            val submitter = FeedbackSubmitter(endpointProvider = { server.url("/v1/feedback").toString() })
            val manager = FeedbackThreadManager(
                submitter = submitter,
                store = store,
                onNotifyReply = { num, title, preview -> notifications.add(Triple(num, title, preview)) },
                clockMs = { nowMs },
            )

            manager.recordSubmitted(
                issueNumber = 40,
                threadToken = "tok-40",
                title = "[Feature] 桌面组件",
                kind = FeedbackKind.FEATURE,
                issueUrl = null,
                createdAt = "2026-11-30T10:50:00Z",
            )

            // 首次同步触发请求与通知
            val firstSync = manager.syncIfDue(force = false)
            assertTrue(firstSync is FeedbackSyncResult.Success)
            assertEquals(1, notifications.size)
            assertEquals(40, notifications[0].first)
            assertEquals(1, manager.unreadCount.value)

            // 节流窗口（3 分钟）内非强制同步被跳过
            nowMs += FeedbackThreadManager.SYNC_THROTTLE_MS - 30_000L
            assertNull(manager.syncIfDue(force = false))
            assertEquals(1, server.requestCount)

            // 超过 3 分钟后自动放行再次检查
            nowMs += 30_000L
            val secondSync = manager.syncIfDue(force = false)
            assertTrue(secondSync is FeedbackSyncResult.Success)
            assertEquals(2, server.requestCount)
            assertEquals(1, notifications.size)

            // 只读查看历史编号 #29
            val readonlyFetch = manager.fetchDetail(issueNumber = 29, readonlyFallback = true)
            assertTrue(readonlyFetch is FeedbackThreadFetchResult.Success)
            val followed = store.findThread(29)
            assertNotNull(followed)
            assertTrue(followed!!.isReadOnlyFollowed)
            assertFalse(followed.canReply)
            assertFalse(followed.hasUnread)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `cold start prioritizes one foreground check while keeping debounce and concurrent dedup`() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBodyDelay(150, TimeUnit.MILLISECONDS)
                .setBody(
                    """{"ok":true,"items":[{"issueNumber":66,"title":"未读提醒","state":"open","locked":false,"commentCount":1,"latestCommentId":601,"latestCommentAt":"2026-12-29T10:00:00Z","latestCommentRole":"maintainer","latestCommentPreview":"收到回复","latestOtherCommentId":601,"latestOtherCommentAt":"2026-12-29T10:00:00Z","latestOtherCommentRole":"maintainer","latestOtherCommentPreview":"收到回复"}]}""",
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"ok":true,"items":[{"issueNumber":66,"title":"未读提醒","state":"open","locked":false,"commentCount":2,"latestCommentId":602,"latestCommentAt":"2026-12-29T10:01:00Z","latestCommentRole":"maintainer","latestCommentPreview":"补充回复","latestOtherCommentId":602,"latestOtherCommentAt":"2026-12-29T10:01:00Z","latestOtherCommentRole":"maintainer","latestOtherCommentPreview":"补充回复"}]}""",
                ),
        )
        server.start()
        try {
            var nowMs = 50_000_000L
            val storage = InMemoryFeedbackStorage()
            val submitter = FeedbackSubmitter(endpointProvider = { server.url("/v1/feedback").toString() })

            // 第一个进程：记录工单并并发触发两次 syncIfDue，只应发出 1 次请求
            val firstManager = FeedbackThreadManager(
                submitter = submitter,
                store = FeedbackThreadStore(storage = storage, clockMs = { nowMs }),
                clockMs = { nowMs },
            )
            firstManager.recordSubmitted(
                issueNumber = 66,
                threadToken = "tok-66",
                title = "未读提醒",
                kind = FeedbackKind.BUG,
                issueUrl = null,
                createdAt = "2026-12-29T09:50:00Z",
            )
            val (r1, r2) = coroutineScope {
                val a = async(Dispatchers.IO) { firstManager.syncIfDue(force = false) }
                val b = async(Dispatchers.IO) { firstManager.syncIfDue(force = false) }
                a.await() to b.await()
            }
            assertEquals(1, listOfNotNull(r1, r2).size)
            assertEquals(1, server.requestCount)

            // 5 秒内重启（短于冷启动防抖 15 秒）：跳过不重复请求
            nowMs += 5_000L
            val debouncedColdStartManager = FeedbackThreadManager(
                submitter = submitter,
                store = FeedbackThreadStore(storage = storage, clockMs = { nowMs }),
                clockMs = { nowMs },
            )
            assertNull(debouncedColdStartManager.syncIfDue(force = false))
            assertEquals(1, server.requestCount)

            // 60 秒后冷启动（超过 15 秒防抖、短于 3 分钟节流）：优先触发一次检查
            nowMs += 60_000L
            val coldStartManager = FeedbackThreadManager(
                submitter = submitter,
                store = FeedbackThreadStore(storage = storage, clockMs = { nowMs }),
                clockMs = { nowMs },
            )
            val coldSync = coldStartManager.syncIfDue(force = false)
            assertTrue(coldSync is FeedbackSyncResult.Success)
            assertEquals(2, server.requestCount)
            assertEquals(1, coldStartManager.unreadCount.value)

            // 同进程内再过 60 秒（未满 3 分钟节流）：被常规节流拦住
            nowMs += 60_000L
            assertNull(coldStartManager.syncIfDue(force = false))
            assertEquals(2, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `background schedule callback tracks open tokened threads across submit close and remove`() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"ok":true,"issue":{"issueNumber":71,"title":"测试关闭","kind":"bug","state":"closed","locked":false,"canReply":false,"bodyText":"已解决","images":[],"hasDiagnosticLog":false,"createdAt":"2026-12-29T08:00:00Z","updatedAt":"2026-12-29T09:00:00Z"},"comments":[]}""",
                ),
        )
        server.start()
        try {
            val scheduleEvents = mutableListOf<Boolean>()
            val storage = InMemoryFeedbackStorage()
            val store = FeedbackThreadStore(storage = storage, clockMs = { 10_000_000L })
            val submitter = FeedbackSubmitter(endpointProvider = { server.url("/v1/feedback").toString() })
            val manager = FeedbackThreadManager(
                submitter = submitter,
                store = store,
                onBackgroundScheduleChanged = { scheduleEvents += it },
                clockMs = { 10_000_000L },
            )

            // 启动对账：无待跟踪反馈 -> false
            manager.reconcileBackgroundSchedule(forceNotify = true)
            assertEquals(listOf(false), scheduleEvents)

            // 提交带凭据工单 -> true
            manager.recordSubmitted(
                issueNumber = 71,
                threadToken = "tok-71",
                title = "测试关闭",
                kind = FeedbackKind.BUG,
                issueUrl = null,
                createdAt = "2026-12-29T08:00:00Z",
            )
            assertEquals(listOf(false, true), scheduleEvents)

            // 详情拉取发现工单已关闭 -> 自动转为 false
            val fetched = manager.fetchDetail(issueNumber = 71)
            assertTrue(fetched is FeedbackThreadFetchResult.Success)
            assertEquals(listOf(false, true, false), scheduleEvents)

            // 再提交一条新的未关闭工单 -> true；本地移除后 -> false
            manager.recordSubmitted(
                issueNumber = 72,
                threadToken = "tok-72",
                title = "待移除工单",
                kind = FeedbackKind.FEATURE,
                issueUrl = null,
                createdAt = "2026-12-29T09:30:00Z",
            )
            assertEquals(listOf(false, true, false, true), scheduleEvents)
            manager.removeThread(72)
            assertEquals(listOf(false, true, false, true, false), scheduleEvents)
        } finally {
            server.shutdown()
        }
    }
}
