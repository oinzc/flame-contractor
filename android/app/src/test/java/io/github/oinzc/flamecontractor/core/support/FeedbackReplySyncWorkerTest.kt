package io.github.oinzc.flamecontractor.core.support

import androidx.work.NetworkType
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedbackReplySyncWorkerTest {

    private class InMemoryStorage : FeedbackDraftStorage {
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
    fun `scheduler builds connected periodic request with expected interval flex and tag`() {
        val request = FeedbackReplySyncScheduler.buildPeriodicWorkRequest()
        val spec = request.workSpec
        assertEquals(NetworkType.CONNECTED, spec.constraints.requiredNetworkType)
        assertEquals(
            TimeUnit.MINUTES.toMillis(FeedbackReplySyncScheduler.SYNC_INTERVAL_MINUTES),
            spec.intervalDuration,
        )
        assertEquals(
            TimeUnit.MINUTES.toMillis(FeedbackReplySyncScheduler.SYNC_FLEX_MINUTES),
            spec.flexDuration,
        )
        assertTrue(request.tags.contains(FeedbackReplySyncScheduler.WORK_NAME))
    }

    @Test
    fun `worker skips network and cancels periodic work when no open tokened thread exists`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val storage = InMemoryStorage()
            val store = FeedbackThreadStore(storage = storage, clockMs = { 1_000_000L })
            val submitter = FeedbackSubmitter(endpointProvider = { server.url("/v1/feedback").toString() })
            var cancelCalls = 0
            val manager = FeedbackThreadManager(
                submitter = submitter,
                store = store,
                clockMs = { 1_000_000L },
            )

            // 1. 没有任何反馈记录
            assertEquals(
                FeedbackBackgroundSyncOutcome.SKIPPED_AND_CANCELLED,
                FeedbackReplySyncWorker.runBackgroundSync(manager) { cancelCalls++ },
            )
            assertEquals(1, cancelCalls)
            assertEquals(0, server.requestCount)

            // 2. 仅有只读关注（无 threadToken）记录
            store.recordReadOnlyFollow(
                FeedbackThreadDetail(
                    issue = FeedbackIssueDetail(
                        issueNumber = 12,
                        title = "只读工单",
                        state = "open",
                    ),
                ),
            )
            assertEquals(
                FeedbackBackgroundSyncOutcome.SKIPPED_AND_CANCELLED,
                FeedbackReplySyncWorker.runBackgroundSync(manager) { cancelCalls++ },
            )
            assertEquals(2, cancelCalls)
            assertEquals(0, server.requestCount)

            // 3. 仅有已关闭（state = closed）的带凭据记录
            store.recordSubmitted(
                issueNumber = 15,
                threadToken = "tok-15",
                title = "已关闭工单",
                kind = FeedbackKind.BUG,
                issueUrl = null,
                createdAt = "2026-12-01T10:00:00Z",
            )
            store.applySyncSummaries(
                listOf(
                    FeedbackSyncSummary(
                        issueNumber = 15,
                        title = "已关闭工单",
                        state = "closed",
                        locked = false,
                        commentCount = 1,
                    ),
                ),
            )
            assertFalse(manager.hasTrackableOpenThreads())
            assertEquals(
                FeedbackBackgroundSyncOutcome.SKIPPED_AND_CANCELLED,
                FeedbackReplySyncWorker.runBackgroundSync(manager) { cancelCalls++ },
            )
            assertEquals(3, cancelCalls)
            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `worker skips and cancels when feedback endpoint is not configured`() = runTest {
        val store = FeedbackThreadStore(storage = InMemoryStorage(), clockMs = { 1_000_000L })
        store.recordSubmitted(
            issueNumber = 66,
            threadToken = "tok-66",
            title = "未配置中转",
            kind = FeedbackKind.BUG,
            issueUrl = null,
            createdAt = "2026-12-01T10:00:00Z",
        )
        val manager = FeedbackThreadManager(
            submitter = FeedbackSubmitter(endpointProvider = { "" }),
            store = store,
            clockMs = { 1_000_000L },
        )
        var cancelCalls = 0
        assertEquals(
            FeedbackBackgroundSyncOutcome.SKIPPED_AND_CANCELLED,
            FeedbackReplySyncWorker.runBackgroundSync(manager) { cancelCalls++ },
        )
        assertEquals(1, cancelCalls)
    }

    @Test
    fun `worker syncs open tokened threads notifies once per comment and cancels after all close`() = runTest {
        val server = MockWebServer()
        // 第 1 次后台同步：#66 收到维护者回复 501（仍为 open）
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"ok":true,"items":[{"issueNumber":66,"title":"收不到回复通知","state":"open","locked":false,"commentCount":1,"latestCommentId":501,"latestCommentAt":"2026-12-29T09:00:00Z","latestCommentRole":"maintainer","latestCommentPreview":"收到，已在排查","latestOtherCommentId":501,"latestOtherCommentAt":"2026-12-29T09:00:00Z","latestOtherCommentRole":"maintainer","latestOtherCommentPreview":"收到，已在排查"}]}""",
                ),
        )
        // 第 2 次后台同步：仍是同一条评论 501，不得重复通知
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"ok":true,"items":[{"issueNumber":66,"title":"收不到回复通知","state":"open","locked":false,"commentCount":1,"latestCommentId":501,"latestCommentAt":"2026-12-29T09:00:00Z","latestCommentRole":"maintainer","latestCommentPreview":"收到，已在排查","latestOtherCommentId":501,"latestOtherCommentAt":"2026-12-29T09:00:00Z","latestOtherCommentRole":"maintainer","latestOtherCommentPreview":"收到，已在排查"}]}""",
                ),
        )
        // 第 3 次后台同步：维护者发出新回复 502 并关闭工单 -> 通知一次并取消后台周期任务
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"ok":true,"items":[{"issueNumber":66,"title":"收不到回复通知","state":"closed","locked":false,"commentCount":2,"latestCommentId":502,"latestCommentAt":"2026-12-29T10:00:00Z","latestCommentRole":"maintainer","latestCommentPreview":"已在新版本修复","latestOtherCommentId":502,"latestOtherCommentAt":"2026-12-29T10:00:00Z","latestOtherCommentRole":"maintainer","latestOtherCommentPreview":"已在新版本修复"}]}""",
                ),
        )
        server.start()
        try {
            var nowMs = 20_000_000L
            val notifications = mutableListOf<Triple<Int, String, String>>()
            val scheduleHistory = mutableListOf<Boolean>()
            var workerCancelCalls = 0
            val store = FeedbackThreadStore(storage = InMemoryStorage(), clockMs = { nowMs })
            val submitter = FeedbackSubmitter(endpointProvider = { server.url("/v1/feedback").toString() })
            val manager = FeedbackThreadManager(
                submitter = submitter,
                store = store,
                onNotifyReply = { num, title, preview -> notifications += Triple(num, title, preview) },
                onBackgroundScheduleChanged = { scheduleHistory += it },
                clockMs = { nowMs },
            )

            // 同时存在一条已关闭带凭据记录和一条未关闭带凭据记录：后台仅查询未关闭记录
            manager.recordSubmitted(
                issueNumber = 65,
                threadToken = "tok-65",
                title = "旧关闭工单",
                kind = FeedbackKind.BUG,
                issueUrl = null,
                createdAt = "2026-12-20T08:00:00Z",
            )
            store.applySyncSummaries(
                listOf(
                    FeedbackSyncSummary(
                        issueNumber = 65,
                        title = "旧关闭工单",
                        state = "closed",
                        locked = false,
                        commentCount = 1,
                    ),
                ),
            )
            manager.recordSubmitted(
                issueNumber = 66,
                threadToken = "tok-66",
                title = "收不到回复通知",
                kind = FeedbackKind.BUG,
                issueUrl = null,
                createdAt = "2026-12-29T08:00:00Z",
            )

            val firstOutcome = FeedbackReplySyncWorker.runBackgroundSync(manager) { workerCancelCalls++ }
            assertEquals(FeedbackBackgroundSyncOutcome.SYNCED, firstOutcome)
            assertEquals(0, workerCancelCalls)
            assertEquals(1, notifications.size)
            assertEquals(Triple(66, "收不到回复通知", "收到，已在排查"), notifications[0])
            assertEquals(1, manager.unreadCount.value)
            val firstReqBody = server.takeRequest().body.readUtf8()
            assertTrue(firstReqBody.contains("\"issueNumber\":66"))
            assertFalse(firstReqBody.contains("\"issueNumber\":65"))

            // 过 60 分钟后再次后台同步，相同评论 ID 501 不得重复通知
            nowMs += TimeUnit.MINUTES.toMillis(60)
            val secondOutcome = FeedbackReplySyncWorker.runBackgroundSync(manager) { workerCancelCalls++ }
            assertEquals(FeedbackBackgroundSyncOutcome.SYNCED, secondOutcome)
            assertEquals(0, workerCancelCalls)
            assertEquals(1, notifications.size)
            server.takeRequest()

            // 再过 60 分钟，维护者发新回复 502 并关闭工单 -> 通知新回复且自动取消周期调度
            nowMs += TimeUnit.MINUTES.toMillis(60)
            val thirdOutcome = FeedbackReplySyncWorker.runBackgroundSync(manager) { workerCancelCalls++ }
            assertEquals(FeedbackBackgroundSyncOutcome.SYNCED, thirdOutcome)
            assertEquals(2, notifications.size)
            assertEquals(Triple(66, "收不到回复通知", "已在新版本修复"), notifications[1])
            assertFalse(manager.hasTrackableOpenThreads())
            assertEquals(1, workerCancelCalls)
            assertEquals(false, scheduleHistory.last())
            server.takeRequest()

            // 后续如果再次被触发，直接跳过不发任何网络请求
            nowMs += TimeUnit.MINUTES.toMillis(60)
            val fourthOutcome = FeedbackReplySyncWorker.runBackgroundSync(manager) { workerCancelCalls++ }
            assertEquals(FeedbackBackgroundSyncOutcome.SKIPPED_AND_CANCELLED, fourthOutcome)
            assertEquals(3, server.requestCount)
        } finally {
            server.shutdown()
        }
    }
}
