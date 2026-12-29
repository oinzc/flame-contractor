package io.github.oinzc.flamecontractor.core.support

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
    fun `manager respects 30 minute throttle supports force sync and readonly follow`() = runTest {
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

            // 10 分钟内非强制同步被节流跳过
            nowMs += 10L * 60L * 1000L
            assertNull(manager.syncIfDue(force = false))
            assertEquals(1, server.requestCount)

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
}
