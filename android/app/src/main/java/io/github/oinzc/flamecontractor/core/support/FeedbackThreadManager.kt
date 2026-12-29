package io.github.oinzc.flamecontractor.core.support

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 反馈工单协调管理器：统一处理提交入库、前台冷启动优先检查与短周期节流、后台低频静默同步、
 * 未读统计、通知触发与对话详情读取/追评。
 */
class FeedbackThreadManager(
    private val submitter: FeedbackSubmitter,
    private val store: FeedbackThreadStore,
    private val onNotifyReply: (issueNumber: Int, title: String, preview: String) -> Unit = { _, _, _ -> },
    private val onBackgroundScheduleChanged: (shouldSchedule: Boolean) -> Unit = {},
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    val threads: StateFlow<List<LocalFeedbackThread>> = store.threads
    val unreadCount: StateFlow<Int> = store.unreadCount

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val syncMutex = Mutex()
    private val scheduleLock = Any()
    private var lastReportedShouldSchedule: Boolean? = null

    @Volatile
    private var coldStartCheckPending: Boolean = true

    val isConfigured: Boolean
        get() = submitter.isConfigured

    fun hasTrackableOpenThreads(): Boolean =
        store.currentThreads().any { it.isTrackableOpen }

    fun shouldScheduleBackgroundSync(): Boolean =
        submitter.isConfigured && hasTrackableOpenThreads()

    fun reconcileBackgroundSchedule(forceNotify: Boolean = true) {
        val shouldSchedule = shouldScheduleBackgroundSync()
        val shouldNotify = synchronized(scheduleLock) {
            val changed = lastReportedShouldSchedule != shouldSchedule
            lastReportedShouldSchedule = shouldSchedule
            forceNotify || changed
        }
        if (shouldNotify) {
            onBackgroundScheduleChanged(shouldSchedule)
        }
    }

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
        reconcileBackgroundSchedule(forceNotify = false)
    }

    suspend fun syncIfDue(force: Boolean = false): FeedbackSyncResult? = syncInternal(
        force = force,
        onlyOpenThreads = false,
        allowColdStartPriority = !force,
    )

    suspend fun syncBackground(): FeedbackSyncResult? = syncInternal(
        force = false,
        onlyOpenThreads = true,
        allowColdStartPriority = false,
    )

    private fun selectTrackedThreads(onlyOpenThreads: Boolean): List<LocalFeedbackThread> {
        val base = store.currentThreads()
        return if (onlyOpenThreads) {
            base.filter { it.isTrackableOpen }
                .take(FeedbackSubmitter.MAX_SYNC_ITEMS)
        } else {
            base.filter { !it.threadToken.isNullOrBlank() }
                .sortedByDescending { if (it.state.equals("open", ignoreCase = true)) 1 else 0 }
                .take(FeedbackSubmitter.MAX_SYNC_ITEMS)
        }
    }

    private suspend fun syncInternal(
        force: Boolean,
        onlyOpenThreads: Boolean,
        allowColdStartPriority: Boolean,
    ): FeedbackSyncResult? {
        if (!submitter.isConfigured) return null
        if (selectTrackedThreads(onlyOpenThreads = onlyOpenThreads).isEmpty()) return null

        // 非强制同步遇到进行中的同步直接并发去重，避免重复发起并发网络请求。
        if (!force) {
            if (!syncMutex.tryLock()) {
                return null
            }
            return try {
                executeLockedSync(
                    force = false,
                    onlyOpenThreads = onlyOpenThreads,
                    allowColdStartPriority = allowColdStartPriority,
                )
            } finally {
                syncMutex.unlock()
            }
        }

        return syncMutex.withLock {
            executeLockedSync(
                force = true,
                onlyOpenThreads = onlyOpenThreads,
                allowColdStartPriority = false,
            )
        }
    }

    private suspend fun executeLockedSync(
        force: Boolean,
        onlyOpenThreads: Boolean,
        allowColdStartPriority: Boolean,
    ): FeedbackSyncResult? {
        val tracked = selectTrackedThreads(onlyOpenThreads = onlyOpenThreads)
        if (tracked.isEmpty()) return null

        val innerNow = clockMs()
        if (!force) {
            val lastAttempt = store.lastSyncAttemptAtEpochMs()
            val isColdStartAttempt = allowColdStartPriority && coldStartCheckPending
            val requiredIntervalMs = if (isColdStartAttempt) COLD_START_DEBOUNCE_MS else SYNC_THROTTLE_MS
            val elapsedMs = innerNow - lastAttempt
            if (lastAttempt > 0L && elapsedMs in 0L until requiredIntervalMs) {
                if (isColdStartAttempt) {
                    coldStartCheckPending = false
                }
                return null
            }
            if (isColdStartAttempt) {
                coldStartCheckPending = false
            }
        } else {
            coldStartCheckPending = false
        }

        store.markSyncAttempted(innerNow)
        _isSyncing.value = true
        return try {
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
                reconcileBackgroundSchedule(forceNotify = false)
                for (thread in newlyNotifiable) {
                    val preview = thread.latestOtherCommentPreview
                        ?.let(::stripMarkdownForPreview)
                        ?.takeIf { it.isNotBlank() }
                        ?: "收到新的回复，点击查看详情"
                    runCatching {
                        onNotifyReply(thread.issueNumber, thread.title, preview)
                    }
                }
            }
            result
        } finally {
            _isSyncing.value = false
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
                reconcileBackgroundSchedule(forceNotify = false)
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
        // 提交结果直接交给编辑器清理草稿，刷新时间线由页面的 onReplyPosted 触发。
        return submitter.postComment(
            issueNumber = issueNumber,
            threadToken = token,
            content = content,
            version = version,
            images = images,
            client = "android",
        )
    }

    fun markRead(issueNumber: Int) {
        store.markThreadRead(issueNumber)
    }

    fun removeThread(issueNumber: Int) {
        store.removeThread(issueNumber)
        reconcileBackgroundSchedule(forceNotify = false)
    }

    companion object {
        const val SYNC_THROTTLE_MS: Long = 3L * 60L * 1000L
        const val COLD_START_DEBOUNCE_MS: Long = 15L * 1000L
    }
}
