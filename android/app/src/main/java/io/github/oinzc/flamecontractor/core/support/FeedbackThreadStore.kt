package io.github.oinzc.flamecontractor.core.support

import android.content.Context
import io.github.oinzc.flamecontractor.core.support.SimpleJsonCodec.appendEscapedJsonString
import io.github.oinzc.flamecontractor.core.support.SimpleJsonCodec.asJsonArray
import io.github.oinzc.flamecontractor.core.support.SimpleJsonCodec.asJsonObject
import io.github.oinzc.flamecontractor.core.support.SimpleJsonCodec.optBoolean
import io.github.oinzc.flamecontractor.core.support.SimpleJsonCodec.optInt
import io.github.oinzc.flamecontractor.core.support.SimpleJsonCodec.optLong
import io.github.oinzc.flamecontractor.core.support.SimpleJsonCodec.optString
import java.time.Instant
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 本机已提交 / 已关注反馈工单持久化存储（纯 JVM 可测，零第三方 JSON 依赖）。
 */
class FeedbackThreadStore(
    private val storage: FeedbackDraftStorage,
    private val onThreadRemoved: (Int) -> Unit = {},
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val _threads = MutableStateFlow(loadPersistedThreads())
    val threads: StateFlow<List<LocalFeedbackThread>> = _threads.asStateFlow()

    private val _unreadCount = MutableStateFlow(countUnread(_threads.value))
    val unreadCount: StateFlow<Int> = _unreadCount.asStateFlow()

    fun currentThreads(): List<LocalFeedbackThread> = _threads.value

    fun findThread(issueNumber: Int): LocalFeedbackThread? =
        _threads.value.firstOrNull { it.issueNumber == issueNumber }

    fun lastSyncAttemptAtEpochMs(): Long {
        synchronized(lock) {
            return storage.getString(KEY_LAST_SYNC_MS)?.toLongOrNull() ?: 0L
        }
    }

    fun markSyncAttempted(nowMs: Long = clockMs()) {
        synchronized(lock) {
            storage.edit {
                putString(KEY_LAST_SYNC_MS, nowMs.toString())
            }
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
        if (issueNumber <= 0) return
        val nowIso = createdAt?.trim()?.takeIf { it.isNotEmpty() } ?: Instant.ofEpochMilli(clockMs()).toString()
        val cleanTitle = title.trim().ifEmpty { "[${kind.label}] 反馈 #$issueNumber" }
        val cleanToken = threadToken?.trim()?.takeIf { it.isNotEmpty() }

        synchronized(lock) {
            val current = _threads.value.toMutableList()
            val existingIdx = current.indexOfFirst { it.issueNumber == issueNumber }
            val updated = if (existingIdx >= 0) {
                val prev = current[existingIdx]
                prev.copy(
                    threadToken = cleanToken ?: prev.threadToken,
                    title = cleanTitle,
                    kind = kind,
                    issueUrl = issueUrl ?: prev.issueUrl,
                    updatedAt = nowIso,
                )
            } else {
                LocalFeedbackThread(
                    issueNumber = issueNumber,
                    threadToken = cleanToken,
                    title = cleanTitle,
                    kind = kind,
                    issueUrl = issueUrl,
                    state = "open",
                    locked = false,
                    createdAt = nowIso,
                    updatedAt = nowIso,
                    lastSyncedAtEpochMs = clockMs(),
                )
            }
            if (existingIdx >= 0) {
                current[existingIdx] = updated
            } else {
                current.add(0, updated)
            }
            saveAndPublishLocked(current)
        }
    }

    fun recordReadOnlyFollow(detail: FeedbackThreadDetail) {
        val issue = detail.issue
        if (issue.issueNumber <= 0) return
        val otherComments = detail.comments.filter { it.authorRole != FeedbackAuthorRole.USER }
        val latestOther = otherComments.lastOrNull()
        val latestOtherId = latestOther?.id ?: 0L
        val latestPreview = latestOther?.let(::buildLocalPreview)
        val nowMs = clockMs()

        synchronized(lock) {
            val current = _threads.value.toMutableList()
            val existingIdx = current.indexOfFirst { it.issueNumber == issue.issueNumber }
            val prev = if (existingIdx >= 0) current[existingIdx] else null
            val merged = LocalFeedbackThread(
                issueNumber = issue.issueNumber,
                threadToken = prev?.threadToken,
                title = issue.title.ifBlank { prev?.title ?: "反馈 #${issue.issueNumber}" },
                kind = issue.kind,
                issueUrl = issue.issueUrl ?: prev?.issueUrl,
                state = issue.state,
                locked = issue.locked,
                createdAt = issue.createdAt.ifBlank { prev?.createdAt.orEmpty() },
                updatedAt = issue.updatedAt.ifBlank { prev?.updatedAt.orEmpty() },
                lastSyncedAtEpochMs = nowMs,
                commentCount = detail.comments.size,
                lastSeenOtherCommentId = maxOf(prev?.lastSeenOtherCommentId ?: 0L, latestOtherId),
                latestOtherCommentId = maxOf(prev?.latestOtherCommentId ?: 0L, latestOtherId),
                latestOtherCommentRole = latestOther?.authorRole ?: prev?.latestOtherCommentRole,
                latestOtherCommentPreview = latestPreview ?: prev?.latestOtherCommentPreview,
                latestOtherCommentAt = latestOther?.createdAt ?: prev?.latestOtherCommentAt,
                notifiedOtherCommentId = maxOf(prev?.notifiedOtherCommentId ?: 0L, latestOtherId),
            )
            if (existingIdx >= 0) {
                current[existingIdx] = merged
            } else {
                current.add(0, merged)
            }
            saveAndPublishLocked(current)
        }
    }

    fun applyFetchedDetail(
        detail: FeedbackThreadDetail,
        markAsRead: Boolean = true,
    ) {
        val issue = detail.issue
        if (issue.issueNumber <= 0) return
        val otherComments = detail.comments.filter { it.authorRole != FeedbackAuthorRole.USER }
        val latestOther = otherComments.lastOrNull()
        val latestOtherId = latestOther?.id ?: 0L
        val latestPreview = latestOther?.let(::buildLocalPreview)
        val nowMs = clockMs()

        synchronized(lock) {
            val current = _threads.value.toMutableList()
            val existingIdx = current.indexOfFirst { it.issueNumber == issue.issueNumber }
            if (existingIdx < 0) {
                return
            }
            val prev = current[existingIdx]
            val resolvedLatestOtherId = maxOf(prev.latestOtherCommentId, latestOtherId)
            val updated = prev.copy(
                title = issue.title.ifBlank { prev.title },
                kind = issue.kind,
                issueUrl = issue.issueUrl ?: prev.issueUrl,
                state = issue.state,
                locked = issue.locked,
                createdAt = issue.createdAt.ifBlank { prev.createdAt },
                updatedAt = issue.updatedAt.ifBlank { prev.updatedAt },
                lastSyncedAtEpochMs = nowMs,
                commentCount = detail.comments.size,
                latestOtherCommentId = resolvedLatestOtherId,
                latestOtherCommentRole = latestOther?.authorRole ?: prev.latestOtherCommentRole,
                latestOtherCommentPreview = latestPreview ?: prev.latestOtherCommentPreview,
                latestOtherCommentAt = latestOther?.createdAt ?: prev.latestOtherCommentAt,
                lastSeenOtherCommentId = if (markAsRead) {
                    maxOf(prev.lastSeenOtherCommentId, resolvedLatestOtherId)
                } else {
                    prev.lastSeenOtherCommentId
                },
                notifiedOtherCommentId = if (markAsRead) {
                    maxOf(prev.notifiedOtherCommentId, resolvedLatestOtherId)
                } else {
                    prev.notifiedOtherCommentId
                },
            )
            current[existingIdx] = updated
            saveAndPublishLocked(current)
        }
    }

    /**
     * 应用批量同步结果，返回本次新产生且尚未通知过用户的外部回复工单列表，并标记已通知避免重复弹窗。
     */
    fun applySyncSummaries(
        summaries: List<FeedbackSyncSummary>,
        syncedAtEpochMs: Long = clockMs(),
    ): List<LocalFeedbackThread> {
        if (summaries.isEmpty()) return emptyList()
        val byNumber = summaries.associateBy { it.issueNumber }
        val newlyNotifiable = mutableListOf<LocalFeedbackThread>()

        synchronized(lock) {
            val current = _threads.value.toMutableList()
            var changed = false
            for (idx in current.indices) {
                val prev = current[idx]
                val summary = byNumber[prev.issueNumber] ?: continue
                val remoteOtherId = summary.latestOtherCommentId ?: 0L
                val effectiveOtherId = maxOf(prev.latestOtherCommentId, remoteOtherId)
                val shouldNotify = effectiveOtherId > prev.notifiedOtherCommentId &&
                    effectiveOtherId > prev.lastSeenOtherCommentId
                val nextUpdatedAt = summary.latestCommentAt?.takeIf { it.isNotBlank() } ?: prev.updatedAt

                val next = prev.copy(
                    title = summary.title.ifBlank { prev.title },
                    state = summary.state,
                    locked = summary.locked,
                    updatedAt = nextUpdatedAt,
                    lastSyncedAtEpochMs = syncedAtEpochMs,
                    commentCount = summary.commentCount,
                    latestOtherCommentId = effectiveOtherId,
                    latestOtherCommentRole = summary.latestOtherCommentRole ?: prev.latestOtherCommentRole,
                    latestOtherCommentPreview = summary.latestOtherCommentPreview ?: prev.latestOtherCommentPreview,
                    latestOtherCommentAt = summary.latestOtherCommentAt ?: prev.latestOtherCommentAt,
                    notifiedOtherCommentId = if (shouldNotify) effectiveOtherId else prev.notifiedOtherCommentId,
                )
                if (next != prev) {
                    current[idx] = next
                    changed = true
                }
                if (shouldNotify) {
                    newlyNotifiable += next
                }
            }
            if (changed) {
                saveAndPublishLocked(current)
            }
        }
        return newlyNotifiable
    }

    fun markThreadRead(issueNumber: Int) {
        synchronized(lock) {
            val current = _threads.value.toMutableList()
            val idx = current.indexOfFirst { it.issueNumber == issueNumber }
            if (idx < 0) return
            val prev = current[idx]
            val targetId = maxOf(prev.lastSeenOtherCommentId, prev.latestOtherCommentId)
            val next = prev.copy(
                lastSeenOtherCommentId = targetId,
                notifiedOtherCommentId = maxOf(prev.notifiedOtherCommentId, targetId),
            )
            if (next != prev) {
                current[idx] = next
                saveAndPublishLocked(current)
            }
        }
    }

    fun removeThread(issueNumber: Int) {
        synchronized(lock) {
            val current = _threads.value.filterNot { it.issueNumber == issueNumber }
            if (current.size != _threads.value.size) {
                saveAndPublishLocked(current)
            }
        }
    }

    private fun saveAndPublishLocked(items: List<LocalFeedbackThread>) {
        val sorted = items
            .distinctBy { it.issueNumber }
            .sortedWith(
                compareByDescending<LocalFeedbackThread> { it.updatedAt.ifBlank { it.createdAt } }
                    .thenByDescending { it.issueNumber },
            )
            .take(MAX_STORED_THREADS)
        val encoded = encodeThreadsJson(sorted)
        storage.edit {
            putString(KEY_THREADS_JSON, encoded)
        }
        // 主动移除或超出本机保存上限时，同时丢弃该工单的私有追评草稿。
        val retained = sorted.mapTo(mutableSetOf()) { it.issueNumber }
        _threads.value.filter { it.issueNumber > 0 && it.issueNumber !in retained }
            .forEach { onThreadRemoved(it.issueNumber) }
        _threads.value = sorted
        _unreadCount.value = countUnread(sorted)
    }

    private fun loadPersistedThreads(): List<LocalFeedbackThread> {
        val raw = storage.getString(KEY_THREADS_JSON).orEmpty().trim()
        if (raw.isEmpty()) return emptyList()
        return decodeThreadsJson(raw)
    }

    companion object {
        private const val PREFS_NAME = "flame_feedback_threads_v1"
        private const val KEY_THREADS_JSON = "threads_json"
        private const val KEY_LAST_SYNC_MS = "last_sync_attempt_ms"
        const val MAX_STORED_THREADS = 50

        fun fromContext(context: Context): FeedbackThreadStore {
            val appCtx = context.applicationContext ?: context
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return FeedbackThreadStore(
                storage = SharedPreferencesFeedbackDraftStorage(prefs),
                onThreadRemoved = { FeedbackDraftStore.forReply(appCtx, it).clearDraftAsync() },
            )
        }

        private fun countUnread(list: List<LocalFeedbackThread>): Int =
            list.count { it.hasUnread }

        private fun buildLocalPreview(comment: FeedbackCommentItem): String {
            val clean = stripMarkdownForPreview(comment.bodyText, maxLength = 80)
            return when {
                clean.isNotEmpty() -> clean
                comment.images.isNotEmpty() -> "[附图]"
                else -> "收到一条新回复"
            }
        }

        internal fun encodeThreadsJson(items: List<LocalFeedbackThread>): String = buildString {
            append('[')
            items.forEachIndexed { idx, item ->
                if (idx > 0) append(',')
                append('{')
                append("\"issueNumber\":"); append(item.issueNumber); append(',')
                append("\"threadToken\":")
                if (item.threadToken != null) appendEscapedJsonString(item.threadToken) else append("null")
                append(',')
                append("\"title\":"); appendEscapedJsonString(item.title); append(',')
                append("\"kind\":"); appendEscapedJsonString(item.kind.wireValue); append(',')
                append("\"issueUrl\":")
                if (item.issueUrl != null) appendEscapedJsonString(item.issueUrl) else append("null")
                append(',')
                append("\"state\":"); appendEscapedJsonString(item.state); append(',')
                append("\"locked\":"); append(if (item.locked) "true" else "false"); append(',')
                append("\"createdAt\":"); appendEscapedJsonString(item.createdAt); append(',')
                append("\"updatedAt\":"); appendEscapedJsonString(item.updatedAt); append(',')
                append("\"lastSyncedAtEpochMs\":"); append(item.lastSyncedAtEpochMs); append(',')
                append("\"commentCount\":"); append(item.commentCount); append(',')
                append("\"lastSeenOtherCommentId\":"); append(item.lastSeenOtherCommentId); append(',')
                append("\"latestOtherCommentId\":"); append(item.latestOtherCommentId); append(',')
                append("\"latestOtherCommentRole\":")
                if (item.latestOtherCommentRole != null) {
                    appendEscapedJsonString(item.latestOtherCommentRole.wireValue)
                } else {
                    append("null")
                }
                append(',')
                append("\"latestOtherCommentPreview\":")
                if (item.latestOtherCommentPreview != null) {
                    appendEscapedJsonString(item.latestOtherCommentPreview)
                } else {
                    append("null")
                }
                append(',')
                append("\"latestOtherCommentAt\":")
                if (item.latestOtherCommentAt != null) {
                    appendEscapedJsonString(item.latestOtherCommentAt)
                } else {
                    append("null")
                }
                append(',')
                append("\"notifiedOtherCommentId\":"); append(item.notifiedOtherCommentId)
                append('}')
            }
            append(']')
        }

        internal fun decodeThreadsJson(raw: String): List<LocalFeedbackThread> {
            val arr = SimpleJsonCodec.parseArrayOrNull(raw) ?: return emptyList()
            return arr.mapNotNull { elem ->
                val obj = elem.asJsonObject() ?: return@mapNotNull null
                val issueNumber = obj.optInt("issueNumber") ?: return@mapNotNull null
                if (issueNumber <= 0) return@mapNotNull null
                val kind = when (obj.optString("kind")?.lowercase(Locale.ROOT)) {
                    "feature" -> FeedbackKind.FEATURE
                    "question" -> FeedbackKind.QUESTION
                    else -> FeedbackKind.BUG
                }
                LocalFeedbackThread(
                    issueNumber = issueNumber,
                    threadToken = obj.optString("threadToken")?.takeIf { it.isNotBlank() },
                    title = obj.optString("title").orEmpty().ifBlank { "反馈 #$issueNumber" },
                    kind = kind,
                    issueUrl = obj.optString("issueUrl")?.takeIf { it.isNotBlank() },
                    state = obj.optString("state") ?: "open",
                    locked = obj.optBoolean("locked") ?: false,
                    createdAt = obj.optString("createdAt").orEmpty(),
                    updatedAt = obj.optString("updatedAt").orEmpty(),
                    lastSyncedAtEpochMs = obj.optLong("lastSyncedAtEpochMs") ?: 0L,
                    commentCount = (obj.optInt("commentCount") ?: 0).coerceAtLeast(0),
                    lastSeenOtherCommentId = obj.optLong("lastSeenOtherCommentId") ?: 0L,
                    latestOtherCommentId = obj.optLong("latestOtherCommentId") ?: 0L,
                    latestOtherCommentRole = obj.optString("latestOtherCommentRole")
                        ?.takeIf { it.isNotBlank() }
                        ?.let { FeedbackAuthorRole.fromWire(it) },
                    latestOtherCommentPreview = obj.optString("latestOtherCommentPreview"),
                    latestOtherCommentAt = obj.optString("latestOtherCommentAt"),
                    notifiedOtherCommentId = obj.optLong("notifiedOtherCommentId") ?: 0L,
                )
            }
        }
    }
}
