package io.github.oinzc.flamecontractor.core.support

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 反馈工单协调管理器：统一处理提交入库、30 分钟节流静默同步、未读统计、通知触发与对话详情读取/追评。
 */
class FeedbackThreadManager(
    private val submitter: FeedbackSubmitter,
    private val store: FeedbackThreadStore,
    private val onNotifyReply: (issueNumber: Int, title: String, preview: String) -> Unit = { _, _, _ -> },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    val threads: StateFlow<List<LocalFeedbackThread>> = store.threads
    val unreadCount: StateFlow<Int> = store.unreadCount

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val syncMutex = Mutex()

    fun recordSubmitted(
        issueNumber: Int,
        threadToken: String?,
        title: String,
        kind: FeedbackKind,
        issueUrl: String?,
        createdAt: String?,
    ) {
        store.recordSubmitted(
            issueNumber = issueNumber,
            threadToken = threadToken,
            title = title,
            kind = kind,
            issueUrl = issueUrl,
            createdAt = createdAt,
        )
    }

    suspend fun syncIfDue(force: Boolean = false): FeedbackSyncResult? {
        if (!submitter.isConfigured) return null
        val tracked = store.currentThreads()
            .filter { !it.threadToken.isNullOrBlank() }
            .sortedByDescending { if (it.state == "open") 1 else 0 }
            .take(FeedbackSubmitter.MAX_SYNC_ITEMS)
        if (tracked.isEmpty()) return null

        val nowMs = clockMs()
        if (!force) {
            val lastAttempt = store.lastSyncAttemptAtEpochMs()
            if (lastAttempt > 0L && nowMs - lastAttempt < SYNC_THROTTLE_MS) {
                return null
            }
        }

        return syncMutex.withLock {
            val innerNow = clockMs()
            if (!force) {
                val lastAttempt = store.lastSyncAttemptAtEpochMs()
                if (lastAttempt > 0L && innerNow - lastAttempt < SYNC_THROTTLE_MS) {
                    return@withLock null
                }
            }
            store.markSyncAttempted(innerNow)
            _isSyncing.value = true
            try {
                val queryItems = tracked.mapNotNull { thread ->
                    val token = thread.threadToken?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    FeedbackSyncQueryItem(issueNumber = thread.issueNumber, threadToken = token)
                }
                val result = submitter.syncThreads(queryItems)
                if (result is FeedbackSyncResult.Success) {
                    val newlyNotifiable = store.applySyncSummaries(
                        summaries = result.items,
                        syncedAtEpochMs = clockMs(),
                    )
                    for (thread in newlyNotifiable) {
                        val preview = thread.latestOtherCommentPreview
                            ?.let(::stripMarkdownForPreview)
                            ?.takeIf { it.isNotBlank() }
                            ?: "收到新的回复，点击查看详情"
                        onNotifyReply(thread.issueNumber, thread.title, preview)
                    }
                }
                result
            } finally {
                _isSyncing.value = false
            }
        }
    }

    suspend fun fetchDetail(
        issueNumber: Int,
        readonlyFallback: Boolean = true,
        markAsRead: Boolean = true,
    ): FeedbackThreadFetchResult {
        val local = store.findThread(issueNumber)
        val token = local?.threadToken?.takeIf { it.isNotBlank() }
        val result = submitter.fetchThread(
            issueNumber = issueNumber,
            threadToken = token,
            readonly = token == null && readonlyFallback,
        )
        if (result is FeedbackThreadFetchResult.Success) {
            if (local != null) {
                store.applyFetchedDetail(result.detail, markAsRead = markAsRead)
            } else if (readonlyFallback) {
                store.recordReadOnlyFollow(result.detail)
            }
        }
        return result
    }

    suspend fun postReply(
        issueNumber: Int,
        content: String,
        version: String,
        images: List<FeedbackImageAttachment> = emptyList(),
    ): FeedbackCommentPostResult {
        val local = store.findThread(issueNumber)
        val token = local?.threadToken?.takeIf { it.isNotBlank() }
            ?: return FeedbackCommentPostResult.Failure("当前工单为只读查看模式，无法在此设备追评", retryable = false)
        val result = submitter.postComment(
            issueNumber = issueNumber,
            threadToken = token,
            content = content,
            version = version,
            images = images,
            client = "android",
        )
        if (result is FeedbackCommentPostResult.Success) {
            // 追评发送成功后顺手同步一次详情保持时间线与计数一致
            fetchDetail(issueNumber = issueNumber, readonlyFallback = false, markAsRead = true)
        }
        return result
    }

    fun markRead(issueNumber: Int) {
        store.markThreadRead(issueNumber)
    }

    fun removeThread(issueNumber: Int) {
        store.removeThread(issueNumber)
    }

    companion object {
        const val SYNC_THROTTLE_MS: Long = 30L * 60L * 1000L
    }
}
