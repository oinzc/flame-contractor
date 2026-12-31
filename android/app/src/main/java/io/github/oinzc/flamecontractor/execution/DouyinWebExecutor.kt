package io.github.oinzc.flamecontractor.execution

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import io.github.oinzc.flamecontractor.core.account.WebViewProfileRegistry
import io.github.oinzc.flamecontractor.core.diagnostics.DiagnosticLogStore
import io.github.oinzc.flamecontractor.core.identity.ConversationMatch
import io.github.oinzc.flamecontractor.core.identity.ConversationRecord
import io.github.oinzc.flamecontractor.core.identity.DouyinProtobufParser
import io.github.oinzc.flamecontractor.core.identity.IdentityDisambiguator
import io.github.oinzc.flamecontractor.core.identity.IdentityMatch
import io.github.oinzc.flamecontractor.core.identity.IdentityRecord
import io.github.oinzc.flamecontractor.core.identity.MatchStatus
import io.github.oinzc.flamecontractor.core.selectors.SelectorBundle
import io.github.oinzc.flamecontractor.core.selectors.SelectorBundleStore
import io.github.oinzc.flamecontractor.core.storage.TemplateImagePinRegistry
import io.github.oinzc.flamecontractor.core.storage.TemplateImageStoreUtils
import io.github.oinzc.flamecontractor.data.db.ContractTargetEntity
import io.github.oinzc.flamecontractor.data.db.DEFAULT_ACCOUNT_ID
import io.github.oinzc.flamecontractor.data.db.FailureClass
import io.github.oinzc.flamecontractor.data.db.JobStatus
import io.github.oinzc.flamecontractor.data.db.StickerObservation
import io.github.oinzc.flamecontractor.domain.AuthProbeOutcome
import io.github.oinzc.flamecontractor.execution.webview.CookieFlushCoordinator
import io.github.oinzc.flamecontractor.execution.webview.DesktopWebViewFactory
import java.io.File
import java.io.FileInputStream
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

data class AuthCheckResult(
    val outcome: AuthProbeOutcome,
    val selfUid: String? = null,
    val douyinNickname: String? = null,
    val webViewVersion: String = "",
    val skeletonMissingDespiteSession: Boolean = false,
    val detail: String? = null,
)

sealed class ScanExecutionResult {
    data class Success(
        val snapshot: ScanReconciliationSnapshot,
        val selfUid: String? = null,
        val douyinNickname: String? = null,
    ) : ScanExecutionResult()

    data class AuthOrGateFailure(
        val outcome: AuthProbeOutcome,
        val detail: String,
        val skeletonMissingDespiteSession: Boolean = false,
    ) : ScanExecutionResult()

    data class Error(
        val failureClass: FailureClass,
        val detail: String,
    ) : ScanExecutionResult()
}

data class SendExecutionResult(
    val jobStatus: JobStatus,
    val failureClass: FailureClass? = null,
    val coreSkeletonBroken: Boolean = false,
    val inputMethodUsed: String? = null,
    val summaryDetail: String? = null,
    val observedPlatformUserId: String? = null,
    val observedPlatformHandle: String? = null,
    val observedPlatformConversationId: String? = null,
    val observedConversationType: String? = null,
    val lookupError: String? = null,
    val stickerObservation: StickerObservation? = null,
) {
    /** 反馈可能在升级后、隔天才发出。只保存固定分类、执行时的版本号和内核主版本。 */
    fun attemptErrorCode(webViewVersion: String): String? {
        val code = lookupError ?: return failureClass?.wireValue
        val major = webViewVersion.substringBefore('.').toIntOrNull()?.takeIf { it in 1..999 } ?: 0
        val version = io.github.oinzc.flamecontractor.BuildConfig.VERSION_NAME.substringBefore('-')
        return "lookup.$code.$version.w$major"
    }
}

data class IdentityRepairResult(
    val repaired: Boolean,
    val ambiguous: Boolean = false,
    val platformUserId: String? = null,
    val platformHandle: String? = null,
    val platformConversationId: String? = null,
    val conversationType: String? = null,
    val detail: String,
)

/**
 * 桌面模式 WebView 完整执行引擎：
 * - 负责只读全量扫描、网页结构体检、身份补采与安全可控的文本/表情发送确认；
 * - 全程在内存维护网络旁路与 IndexedDB 身份记录，绝不落盘或打印任何真实昵称/UID/Cookie；
 * - 调用 `withOffscreenSession` 或单次方法结束后在 `finally` 冲刷 Cookie 并销毁自建离屏 WebView。
 */
class DouyinWebExecutor(
    context: Context,
    private val selectorBundleStore: SelectorBundleStore =
        SelectorBundleStore(context.applicationContext ?: context),
    private val beforeProfileOpen: suspend (String) -> Unit = {},
) {
    private val appContext: Context = context.applicationContext ?: context
    private val sessionGenerationSeq = AtomicLong(0L)
    private val deadWebViews: MutableSet<WebView> = Collections.newSetFromMap(ConcurrentHashMap())

    class SessionHandle internal constructor(
        internal val webView: WebView,
        internal val identityStore: IdentityStore,
        internal val bridge: FlameBridge,
        internal val mainFrameError: AtomicReference<Pair<Int, String>?>,
        internal val httpError: AtomicReference<Pair<Int, String>?>,
        internal val documentStartSupported: Boolean,
        internal val webViewVersion: String,
        internal val pageFinished: AtomicBoolean = AtomicBoolean(false),
        val accountId: String = DEFAULT_ACCOUNT_ID,
        val profileName: String = WebViewProfileRegistry.DEFAULT_PROFILE_NAME,
        internal val fileChooserSlot: PendingFileChooserSlot<Uri> = PendingFileChooserSlot(),
        internal val renderProcessGone: AtomicBoolean = AtomicBoolean(false),
        val sessionGeneration: Long = 0L,
    ) {
        internal var warmedUp: Boolean = false
        internal var cachedIdentitiesLoaded: Boolean = false
        internal var fallbackHookInjected: Boolean = false
        internal var authenticatedSelfUid: String? = null
        val isRenderProcessGone: Boolean get() = renderProcessGone.get()
    }

    /**
     * 离屏 WebView 文件选择器一次性回调槽：
     * - 未武装、已超时或已消费后到来的 `onShowFileChooser` 一律回传 `null` 并返回 `true`，
     *   避免 Chromium 等待 `ValueCallback` 导致后续 `<input type="file">` 永久挂死。
     */
    internal class PendingFileChooserSlot<T : Any> {
        private val lock = Any()
        private var currentRequest: Request<T>? = null
        private var currentGeneration: Long = 0L

        class Request<T : Any>(
            val id: String = UUID.randomUUID().toString(),
            val payload: T,
            val triggered: CompletableDeferred<Boolean> = CompletableDeferred(),
            val generation: Long = 0L,
        )

        fun arm(payload: T): Request<T> {
            val prev: Request<T>?
            val req = synchronized(lock) {
                currentGeneration += 1L
                val created = Request(payload = payload, generation = currentGeneration)
                prev = currentRequest
                currentRequest = created
                created
            }
            if (prev != null && !prev.triggered.isCompleted) {
                prev.triggered.complete(false)
            }
            return req
        }

        fun disarm(request: Request<T>) {
            synchronized(lock) {
                if (currentRequest?.id == request.id && currentRequest?.generation == request.generation) {
                    currentRequest = null
                    currentGeneration += 1L
                }
            }
            if (!request.triggered.isCompleted) {
                request.triggered.complete(false)
            }
        }

        fun clear() {
            val prev = synchronized(lock) {
                currentGeneration += 1L
                currentRequest.also { currentRequest = null }
            }
            if (prev != null && !prev.triggered.isCompleted) {
                prev.triggered.complete(false)
            }
        }

        fun handleShowFileChooser(
            isAcceptable: () -> Boolean = { true },
            deliverResult: (Array<T>?) -> Unit,
        ): Boolean {
            if (!isAcceptable()) {
                try {
                    deliverResult(null)
                } catch (_: Throwable) {
                }
                return true
            }
            val req = synchronized(lock) {
                val candidate = currentRequest
                if (candidate != null && candidate.generation == currentGeneration) {
                    currentRequest = null
                    currentGeneration += 1L
                    candidate
                } else {
                    null
                }
            }
            if (req == null) {
                try {
                    deliverResult(null)
                } catch (_: Throwable) {
                }
                return true
            }
            val delivered = try {
                @Suppress("UNCHECKED_CAST")
                val arr = java.lang.reflect.Array.newInstance(req.payload.javaClass, 1) as Array<T>
                arr[0] = req.payload
                deliverResult(arr)
                true
            } catch (_: Throwable) {
                try {
                    deliverResult(null)
                } catch (_: Throwable) {
                }
                false
            }
            req.triggered.complete(delivered)
            return true
        }
    }

    internal data class IdentityCaptureStats(
        val users: Int,
        val groups: Int,
        val protoHits: Int,
        val idbGroups: Int,
        val domGroups: Int,
    )

    internal class IdentityStore {
        internal sealed class StickerPeerUidStatus {
            data class Resolved(val uid: String) : StickerPeerUidStatus()
            data object Missing : StickerPeerUidStatus()
            data object Conflict : StickerPeerUidStatus()
        }

        private val lock = Any()
        private val usersById = LinkedHashMap<String, IdentityRecord>()
        // 仅用于核对当前页面的单聊成员。不同 UID 指向同一个 secUid（或反向冲突）时，本次会话不再采信该映射。
        private val peerUids = mutableMapOf<String, String?>()
        private val liveSecByUid = mutableMapOf<String, String?>()
        // 缓存记录仅用于检测同键 UID 冲突与错友拦截，绝不用于建立实时 peerUid 映射。
        private val cachedPeerUids = mutableMapOf<String, String?>()
        private val cachedSecsByUid = mutableMapOf<String, MutableSet<String>>()
        private val groupsById = LinkedHashMap<String, ConversationRecord>()
        private var version = 0L
        private var protoHitsCount = 0
        private var idbGroupsCount = 0
        private var domGroupsCount = 0

        fun clear() = synchronized(lock) {
            usersById.clear()
            peerUids.clear()
            liveSecByUid.clear()
            cachedPeerUids.clear()
            cachedSecsByUid.clear()
            groupsById.clear()
            version += 1L
            protoHitsCount = 0
            idbGroupsCount = 0
            domGroupsCount = 0
        }

        fun identityVersion(): Long = synchronized(lock) { version }

        fun stats(): IdentityCaptureStats = synchronized(lock) {
            IdentityCaptureStats(
                users = usersById.size,
                groups = groupsById.size,
                protoHits = protoHitsCount,
                idbGroups = idbGroupsCount,
                domGroups = domGroupsCount,
            )
        }

        fun ingestIdentityJson(rawJson: String, fromCache: Boolean = false) {
            val parsed = ExecJson.parseOrNull(rawJson) ?: return
            when (parsed) {
                is List<*> -> ingestUserList(parsed, fromCache)
                is Map<*, *> -> {
                    (parsed["users"] as? List<*>)?.let { ingestUserList(it, fromCache) }
                    (parsed["groups"] as? List<*>)?.let { ingestGroupList(it, fromIndexedDb = true) }
                }
            }
        }

        fun ingestGroupRecordsJson(rawJson: String, fromIndexedDb: Boolean = false) {
            val parsed = ExecJson.parseOrNull(rawJson) ?: return
            when (parsed) {
                is List<*> -> ingestGroupList(parsed, fromIndexedDb = fromIndexedDb)
                is Map<*, *> -> (parsed["groups"] as? List<*>)?.let { ingestGroupList(it, fromIndexedDb = fromIndexedDb) }
            }
        }

        fun ingestGroupRecord(
            rawConversationId: String?,
            rawTitle: String?,
            fromIndexedDb: Boolean = false,
            fromDom: Boolean = false,
        ): Boolean {
            val cleanId = normalizeGroupConversationId(rawConversationId) ?: return false
            val cleanTitle = normalizeGroupTitle(rawTitle) ?: return false
            synchronized(lock) {
                val isNew = !groupsById.containsKey(cleanId)
                if (!isNew && fromIndexedDb) return true
                groupsById[cleanId] = ConversationRecord(
                    platformConversationId = cleanId,
                    title = cleanTitle,
                )
                if (isNew) {
                    if (fromIndexedDb) idbGroupsCount += 1
                    if (fromDom) domGroupsCount += 1
                }
                version += 1L
            }
            return true
        }

        private fun isPositiveNumericUid(raw: String?): Boolean =
            !raw.isNullOrEmpty() && raw.first() != '0' && raw.all { ch -> ch in '0'..'9' }

        private fun ingestUserList(list: List<*>, fromCache: Boolean) {
            val incoming = ArrayList<IdentityRecord>(list.size)
            val peers = mutableListOf<Pair<String, String>>()
            for (item in list) {
                @Suppress("UNCHECKED_CAST")
                val obj = item as? Map<String, Any?> ?: continue
                val secUid = firstNonEmpty(
                    obj.stringOrNull("sec_uid"),
                    obj.stringOrNull("sec_user_id"),
                    obj.stringOrNull("secUid"),
                    obj.stringOrNull("secUserId"),
                )
                val uid = firstNonEmpty(
                    obj.stringOrNull("uid"),
                    obj.stringOrNull("user_id"),
                    obj.stringOrNull("userId"),
                )
                val platformUserId = secUid ?: uid ?: continue
                if (secUid != null && isPositiveNumericUid(uid)) peers.add(secUid to uid!!)
                val uniqueId = obj.stringOrNull("unique_id") ?: obj.stringOrNull("uniqueId")
                val shortId = obj.stringOrNull("short_id") ?: obj.stringOrNull("shortId")
                val handle = uniqueId ?: shortId
                val handleSource = when {
                    uniqueId != null -> "unique_id"
                    shortId != null -> "short_id"
                    else -> null
                }
                val nickname = obj.stringOrNull("nickname") ?: obj.stringOrNull("nickName")
                val remarkName = obj.stringOrNull("remark_name") ?: obj.stringOrNull("remarkName")
                incoming.add(
                    IdentityRecord(
                        platformUserId = platformUserId,
                        platformHandle = handle,
                        platformHandleSource = handleSource,
                        nickname = nickname,
                        remarkName = remarkName,
                    ),
                )
            }
            if (incoming.isEmpty()) return
            synchronized(lock) {
                if (fromCache) {
                    for ((secUid, uid) in peers) {
                        cachedPeerUids[secUid] = if (secUid in cachedPeerUids && cachedPeerUids[secUid] != uid) null else uid
                        cachedSecsByUid.getOrPut(uid) { LinkedHashSet() }.add(secUid)
                    }
                } else {
                    for ((secUid, uid) in peers) {
                        peerUids[secUid] = if (secUid in peerUids && peerUids[secUid] != uid) null else uid
                        if (uid in liveSecByUid && liveSecByUid[uid] != secUid) {
                            liveSecByUid[uid]?.let { prevSec -> peerUids[prevSec] = null }
                            peerUids[secUid] = null
                            liveSecByUid[uid] = null
                        } else if (uid !in liveSecByUid) {
                            liveSecByUid[uid] = secUid
                        }
                    }
                }
                for (record in incoming) {
                    val prev = usersById[record.platformUserId]
                    usersById[record.platformUserId] = if (prev == null) {
                        record
                    } else if (fromCache) {
                        prev.copy(
                            nickname = prev.nickname ?: record.nickname,
                            platformHandle = prev.platformHandle ?: record.platformHandle,
                            platformHandleSource = prev.platformHandleSource ?: record.platformHandleSource,
                        )
                    } else {
                        IdentityRecord(
                            platformUserId = record.platformUserId,
                            platformHandle = record.platformHandle ?: prev.platformHandle,
                            platformHandleSource = record.platformHandleSource ?: prev.platformHandleSource,
                            nickname = record.nickname ?: prev.nickname,
                            remarkName = record.remarkName ?: prev.remarkName,
                        )
                    }
                }
                version += 1L
            }
        }

        fun resolveStickerPeerUid(userId: String?): StickerPeerUidStatus = synchronized(lock) {
            if (userId.isNullOrBlank()) return@synchronized StickerPeerUidStatus.Missing
            if (userId in peerUids) {
                val live = peerUids[userId] ?: return@synchronized StickerPeerUidStatus.Conflict
                if (live in liveSecByUid && liveSecByUid[live] == null) {
                    return@synchronized StickerPeerUidStatus.Conflict
                }
                return@synchronized if (isPositiveNumericUid(live)) {
                    StickerPeerUidStatus.Resolved(live)
                } else {
                    StickerPeerUidStatus.Missing
                }
            }
            if (userId in cachedPeerUids) {
                val cached = cachedPeerUids[userId] ?: return@synchronized StickerPeerUidStatus.Conflict
                val secsForCached = cachedSecsByUid[cached]
                if (secsForCached != null && secsForCached.any { it != userId }) {
                    return@synchronized StickerPeerUidStatus.Conflict
                }
            }
            if (isPositiveNumericUid(userId)) {
                if (userId in liveSecByUid && liveSecByUid[userId] == null) {
                    return@synchronized StickerPeerUidStatus.Conflict
                }
                return@synchronized StickerPeerUidStatus.Resolved(userId)
            }
            StickerPeerUidStatus.Missing
        }

        fun cachedStickerPeerUidHint(userId: String?): String? = synchronized(lock) {
            if (userId.isNullOrBlank() || userId in peerUids) return@synchronized null
            cachedPeerUids[userId]?.takeIf { isPositiveNumericUid(it) }
        }

        fun foreignPeerUids(targetUserId: String?, selfUid: String?): Set<String> = synchronized(lock) {
            if (targetUserId.isNullOrBlank()) return@synchronized emptySet()
            val selfNumericUids = LinkedHashSet<String>()
            if (!selfUid.isNullOrBlank()) {
                if (isPositiveNumericUid(selfUid)) selfNumericUids.add(selfUid)
                peerUids[selfUid]?.takeIf { isPositiveNumericUid(it) }?.let { selfNumericUids.add(it) }
                cachedPeerUids[selfUid]?.takeIf { isPositiveNumericUid(it) }?.let { selfNumericUids.add(it) }
            }
            val foreign = LinkedHashSet<String>()
            for ((uid, sec) in liveSecByUid) {
                if (uid in selfNumericUids) continue
                if (sec == null || (sec != targetUserId && uid != targetUserId)) {
                    if (isPositiveNumericUid(uid)) foreign.add(uid)
                }
            }
            for ((uid, secs) in cachedSecsByUid) {
                if (uid in selfNumericUids) continue
                if (secs.any { it != targetUserId } && uid != targetUserId) {
                    if (isPositiveNumericUid(uid)) foreign.add(uid)
                }
            }
            for (key in usersById.keys) {
                if (key != targetUserId && key !in selfNumericUids && isPositiveNumericUid(key)) {
                    foreign.add(key)
                }
            }
            foreign
        }

        fun stickerPeerUid(userId: String?): String? =
            (resolveStickerPeerUid(userId) as? StickerPeerUidStatus.Resolved)?.uid

        private fun ingestGroupList(list: List<*>, fromIndexedDb: Boolean) {
            for (item in list) {
                @Suppress("UNCHECKED_CAST")
                val obj = item as? Map<String, Any?> ?: continue
                val rawType = firstNonEmpty(
                    obj.stringOrNull("conversation_type"),
                    obj.stringOrNull("conversationType"),
                )?.lowercase()
                if (rawType != null && rawType != "group" && rawType != "2") {
                    continue
                }
                val rawId = firstNonEmpty(
                    obj.stringOrNull("platform_conversation_id"),
                    obj.stringOrNull("platformConversationId"),
                    obj.stringOrNull("conversation_short_id"),
                    obj.stringOrNull("conversationShortId"),
                    obj.stringOrNull("conversation_id"),
                    obj.stringOrNull("conversationId"),
                )
                val rawTitle = firstNonEmpty(
                    obj.stringOrNull("title"),
                    obj.stringOrNull("name"),
                )
                ingestGroupRecord(
                    rawConversationId = rawId,
                    rawTitle = rawTitle,
                    fromIndexedDb = fromIndexedDb,
                )
            }
        }

        fun ingestProtoBase64(base64Str: String) {
            if (base64Str.isBlank()) return
            val bytes = try {
                java.util.Base64.getMimeDecoder().decode(base64Str)
            } catch (_: IllegalArgumentException) {
                return
            }
            if (bytes.isEmpty()) return
            val parsed = DouyinProtobufParser.parseGroupConversations(bytes)
            synchronized(lock) {
                protoHitsCount += 1
                for (conv in parsed) {
                    groupsById[conv.platformConversationId] = conv
                }
                version += 1L
            }
        }

        fun matchUser(label: String): IdentityMatch {
            val snapshot = synchronized(lock) { usersById.values.toList() }
            return IdentityDisambiguator.matchUser(label, snapshot)
        }

        fun matchGroup(label: String): ConversationMatch {
            val snapshot = synchronized(lock) { groupsById.values.toList() }
            return IdentityDisambiguator.matchGroup(label, snapshot)
        }

        fun userIdsForLabel(label: String): Set<String> {
            val normalized = IdentityDisambiguator.normalizeLabel(label)
            if (normalized.isEmpty()) return emptySet()
            val snapshot = synchronized(lock) { usersById.values.toList() }
            val ids = LinkedHashSet<String>()
            for (record in snapshot) {
                val labels = arrayOf(record.remarkName, record.nickname, record.platformHandle)
                if (labels.any { it != null && IdentityDisambiguator.normalizeLabel(it) == normalized }) {
                    ids.add(record.platformUserId)
                }
            }
            return ids
        }

        fun groupIdsForLabel(label: String): Set<String> {
            val normalized = IdentityDisambiguator.normalizeLabel(label)
            if (normalized.isEmpty()) return emptySet()
            val snapshot = synchronized(lock) { groupsById.values.toList() }
            val ids = LinkedHashSet<String>()
            for (record in snapshot) {
                if (IdentityDisambiguator.normalizeLabel(record.title) == normalized) {
                    ids.add(record.platformConversationId)
                }
            }
            return ids
        }

        // 别名只用于找候选。来自本账号当前会话，且同名不能同时映射到其他账号或群。
        fun lookupNames(snapshot: String, userId: String?, conversationId: String?): List<String> = synchronized(lock) {
            if (userId != null && conversationId != null) return@synchronized emptyList()
            val user = usersById[userId]
            val group = groupsById[conversationId]
            // 原备注也可能已被别人使用。允许尚未观察到的旧名找候选，已知冲突时连点击都跳过。
            listOfNotNull(user?.remarkName, user?.nickname, group?.title, snapshot)
                .map(String::trim)
                .filter(String::isNotBlank)
                .distinctBy(IdentityDisambiguator::normalizeLabel)
                .filter { name ->
                    when {
                        userId != null -> userIdsForLabel(name).all { it == userId } && groupIdsForLabel(name).isEmpty()
                        conversationId != null -> groupIdsForLabel(name).all { it == conversationId } && userIdsForLabel(name).isEmpty()
                        else -> true
                    }
                }
        }

        private fun normalizeGroupConversationId(raw: String?): String? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (GROUP_ID_PURE_REGEX.matches(trimmed)) return trimmed
            val colonMatch = GROUP_ID_COLON_REGEX.matchEntire(trimmed)
            return colonMatch?.groupValues?.get(1)
        }

        private fun normalizeGroupTitle(raw: String?): String? {
            val trimmed = raw?.trim { ch ->
                ch.isWhitespace() || Character.isSpaceChar(ch) || ch == '\u0085'
            } ?: return null
            if (trimmed.isEmpty()) return null
            if (trimmed.codePointCount(0, trimmed.length) > MAX_GROUP_TITLE_CODE_POINTS) return null
            for (ch in trimmed) {
                if (ch.code < 32 || Character.isISOControl(ch)) return null
            }
            return trimmed
        }

        private fun firstNonEmpty(vararg values: String?): String? =
            values.firstOrNull { !it.isNullOrBlank() }?.trim()

        companion object {
            private val GROUP_ID_PURE_REGEX = Regex("""^\d{15,25}$""")
            private val GROUP_ID_COLON_REGEX = Regex("""^\d{1,4}:2:(\d{15,25})$""")
            private const val MAX_GROUP_TITLE_CODE_POINTS = 80
        }
    }

    internal class FlameBridge(
        private val identityStore: IdentityStore,
        private val scope: CoroutineScope,
    ) {
        private class ProtoTransferBuffer(val total: Int) {
            val parts: Array<String?> = arrayOfNulls(total)
            var receivedCount: Int = 0
        }

        private val pendingAsyncCalls = ConcurrentHashMap<String, CompletableDeferred<String>>()
        private val jobsLock = Any()
        private val pendingJobs = LinkedHashSet<Job>()
        private val protoLock = Any()
        private val protoTransfers = LinkedHashMap<String, ProtoTransferBuffer>()

        @JavascriptInterface
        fun onIdentityRecords(json: String) {
            val job = scope.launch(Dispatchers.Default) {
                try {
                    identityStore.ingestIdentityJson(json)
                } catch (_: Throwable) {
                }
            }
            trackJob(job)
        }

        @JavascriptInterface
        fun onCachedIdentityRecords(json: String) {
            val job = scope.launch(Dispatchers.Default) {
                try {
                    identityStore.ingestIdentityJson(json, fromCache = true)
                } catch (_: Throwable) {
                }
            }
            trackJob(job)
        }

        @JavascriptInterface
        fun onGroupRecords(json: String) {
            val job = scope.launch(Dispatchers.Default) {
                try {
                    identityStore.ingestGroupRecordsJson(json, fromIndexedDb = true)
                } catch (_: Throwable) {
                }
            }
            trackJob(job)
        }

        @JavascriptInterface
        fun onInitProtoBase64(base64: String) {
            val job = scope.launch(Dispatchers.Default) {
                try {
                    identityStore.ingestProtoBase64(base64)
                } catch (_: Throwable) {
                }
            }
            trackJob(job)
        }

        @JavascriptInterface
        fun onInitProtoChunk(txId: String, index: Int, total: Int, chunk: String) {
            if (txId.isBlank() || total !in 1..MAX_PROTO_TOTAL_CHUNKS || index !in 0 until total) {
                return
            }
            if (chunk.length > MAX_PROTO_CHUNK_CHARS) {
                return
            }
            val completedPayload: String? = synchronized(protoLock) {
                var buf = protoTransfers[txId]
                if (buf == null) {
                    while (protoTransfers.size >= MAX_PROTO_TRANSFERS) {
                        val oldestKey = protoTransfers.keys.firstOrNull() ?: break
                        protoTransfers.remove(oldestKey)
                    }
                    buf = ProtoTransferBuffer(total)
                    protoTransfers[txId] = buf
                } else if (buf.total != total) {
                    protoTransfers.remove(txId)
                    return@synchronized null
                }
                if (buf.parts[index] == null) {
                    buf.parts[index] = chunk
                    buf.receivedCount += 1
                }
                if (buf.receivedCount == buf.total) {
                    protoTransfers.remove(txId)
                    buildString(buf.parts.sumOf { it?.length ?: 0 }) {
                        for (part in buf.parts) {
                            if (part != null) append(part)
                        }
                    }
                } else {
                    null
                }
            }
            if (!completedPayload.isNullOrBlank()) {
                onInitProtoBase64(completedPayload)
            }
        }

        @JavascriptInterface
        fun onAsyncResult(callId: String, json: String) {
            pendingAsyncCalls.remove(callId)?.complete(json)
        }

        fun registerAsyncCall(callId: String): CompletableDeferred<String> {
            val deferred = CompletableDeferred<String>()
            pendingAsyncCalls[callId] = deferred
            return deferred
        }

        fun cancelAsyncCall(callId: String) {
            pendingAsyncCalls.remove(callId)?.cancel()
        }

        suspend fun awaitPendingJobs(timeoutMs: Long = 2_000L) {
            val snapshot = synchronized(jobsLock) {
                if (pendingJobs.isEmpty()) emptyList() else ArrayList(pendingJobs)
            }
            if (snapshot.isEmpty()) return
            withTimeoutOrNull(timeoutMs) {
                for (job in snapshot) {
                    if (job.isActive) job.join()
                }
            }
        }

        fun clearAll() {
            for ((_, deferred) in pendingAsyncCalls) {
                deferred.cancel()
            }
            pendingAsyncCalls.clear()
            synchronized(protoLock) {
                protoTransfers.clear()
            }
        }

        private fun trackJob(job: Job) {
            synchronized(jobsLock) {
                if (job.isCompleted) return
                pendingJobs.add(job)
            }
            job.invokeOnCompletion {
                synchronized(jobsLock) {
                    pendingJobs.remove(job)
                }
            }
        }

        companion object {
            private const val MAX_PROTO_TRANSFERS = 16
            private const val MAX_PROTO_TOTAL_CHUNKS = 128
            private const val MAX_PROTO_CHUNK_CHARS = 200_000
        }
    }

    suspend fun <T> withOffscreenSession(
        accountId: String = DEFAULT_ACCOUNT_ID,
        coldStartDelayMs: Long = 0L,
        onRenderProcessGone: ((didCrash: Boolean, rendererPriorityAtExit: Int) -> Unit)? = null,
        block: suspend (SessionHandle) -> T,
    ): T {
        if (coldStartDelayMs > 0L) {
            delay(coldStartDelayMs)
        }
        beforeProfileOpen(accountId)
        val bundle = selectorBundleStore.current()
        val profileName = WebViewProfileRegistry.profileNameForAccount(accountId)
        val sessionGen = sessionGenerationSeq.incrementAndGet()
        val fileChooserSlot = PendingFileChooserSlot<Uri>()
        val bridgeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val identityStore = IdentityStore()
        val bridge = FlameBridge(identityStore, bridgeScope)
        val mainFrameError = AtomicReference<Pair<Int, String>?>(null)
        val httpError = AtomicReference<Pair<Int, String>?>(null)
        val pageFinished = AtomicBoolean(false)
        val renderProcessGone = AtomicBoolean(false)
        val webViewRef = AtomicReference<WebView?>(null)
        val createdViewForCleanup = AtomicReference<WebView?>(null)

        return try {
            val session = withContext(Dispatchers.Main) {
                val docStartJs = DouyinJsScripts.buildIdentityCaptureDocumentStartJs()
                val webChromeClient = object : WebChromeClient() {
                    override fun onShowFileChooser(
                        webView: WebView?,
                        filePathCallback: ValueCallback<Array<Uri>>?,
                        fileChooserParams: FileChooserParams?,
                    ): Boolean {
                        if (filePathCallback == null) return false
                        val expectedWebView = webViewRef.get()
                        return fileChooserSlot.handleShowFileChooser(
                            isAcceptable = {
                                !renderProcessGone.get() &&
                                    expectedWebView != null &&
                                    (webView == null || webView === expectedWebView) &&
                                    isAcceptableImageChooserParams(
                                        mode = fileChooserParams?.mode,
                                        acceptTypes = fileChooserParams?.acceptTypes?.toList(),
                                    )
                            },
                        ) { uris ->
                            filePathCallback.onReceiveValue(uris)
                        }
                    }
                }
                val (createdWebView, config) = DesktopWebViewFactory.createOffscreenWebView(
                    context = appContext,
                    widthPx = 1440,
                    heightPx = 900,
                    onPageFinished = { originPath ->
                        if (!renderProcessGone.get() &&
                            (originPath.startsWith("http://") || originPath.startsWith("https://"))
                        ) {
                            pageFinished.set(true)
                        }
                    },
                    onMainFrameError = { code, desc ->
                        mainFrameError.compareAndSet(null, code to desc)
                    },
                    documentStartScript = docStartJs,
                    onReceivedHttpError = { code, _ ->
                        httpError.compareAndSet(null, code to "http_error")
                    },
                    profileName = profileName,
                    webChromeClient = webChromeClient,
                    onRenderProcessGone = { didCrash, priority ->
                        if (renderProcessGone.compareAndSet(false, true)) {
                            fileChooserSlot.clear()
                            webViewRef.getAndSet(null)?.let { crashedView ->
                                deadWebViews.add(crashedView)
                                runCatching {
                                    crashedView.removeJavascriptInterface(DouyinJsScripts.DEFAULT_BRIDGE_NAME)
                                    crashedView.destroy()
                                }
                            }
                            ProcessWebViewSlotRegistry.shared.recordRenderProcessGone()
                            DiagnosticLogStore.recordGlobal(
                                category = "WEBVIEW",
                                event = "render_process_gone",
                                level = "WARN",
                                detail = "didCrash=$didCrash priority=$priority gen=$sessionGen",
                                accountTag = DiagnosticLogStore.safeAccountTag(accountId),
                            )
                            runCatching { onRenderProcessGone?.invoke(didCrash, priority) }
                        }
                        true
                    },
                )
                createdWebView.addJavascriptInterface(bridge, DouyinJsScripts.DEFAULT_BRIDGE_NAME)
                createdViewForCleanup.set(createdWebView)
                webViewRef.set(createdWebView)
                val webViewPkgVersion = WebViewCompat.getCurrentWebViewPackage(appContext)?.versionName.orEmpty()
                createdWebView.loadUrl(bundle.chatUrl)
                SessionHandle(
                    webView = createdWebView,
                    identityStore = identityStore,
                    bridge = bridge,
                    mainFrameError = mainFrameError,
                    httpError = httpError,
                    documentStartSupported = config.documentStartSupported,
                    webViewVersion = webViewPkgVersion,
                    pageFinished = pageFinished,
                    accountId = accountId,
                    profileName = profileName,
                    fileChooserSlot = fileChooserSlot,
                    renderProcessGone = renderProcessGone,
                    sessionGeneration = sessionGen,
                )
            }
            block(session)
        } finally {
            withContext(NonCancellable) {
                fileChooserSlot.clear()
                bridge.clearAll()
                bridgeScope.coroutineContext[Job]?.cancel()
                val resolvedCookieManager = withContext(Dispatchers.Main) {
                    val cm = runCatching {
                        WebViewProfileRegistry.cookieManagerForProfileName(profileName)
                    }.getOrNull()
                    webViewRef.getAndSet(null)?.let { wv ->
                        deadWebViews.add(wv)
                        try {
                            wv.stopLoading()
                            wv.removeJavascriptInterface(DouyinJsScripts.DEFAULT_BRIDGE_NAME)
                            wv.destroy()
                        } catch (_: Throwable) {
                        }
                    }
                    createdViewForCleanup.getAndSet(null)?.let(deadWebViews::remove)
                    cm
                }
                // 使用有界异步合并落盘替代 Main 线程同步 flush()，超时则转后台继续完成
                CookieFlushCoordinator.flushNow(
                    profileName = profileName,
                    preResolvedCookieManager = resolvedCookieManager,
                    timeoutMs = 1_200L,
                )
            }
        }
    }

    suspend fun checkAuthAndIdentity(
        session: SessionHandle? = null,
        timeoutMs: Long = AUTH_WAIT_TIMEOUT_MS,
        accountId: String = DEFAULT_ACCOUNT_ID,
    ): AuthCheckResult {
        if (session != null) {
            return checkAuthInSession(session, timeoutMs)
        }
        return withOffscreenSession(accountId = accountId) { created ->
            checkAuthInSession(created, timeoutMs)
        }
    }

    suspend fun scanAllChats(
        existingTargets: List<ContractTargetEntity> = emptyList(),
        scanRunId: String = UUID.randomUUID().toString(),
        onProgress: (suspend (discoveredCount: Int) -> Unit)? = null,
        session: SessionHandle? = null,
        accountId: String = DEFAULT_ACCOUNT_ID,
        skipAuthCheck: Boolean = false,
    ): ScanExecutionResult {
        if (session == null) {
            return withOffscreenSession(accountId = accountId) { created ->
                scanAllChatsInSession(created, existingTargets, scanRunId, onProgress, skipAuthCheck)
            }
        }
        return scanAllChatsInSession(session, existingTargets, scanRunId, onProgress, skipAuthCheck)
    }

    suspend fun probeStructure(
        sampleTarget: ContractTargetEntity? = null,
        session: SessionHandle? = null,
        existingWebView: WebView? = null,
        accountId: String = DEFAULT_ACCOUNT_ID,
    ): StructureProbeReport {
        if (session != null) {
            return probeStructureInSession(session, sampleTarget)
        }
        if (existingWebView != null) {
            val bridgeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val identityStore = IdentityStore()
            val bridge = FlameBridge(identityStore, bridgeScope)
            val tempSession = SessionHandle(
                webView = existingWebView,
                identityStore = identityStore,
                bridge = bridge,
                mainFrameError = AtomicReference(null),
                httpError = AtomicReference(null),
                documentStartSupported = true,
                webViewVersion = WebViewCompat.getCurrentWebViewPackage(appContext)?.versionName.orEmpty(),
                accountId = accountId,
                profileName = WebViewProfileRegistry.profileNameForAccount(accountId),
            )
            return try {
                probeStructureInSession(tempSession, sampleTarget)
            } finally {
                bridge.clearAll()
                bridgeScope.coroutineContext[Job]?.cancel()
            }
        }
        return withOffscreenSession(accountId = accountId) { created ->
            probeStructureInSession(created, sampleTarget)
        }
    }

    suspend fun sendText(
        target: ContractTargetEntity,
        text: String,
        isVisibleActivity: Boolean = false,
        session: SessionHandle? = null,
        onStageSending: (suspend () -> Unit)? = null,
        onStageConfirming: (suspend () -> Unit)? = null,
        accountId: String = DEFAULT_ACCOUNT_ID,
    ): SendExecutionResult {
        if (session == null) {
            return withOffscreenSession(accountId = accountId) { created ->
                val auth = checkAuthInSession(created, AUTH_WAIT_TIMEOUT_MS)
                if (auth.outcome != AuthProbeOutcome.AUTHENTICATED) {
                    return@withOffscreenSession SendExecutionResult(
                        jobStatus = JobStatus.FAILED_RETRYABLE,
                        failureClass = authOutcomeToFailureClass(auth.outcome),
                        coreSkeletonBroken = false,
                        summaryDetail = auth.detail ?: "登录态或网络检查未通过",
                    )
                }
                sendTextInSession(
                    session = created,
                    target = target,
                    text = text,
                    isVisibleActivity = isVisibleActivity,
                    onStageSending = onStageSending,
                    onStageConfirming = onStageConfirming,
                )
            }
        }
        return sendTextInSession(
            session = session,
            target = target,
            text = text,
            isVisibleActivity = isVisibleActivity,
            onStageSending = onStageSending,
            onStageConfirming = onStageConfirming,
        )
    }

    suspend fun sendSticker(
        target: ContractTargetEntity,
        stickerName: String,
        stickerLabel: String? = null,
        stickerCategory: String? = null,
        fallbackIndex: Int? = null,
        session: SessionHandle? = null,
        onStageSending: (suspend () -> Unit)? = null,
        onStageConfirming: (suspend () -> Unit)? = null,
        accountId: String = DEFAULT_ACCOUNT_ID,
        canDispatchFallbackClick: (() -> Boolean)? = null,
    ): SendExecutionResult {
        if (session == null) {
            return withOffscreenSession(accountId = accountId) { created ->
                val auth = checkAuthInSession(created, AUTH_WAIT_TIMEOUT_MS)
                if (auth.outcome != AuthProbeOutcome.AUTHENTICATED) {
                    return@withOffscreenSession SendExecutionResult(
                        jobStatus = JobStatus.FAILED_RETRYABLE,
                        failureClass = authOutcomeToFailureClass(auth.outcome),
                        coreSkeletonBroken = false,
                        summaryDetail = auth.detail ?: "登录态或网络检查未通过",
                    )
                }
                sendStickerInSession(
                    session = created,
                    target = target,
                    stickerName = stickerName,
                    stickerLabel = stickerLabel,
                    stickerCategory = stickerCategory,
                    fallbackIndex = fallbackIndex,
                    onStageSending = onStageSending,
                    onStageConfirming = onStageConfirming,
                    canDispatchFallbackClick = canDispatchFallbackClick,
                )
            }
        }
        return sendStickerInSession(
            session = session,
            target = target,
            stickerName = stickerName,
            stickerLabel = stickerLabel,
            stickerCategory = stickerCategory,
            fallbackIndex = fallbackIndex,
            onStageSending = onStageSending,
            onStageConfirming = onStageConfirming,
            canDispatchFallbackClick = canDispatchFallbackClick,
        )
    }

    suspend fun sendImage(
        session: SessionHandle? = null,
        target: ContractTargetEntity,
        imageFile: File?,
        imageContentUri: Uri?,
        onStageSending: (suspend () -> Unit)? = null,
        onStageConfirming: (suspend () -> Unit)? = null,
        accountId: String = DEFAULT_ACCOUNT_ID,
    ): SendExecutionResult {
        if (!isValidImageFile(imageFile)) {
            return missingImageTerminalResult()
        }
        if (session == null) {
            return withOffscreenSession(accountId = accountId) { created ->
                val auth = checkAuthInSession(created, AUTH_WAIT_TIMEOUT_MS)
                if (auth.outcome != AuthProbeOutcome.AUTHENTICATED) {
                    return@withOffscreenSession SendExecutionResult(
                        jobStatus = JobStatus.FAILED_RETRYABLE,
                        failureClass = authOutcomeToFailureClass(auth.outcome),
                        coreSkeletonBroken = false,
                        summaryDetail = auth.detail ?: "登录态或网络检查未通过",
                    )
                }
                sendImageInSession(
                    session = created,
                    target = target,
                    imageFile = imageFile,
                    imageContentUri = imageContentUri,
                    onStageSending = onStageSending,
                    onStageConfirming = onStageConfirming,
                )
            }
        }
        return sendImageInSession(
            session = session,
            target = target,
            imageFile = imageFile,
            imageContentUri = imageContentUri,
            onStageSending = onStageSending,
            onStageConfirming = onStageConfirming,
        )
    }

    suspend fun repairTargetIdentity(
        target: ContractTargetEntity,
        session: SessionHandle? = null,
        accountId: String = DEFAULT_ACCOUNT_ID,
    ): IdentityRepairResult {
        if (session != null) {
            return repairTargetIdentityInSession(session, target)
        }
        return withOffscreenSession(accountId = accountId) { created ->
            val auth = checkAuthInSession(created, AUTH_WAIT_TIMEOUT_MS)
            if (auth.outcome != AuthProbeOutcome.AUTHENTICATED) {
                return@withOffscreenSession IdentityRepairResult(
                    repaired = false,
                    detail = auth.detail ?: "当前未登录，无法补采身份",
                )
            }
            repairTargetIdentityInSession(created, target)
        }
    }

    internal suspend fun repairTargetIdentityInSession(
        session: SessionHandle,
        target: ContractTargetEntity,
    ): IdentityRepairResult {
        val bundle = selectorBundleStore.current()
        val opened = openConversation(
            session = session,
            bundle = bundle,
            targetName = target.nicknameSnapshot,
            expectedUserId = target.platformUserId,
            expectedConversationId = target.platformConversationId,
        )
        if (opened.ambiguous) {
            return IdentityRepairResult(false, ambiguous = true, detail = "找到多个同名会话，为避免选错，请先修改备注再扫描。")
        }
        if (!opened.opened) {
            return IdentityRepairResult(false, detail = "没有找到这个会话，请确认好友备注或群名后再扫描。")
        }
        if (!opened.exact) {
            return IdentityRepairResult(
                repaired = false,
                detail = "右侧会话标题与目标名不完全一致，已阻止自动绑定",
            )
        }
        val uid = opened.observedPlatformUserId
        val cid = opened.observedPlatformConversationId
        if (uid == null && cid == null) {
            return IdentityRepairResult(
                repaired = false,
                detail = "已打开会话，但本次未观察到唯一平台 ID",
            )
        }
        return IdentityRepairResult(
            repaired = true,
            platformUserId = uid,
            platformHandle = opened.observedPlatformHandle,
            platformConversationId = cid,
            conversationType = opened.observedConversationType ?: if (cid != null) "group" else "friend",
            detail = "已安全补采并核验唯一平台身份",
        )
    }

    internal suspend fun sendTextInSession(
        session: SessionHandle,
        target: ContractTargetEntity,
        text: String,
        isVisibleActivity: Boolean = false,
        onStageSending: (suspend () -> Unit)? = null,
        onStageConfirming: (suspend () -> Unit)? = null,
    ): SendExecutionResult {
        val bundle = selectorBundleStore.current()
        val opened = openConversation(
            session = session,
            bundle = bundle,
            targetName = target.nicknameSnapshot,
            expectedUserId = target.platformUserId,
            expectedConversationId = target.platformConversationId,
        )
        if (!opened.opened || !opened.exact) return opened.lookupFailure()

        onStageSending?.invoke()

        val editorReady = waitForEditorReady(session, bundle, EDITOR_READY_TIMEOUT_MS)
        if (!editorReady) {
            return SendExecutionResult(
                jobStatus = JobStatus.FAILED_TERMINAL,
                failureClass = FailureClass.DOM_CHANGED,
                coreSkeletonBroken = true,
                summaryDetail = "核心页面结构缺失：未找到可见聊天输入框",
            )
        }

        val emptyCheck = evalObject(session.webView, DouyinJsScripts.buildCheckEditorEmptyJs(bundle))
        if (emptyCheck == null || !emptyCheck.boolOrDefault("editorVisible", false)) {
            return SendExecutionResult(
                jobStatus = JobStatus.FAILED_RETRYABLE,
                failureClass = FailureClass.OTHER,
                summaryDetail = "输入框未就绪，已跳过本次发送",
            )
        }
        if (!emptyCheck.boolOrDefault("empty", false)) {
            return SendExecutionResult(
                jobStatus = JobStatus.FAILED_RETRYABLE,
                failureClass = FailureClass.OTHER,
                summaryDetail = "输入框存在残留草稿，已中止发送防误拼接",
            )
        }

        var inputMethod = "js_execCommand"
        val insertRes = evalObject(
            session.webView,
            DouyinJsScripts.buildInsertTextExecCommandJs(bundle, text),
        )
        val insertOk = insertRes?.boolOrDefault("ok", false) == true
        delay(220L)

        var verifyRes = evalObject(
            session.webView,
            DouyinJsScripts.buildVerifyEditorTextAndSendReadyJs(bundle, text),
        )
        var textMatched = insertOk && verifyRes?.boolOrDefault("textMatched", false) == true

        if (!textMatched && isVisibleActivity) {
            val committed = tryAndroidImeCommit(session.webView, text)
            if (committed) {
                inputMethod = "android_ime"
                delay(220L)
                verifyRes = evalObject(
                    session.webView,
                    DouyinJsScripts.buildVerifyEditorTextAndSendReadyJs(bundle, text),
                )
                textMatched = verifyRes?.boolOrDefault("textMatched", false) == true
            }
        }

        if (!textMatched) {
            return SendExecutionResult(
                jobStatus = JobStatus.FAILED_RETRYABLE,
                failureClass = FailureClass.OTHER,
                inputMethodUsed = inputMethod,
                summaryDetail = "写入后去零宽字符强校验未通过，尚未触发发送",
                observedPlatformUserId = opened.observedPlatformUserId,
                observedPlatformHandle = opened.observedPlatformHandle,
                observedPlatformConversationId = opened.observedPlatformConversationId,
                observedConversationType = opened.observedConversationType,
            )
        }

        if (verifyRes?.boolOrDefault("sendButtonReady", false) != true) {
            return SendExecutionResult(
                jobStatus = JobStatus.FAILED_RETRYABLE,
                failureClass = FailureClass.DOM_CHANGED,
                coreSkeletonBroken = true,
                inputMethodUsed = inputMethod,
                summaryDetail = "发送按钮未呈现可用状态，尚未触发发送",
            )
        }

        waitForMessageListSettled(
            session = session,
            bundle = bundle,
            minWaitMs = 500L,
            maxWaitMs = 1_500L,
        )

        val normalizedKey = DouyinJsScripts.stripBlankAndZeroWidth(text)
        val baseline = evalObject(
            session.webView,
            DouyinJsScripts.buildSampleTextConfirmJs(bundle, normalizedKey, captureBaseline = true),
        )
        if (baseline?.get("baselineReady") != true) {
            return SendExecutionResult(
                jobStatus = JobStatus.FAILED_RETRYABLE,
                failureClass = FailureClass.OTHER,
                inputMethodUsed = inputMethod,
                summaryDetail = "点击前无法核实输入内容或消息列表，尚未触发发送",
            )
        }

        // 先将状态落为 CONFIRMING 再点击不可逆发送按钮，防止进程强杀后漏判为可重试
        onStageConfirming?.invoke()
        val clickRes = evalObject(session.webView, DouyinJsScripts.buildClickSendButtonJs(bundle, text))
        val pollScript = DouyinJsScripts.buildSampleTextConfirmJs(bundle, normalizedKey)
        val outcome = SendConfirmer.confirmTextAfterClick(
            clickResult = clickRes,
            clockMs = { SystemClock.elapsedRealtime() },
        ) {
            SendConfirmer.textPollSample(evalObject(session.webView, pollScript))
        }
        return when (outcome) {
            ConfirmOutcome.SUCCEEDED -> SendExecutionResult(
                jobStatus = JobStatus.SUCCEEDED,
                inputMethodUsed = inputMethod,
                summaryDetail = "本机已连续确认新增的本人文本气泡，输入框已清空",
                observedPlatformUserId = opened.observedPlatformUserId,
                observedPlatformHandle = opened.observedPlatformHandle,
                observedPlatformConversationId = opened.observedPlatformConversationId,
                observedConversationType = opened.observedConversationType,
            )
            ConfirmOutcome.RETRYABLE_FAILURE -> SendExecutionResult(
                jobStatus = JobStatus.FAILED_RETRYABLE,
                failureClass = FailureClass.OTHER,
                inputMethodUsed = inputMethod,
                summaryDetail = "点击前输入内容或按钮状态已变化，未触发发送",
            )
            ConfirmOutcome.UNKNOWN_REQUIRES_REVIEW,
            ConfirmOutcome.CONFIRMING_PENDING,
            -> SendExecutionResult(
                jobStatus = JobStatus.UNKNOWN_REQUIRES_REVIEW,
                failureClass = FailureClass.UNKNOWN_OUTCOME,
                inputMethodUsed = inputMethod,
                summaryDetail = "无法确认文本是否发出，已阻止自动重发，请到抖音核对",
                observedPlatformUserId = opened.observedPlatformUserId,
                observedPlatformHandle = opened.observedPlatformHandle,
                observedPlatformConversationId = opened.observedPlatformConversationId,
                observedConversationType = opened.observedConversationType,
            )
        }
    }

    private data class StickerIdentityGuardContext(
        val peerUid: String?,
        val cachedPeerUid: String?,
        val foreignPeerUids: Set<String>,
        val groupId: String?,
        val targetType: String?,
    )

    internal suspend fun sendStickerInSession(
        session: SessionHandle,
        target: ContractTargetEntity,
        stickerName: String,
        stickerLabel: String? = null,
        stickerCategory: String? = null,
        fallbackIndex: Int? = null,
        onStageSending: (suspend () -> Unit)? = null,
        onStageConfirming: (suspend () -> Unit)? = null,
        canDispatchFallbackClick: (() -> Boolean)? = null,
    ): SendExecutionResult {
        if (session.accountId != target.accountId) return OpenConversationResult(false, false).lookupFailure()
        val bundle = selectorBundleStore.current()
        val opened = openConversation(
            session = session,
            bundle = bundle,
            targetName = target.nicknameSnapshot,
            expectedUserId = target.platformUserId,
            expectedConversationId = target.platformConversationId,
        )
        if (!opened.opened || !opened.exact) return opened.lookupFailure()

        suspend fun resolveIdentityContext(
            baselineContext: StickerIdentityGuardContext? = null,
        ): StickerIdentityGuardContext? {
            session.bridge.awaitPendingJobs(300L)
            val peerStatus = session.identityStore.resolveStickerPeerUid(opened.observedPlatformUserId)
            if (peerStatus is IdentityStore.StickerPeerUidStatus.Conflict) return null
            val resolvedPeerUid = (peerStatus as? IdentityStore.StickerPeerUidStatus.Resolved)?.uid
            val resolvedCachedPeerUid = if (resolvedPeerUid == null) {
                session.identityStore.cachedStickerPeerUidHint(opened.observedPlatformUserId)
            } else {
                null
            }
            if (baselineContext != null &&
                (baselineContext.peerUid != resolvedPeerUid || baselineContext.cachedPeerUid != resolvedCachedPeerUid)
            ) {
                return null
            }
            val rightTitle = opened.observedRightTitle
            if (rightTitle != null) {
                if (opened.observedPlatformUserId != null) {
                    val titleUsers = session.identityStore.userIdsForLabel(rightTitle)
                    if (titleUsers.any { it != opened.observedPlatformUserId } ||
                        session.identityStore.groupIdsForLabel(rightTitle).isNotEmpty()
                    ) {
                        return null
                    }
                }
                if (opened.observedPlatformConversationId != null) {
                    val titleGroups = session.identityStore.groupIdsForLabel(rightTitle)
                    if (titleGroups.any { it != opened.observedPlatformConversationId } ||
                        session.identityStore.userIdsForLabel(rightTitle).isNotEmpty()
                    ) {
                        return null
                    }
                }
            }
            return StickerIdentityGuardContext(
                peerUid = resolvedPeerUid,
                cachedPeerUid = resolvedCachedPeerUid,
                foreignPeerUids = session.identityStore.foreignPeerUids(
                    targetUserId = opened.observedPlatformUserId,
                    selfUid = session.authenticatedSelfUid,
                ),
                groupId = opened.observedPlatformConversationId,
                targetType = opened.observedConversationType ?: when {
                    opened.observedPlatformConversationId != null -> "group"
                    opened.observedPlatformUserId != null -> "friend"
                    else -> null
                },
            )
        }

        fun unknownAfterDispatchResult(
            observation: StickerObservation? = null,
            detail: String,
        ) = SendExecutionResult(
            jobStatus = JobStatus.UNKNOWN_REQUIRES_REVIEW,
            failureClass = FailureClass.UNKNOWN_OUTCOME,
            inputMethodUsed = "sticker_click",
            stickerObservation = observation,
            summaryDetail = detail,
            observedPlatformUserId = opened.observedPlatformUserId,
            observedPlatformHandle = opened.observedPlatformHandle,
            observedPlatformConversationId = opened.observedPlatformConversationId,
            observedConversationType = opened.observedConversationType,
        )

        onStageSending?.invoke()

        if (!waitForEditorReady(session, bundle, EDITOR_READY_TIMEOUT_MS)) {
            return SendExecutionResult(
                jobStatus = JobStatus.FAILED_TERMINAL,
                failureClass = FailureClass.DOM_CHANGED,
                coreSkeletonBroken = true,
                summaryDetail = "核心页面结构缺失：未找到可见聊天输入框",
            )
        }

        // 先等当前会话的历史消息和图片完成初步水合，避免与发送动作并发渲染造成基线失真
        val historySettled = waitForMessageListSettled(session, bundle)

        return try {
            // 首击前若编辑器已存在未归属本次的文字或嵌入式草稿，立即停止点击并转安全非重发结果。
            val preDraftProbe = evalObject(
                session.webView,
                DouyinJsScripts.buildInspectPendingStickerDraftJs(bundle),
            )
            if (preDraftProbe?.boolOrDefault("editorFound", false) != true) {
                return SendExecutionResult(
                    jobStatus = JobStatus.FAILED_RETRYABLE,
                    failureClass = FailureClass.OTHER,
                    inputMethodUsed = "sticker_click",
                    summaryDetail = "未找到可见聊天输入框，尚未触发发送",
                )
            }
            if (preDraftProbe.boolOrDefault("hasDraft", true)) {
                return SendExecutionResult(
                    jobStatus = JobStatus.FAILED_TERMINAL,
                    failureClass = FailureClass.OTHER,
                    inputMethodUsed = "sticker_click",
                    summaryDetail = "输入框已存在未发送的草稿或图片，已中止本次表情发送",
                )
            }

            val alreadyOpenRes = evalObject(
                session.webView,
                DouyinJsScripts.buildCheckStickerPanelReadyJs(bundle),
            )
            val alreadyReady = alreadyOpenRes?.boolOrDefault("panelFound", false) == true &&
                (alreadyOpenRes.intOrNull("itemCount") ?: 0) > 0
            if (!alreadyReady) {
                val openBtnRes = evalObject(
                    session.webView,
                    DouyinJsScripts.buildOpenStickerPanelJs(bundle),
                )
                if (openBtnRes?.boolOrDefault("clicked", false) != true) {
                    return SendExecutionResult(
                        jobStatus = JobStatus.FAILED_RETRYABLE,
                        failureClass = FailureClass.OTHER,
                        inputMethodUsed = "sticker_click",
                        summaryDetail = "未找到表情面板触发按钮",
                    )
                }

                val panelReady = waitForStickerPanelItems(session, bundle, STICKER_PANEL_TIMEOUT_MS)
                if (!panelReady) {
                    return SendExecutionResult(
                        jobStatus = JobStatus.FAILED_RETRYABLE,
                        failureClass = FailureClass.OTHER,
                        inputMethodUsed = "sticker_click",
                        summaryDetail = "表情面板打开后未渲染出可用表情项",
                    )
                }
            }

            var identityCtx = resolveIdentityContext()
                ?: return OpenConversationResult(false, false, ambiguous = true, reason = "uid_conflict").lookupFailure()

            suspend fun captureBaseline(ctx: StickerIdentityGuardContext): Pair<Map<String, Int>?, SendExecutionResult?> {
                val beforeMediaObj = evalObject(
                    session.webView,
                    DouyinJsScripts.buildStickerBaselineJs(
                        bundle = bundle,
                        selfUid = session.authenticatedSelfUid,
                        peerUid = ctx.peerUid,
                        groupId = ctx.groupId,
                        historySettled = historySettled,
                        targetType = ctx.targetType,
                        peerConflict = false,
                        cachedPeerUid = ctx.cachedPeerUid,
                        foreignPeerUids = ctx.foreignPeerUids,
                    ),
                )
                if (beforeMediaObj?.get("identityMismatch") == true) {
                    return null to OpenConversationResult(false, false).lookupFailure()
                }
                if (beforeMediaObj?.get("editorNotEmpty") == true) {
                    return null to SendExecutionResult(
                        jobStatus = JobStatus.FAILED_TERMINAL,
                        failureClass = FailureClass.OTHER,
                        inputMethodUsed = "sticker_click",
                        summaryDetail = "输入框已存在未发送的草稿或图片，已中止本次表情发送",
                    )
                }
                val multiset = SendConfirmer.stickerBaseline(beforeMediaObj)
                if (multiset == null) {
                    return null to SendExecutionResult(
                        jobStatus = JobStatus.FAILED_RETRYABLE,
                        failureClass = FailureClass.OTHER,
                        inputMethodUsed = "sticker_click",
                        summaryDetail = "无法读取表情发送前的消息列表，尚未触发发送",
                    )
                }
                return multiset to null
            }

            var (beforeMultiset, baselineErr) = captureBaseline(identityCtx)
            if (baselineErr != null || beforeMultiset == null) return baselineErr!!

            var categoryDispatched = false
            if (!stickerCategory.isNullOrBlank()) {
                val switchRes = evalObject(
                    session.webView,
                    DouyinJsScripts.buildSwitchStickerCategoryJs(bundle, stickerCategory),
                )
                if (switchRes == null) {
                    return unknownAfterDispatchResult(
                        observation = StickerObservation.SAMPLE_MISSING,
                        detail = "表情分类切换求值超时，无法确认是否触发点击，已阻止自动重发",
                    )
                }
                val switched = switchRes["clicked"] == true
                val anySwitchClick = switchRes["dispatchedAnyClick"] == true
                if (!switched && !anySwitchClick) {
                    when (switchRes.stringOrNull("reason")) {
                        "conversation_changed" -> return OpenConversationResult(false, false).lookupFailure()
                        "editor_not_empty" -> return SendExecutionResult(
                            jobStatus = JobStatus.FAILED_TERMINAL,
                            failureClass = FailureClass.OTHER,
                            inputMethodUsed = "sticker_click",
                            summaryDetail = "输入框已存在未发送的草稿或图片，已中止本次表情发送",
                        )
                    }
                } else {
                    categoryDispatched = true
                    val panelReadyAfterCat = waitForStickerPanelItems(session, bundle, STICKER_PANEL_TIMEOUT_MS)
                    if (!panelReadyAfterCat) {
                        return unknownAfterDispatchResult(
                            detail = "切换表情分类后未重新检测到可用面板，已阻止自动重发",
                        )
                    }
                    identityCtx = resolveIdentityContext(identityCtx)
                        ?: return unknownAfterDispatchResult(
                            detail = "切换表情分类后会话或身份映射发生冲突，已阻止自动重发",
                        )
                    val (refreshedMultiset, refreshedErr) = captureBaseline(identityCtx)
                    if (refreshedErr != null || refreshedMultiset == null) {
                        return unknownAfterDispatchResult(
                            detail = "切换表情分类后无法重新核对发送前基线，已阻止自动重发",
                        )
                    }
                    beforeMultiset = refreshedMultiset
                }
            }

            // 不可逆点击前复核最新身份映射状态，避免基线生成后才到达的冲突映射漏检。
            if (resolveIdentityContext(identityCtx) == null) {
                return if (categoryDispatched) {
                    unknownAfterDispatchResult(detail = "点击前检测到会话或身份映射冲突，因已有面板交互已阻止自动重发")
                } else {
                    OpenConversationResult(false, false, ambiguous = true, reason = "uid_conflict").lookupFailure()
                }
            }

            onStageConfirming?.invoke()

            if (resolveIdentityContext(identityCtx) == null) {
                return if (categoryDispatched) {
                    unknownAfterDispatchResult(detail = "落库后点击前检测到身份映射冲突，因已有面板交互已阻止自动重发")
                } else {
                    OpenConversationResult(false, false, ambiguous = true, reason = "uid_conflict").lookupFailure()
                }
            }

            val clickWallMs = System.currentTimeMillis()
            val clickStickerRes = evalObject(
                session.webView,
                DouyinJsScripts.buildClickStickerJs(
                    bundle = bundle,
                    stickerName = stickerName,
                    stickerLabel = stickerLabel,
                    stickerCategory = null,
                    fallbackIndex = fallbackIndex,
                    clickWallMs = clickWallMs,
                ),
            )
            val anyClickDispatched = categoryDispatched || clickStickerRes?.get("dispatchedAnyClick") == true
            if (clickStickerRes?.get("clicked") == false && !anyClickDispatched) {
                return when (clickStickerRes.stringOrNull("reason")) {
                    "conversation_changed" -> OpenConversationResult(false, false).lookupFailure()
                    "editor_not_empty" -> SendExecutionResult(
                        jobStatus = JobStatus.FAILED_TERMINAL,
                        failureClass = FailureClass.OTHER,
                        inputMethodUsed = "sticker_click",
                        summaryDetail = "输入框已存在未发送的草稿或图片，已中止本次表情发送",
                    )
                    else -> SendExecutionResult(
                        jobStatus = JobStatus.FAILED_RETRYABLE,
                        failureClass = FailureClass.OTHER,
                        inputMethodUsed = "sticker_click",
                        summaryDetail = "表情面板中未匹配到目标表情",
                    )
                }
            }
            if (clickStickerRes?.get("clicked") == false && anyClickDispatched) {
                return unknownAfterDispatchResult(
                    detail = "已触发面板点击后未能命中目标表情，无法排除派发可能，已阻止自动重发",
                )
            }
            val clickMethod = clickStickerRes?.stringOrNull("method") ?: "unknown"
            val targetTag = clickStickerRes?.stringOrNull("targetTag").orEmpty().ifBlank { "?" }

            suspend fun verifyFinalBeforeSuccess(
                activeClickWallMs: Long,
                clickResult: Map<String, Any?>?,
                expectedGeneration: Int,
                expectedMultiset: Map<String, Int>,
            ): StickerConfirmation {
                if (resolveIdentityContext(identityCtx) == null) {
                    return StickerConfirmation(ConfirmOutcome.UNKNOWN_REQUIRES_REVIEW, StickerObservation.UNSTABLE)
                }
                val finalSample = sampleStickerPoll(session, bundle, activeClickWallMs)
                if (finalSample.failureMarkerHit) {
                    return StickerConfirmation(ConfirmOutcome.UNKNOWN_REQUIRES_REVIEW, StickerObservation.FAILURE_SIGNAL)
                }
                if (finalSample.sampleMissing) {
                    return StickerConfirmation(ConfirmOutcome.UNKNOWN_REQUIRES_REVIEW, StickerObservation.SAMPLE_MISSING)
                }
                if (finalSample.pending) {
                    return StickerConfirmation(ConfirmOutcome.UNKNOWN_REQUIRES_REVIEW, StickerObservation.PENDING)
                }
                if (finalSample.identityConflict) {
                    return StickerConfirmation(ConfirmOutcome.UNKNOWN_REQUIRES_REVIEW, StickerObservation.UNSTABLE)
                }
                val sameCandidate = finalSample.generation == expectedGeneration &&
                    finalSample.afterMultiset == expectedMultiset
                val confirmed = sameCandidate &&
                    SendConfirmer.isStickerSampleConfirmed(finalSample, beforeMultiset, clickResult)
                return if (confirmed) {
                    StickerConfirmation(ConfirmOutcome.SUCCEEDED)
                } else {
                    StickerConfirmation(ConfirmOutcome.UNKNOWN_REQUIRES_REVIEW, StickerObservation.UNSTABLE)
                }
            }

            var blocksDraftPublish = false
            var confirmedGeneration = 0
            var confirmedMultiset: Map<String, Int> = emptyMap()
            var confirmation = SendConfirmer.confirmStickerAfterClick(
                clickResult = clickStickerRes,
                beforeMultiset = beforeMultiset,
                postClickSettleMs = STICKER_POST_CLICK_SETTLE_MS,
                timeoutMs = SendConfirmer.DEFAULT_CONFIRM_TIMEOUT_MS,
                pollIntervalMs = SendConfirmer.DEFAULT_POLL_INTERVAL_MS,
                clockMs = { SystemClock.elapsedRealtime() },
                onConfirmedCandidate = { gen, multiset ->
                    confirmedGeneration = gen
                    confirmedMultiset = multiset
                },
            ) {
                val sample = sampleStickerPoll(session, bundle, clickWallMs)
                if (sample.blocksDraftPublish) blocksDraftPublish = true
                sample
            }
            if (confirmation.outcome == ConfirmOutcome.SUCCEEDED) {
                confirmation = verifyFinalBeforeSuccess(
                    clickWallMs,
                    clickStickerRes,
                    confirmedGeneration,
                    confirmedMultiset,
                )
                if (confirmation.outcome == ConfirmOutcome.SUCCEEDED) {
                    return SendExecutionResult(
                        jobStatus = JobStatus.SUCCEEDED,
                        inputMethodUsed = "sticker_click",
                        summaryDetail = "已连续确认本次新发的表情气泡",
                        observedPlatformUserId = opened.observedPlatformUserId,
                        observedPlatformHandle = opened.observedPlatformHandle,
                        observedPlatformConversationId = opened.observedPlatformConversationId,
                        observedConversationType = opened.observedConversationType,
                    )
                }
                blocksDraftPublish = true
            }
            val firstClickExplicitlyTrue = clickStickerRes?.get("clicked") == true

            // 有请求、气泡、异常、冲突或采样缺失时都不能补点。仅在确认首击只插入本次目标表情草稿时才可发布。
            val canAttemptFallback = firstClickExplicitlyTrue &&
                !blocksDraftPublish &&
                confirmation.observation != StickerObservation.FAILURE_SIGNAL
            val editorHasPendingDraft = if (canAttemptFallback) {
                val draftProbe = evalObject(
                    session.webView,
                    DouyinJsScripts.buildInspectPendingStickerDraftJs(bundle, requireStickerMatch = true),
                )
                draftProbe?.boolOrDefault("editorFound", false) == true &&
                    draftProbe.boolOrDefault("canPublish", false)
            } else {
                false
            }
            var skippedFallbackDueToBoundary = false
            if (canAttemptFallback && editorHasPendingDraft && resolveIdentityContext(identityCtx) != null) {
                if (canDispatchFallbackClick?.invoke() == false) {
                    skippedFallbackDueToBoundary = true
                } else {
                    val publishWallMs = System.currentTimeMillis().coerceAtLeast(clickWallMs + 1L)
                    val sendBtnRes = evalObject(
                        session.webView,
                        DouyinJsScripts.buildClickSendButtonJs(
                            bundle = bundle,
                            stickerClickWallMs = clickWallMs,
                            publishWallMs = publishWallMs,
                        ),
                    )
                    if (SendConfirmer.classifyIrreversibleClickResult(sendBtnRes) ==
                        ClickDispatchOutcome.PROCEED_TO_CONFIRM
                    ) {
                        val activePollWallMs = if (sendBtnRes?.get("clicked") == true) publishWallMs else clickWallMs
                        confirmedGeneration = 0
                        confirmedMultiset = emptyMap()
                        confirmation = SendConfirmer.confirmStickerAfterClick(
                            clickResult = sendBtnRes,
                            beforeMultiset = beforeMultiset,
                            postClickSettleMs = 0L,
                            timeoutMs = SendConfirmer.DEFAULT_CONFIRM_TIMEOUT_MS,
                            pollIntervalMs = SendConfirmer.DEFAULT_POLL_INTERVAL_MS,
                            clockMs = { SystemClock.elapsedRealtime() },
                            onConfirmedCandidate = { gen, multiset ->
                                confirmedGeneration = gen
                                confirmedMultiset = multiset
                            },
                        ) {
                            sampleStickerPoll(session, bundle, activePollWallMs)
                        }
                        if (confirmation.outcome == ConfirmOutcome.SUCCEEDED) {
                            confirmation = verifyFinalBeforeSuccess(
                                activePollWallMs,
                                sendBtnRes,
                                confirmedGeneration,
                                confirmedMultiset,
                            )
                            if (confirmation.outcome == ConfirmOutcome.SUCCEEDED) {
                                return SendExecutionResult(
                                    jobStatus = JobStatus.SUCCEEDED,
                                    inputMethodUsed = "sticker_click",
                                    summaryDetail = "表情通过发布按钮补发后已确认成功",
                                    observedPlatformUserId = opened.observedPlatformUserId,
                                    observedPlatformHandle = opened.observedPlatformHandle,
                                    observedPlatformConversationId = opened.observedPlatformConversationId,
                                    observedConversationType = opened.observedConversationType,
                                )
                            }
                        }
                    }
                }
            }

            SendExecutionResult(
                jobStatus = JobStatus.UNKNOWN_REQUIRES_REVIEW,
                failureClass = FailureClass.UNKNOWN_OUTCOME,
                inputMethodUsed = "sticker_click",
                stickerObservation = confirmation.observation,
                summaryDetail = if (skippedFallbackDueToBoundary) {
                    "已点击目标表情（$clickMethod/$targetTag）但未检测到新增媒体气泡，且已超过业务日或定时截止时间，已停止补点并转人工核对"
                } else {
                    "已点击目标表情（$clickMethod/$targetTag，发送前媒体数 ${beforeMultiset.values.sum()}）但无法确认发送结果，已阻止重复点击"
                },
                observedPlatformUserId = opened.observedPlatformUserId,
                observedPlatformHandle = opened.observedPlatformHandle,
                observedPlatformConversationId = opened.observedPlatformConversationId,
                observedConversationType = opened.observedConversationType,
            )
        } finally {
            withContext(NonCancellable) {
                evalObject(session.webView, DouyinJsScripts.buildResetInputFocusJs(bundle))
            }
        }
    }

    internal suspend fun sendImageInSession(
        session: SessionHandle,
        target: ContractTargetEntity,
        imageFile: File?,
        imageContentUri: Uri?,
        onStageSending: (suspend () -> Unit)? = null,
        onStageConfirming: (suspend () -> Unit)? = null,
    ): SendExecutionResult {
        val imagePin = TemplateImagePinRegistry.pin(imageFile?.absolutePath)
        return try {
            if (!isValidImageFile(imageFile)) {
                return missingImageTerminalResult()
            }
            sendImageInSessionPinned(
                session = session,
                target = target,
                imageFile = imageFile!!,
                imageContentUri = imageContentUri,
                onStageSending = onStageSending,
                onStageConfirming = onStageConfirming,
            )
        } finally {
            runCatching { imagePin?.close() }
        }
    }

    private suspend fun sendImageInSessionPinned(
        session: SessionHandle,
        target: ContractTargetEntity,
        imageFile: File,
        imageContentUri: Uri?,
        onStageSending: (suspend () -> Unit)? = null,
        onStageConfirming: (suspend () -> Unit)? = null,
    ): SendExecutionResult {
        val bundle = selectorBundleStore.current()
        val transport = object : ImageSendTransport {
            override suspend fun openTargetConversation(
                bundle: SelectorBundle,
                target: ContractTargetEntity,
            ): OpenConversationResult = openConversation(
                session = session,
                bundle = bundle,
                targetName = target.nicknameSnapshot,
                expectedUserId = target.platformUserId,
                expectedConversationId = target.platformConversationId,
            )

            override suspend fun waitForEditorReady(bundle: SelectorBundle, timeoutMs: Long): Boolean =
                this@DouyinWebExecutor.waitForEditorReady(session, bundle, timeoutMs)

            override suspend fun waitForMessageListSettled(bundle: SelectorBundle) {
                this@DouyinWebExecutor.waitForMessageListSettled(session, bundle)
            }

            override suspend fun evalJsObject(script: String): Map<String, Any?>? =
                evalObject(session.webView, script)

            override suspend fun dispatchMotionTap(
                cssX: Float,
                cssY: Float,
                viewportWidth: Int,
                viewportHeight: Int,
            ): Boolean = dispatchNativeTapOnWebView(
                webView = session.webView,
                cssX = cssX,
                cssY = cssY,
                viewportWidth = viewportWidth,
                viewportHeight = viewportHeight,
            )

            override suspend fun runWithFileChooserArmed(
                triggerActions: suspend (awaitTriggered: suspend (Long) -> Boolean) -> Boolean,
            ): Boolean {
                val uri = imageContentUri ?: return false
                val request = session.fileChooserSlot.arm(uri)
                return try {
                    triggerActions { timeoutMs ->
                        withTimeoutOrNull(timeoutMs) { request.triggered.await() } == true
                    }
                } finally {
                    session.fileChooserSlot.disarm(request)
                }
            }

            override fun encodeImageForDataTransfer(imageFile: File): EncodedImagePayload? =
                encodeImageFileToPayload(imageFile)

            override fun clockMs(): Long = SystemClock.elapsedRealtime()

            override suspend fun delayMs(ms: Long) {
                delay(ms)
            }
        }
        return try {
            executeImageSend(
                bundle = bundle,
                target = target,
                imageFile = imageFile,
                hasContentUri = imageContentUri != null,
                transport = transport,
                onStageSending = onStageSending,
                onStageConfirming = onStageConfirming,
            )
        } finally {
            withContext(NonCancellable) {
                evalObject(session.webView, DouyinJsScripts.buildResetInputFocusJs(bundle))
            }
        }
    }

    private suspend fun sampleStickerPoll(
        session: SessionHandle,
        bundle: SelectorBundle,
        clickWallMs: Long,
    ): StickerPollSample {
        val sample = evalObject(
            session.webView,
            DouyinJsScripts.buildStickerPollJs(bundle, clickWallMs),
        )
        return SendConfirmer.stickerPollSample(sample)
    }

    private suspend fun checkAuthInSession(
        session: SessionHandle,
        timeoutMs: Long,
        requireConversations: Boolean = true,
    ): AuthCheckResult {
        session.authenticatedSelfUid = null
        val bundle = selectorBundleStore.current()
        val startedAt = SystemClock.elapsedRealtime()
        return retryAuthNetworkErrorOnce(
            timeoutMs = timeoutMs,
            poll = { windowMs, reloadedNetworkErrorOnce ->
                pollAuthInSession(session, bundle, windowMs, reloadedNetworkErrorOnce, requireConversations)
            },
            onRetry = {
                DiagnosticLogStore.recordGlobal(
                    "AUTH", "auth_net_retry", "WARN",
                    "mainErr=${session.mainFrameError.get()?.first ?: "none"} " +
                        "httpErr=${session.httpError.get()?.first ?: "none"} " +
                        "elapsedMs=${SystemClock.elapsedRealtime() - startedAt}",
                    accountTag = DiagnosticLogStore.safeAccountTag(session.accountId),
                )
            },
            reload = {
                withContext(Dispatchers.Main) {
                    session.mainFrameError.set(null)
                    session.httpError.set(null)
                    session.pageFinished.set(false)
                    session.fallbackHookInjected = false
                    session.webView.loadUrl(bundle.chatUrl)
                }
            },
        )
    }

    private suspend fun pollAuthInSession(
        session: SessionHandle,
        bundle: SelectorBundle,
        timeoutMs: Long,
        reloadedNetworkErrorOnce: Boolean,
        requireConversations: Boolean,
    ): AuthCheckResult {
        val startMs = SystemClock.elapsedRealtime()
        var deadline = startMs + timeoutMs
        var reloadedSkeletonOnce = false
        var consecutiveVerificationSignals = 0
        var consecutiveLoginSignals = 0
        var previousReady = false
        val authScript = DouyinJsScripts.buildAuthAndSelfIdentityProbeJs(bundle)

        val accountTag = DiagnosticLogStore.safeAccountTag(session.accountId)

        fun recordAuthOutcome(
            event: String,
            level: String,
            result: AuthCheckResult,
            probe: Map<String, Any?>?,
            elapsedMs: Long,
            mainErr: Pair<Int, String>?,
            httpErr: Pair<Int, String>?,
            pageFinished: Boolean = session.pageFinished.get(),
            deviceNetworkUsable: Boolean? = null,
        ) {
            val route = sanitizeRouteFeature(probe?.stringOrNull("originPath"))
            val isChatRoute = probe?.boolOrDefault("isChatRoute", false) ?: false
            val verifySig = probe?.stringOrNull("verificationSignal") ?: "none"
            val loginSig = probe?.boolOrDefault("hasQrOrLoginSignal", false) ?: false
            val hasUserInfo = probe?.boolOrDefault("hasLocalStorageUserInfo", false) ?: false
            val convCount = probe?.intOrNull("conversationCount") ?: 0
            val titleLen = probe?.intOrNull("pageTitleLen") ?: 0
            val readyState = when (probe?.stringOrNull("readyState")?.lowercase()) {
                "loading", "interactive", "complete" -> probe.stringOrNull("readyState")!!.lowercase()
                else -> "unknown"
            }
            val detail = buildString {
                append("outcome=").append(result.outcome.name)
                append(" elapsedMs=").append(elapsedMs)
                append(" route=").append(route)
                append(" isChat=").append(isChatRoute)
                append(" verifySig=").append(verifySig)
                append(" loginSig=").append(loginSig)
                append(" userInfo=").append(hasUserInfo)
                append(" convs=").append(convCount)
                append(" titleLen=").append(titleLen)
                append(" pageFin=").append(pageFinished)
                append(" ready=").append(readyState)
                append(" skelMiss=").append(result.skeletonMissingDespiteSession)
                if (deviceNetworkUsable != null) append(" netOk=").append(deviceNetworkUsable)
                if (reloadedSkeletonOnce) append(" reloaded=true")
                if (mainErr != null) append(" mainErr=").append(mainErr.first)
                if (httpErr != null) append(" httpErr=").append(httpErr.first)
            }
            DiagnosticLogStore.recordGlobal(
                category = "AUTH",
                event = event,
                level = level,
                detail = detail,
                accountTag = accountTag,
            )
        }

        while (true) {
            val probe = evalObject(session.webView, authScript)
            val mainErr = session.mainFrameError.get()
            val httpErr = session.httpError.get()
            val nowMs = SystemClock.elapsedRealtime()
            val elapsed = nowMs - startMs

            if (probe != null) {
                val isDouyinHost = probe.boolOrDefault("isDouyinHost", false)
                if (!session.documentStartSupported && isDouyinHost && !session.fallbackHookInjected) {
                    session.fallbackHookInjected = true
                    evalJsRaw(session.webView, DouyinJsScripts.buildIdentityCaptureDocumentStartJs())
                }
                consecutiveVerificationSignals = if (probe.boolOrDefault("verificationRequired", false)) {
                    consecutiveVerificationSignals + 1
                } else {
                    0
                }
                consecutiveLoginSignals = if (probe.boolOrDefault("hasQrOrLoginSignal", false)) {
                    consecutiveLoginSignals + 1
                } else {
                    0
                }
            } else {
                consecutiveVerificationSignals = 0
                consecutiveLoginSignals = 0
            }

            val decision = evaluateAuthPollDecision(
                probe = probe,
                mainErr = mainErr,
                pageFinished = session.pageFinished.get(),
                elapsedMs = elapsed,
                consecutiveVerificationSignals = consecutiveVerificationSignals,
                consecutiveLoginSignals = consecutiveLoginSignals,
                reloadedNetworkErrorOnce = reloadedNetworkErrorOnce,
                requireConversations = requireConversations,
            )
            val readyTwice = previousReady && decision == AuthPollDecision.AUTHENTICATED
            previousReady = decision == AuthPollDecision.AUTHENTICATED
            when (decision) {
                AuthPollDecision.NETWORK_ERROR -> {
                    val result = AuthCheckResult(
                        outcome = AuthProbeOutcome.NETWORK_ERROR,
                        webViewVersion = session.webViewVersion,
                        detail = "页面未能正常加载（网络异常）",
                    )
                    if (reloadedNetworkErrorOnce) {
                        recordAuthOutcome("auth_probe", "WARN", result, probe, elapsed, mainErr, httpErr)
                    }
                    return result
                }

                AuthPollDecision.VERIFICATION_REQUIRED -> {
                    val result = AuthCheckResult(
                        outcome = AuthProbeOutcome.VERIFICATION_REQUIRED,
                        webViewVersion = session.webViewVersion,
                        detail = "检测到抖音安全验证弹窗，请在页面内完成验证",
                    )
                    recordAuthOutcome("auth_verify", "WARN", result, probe, elapsed, mainErr, httpErr)
                    return result
                }

                AuthPollDecision.AUTHENTICATED -> {
                    // 容器可能一闪即逝。第二次必须完整通过同一套验证，不能沿用上一次的页面信息。
                    if (!readyTwice) {
                        delay(CONVERSATION_LIST_HYDRATION_DELAY_MS)
                        continue
                    }
                    val result = AuthCheckResult(
                        outcome = AuthProbeOutcome.AUTHENTICATED,
                        selfUid = probe?.stringOrNull("selfUid"),
                        douyinNickname = probe?.stringOrNull("douyinNickname"),
                        webViewVersion = session.webViewVersion,
                        detail = "登录态有效",
                    )
                    session.authenticatedSelfUid = result.selfUid
                    recordAuthOutcome("auth_ok", "INFO", result, probe, elapsed, mainErr, httpErr)
                    return result
                }

                AuthPollDecision.UNAUTHENTICATED -> {
                    val result = AuthCheckResult(
                        outcome = AuthProbeOutcome.UNAUTHENTICATED,
                        webViewVersion = session.webViewVersion,
                        detail = "页面存在扫码或登录提示，请重新扫码登录",
                    )
                    recordAuthOutcome("auth_unauth", "WARN", result, probe, elapsed, mainErr, httpErr)
                    return result
                }

                AuthPollDecision.CONTINUE -> {
                    val hasUserInfo = probe?.boolOrDefault("hasLocalStorageUserInfo", false) == true
                    val isChatRoute = probe?.boolOrDefault("isChatRoute", true) == true
                    val remainingMs = deadline - nowMs
                    if (
                        probe?.stringOrNull("readyState") != "loading" &&
                        consecutiveLoginSignals == 0 && consecutiveVerificationSignals == 0 &&
                        shouldReloadForMissingSkeleton(
                            hasUserInfo = hasUserInfo,
                            isChatRoute = isChatRoute,
                            pageFinished = session.pageFinished.get(),
                            elapsedMs = elapsed,
                            remainingMs = remainingMs,
                            reloadedSkeletonOnce = reloadedSkeletonOnce,
                            reloadedNetworkErrorOnce = reloadedNetworkErrorOnce,
                        )
                    ) {
                        reloadedSkeletonOnce = true
                        withContext(Dispatchers.Main) {
                            session.mainFrameError.set(null)
                            session.httpError.set(null)
                            session.pageFinished.set(false)
                            session.fallbackHookInjected = false
                            session.webView.reload()
                        }
                        deadline = maxOf(deadline, SystemClock.elapsedRealtime() + SKELETON_RELOAD_MIN_REMAINING_MS)
                        delay(2_500L)
                        continue
                    }
                }
            }

            if (SystemClock.elapsedRealtime() >= deadline) {
                val pageFinishedNow = session.pageFinished.get()
                val deviceNetworkUsable = DeviceNetworkReadiness.snapshot(appContext).usable
                val result = classifyAuthTimeout(
                    probe = probe,
                    mainErr = mainErr,
                    httpErr = httpErr,
                    webViewVersion = session.webViewVersion,
                    pageFinished = pageFinishedNow,
                    deviceNetworkUsable = deviceNetworkUsable,
                )
                if (result.outcome != AuthProbeOutcome.NETWORK_ERROR || reloadedNetworkErrorOnce) {
                    recordAuthOutcome(
                        event = "auth_timeout",
                        level = "WARN",
                        result = result,
                        probe = probe,
                        elapsedMs = elapsed,
                        mainErr = mainErr,
                        httpErr = httpErr,
                        pageFinished = pageFinishedNow,
                        deviceNetworkUsable = deviceNetworkUsable,
                    )
                }
                return result
            }
            delay(500L)
        }
    }

    private suspend fun scanAllChatsInSession(
        session: SessionHandle,
        existingTargets: List<ContractTargetEntity>,
        scanRunId: String,
        onProgress: (suspend (discoveredCount: Int) -> Unit)?,
        skipAuthCheck: Boolean = false,
    ): ScanExecutionResult {
        val auth: AuthCheckResult? = if (skipAuthCheck) {
            null
        } else {
            val checked = checkAuthInSession(session, AUTH_WAIT_TIMEOUT_MS, requireConversations = existingTargets.isNotEmpty())
            if (checked.outcome != AuthProbeOutcome.AUTHENTICATED) {
                return ScanExecutionResult.AuthOrGateFailure(
                    outcome = checked.outcome,
                    detail = checked.detail ?: "未登录或网络不可用，无法扫描会话",
                    skeletonMissingDespiteSession = checked.skeletonMissingDespiteSession,
                )
            }
            checked
        }

        val bundle = selectorBundleStore.current()
        waitForInitialConversationSyncSettle(session, bundle)
        evalObject(session.webView, DouyinJsScripts.buildScrollConversationListStepJs(bundle, 0))
        delay(250L)

        data class RawScannedRow(
            val title: String,
            val spark: ParsedScannedRowSpark,
            val domConversationType: String?,
        )

        val discovered = LinkedHashMap<String, RawScannedRow>()
        val iconVariants = LinkedHashSet<String>()
        var scrollState = ScanScrollState()
        var roundsCompleted = 0
        var stopReason = "max_rounds"
        var lastClientHeight = 0
        var lastScrollerSource = "unknown"
        var sawMidScanGrowth = false
        var didTopRescanAfterGrowth = false
        val scanStartMs = SystemClock.elapsedRealtime()
        val accountTag = DiagnosticLogStore.safeAccountTag(session.accountId)

        for (round in 1..SCAN_MAX_ROUNDS) {
            roundsCompleted = round
            val countBefore = discovered.size
            val pageObj = evalObject(session.webView, DouyinJsScripts.buildScrollAndCollectChatsJs(bundle))
            if (pageObj == null || !pageObj.boolOrDefault("listFound", false)) {
                if (discovered.isEmpty()) {
                    DiagnosticLogStore.recordGlobal(
                        category = "SCAN",
                        event = "scan_dom_miss",
                        level = "WARN",
                        detail = "round=$round listFound=false",
                        accountTag = accountTag,
                    )
                    return ScanExecutionResult.Error(
                        failureClass = FailureClass.DOM_CHANGED,
                        detail = "未找到左侧会话列表容器",
                    )
                }
                stopReason = "list_missing"
                break
            }

            val rawItems = pageObj["items"] as? List<*> ?: emptyList<Any?>()
            for (raw in rawItems) {
                @Suppress("UNCHECKED_CAST")
                val row = raw as? Map<String, Any?> ?: continue
                val parsedSpark = parseScannedRowSpark(row)
                parsedSpark.iconVariant?.let { variant ->
                    if (iconVariants.size < MAX_LOGGED_ICON_VARIANTS) {
                        iconVariants.add(variant)
                    }
                }
                val domGroupId = row.stringOrNull("domGroupId")
                val domGroupTitle = row.stringOrNull("domGroupTitle")
                if (domGroupId != null && domGroupTitle != null) {
                    session.identityStore.ingestGroupRecord(
                        rawConversationId = domGroupId,
                        rawTitle = domGroupTitle,
                        fromDom = true,
                    )
                }
                val domConversationType = row.stringOrNull("domConversationType")
                    ?.takeIf { it == "group" || it == "friend" }
                val title = row.stringOrNull("title") ?: continue
                val existingRow = discovered[title]
                if (existingRow == null) {
                    discovered[title] = RawScannedRow(
                        title = title,
                        spark = parsedSpark,
                        domConversationType = domConversationType,
                    )
                } else {
                    val mergedSpark = mergeScannedRowSpark(existingRow.spark, parsedSpark)
                    val mergedType = existingRow.domConversationType ?: domConversationType
                    if (mergedSpark != existingRow.spark || mergedType != existingRow.domConversationType) {
                        discovered[title] = existingRow.copy(
                            spark = mergedSpark,
                            domConversationType = mergedType,
                        )
                    }
                }
            }

            onProgress?.invoke(discovered.size)

            val newItemsAdded = discovered.size - countBefore
            val atBottom = pageObj.boolOrDefault("atBottom", false)
            val scrollTop = pageObj.intOrNull("scrollTop") ?: 0
            val scrollHeight = pageObj.intOrNull("scrollHeight") ?: 0
            val clientHeight = pageObj.intOrNull("clientHeight") ?: 0
            val protoInFlight = pageObj.intOrNull("protoInFlight") ?: 0
            val protoQuietMs = pageObj.intOrNull("protoQuietMs") ?: -1
            if (clientHeight > 0) lastClientHeight = clientHeight
            pageObj.stringOrNull("scrollerSource")?.let { lastScrollerSource = it }

            val prevGrowths = scrollState.scrollHeightGrowths
            val elapsedMs = SystemClock.elapsedRealtime() - scanStartMs
            val decision = decideNextScanScrollStep(
                state = scrollState,
                round = round,
                newItemsAdded = newItemsAdded,
                atBottom = atBottom,
                scrollTop = scrollTop,
                scrollHeight = scrollHeight,
                clientHeight = clientHeight,
                elapsedMs = elapsedMs,
                protoInFlight = protoInFlight,
                protoQuietMs = protoQuietMs,
            )
            scrollState = decision.nextState
            if (scrollState.scrollHeightGrowths > prevGrowths && scrollTop > 0) {
                sawMidScanGrowth = true
            }
            if (!decision.shouldContinue) {
                if (decision.stopReason == "bottom_settled" && sawMidScanGrowth && !didTopRescanAfterGrowth &&
                    round < SCAN_MAX_ROUNDS - 4 && elapsedMs < SCAN_MAX_DURATION_MS - 10_000L
                ) {
                    didTopRescanAfterGrowth = true
                    scrollState = scrollState.copy(
                        bottomStagnantRounds = 0,
                        midIdleRounds = 0,
                        noNewItemRounds = 0,
                        lastScrollTop = -1,
                    )
                    evalObject(session.webView, DouyinJsScripts.buildScrollConversationListStepJs(bundle, 0))
                    delay(SCAN_STEP_DELAY_MS)
                    continue
                }
                stopReason = decision.stopReason ?: "stopped"
                break
            }
            if (decision.nudgeBottom) {
                // 跨帧先上拉一小段再滚到底，避免同步赋值被浏览器合并导致翻页监听器不触发
                evalObject(
                    session.webView,
                    DouyinJsScripts.buildScrollConversationListStepJs(
                        bundle = bundle,
                        deltaPx = -SCAN_BOTTOM_PULLBACK_PX,
                        nudgeBottom = false,
                    ),
                )
                delay(SCAN_BOTTOM_PULLBACK_DELAY_MS)
                evalObject(
                    session.webView,
                    DouyinJsScripts.buildScrollConversationListStepJs(
                        bundle = bundle,
                        deltaPx = maxOf(decision.stepPx, SCAN_BOTTOM_PULLBACK_PX * 2),
                        nudgeBottom = false,
                    ),
                )
            } else {
                evalObject(
                    session.webView,
                    DouyinJsScripts.buildScrollConversationListStepJs(
                        bundle = bundle,
                        deltaPx = decision.stepPx,
                        nudgeBottom = false,
                    ),
                )
            }
            delay(decision.delayMs)
        }

        session.bridge.awaitPendingJobs(2_000L)
        loadIndexedDbIdentitiesOnce(session)

        val activeTargets = existingTargets.filter { it.deletedAt == null }
        val deletedTargets = existingTargets.filter { it.deletedAt != null }

        val rawCandidates = discovered.values.map { row ->
            val userMatch = session.identityStore.matchUser(row.title)
            val groupMatch = session.identityStore.matchGroup(row.title)

            val (convType, matchStatus, pUserId, pHandle, pConvId, matchDetail) = resolveCandidateIdentity(
                userMatch = userMatch,
                groupMatch = groupMatch,
                domConversationType = row.domConversationType,
            )

            val activeMatch = matchExistingTarget(
                displayName = row.title,
                conversationType = convType,
                platformUserId = pUserId,
                platformConversationId = pConvId,
                targets = activeTargets,
            )
            val deletedMatch = if (activeMatch == null) {
                matchExistingTarget(
                    displayName = row.title,
                    conversationType = convType,
                    platformUserId = pUserId,
                    platformConversationId = pConvId,
                    targets = deletedTargets,
                )
            } else {
                null
            }

            ScannedChatCandidate(
                displayName = row.title,
                conversationType = convType,
                sparkDays = row.spark.sparkDays,
                sparkKind = row.spark.sparkKind,
                sparkLabel = row.spark.sparkLabel,
                matchStatus = matchStatus,
                platformUserId = pUserId,
                platformHandle = pHandle,
                platformConversationId = pConvId,
                matchDetail = matchDetail,
                alreadyImported = activeMatch != null,
                existingTargetId = activeMatch?.id ?: deletedMatch?.id,
                preselected = false,
                sparkLitToday = row.spark.sparkLitToday,
            )
        }

        val sortedCandidates = ScanReconciliationBuilder.sortAndComputePreselection(rawCandidates)
        val sparkCount = sortedCandidates.count { ScanReconciliationBuilder.hasOfficialSpark(it) }
        val litCount = sortedCandidates.count { it.sparkLitToday == true }
        val grayCount = sortedCandidates.count { it.sparkLitToday == false }
        val snapshot = ScanReconciliationSnapshot(
            scanRunId = scanRunId,
            scannedAtEpochMs = System.currentTimeMillis(),
            discoveredCount = sortedCandidates.size,
            sparkCount = sparkCount,
            candidates = sortedCandidates,
        )
        val variantsSummary = if (iconVariants.isEmpty()) "none" else iconVariants.joinToString(",")
        val idStats = session.identityStore.stats()
        DiagnosticLogStore.recordGlobal(
            category = "SCAN",
            event = "scan_done",
            level = "INFO",
            detail = "rounds=$roundsCompleted stop=$stopReason scroller=$lastScrollerSource ch=$lastClientHeight maxSh=${scrollState.maxScrollHeight} growths=${scrollState.scrollHeightGrowths} bottomWaits=${scrollState.bottomWaitHits} discovered=${sortedCandidates.size} sparks=$sparkCount lit=$litCount gray=$grayCount users=${idStats.users} groups=${idStats.groups} protoHits=${idStats.protoHits} idbGroups=${idStats.idbGroups} domGroups=${idStats.domGroups} iconVariants=$variantsSummary",
            accountTag = accountTag,
        )
        if (skipAuthCheck) {
            // 同会话预检结束后将左侧列表复位至顶部，便于紧随其后的定位与发送从第 0 行起步
            evalObject(session.webView, DouyinJsScripts.buildScrollConversationListStepJs(bundle, 0))
            delay(150L)
        }
        return ScanExecutionResult.Success(
            snapshot = snapshot,
            selfUid = auth?.selfUid,
            douyinNickname = auth?.douyinNickname,
        )
    }

    /**
     * 抖音网页端 `get_message_by_init` 会分多包异步拉取会话（常见第 1 包 ~20 条先挂 DOM，
     * 第 2 包 1–2MB 晚 1–3 秒到达）。开扫前做短时静置等待，确保初始化多包落稳再从顶到底扫描。
     */
    private suspend fun waitForInitialConversationSyncSettle(
        session: SessionHandle,
        bundle: SelectorBundle,
        timeoutMs: Long = SCAN_INIT_SETTLE_TIMEOUT_MS,
    ) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var lastHeight = -1
        var stablePolls = 0
        val probeJs = DouyinJsScripts.buildReadConversationSyncStateJs(bundle)
        while (SystemClock.elapsedRealtime() < deadline) {
            val state = evalObject(session.webView, probeJs)
            val listFound = state?.boolOrDefault("listFound", false) == true
            val scrollHeight = state?.intOrNull("scrollHeight") ?: 0
            val protoInFlight = state?.intOrNull("protoInFlight") ?: 0
            val protoQuietMs = state?.intOrNull("protoQuietMs") ?: -1
            val protoSettled = protoInFlight == 0 && (protoQuietMs < 0 || protoQuietMs >= SCAN_PROTO_QUIET_MS)
            if (listFound && scrollHeight > 0 && protoSettled) {
                if (lastHeight > 0 && kotlin.math.abs(scrollHeight - lastHeight) <= 5) {
                    stablePolls += 1
                    if (stablePolls >= 2) return
                } else {
                    stablePolls = 1
                }
                lastHeight = scrollHeight
            } else {
                stablePolls = 0
                if (scrollHeight > 0) lastHeight = scrollHeight
            }
            delay(SCAN_INIT_SETTLE_POLL_MS)
        }
    }

    private suspend fun probeStructureInSession(
        session: SessionHandle,
        sampleTarget: ContractTargetEntity?,
    ): StructureProbeReport {
        val checkedAt = System.currentTimeMillis()
        val bundle = selectorBundleStore.current()
        val digest = selectorBundleStore.digest()
        val auth = checkAuthInSession(session, AUTH_WAIT_TIMEOUT_MS, requireConversations = false)

        if (auth.outcome != AuthProbeOutcome.AUTHENTICATED) {
            val baseObj = evalObject(session.webView, DouyinJsScripts.buildStructureProbeJs(bundle))
            val listItem = parseProbeItem(baseObj, "conversationList", "CONVERSATION_LIST", "会话列表容器")
            val convItem = parseProbeItem(baseObj, "conversationItem", "CONVERSATION_ITEM", "会话列表项")
            val searchItem = parseProbeItem(baseObj, "searchInputs", "SEARCH_INPUTS", "顶部会话搜索框")
            val items = listOf(
                listItem,
                convItem,
                searchItem,
                StructureProbeItem("RIGHT_TITLE", "右侧会话标题栏", false, 0, "未登录，未核验右侧区域"),
                StructureProbeItem("CHAT_EDITOR_SELECTORS", "消息输入框", false, 0, "未登录，未核验右侧区域"),
                StructureProbeItem("SEND_BUTTONS", "发送按钮", false, 0, "未登录，未核验右侧区域"),
                StructureProbeItem("STICKER_BUTTONS", "表情面板触发按钮", false, 0, "未登录，未核验表情区域"),
                StructureProbeItem("STICKER_PANELS", "表情面板容器", false, 0, "未登录，未核验表情区域"),
                StructureProbeItem("STICKER_ITEM", "表情项与「比心」核验", false, 0, "未登录，未核验表情区域"),
            )
            return StructureProbeReport(
                checkedAtEpochMs = checkedAt,
                loggedIn = false,
                coreSkeletonOk = false,
                bundleDigest = digest,
                webViewVersion = session.webViewVersion,
                items = items,
                summary = auth.detail ?: "当前未处于已登录聊天页，请先完成扫码或验证后再体检",
            )
        }

        // 只读打开首个可见或指定样本会话，绝不写入任何文字或点击发送
        val sampleClick = evalObject(
            session.webView,
            DouyinJsScripts.buildOpenSampleConversationForProbeJs(bundle),
        )
        var sampleOpened = sampleClick?.boolOrDefault("clicked", false) == true
        if (!sampleOpened && sampleTarget != null) {
            val opened = openConversation(
                session = session,
                bundle = bundle,
                targetName = sampleTarget.nicknameSnapshot,
                expectedUserId = sampleTarget.platformUserId,
                expectedConversationId = sampleTarget.platformConversationId,
            )
            sampleOpened = opened.opened
        }
        if (sampleOpened) {
            delay(700L)
        }

        var stickerPanelOpenedForProbe = false
        val probeObj = try {
            if (sampleOpened) {
                val openSticker = evalObject(
                    session.webView,
                    DouyinJsScripts.buildOpenStickerPanelJs(bundle),
                )
                if (openSticker?.boolOrDefault("clicked", false) == true) {
                    stickerPanelOpenedForProbe = true
                    waitForStickerPanelItems(session, bundle, 3_000L)
                }
            }
            evalObject(session.webView, DouyinJsScripts.buildStructureProbeJs(bundle))
        } finally {
            if (stickerPanelOpenedForProbe) {
                withContext(NonCancellable) {
                    evalObject(session.webView, DouyinJsScripts.buildResetInputFocusJs(bundle))
                }
            }
        }

        val listItem = parseProbeItem(probeObj, "conversationList", "CONVERSATION_LIST", "会话列表容器")
        val convItem = parseProbeItem(probeObj, "conversationItem", "CONVERSATION_ITEM", "会话列表项")
        val searchItem = parseProbeItem(probeObj, "searchInputs", "SEARCH_INPUTS", "顶部会话搜索框")
        val rightTitleItem = parseProbeItem(
            probeObj,
            "rightTitle",
            "RIGHT_TITLE",
            "右侧会话标题栏",
            skippedDetail = if (!sampleOpened) "当前暂无可打开的样本会话" else null,
        )
        val editorItem = parseProbeItem(
            probeObj,
            "chatEditorSelectors",
            "CHAT_EDITOR_SELECTORS",
            "消息输入框",
            skippedDetail = if (!sampleOpened) "当前暂无可打开的样本会话" else null,
        )
        val sendItemRaw = parseProbeItem(
            probeObj,
            "sendButtons",
            "SEND_BUTTONS",
            "发送按钮",
        )
        val sendItem = if (sampleOpened && !sendItemRaw.hit) {
            sendItemRaw.copy(detail = "空输入状态下未渲染发布按钮（输入文字后按需出现，属正常现象）")
        } else {
            sendItemRaw
        }
        val stickerBtnItem = parseProbeItem(probeObj, "stickerButtons", "STICKER_BUTTONS", "表情面板触发按钮")
        val stickerPanelItem = parseProbeItem(probeObj, "stickerPanels", "STICKER_PANELS", "表情面板容器")
        @Suppress("UNCHECKED_CAST")
        val stickerItemMap = probeObj?.get("stickerItem") as? Map<String, Any?>
        val stickerItemCount = stickerItemMap?.intOrNull("count") ?: 0
        val stickerItemHit = stickerItemMap?.boolOrDefault("hit", false) == true
        val heartFound = stickerItemMap?.boolOrDefault("heartFound", false) == true
        val stickerItem = StructureProbeItem(
            key = "STICKER_ITEM",
            label = "表情项与「比心」核验",
            hit = stickerItemHit,
            matchedCount = stickerItemCount,
            detail = when {
                !sampleOpened -> "当前暂无可打开的样本会话"
                stickerItemHit && heartFound -> "检测到 $stickerItemCount 个表情项，且已匹配「比心」"
                stickerItemHit -> "检测到 $stickerItemCount 个表情项（首屏未见名为「比心」的描述）"
                else -> "未检测到表情项节点"
            },
        )

        val items = listOf(
            listItem,
            convItem,
            searchItem,
            rightTitleItem,
            editorItem,
            sendItem,
            stickerBtnItem,
            stickerPanelItem,
            stickerItem,
        )

        val coreSkeletonOk = listItem.hit && searchItem.hit &&
            (!sampleOpened || (rightTitleItem.hit && editorItem.hit))

        val missingRequired = buildList {
            if (!listItem.hit) add(listItem.label)
            if (!searchItem.hit) add(searchItem.label)
            if (sampleOpened) {
                if (!rightTitleItem.hit) add(rightTitleItem.label)
                if (!editorItem.hit) add(editorItem.label)
                if (!stickerBtnItem.hit) add(stickerBtnItem.label)
                if (stickerBtnItem.hit && !stickerPanelItem.hit) add(stickerPanelItem.label)
                if (stickerPanelItem.hit && !stickerItem.hit) add(stickerItem.label)
            }
        }
        val summary = if (missingRequired.isEmpty()) {
            "页面核心骨架及常用定位器全部正常（只读体检，未写入或发送任何字符）"
        } else {
            "检测到 ${missingRequired.size} 项定位器未命中：${missingRequired.joinToString("、")}"
        }

        return StructureProbeReport(
            checkedAtEpochMs = checkedAt,
            loggedIn = true,
            coreSkeletonOk = coreSkeletonOk,
            bundleDigest = digest,
            webViewVersion = session.webViewVersion,
            items = items,
            summary = summary,
        )
    }

    internal data class OpenConversationResult(
        val opened: Boolean,
        val exact: Boolean,
        val ambiguous: Boolean = false,
        val observedPlatformUserId: String? = null,
        val observedPlatformHandle: String? = null,
        val observedPlatformConversationId: String? = null,
        val observedConversationType: String? = null,
        val reason: String = "",
        val observedRightTitle: String? = null,
    ) {
        fun lookupFailure(): SendExecutionResult {
            val (code, detail) = when {
                ambiguous -> "ambiguous" to "找到多个同名会话，无法确认收件人，已停止发送。"
                reason == "input_missing" -> "no_input" to "没有找到可用的好友搜索框，聊天列表里也没找到对方。"
                reason == "input_reset" -> "reset" to "搜索内容被网页清空，聊天列表里也没找到对方。"
                reason == "no_panel" -> "no_panel" to "搜索结果没有加载出来，聊天列表里也没找到对方。"
                reason == "list_unavailable" -> "no_list" to "聊天列表未加载出来，未发送。"
                reason in setOf("page_pending", "scroll_stuck", "max_scrolls", "list_missing") ->
                    "incomplete" to "聊天列表未能完整加载，无法确认收件人，未发送。"
                reason == "not_found" -> "not_found" to "没找到对方，请确认好友备注或群名后重新扫描。"
                reason == "right_title_empty" || reason == "click_failed" ->
                    "not_open" to "没能打开对方的聊天窗口，未发送。"
                else -> "identity" to "聊天窗口和已保存的好友或群聊身份无法核对，未发送。"
            }
            return SendExecutionResult(
                jobStatus = JobStatus.FAILED_TERMINAL,
                failureClass = FailureClass.TARGET_UNCERTAIN,
                summaryDetail = detail,
                lookupError = code,
            )
        }
    }

    internal data class EncodedImagePayload(
        val base64: String,
        val fileName: String,
        val mimeType: String,
    )

    internal interface ImageSendTransport {
        suspend fun openTargetConversation(
            bundle: SelectorBundle,
            target: ContractTargetEntity,
        ): OpenConversationResult

        suspend fun waitForEditorReady(bundle: SelectorBundle, timeoutMs: Long): Boolean

        suspend fun waitForMessageListSettled(bundle: SelectorBundle)

        suspend fun evalJsObject(script: String): Map<String, Any?>?

        suspend fun dispatchMotionTap(
            cssX: Float,
            cssY: Float,
            viewportWidth: Int,
            viewportHeight: Int,
        ): Boolean

        suspend fun runWithFileChooserArmed(
            triggerActions: suspend (awaitTriggered: suspend (Long) -> Boolean) -> Boolean,
        ): Boolean

        fun encodeImageForDataTransfer(imageFile: File): EncodedImagePayload?

        fun clockMs(): Long

        suspend fun delayMs(ms: Long)
    }

    private suspend fun openConversation(
        session: SessionHandle,
        bundle: SelectorBundle,
        targetName: String,
        expectedUserId: String?,
        expectedConversationId: String?,
    ): OpenConversationResult {
        val accountTag = DiagnosticLogStore.safeAccountTag(session.accountId)
        val nameLen = targetName.trim().length
        val expectedIdType = when {
            expectedUserId != null -> "user"
            expectedConversationId != null -> "group"
            else -> "none"
        }

        if (!session.warmedUp) {
            waitForInitialConversationSyncSettle(
                session = session,
                bundle = bundle,
                timeoutMs = OPEN_INITIAL_SYNC_SETTLE_TIMEOUT_MS,
            )
            evalObject(session.webView, DouyinJsScripts.buildScrollConversationListStepJs(bundle, 0))
            delay(200L)
            session.warmedUp = true
        }

        // 先清零可能残留的上一轮搜索框内容（仅当非空或搜索面板开启时操作，不打扰空白状态）
        val preClear = evalObject(
            session.webView,
            DouyinJsScripts.buildClearSearchInputIfNonEmptyJs(bundle),
        )
        if (preClear?.boolOrDefault("cleared", false) == true) {
            delay(350L)
        }

        var searchState = "skipped"
        var maxVisibleRows = 0
        var searchRows = 0
        var scrollSteps = 0
        var matchCount = 0
        var stopReason = "none"
        var names = session.identityStore.lookupNames(targetName, expectedUserId, expectedConversationId)

        fun finish(result: OpenConversationResult, via: String): OpenConversationResult {
            val ok = result.opened && result.exact
            DiagnosticLogStore.recordGlobal(
                category = "SEND",
                event = if (ok) "target_lookup_ok" else "target_lookup_miss",
                level = if (ok) "INFO" else "WARN",
                detail = "via=$via nameLen=$nameLen idType=$expectedIdType aliases=${names.size} " +
                    "search=$searchState searchRows=$searchRows visibleRows=$maxVisibleRows scrollSteps=$scrollSteps " +
                    "stop=$stopReason matchCount=$matchCount opened=${result.opened} exact=${result.exact} " +
                    "ambig=${result.ambiguous} reason=${result.reason}",
                accountTag = accountTag,
            )
            return result
        }

        if (names.isEmpty() && !session.cachedIdentitiesLoaded && (expectedUserId != null || expectedConversationId != null)) {
            loadIndexedDbIdentitiesOnce(session)
            names = session.identityStore.lookupNames(targetName, expectedUserId, expectedConversationId)
        }
        if (names.isEmpty()) {
            return finish(OpenConversationResult(false, false, reason = "invalid_target"), "blocked")
        }

        // 命中候选后只核验这一次。即使同名的另一行看起来更像，也不能在身份冲突后继续尝试。
        suspend fun confirm(probe: Map<String, Any?>, clickedName: String): OpenConversationResult? {
            matchCount = probe.intOrNull("totalMatches") ?: 0
            if (matchCount == 0) return null
            if (matchCount > 1) return OpenConversationResult(false, false, true, reason = "duplicate_rows")
            if (!probe.boolOrDefault("clicked", false)) return OpenConversationResult(false, false, reason = "click_failed")
            val rowType = probe.stringOrNull("rowType")
            val rowGroupId = probe.stringOrNull("rowGroupId")
            if ((expectedUserId != null && (rowType == "group" || rowGroupId != null)) ||
                (expectedConversationId != null && (rowType == "friend" ||
                    (rowGroupId != null && rowGroupId != expectedConversationId)))
            ) {
                return OpenConversationResult(true, false, reason = "row_identity_mismatch")
            }
            return confirmOpenedPanel(session, bundle, clickedName, expectedUserId, expectedConversationId)
        }

        suspend fun probeList(): Pair<Map<String, Any?>?, OpenConversationResult?> {
            if (names.isEmpty()) return null to OpenConversationResult(false, false, reason = "invalid_target")
            val probe = evalObject(
                session.webView,
                DouyinJsScripts.buildClickListItemByTitleJs(bundle, names.first(), additionalTitles = names.drop(1)),
            ) ?: return null to null
            maxVisibleRows = maxOf(maxVisibleRows, probe.intOrNull("visibleRows") ?: 0)
            val clickedName = names.getOrNull(probe.intOrNull("titleIndex") ?: 0)
                ?: return probe to OpenConversationResult(false, false, reason = "invalid_target")
            return probe to confirm(probe, clickedName)
        }

        probeList().second?.let { return finish(it, "list_fast") }
        if (expectedUserId != null || expectedConversationId != null) {
            // 每个 WebView 只读一次缓存，优先使用本次页面实时观察到的备注和昵称。
            loadIndexedDbIdentitiesOnce(session)
            names = session.identityStore.lookupNames(targetName, expectedUserId, expectedConversationId)
        }

        val searchDeadline = SystemClock.elapsedRealtime() + SEARCH_RESULTS_TIMEOUT_MS
        for (query in names) {
            if (SystemClock.elapsedRealtime() >= searchDeadline) break
            val searchJs = DouyinJsScripts.buildSearchAndOpenJs(bundle, query)
            val fillJs = DouyinJsScripts.buildFillSearchInputJs(bundle, query)
            var refilled = false
            val searchStart = SystemClock.elapsedRealtime()
            val input = evalObject(session.webView, fillJs)
            if (input?.boolOrDefault("found", false) != true) {
                searchState = "input_missing"
                break
            }
            delay(SEARCH_INITIAL_WAIT_MS)
            while (SystemClock.elapsedRealtime() < searchDeadline) {
                val probe = evalObject(session.webView, searchJs)
                if (probe?.boolOrDefault("queryMatches", false) != true) {
                    searchState = "input_reset"
                    if (refilled) break
                    refilled = true
                    evalObject(session.webView, fillJs)
                    delay(SEARCH_INITIAL_WAIT_MS)
                    continue
                }
                val rows = probe.intOrNull("searchPanelRows") ?: 0
                searchRows = maxOf(searchRows, rows)
                searchState = when {
                    (probe.intOrNull("totalMatches") ?: 0) > 0 -> "matched"
                    probe.boolOrDefault("searchNoResult", false) -> "empty"
                    rows > 0 -> "no_match"
                    else -> "no_panel"
                }
                confirm(probe, query)?.let { return finish(it, "search") }
                if (SystemClock.elapsedRealtime() - searchStart >= SEARCH_NO_RESULT_MIN_WAIT_MS &&
                    (searchState == "empty" || names.size > 1)
                ) break
                delay(SEARCH_POLL_INTERVAL_MS)
            }
            evalObject(session.webView, DouyinJsScripts.buildClearSearchInputIfNonEmptyJs(bundle))
            delay(350L)
            if (searchState == "input_reset") break
        }

        // 搜索期间也可能收到新身份，所有名称在一次列表遍历中匹配，避免按名称重复翻页。
        names = session.identityStore.lookupNames(targetName, expectedUserId, expectedConversationId)
        evalObject(session.webView, DouyinJsScripts.buildScrollConversationListStepJs(bundle, 0))
        delay(250L)
        var scrollState = OpenListScrollState()
        for (round in 0 until MAX_LIST_SCROLLS) {
            scrollSteps++
            val (probe, result) = probeList()
            if (result != null) return finish(result, "list")
            if (probe?.boolOrDefault("listFound", false) != true) {
                stopReason = "list_missing"
                break
            }
            val decision = decideNextOpenListScrollStep(
                state = scrollState,
                scrollRound = round,
                probedAtBottom = probe.boolOrDefault("atBottom", false),
                scrollTop = probe.intOrNull("scrollTop") ?: 0,
                clientHeight = probe.intOrNull("clientHeight") ?: 0,
                scrollHeight = probe.intOrNull("scrollHeight") ?: 0,
                protoInFlight = probe.intOrNull("protoInFlight") ?: 0,
            )
            scrollState = decision.nextState
            if (!decision.shouldContinue) {
                stopReason = decision.stopReason ?: "stopped"
                break
            }
            if (decision.waitForPage) {
                delay(SCAN_BOTTOM_SETTLE_DELAY_MS)
            } else {
                evalObject(session.webView, DouyinJsScripts.buildScrollConversationListStepJs(bundle, decision.stepPx))
                delay(OPEN_LIST_SCROLL_STEP_DELAY_MS)
            }
        }

        // 新消息会将会话顶到前面；仅在没有任何候选、没有身份冲突时回顶补查。
        evalObject(session.webView, DouyinJsScripts.buildScrollConversationListStepJs(bundle, 0))
        delay(300L)
        for (round in 0 until OPEN_LIST_TOP_RECHECK_STEPS) {
            scrollSteps++
            val (probe, result) = probeList()
            if (result != null) return finish(result, "list_recheck")
            if (probe == null || probe.boolOrDefault("atBottom", true) || round + 1 >= OPEN_LIST_TOP_RECHECK_STEPS) break
            val step = computeScanScrollStepPx(probe.intOrNull("clientHeight") ?: 0)
            evalObject(session.webView, DouyinJsScripts.buildScrollConversationListStepJs(bundle, step))
            delay(OPEN_LIST_SCROLL_STEP_DELAY_MS)
        }

        val reason = when {
            maxVisibleRows == 0 -> "list_unavailable"
            stopReason != "bottom_probed" -> stopReason
            searchState in setOf("input_missing", "input_reset", "no_panel") -> searchState
            else -> "not_found"
        }
        return finish(OpenConversationResult(false, false, reason = reason), "fallback_miss")
    }

    private suspend fun confirmOpenedPanel(
        session: SessionHandle,
        bundle: SelectorBundle,
        targetName: String,
        expectedUserId: String?,
        expectedConversationId: String?,
    ): OpenConversationResult {
        val normalizedTarget = IdentityDisambiguator.normalizeLabel(targetName)
        val deadline = SystemClock.elapsedRealtime() + OPEN_CONFIRM_TIMEOUT_MS
        var lastPrimary: String? = null
        var matchedLastSample = false

        while (true) {
            session.bridge.awaitPendingJobs(600L)
            val titleObj = evalObject(session.webView, DouyinJsScripts.buildReadRightTitleJs(bundle))
            val rawTitle = titleObj?.stringOrNull("rawTitle")
            val primary = IdentityDisambiguator.stripUnreadSuffix(rawTitle)
            if (primary != null) lastPrimary = primary
            val normalizedPrimary = primary?.let { IdentityDisambiguator.normalizeLabel(it) }

            // 切换面板时前一个标题会短暂残留。等待重绘后再用新的标题和身份数据核对。
            if (normalizedPrimary == normalizedTarget && !matchedLastSample) {
                matchedLastSample = true
                delay(300L)
                continue
            }
            if (matchedLastSample && normalizedPrimary != normalizedTarget) {
                return OpenConversationResult(true, false, reason = "title_changed")
            }

            when {
                expectedUserId != null -> {
                    val lookupLabel = primary.orEmpty()
                    var ids = session.identityStore.userIdsForLabel(lookupLabel)
                    if (ids.isEmpty() && !session.cachedIdentitiesLoaded) {
                        loadIndexedDbIdentitiesOnce(session)
                        ids = session.identityStore.userIdsForLabel(lookupLabel)
                    }
                    if (normalizedPrimary == normalizedTarget && session.identityStore.groupIdsForLabel(lookupLabel).isNotEmpty()) {
                        return OpenConversationResult(true, false, true, reason = "type_conflict")
                    }
                    if (normalizedPrimary == normalizedTarget && ids == setOf(expectedUserId)) {
                        val match = session.identityStore.matchUser(lookupLabel)
                        return OpenConversationResult(
                            opened = true,
                            exact = true,
                            observedPlatformUserId = expectedUserId,
                            observedPlatformHandle = match.platformHandle,
                            observedConversationType = "friend",
                            reason = "uid_exact",
                            observedRightTitle = lookupLabel,
                        )
                    }
                    if (ids.size == 1 && normalizedPrimary == normalizedTarget) {
                        return OpenConversationResult(opened = true, exact = false, reason = "uid_mismatch")
                    }
                    if (normalizedPrimary == normalizedTarget && ids.size > 1) {
                        return OpenConversationResult(opened = true, exact = false, ambiguous = true, reason = "uid_ambig")
                    }
                }

                expectedConversationId != null -> {
                    val lookupLabel = primary.orEmpty()
                    var ids = session.identityStore.groupIdsForLabel(lookupLabel)
                    if (ids.isEmpty() && !session.cachedIdentitiesLoaded) {
                        loadIndexedDbIdentitiesOnce(session)
                        ids = session.identityStore.groupIdsForLabel(lookupLabel)
                    }
                    if (ids.isEmpty()) {
                        collectVisibleDomGroupIdentities(session, bundle)
                        ids = session.identityStore.groupIdsForLabel(lookupLabel)
                    }
                    if (normalizedPrimary == normalizedTarget && session.identityStore.userIdsForLabel(lookupLabel).isNotEmpty()) {
                        return OpenConversationResult(true, false, true, reason = "type_conflict")
                    }
                    if (normalizedPrimary == normalizedTarget && ids == setOf(expectedConversationId)) {
                        return OpenConversationResult(
                            opened = true,
                            exact = true,
                            observedPlatformConversationId = expectedConversationId,
                            observedConversationType = "group",
                            reason = "cid_exact",
                            observedRightTitle = lookupLabel,
                        )
                    }
                    if (ids.size == 1 && normalizedPrimary == normalizedTarget) {
                        return OpenConversationResult(opened = true, exact = false, reason = "cid_mismatch")
                    }
                    if (normalizedPrimary == normalizedTarget && ids.size > 1) {
                        return OpenConversationResult(opened = true, exact = false, ambiguous = true, reason = "cid_ambig")
                    }
                }

                else -> {
                    if (normalizedPrimary != null && normalizedPrimary == normalizedTarget) {
                        if (!session.cachedIdentitiesLoaded) {
                            loadIndexedDbIdentitiesOnce(session)
                        }
                        var userMatch = session.identityStore.matchUser(targetName)
                        var groupMatch = session.identityStore.matchGroup(targetName)
                        if (userMatch.status == MatchStatus.NOT_OBSERVED &&
                            groupMatch.status == MatchStatus.NOT_OBSERVED
                        ) {
                            collectVisibleDomGroupIdentities(session, bundle)
                            userMatch = session.identityStore.matchUser(targetName)
                            groupMatch = session.identityStore.matchGroup(targetName)
                        }
                        val isAmbiguous = userMatch.status == MatchStatus.AMBIGUOUS ||
                            groupMatch.status == MatchStatus.AMBIGUOUS ||
                            (userMatch.status == MatchStatus.BOUND && groupMatch.status == MatchStatus.BOUND)
                        if (isAmbiguous) {
                            return OpenConversationResult(opened = true, exact = false, ambiguous = true, reason = "title_ambig")
                        }
                        if (userMatch.status != MatchStatus.BOUND && groupMatch.status != MatchStatus.BOUND) {
                            return OpenConversationResult(true, false, reason = "identity_not_observed")
                        }
                        return OpenConversationResult(
                            opened = true,
                            exact = true,
                            observedPlatformUserId = userMatch.platformUserId,
                            observedPlatformHandle = userMatch.platformHandle,
                            observedPlatformConversationId = groupMatch.platformConversationId,
                            observedConversationType = when {
                                groupMatch.status == MatchStatus.BOUND -> "group"
                                userMatch.status == MatchStatus.BOUND -> "friend"
                                else -> null
                            },
                            reason = "title_exact",
                            observedRightTitle = primary,
                        )
                    }
                }
            }

            if (SystemClock.elapsedRealtime() >= deadline) {
                val timeoutReason = when {
                    lastPrimary == null -> "right_title_empty"
                    expectedUserId != null -> "uid_not_observed"
                    expectedConversationId != null -> "cid_not_observed"
                    else -> "title_mismatch"
                }
                return OpenConversationResult(opened = lastPrimary != null, exact = false, reason = timeoutReason)
            }
            delay(500L)
        }
    }

    private suspend fun waitForEditorReady(
        session: SessionHandle,
        bundle: SelectorBundle,
        timeoutMs: Long,
    ): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            val res = evalObject(session.webView, DouyinJsScripts.buildCheckEditorEmptyJs(bundle))
            if (res?.boolOrDefault("editorVisible", false) == true) {
                return true
            }
            if (SystemClock.elapsedRealtime() >= deadline) {
                return false
            }
            delay(250L)
        }
    }

    private suspend fun waitForStickerPanelItems(
        session: SessionHandle,
        bundle: SelectorBundle,
        timeoutMs: Long,
    ): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            val res = evalObject(session.webView, DouyinJsScripts.buildCheckStickerPanelReadyJs(bundle))
            if (res?.boolOrDefault("panelFound", false) == true &&
                (res.intOrNull("itemCount") ?: 0) > 0
            ) {
                return true
            }
            if (SystemClock.elapsedRealtime() >= deadline) {
                return false
            }
            delay(300L)
        }
    }

    private suspend fun waitForMessageListSettled(
        session: SessionHandle,
        bundle: SelectorBundle,
        minWaitMs: Long = MESSAGE_LIST_MIN_SETTLE_MS,
        maxWaitMs: Long = MESSAGE_LIST_MAX_SETTLE_MS,
    ): Boolean {
        val startMs = SystemClock.elapsedRealtime()
        val deadline = startMs + maxWaitMs
        var previous: MediaSettleSample? = null
        var stablePolls = 0

        while (true) {
            val sampleObj = evalObject(
                session.webView,
                DouyinJsScripts.buildSampleOutgoingMediaMultisetJs(bundle),
            )
            val current = if (sampleObj != null) {
                MediaSettleSample(
                    totalBoxes = sampleObj.intOrNull("totalBoxes") ?: 0,
                    pendingImgCount = sampleObj.intOrNull("pendingImgCount") ?: 0,
                    signatures = sampleObj.stringListOrEmpty("signatures"),
                )
            } else {
                null
            }

            if (current != null) {
                val unchanged = previous != null &&
                    current.pendingImgCount == 0 &&
                    previous.totalBoxes == current.totalBoxes &&
                    previous.signatures == current.signatures
                stablePolls = if (unchanged) stablePolls + 1 else 1
                val elapsedMs = SystemClock.elapsedRealtime() - startMs
                if (isMessageListSettled(
                        previous = previous,
                        current = current,
                        stablePolls = stablePolls,
                        elapsedMs = elapsedMs,
                        minWaitMs = minWaitMs,
                    )
                ) {
                    return true
                }
                previous = current
            } else {
                stablePolls = 0
                previous = null
            }

            if (SystemClock.elapsedRealtime() >= deadline) {
                return false
            }
            delay(MESSAGE_LIST_POLL_INTERVAL_MS)
        }
    }

    private suspend fun loadIndexedDbIdentitiesOnce(session: SessionHandle) {
        if (session.cachedIdentitiesLoaded) return
        session.cachedIdentitiesLoaded = true
        val callId = UUID.randomUUID().toString()
        val deferred = session.bridge.registerAsyncCall(callId)
        try {
            val script = DouyinJsScripts.buildReadIndexedDbIdentitiesJs(
                bridgeName = DouyinJsScripts.DEFAULT_BRIDGE_NAME,
                callId = callId,
            )
            evalJsRaw(session.webView, script)
            val json = withTimeoutOrNull(4_500L) { deferred.await() }
            if (!json.isNullOrBlank()) {
                session.identityStore.ingestIdentityJson(json, fromCache = true)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
        } finally {
            session.bridge.cancelAsyncCall(callId)
        }
    }

    private suspend fun collectVisibleDomGroupIdentities(
        session: SessionHandle,
        bundle: SelectorBundle,
    ) {
        try {
            val obj = evalObject(session.webView, DouyinJsScripts.buildCollectVisibleGroupIdentitiesJs(bundle))
            val groups = obj?.get("groups") as? List<*> ?: return
            for (raw in groups) {
                @Suppress("UNCHECKED_CAST")
                val entry = raw as? Map<String, Any?> ?: continue
                session.identityStore.ingestGroupRecord(
                    rawConversationId = entry.stringOrNull("platform_conversation_id"),
                    rawTitle = entry.stringOrNull("title"),
                    fromDom = true,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
        }
    }

    private suspend fun dispatchNativeTapOnWebView(
        webView: WebView,
        cssX: Float,
        cssY: Float,
        viewportWidth: Int,
        viewportHeight: Int,
    ): Boolean = withContext(Dispatchers.Main) {
        try {
            val viewW = webView.width
            val viewH = webView.height
            val scaleX = if (viewportWidth > 0 && viewW > 0) viewW.toFloat() / viewportWidth.toFloat() else 1f
            val scaleY = if (viewportHeight > 0 && viewH > 0) viewH.toFloat() / viewportHeight.toFloat() else scaleX
            val rawX = cssX * scaleX
            val rawY = cssY * scaleY
            val x = if (viewW > 0) rawX.coerceIn(0f, (viewW - 1).toFloat()) else rawX
            val y = if (viewH > 0) rawY.coerceIn(0f, (viewH - 1).toFloat()) else rawY

            val downTime = SystemClock.uptimeMillis()
            val downEvent = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
            val downHandled = try {
                webView.requestFocus()
                webView.dispatchTouchEvent(downEvent)
            } finally {
                downEvent.recycle()
            }
            delay(40L)
            val upTime = SystemClock.uptimeMillis()
            val upEvent = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, x, y, 0)
            val upHandled = try {
                webView.dispatchTouchEvent(upEvent)
            } finally {
                upEvent.recycle()
            }
            downHandled || upHandled
        } catch (_: Throwable) {
            false
        }
    }

    private suspend fun tryAndroidImeCommit(webView: WebView, text: String): Boolean =
        withContext(Dispatchers.Main) {
            try {
                webView.requestFocus()
                val ic = webView.onCreateInputConnection(EditorInfo()) ?: return@withContext false
                ic.commitText(text, 1)
                true
            } catch (_: Throwable) {
                false
            }
        }

    private suspend fun evalJsRaw(webView: WebView, script: String): String? {
        if (deadWebViews.contains(webView)) return null
        return withTimeoutOrNull(JS_EVAL_TIMEOUT_MS) {
            withContext(Dispatchers.Main) {
                if (deadWebViews.contains(webView)) return@withContext null
                suspendCancellableCoroutine { cont ->
                    try {
                        webView.evaluateJavascript(script) { value ->
                            if (cont.isActive) {
                                cont.resume(value)
                            }
                        }
                    } catch (_: Throwable) {
                        if (cont.isActive) {
                            cont.resume(null)
                        }
                    }
                }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun evalObject(webView: WebView, script: String): Map<String, Any?>? {
        val raw = evalJsRaw(webView, script) ?: return null
        return ExecJson.unwrapEvaluateResult(raw) as? Map<String, Any?>
    }

    internal data class CandidateIdentityTuple(
        val conversationType: String,
        val matchStatus: MatchStatus,
        val platformUserId: String?,
        val platformHandle: String?,
        val platformConversationId: String?,
        val matchDetail: String?,
    )

    private fun matchExistingTarget(
        displayName: String,
        conversationType: String,
        platformUserId: String?,
        platformConversationId: String?,
        targets: List<ContractTargetEntity>,
    ): ContractTargetEntity? {
        if (platformConversationId != null) {
            targets.firstOrNull { it.platformConversationId == platformConversationId }?.let { return it }
        }
        if (platformUserId != null) {
            targets.firstOrNull { it.platformUserId == platformUserId }?.let { return it }
            val normName = IdentityDisambiguator.normalizeLabel(displayName)
            val conflictingSameName = targets.any {
                IdentityDisambiguator.normalizeLabel(it.nicknameSnapshot) == normName &&
                    !it.platformUserId.isNullOrBlank()
            }
            if (conflictingSameName) return null
        }

        val normalizedDisplay = IdentityDisambiguator.normalizeLabel(displayName)
        val knownType = conversationType.takeIf { it == "friend" || it == "group" }
        for (target in targets) {
            if (IdentityDisambiguator.normalizeLabel(target.nicknameSnapshot) != normalizedDisplay) {
                continue
            }
            if (!target.conversationType.isNullOrBlank() &&
                knownType != null &&
                target.conversationType != knownType
            ) {
                continue
            }
            if (!target.platformUserId.isNullOrBlank() && platformUserId != null &&
                target.platformUserId != platformUserId
            ) {
                continue
            }
            if (!target.platformConversationId.isNullOrBlank() &&
                (platformConversationId == null || target.platformConversationId != platformConversationId)
            ) {
                continue
            }
            return target
        }
        return null
    }

    private fun parseProbeItem(
        probeObj: Map<String, Any?>?,
        jsonKey: String,
        key: String,
        label: String,
        skippedDetail: String? = null,
    ): StructureProbeItem {
        if (skippedDetail != null) {
            return StructureProbeItem(key = key, label = label, hit = false, matchedCount = 0, detail = skippedDetail)
        }
        @Suppress("UNCHECKED_CAST")
        val section = probeObj?.get(jsonKey) as? Map<String, Any?>
        val hit = section?.boolOrDefault("hit", false) == true
        val count = section?.intOrNull("count") ?: 0
        val detail = if (hit) "命中 $count 处" else "未命中目标元素"
        return StructureProbeItem(
            key = key,
            label = label,
            hit = hit,
            matchedCount = count,
            detail = detail,
        )
    }

    private fun authOutcomeToFailureClass(outcome: AuthProbeOutcome): FailureClass = when (outcome) {
        AuthProbeOutcome.NETWORK_ERROR -> FailureClass.NETWORK
        AuthProbeOutcome.VERIFICATION_REQUIRED -> FailureClass.VERIFICATION
        AuthProbeOutcome.UNAUTHENTICATED -> FailureClass.AUTH
        AuthProbeOutcome.AUTHENTICATED -> FailureClass.OTHER
    }

    internal enum class AuthPollDecision {
        CONTINUE,
        NETWORK_ERROR,
        VERIFICATION_REQUIRED,
        AUTHENTICATED,
        UNAUTHENTICATED,
    }

    internal data class ParsedScannedRowSpark(
        val sparkDays: Int? = null,
        val sparkKind: String? = null,
        val sparkLabel: String? = null,
        val sparkLitToday: Boolean? = null,
        val iconVariant: String? = null,
    )

    internal data class ScanScrollState(
        val bottomStagnantRounds: Int = 0,
        val midIdleRounds: Int = 0,
        val noNewItemRounds: Int = 0,
        val lastScrollTop: Int = -1,
        val maxScrollHeight: Int = 0,
        val scrollHeightGrowths: Int = 0,
        val bottomWaitHits: Int = 0,
    )

    internal data class ScanScrollDecision(
        val shouldContinue: Boolean,
        val stepPx: Int = 0,
        val nudgeBottom: Boolean = false,
        val delayMs: Long = 0L,
        val stopReason: String? = null,
        val nextState: ScanScrollState,
    )

    internal data class OpenListScrollState(
        val lastScrollTop: Int = -1,
        val maxScrollHeight: Int = 0,
        val stuckRounds: Int = 0,
        val bottomRounds: Int = 0,
    )

    internal data class OpenListScrollDecision(
        val shouldContinue: Boolean,
        val stepPx: Int = 0,
        val stopReason: String? = null,
        val nextState: OpenListScrollState,
        val waitForPage: Boolean = false,
    )

    internal data class MediaSettleSample(
        val totalBoxes: Int,
        val pendingImgCount: Int,
        val signatures: List<String>,
    )

    internal data class ImageMediaPollSample(
        val failureMarkerHit: Boolean,
        val modalVisible: Boolean,
        val hasSendingIndicator: Boolean,
        val totalBoxes: Int,
        val remoteMultiset: Map<String, Int>,
        val previewMultiset: Map<String, Int>,
        val settledLocalMultiset: Map<String, Int>,
        val tempPreviewMultiset: Map<String, Int>,
        val imSendSucceeded: Boolean,
        val uploadOrSendInFlight: Boolean,
        val uploadOrSendFailed: Boolean,
        val sanitizedImgSummary: List<String>,
    )

    companion object {
        private const val TAG = "FlameImageExec"

        internal fun resolveCandidateIdentity(
            userMatch: IdentityMatch,
            groupMatch: ConversationMatch,
            domConversationType: String? = null,
        ): CandidateIdentityTuple {
            val cleanDomType = domConversationType?.takeIf { it == "group" || it == "friend" }
            if (groupMatch.status == MatchStatus.BOUND && userMatch.status == MatchStatus.BOUND) {
                return CandidateIdentityTuple(
                    conversationType = cleanDomType ?: "unknown",
                    matchStatus = MatchStatus.AMBIGUOUS,
                    platformUserId = null,
                    platformHandle = null,
                    platformConversationId = null,
                    matchDetail = "同名同时命中好友与群聊，已阻止自动绑定",
                )
            }
            if (groupMatch.status == MatchStatus.AMBIGUOUS) {
                return CandidateIdentityTuple(
                    conversationType = "group",
                    matchStatus = MatchStatus.AMBIGUOUS,
                    platformUserId = null,
                    platformHandle = null,
                    platformConversationId = null,
                    matchDetail = groupMatch.detail,
                )
            }
            if (groupMatch.status == MatchStatus.BOUND) {
                return CandidateIdentityTuple(
                    conversationType = "group",
                    matchStatus = MatchStatus.BOUND,
                    platformUserId = null,
                    platformHandle = null,
                    platformConversationId = groupMatch.platformConversationId,
                    matchDetail = groupMatch.detail,
                )
            }
            if (userMatch.status == MatchStatus.AMBIGUOUS) {
                return CandidateIdentityTuple(
                    conversationType = "friend",
                    matchStatus = MatchStatus.AMBIGUOUS,
                    platformUserId = null,
                    platformHandle = null,
                    platformConversationId = null,
                    matchDetail = userMatch.detail,
                )
            }
            if (userMatch.status == MatchStatus.BOUND) {
                return CandidateIdentityTuple(
                    conversationType = "friend",
                    matchStatus = MatchStatus.BOUND,
                    platformUserId = userMatch.platformUserId,
                    platformHandle = userMatch.platformHandle,
                    platformConversationId = null,
                    matchDetail = userMatch.detail,
                )
            }
            val fallbackDetail = when (cleanDomType) {
                "group" -> "本次扫描未观察到该群聊的稳定会话 ID，可导入后补采身份"
                "friend" -> userMatch.detail
                else -> "本次扫描未观察到带此名称的好友或群聊稳定身份数据"
            }
            return CandidateIdentityTuple(
                conversationType = cleanDomType ?: "unknown",
                matchStatus = MatchStatus.NOT_OBSERVED,
                platformUserId = null,
                platformHandle = null,
                platformConversationId = null,
                matchDetail = fallbackDetail,
            )
        }
        internal const val AUTH_WAIT_TIMEOUT_MS = 30_000L
        internal const val SKELETON_RELOAD_AFTER_PAGE_FINISHED_MS = 12_000L
        internal const val SKELETON_RELOAD_UNFINISHED_MS = 16_000L
        internal const val SKELETON_RELOAD_MIN_REMAINING_MS = 12_000L
        private const val CONVERSATION_LIST_HYDRATION_DELAY_MS = 1_000L
        private const val OPEN_INITIAL_SYNC_SETTLE_TIMEOUT_MS = 2_500L
        private const val SEARCH_INITIAL_WAIT_MS = 1_200L
        private const val SEARCH_RESULTS_TIMEOUT_MS = 8_000L
        private const val SEARCH_NO_RESULT_MIN_WAIT_MS = 2_500L
        private const val SEARCH_POLL_INTERVAL_MS = 650L
        private const val OPEN_CONFIRM_TIMEOUT_MS = 8_000L
        private const val OPEN_LIST_SCROLL_STEP_DELAY_MS = 300L
        private const val OPEN_LIST_TOP_RECHECK_STEPS = 2
        private const val EDITOR_READY_TIMEOUT_MS = 8_000L
        private const val STICKER_PANEL_TIMEOUT_MS = 5_000L
        private const val STICKER_POST_CLICK_SETTLE_MS = 800L
        private const val FILE_CHOOSER_TRIGGER_TIMEOUT_MS = 1_500L
        private const val FILE_CHOOSER_FALLBACK_TIMEOUT_MS = 1_000L
        private const val IMAGE_CONFIRM_MODAL_TIMEOUT_MS = 6_000L
        private const val IMAGE_CONFIRM_TIMEOUT_MS = 20_000L
        private const val IMAGE_MODAL_POLL_INTERVAL_MS = 300L
        private const val MESSAGE_LIST_POLL_INTERVAL_MS = 350L
        private const val MESSAGE_LIST_MIN_SETTLE_MS = 700L
        private const val MESSAGE_LIST_MAX_SETTLE_MS = 2_500L
        private const val MESSAGE_LIST_EMPTY_MIN_WAIT_MS = 1_500L
        private const val JS_EVAL_TIMEOUT_MS = 5_000L
        internal const val MAX_LIST_SCROLLS = 40
        internal const val OPEN_LIST_STUCK_LIMIT = 2
        internal const val SCAN_MAX_ROUNDS = 160
        internal const val SCAN_BOTTOM_SETTLE_ROUNDS = 3
        internal const val SCAN_MID_IDLE_ROUNDS = 4
        internal const val SCAN_NO_NEW_ITEMS_ROUNDS = 12
        internal const val SCAN_MAX_DURATION_MS = 120_000L
        internal const val SCAN_STEP_DELAY_MS = 350L
        internal const val SCAN_BOTTOM_SETTLE_DELAY_MS = 1_000L
        internal const val SCAN_INIT_SETTLE_TIMEOUT_MS = 4_500L
        internal const val SCAN_INIT_SETTLE_POLL_MS = 350L
        internal const val SCAN_PROTO_QUIET_MS = 900
        internal const val SCAN_BOTTOM_PULLBACK_PX = 160
        internal const val SCAN_BOTTOM_PULLBACK_DELAY_MS = 220L
        internal const val SCAN_DEFAULT_STEP_PX = 450
        internal const val SCAN_MAX_STEP_PX = 520
        private const val MAX_LOGGED_ICON_VARIANTS = 20
        private val SAFE_UPLOAD_NAME_REGEX = Regex("""^[A-Za-z0-9._-]{1,64}$""")
        private val SAFE_FLAME_ICON_VARIANT_REGEX = Regex("""^[A-Za-z0-9._/-]{1,80}$""")
        private val PURE_ZERO_REGEX = Regex("""^0+$""")
        private val SAFE_ROUTE_SEGMENT_REGEX = Regex("""^[A-Za-z0-9._-]{1,20}$""")
        private val LONG_DIGIT_SEGMENT_REGEX = Regex("""\d{6,}""")

        /**
         * 打开指定会话时的兜底滚动决策（纯函数便于单测）：
         * - 必须在**完成当前屏探测后**才检查 `probedAtBottom`，杜绝旧逻辑「滚动触底立即 break 跳过最后一屏」；
         * - 始终按可见高度 60% 重叠步长推进（`computeScanScrollStepPx`），防止虚拟列表跳行与新消息重排漏检。
         */
        internal fun decideNextOpenListScrollStep(
            state: OpenListScrollState,
            scrollRound: Int,
            probedAtBottom: Boolean,
            scrollTop: Int,
            clientHeight: Int,
            scrollHeight: Int,
            maxScrolls: Int = MAX_LIST_SCROLLS,
            stuckLimit: Int = OPEN_LIST_STUCK_LIMIT,
            protoInFlight: Int = 0,
        ): OpenListScrollDecision {
            val heightGrew = state.maxScrollHeight > 0 && scrollHeight > state.maxScrollHeight + 5
            val newMaxHeight = maxOf(state.maxScrollHeight, scrollHeight)
            val advanced = state.lastScrollTop >= 0 && scrollTop > state.lastScrollTop + 2
            val nextStuck = if (scrollRound == 0 || advanced || heightGrew) 0 else state.stuckRounds + 1
            val bottomRounds = if (probedAtBottom && !heightGrew) state.bottomRounds + 1 else 0
            val nextState = OpenListScrollState(
                lastScrollTop = scrollTop,
                maxScrollHeight = newMaxHeight,
                stuckRounds = nextStuck,
                bottomRounds = bottomRounds,
            )
            val stopReason = when {
                scrollRound >= maxScrolls - 1 -> "max_scrolls"
                bottomRounds >= 2 && protoInFlight == 0 -> "bottom_probed"
                bottomRounds >= 5 -> "page_pending"
                !probedAtBottom && nextStuck >= stuckLimit -> "scroll_stuck"
                else -> null
            }
            if (stopReason != null) {
                return OpenListScrollDecision(
                    shouldContinue = false,
                    stopReason = stopReason,
                    nextState = nextState,
                )
            }
            return OpenListScrollDecision(
                shouldContinue = true,
                stepPx = computeScanScrollStepPx(clientHeight),
                waitForPage = bottomRounds > 0,
                nextState = nextState,
            )
        }

        /**
         * 从单条会话扫描行提取官方火花信号：
         * - 严格只接受来自抖音官方火花 DOM 容器（`CONVERSATION_STREAK`）内的确定信号：
         *   正整数天数（`streakDays > 0`）、容器内官方状态文案（`streakLabel`）、或容器内 `img[src*="flame_icon"]` 图标；
         * - 严禁以最后一条消息预览文本（如 `已读 · [续火花]` / `记得续火花`）作为官方火花判定依据；
         * - 容器内仅命中未知种类 `flame_icon` 图标且无天数/文案时，使用 [ScanReconciliationBuilder.UNKNOWN_SPARK_KIND]
         *   占位以保证真实仅图标火花可识别且展示为「官方火花」。
         */
        internal fun parseScannedRowSpark(row: Map<String, Any?>): ParsedScannedRowSpark {
            val sparkDays = row.intOrNull("streakDays")?.takeIf { it > 0 }
            val sparkLabel = row.stringOrNull("streakLabel")
                ?.trim()
                ?.takeIf {
                    it.isNotEmpty() &&
                        it != "无火花" &&
                        !PURE_ZERO_REGEX.matches(it)
                }
            val iconVariant = sanitizeFlameIconVariant(row.stringOrNull("streakIconVariant"))
            val hasStreakIcon = row.boolOrDefault("hasStreakIcon", false) || iconVariant != null
            val resolvedKind = row.stringOrNull("streakKind")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: ScanReconciliationBuilder.inferSparkKindFromIconVariant(iconVariant)
            val sparkKind = resolvedKind ?: if (hasStreakIcon && sparkDays == null && sparkLabel == null) {
                ScanReconciliationBuilder.UNKNOWN_SPARK_KIND
            } else {
                null
            }
            val sparkLitToday = if (iconVariant != null) {
                ScanReconciliationBuilder.inferSparkLitTodayFromIconVariant(
                    iconVariant = iconVariant,
                    sparkDays = sparkDays,
                    sparkLabel = sparkLabel,
                )
            } else {
                null
            }
            return ParsedScannedRowSpark(
                sparkDays = sparkDays,
                sparkKind = sparkKind,
                sparkLabel = sparkLabel,
                sparkLitToday = sparkLitToday,
                iconVariant = iconVariant,
            )
        }

        internal fun mergeScannedRowSpark(
            existing: ParsedScannedRowSpark,
            incoming: ParsedScannedRowSpark,
        ): ParsedScannedRowSpark {
            val existingHas = ScanReconciliationBuilder.hasOfficialSpark(
                sparkDays = existing.sparkDays,
                sparkKind = existing.sparkKind,
                sparkLabel = existing.sparkLabel,
            )
            val incomingHas = ScanReconciliationBuilder.hasOfficialSpark(
                sparkDays = incoming.sparkDays,
                sparkKind = incoming.sparkKind,
                sparkLabel = incoming.sparkLabel,
            )
            if (!existingHas) {
                return if (incomingHas) incoming else existing
            }
            if (!incomingHas) {
                return existing
            }
            val mergedDays = existing.sparkDays ?: incoming.sparkDays
            val mergedLabel = existing.sparkLabel ?: incoming.sparkLabel
            val mergedKind = when {
                existing.sparkKind != null && existing.sparkKind != ScanReconciliationBuilder.UNKNOWN_SPARK_KIND ->
                    existing.sparkKind
                incoming.sparkKind != null && incoming.sparkKind != ScanReconciliationBuilder.UNKNOWN_SPARK_KIND ->
                    incoming.sparkKind
                else -> existing.sparkKind ?: incoming.sparkKind
            }
            val mergedVariant = existing.iconVariant ?: incoming.iconVariant
            val mergedLitToday = if (mergedVariant != null) {
                ScanReconciliationBuilder.inferSparkLitTodayFromIconVariant(
                    iconVariant = mergedVariant,
                    sparkDays = mergedDays,
                    sparkLabel = mergedLabel,
                )
            } else {
                existing.sparkLitToday ?: incoming.sparkLitToday
            }
            return ParsedScannedRowSpark(
                sparkDays = mergedDays,
                sparkKind = mergedKind,
                sparkLabel = mergedLabel,
                sparkLitToday = mergedLitToday,
                iconVariant = mergedVariant,
            )
        }

        internal fun computeScanScrollStepPx(clientHeight: Int): Int {
            if (clientHeight <= 0) return SCAN_DEFAULT_STEP_PX
            // 小窗口也必须保留重叠，固定的 240px 下限会跨过整屏虚拟列表。
            return (clientHeight * 0.60).toInt().coerceIn(1, SCAN_MAX_STEP_PX)
        }

        internal fun isAcceptableImageChooserParams(
            mode: Int?,
            acceptTypes: List<String>?,
        ): Boolean {
            if (mode == WebChromeClient.FileChooserParams.MODE_SAVE) return false
            val normalized = acceptTypes
                ?.flatMap { it.split(',') }
                ?.map { it.trim().lowercase() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
            if (normalized.isEmpty()) return true
            return normalized.any { token ->
                token == "*/*" ||
                    token.startsWith("image/") ||
                    token in IMAGE_FILE_EXTENSIONS
            }
        }

        private val IMAGE_FILE_EXTENSIONS = setOf(
            ".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp", ".heic", ".heif",
        )

        internal fun decideNextScanScrollStep(
            state: ScanScrollState,
            round: Int,
            newItemsAdded: Int,
            atBottom: Boolean,
            scrollTop: Int,
            scrollHeight: Int,
            clientHeight: Int,
            elapsedMs: Long,
            protoInFlight: Int = 0,
            protoQuietMs: Int = -1,
            maxRounds: Int = SCAN_MAX_ROUNDS,
            bottomSettleRounds: Int = SCAN_BOTTOM_SETTLE_ROUNDS,
            midIdleLimit: Int = SCAN_MID_IDLE_ROUNDS,
            noNewItemsLimit: Int = SCAN_NO_NEW_ITEMS_ROUNDS,
            maxDurationMs: Long = SCAN_MAX_DURATION_MS,
        ): ScanScrollDecision {
            val prevMaxHeight = state.maxScrollHeight
            val scrollHeightGrew = prevMaxHeight > 0 && scrollHeight > prevMaxHeight + 5
            val newMaxHeight = maxOf(prevMaxHeight, scrollHeight)
            val newGrowths = state.scrollHeightGrowths + if (scrollHeightGrew) 1 else 0
            val scrollAdvanced = state.lastScrollTop >= 0 && scrollTop > state.lastScrollTop + 2
            val protoBusy = protoInFlight > 0 || (protoQuietMs in 0 until SCAN_PROTO_QUIET_MS)
            val madeProgress = newItemsAdded > 0 || scrollHeightGrew || protoBusy

            val nextNoNewItemRounds = if (madeProgress) 0 else state.noNewItemRounds + 1
            val nextBottomStagnantRounds = if (!atBottom || madeProgress) 0 else state.bottomStagnantRounds + 1
            val nextMidIdleRounds = if (atBottom || madeProgress || scrollAdvanced) 0 else state.midIdleRounds + 1
            val nextBottomWaitHits = state.bottomWaitHits + if (atBottom) 1 else 0

            val nextState = ScanScrollState(
                bottomStagnantRounds = nextBottomStagnantRounds,
                midIdleRounds = nextMidIdleRounds,
                noNewItemRounds = nextNoNewItemRounds,
                lastScrollTop = scrollTop,
                maxScrollHeight = newMaxHeight,
                scrollHeightGrowths = newGrowths,
                bottomWaitHits = nextBottomWaitHits,
            )

            val stopReason = when {
                round >= maxRounds -> "max_rounds"
                elapsedMs >= maxDurationMs -> "timeout"
                atBottom && nextBottomStagnantRounds >= bottomSettleRounds -> "bottom_settled"
                !atBottom && nextMidIdleRounds >= midIdleLimit -> "scroll_stuck"
                nextNoNewItemRounds >= noNewItemsLimit -> "idle_limit"
                else -> null
            }
            if (stopReason != null) {
                return ScanScrollDecision(
                    shouldContinue = false,
                    stopReason = stopReason,
                    nextState = nextState,
                )
            }

            return ScanScrollDecision(
                shouldContinue = true,
                stepPx = computeScanScrollStepPx(clientHeight),
                nudgeBottom = atBottom,
                delayMs = if (atBottom || newItemsAdded == 0 || protoBusy) SCAN_BOTTOM_SETTLE_DELAY_MS else SCAN_STEP_DELAY_MS,
                nextState = nextState,
            )
        }

        private fun safeLogInfo(message: String) {
            try {
                Log.i(TAG, message)
            } catch (_: Throwable) {
            }
        }

        internal fun isLocalPreviewSignature(signature: String): Boolean {
            val lower = signature.lowercase()
            return lower.contains("blob:") || lower.contains("data:")
        }

        internal fun isTempUploadSignature(signature: String): Boolean =
            signature.lowercase().contains("temp")

        internal fun extractImageConfirmSample(sampleObj: Map<String, Any?>?): ImageMediaPollSample {
            if (sampleObj == null) {
                return ImageMediaPollSample(
                    failureMarkerHit = false,
                    modalVisible = false,
                    hasSendingIndicator = false,
                    totalBoxes = 0,
                    remoteMultiset = emptyMap(),
                    previewMultiset = emptyMap(),
                    settledLocalMultiset = emptyMap(),
                    tempPreviewMultiset = emptyMap(),
                    imSendSucceeded = false,
                    uploadOrSendInFlight = false,
                    uploadOrSendFailed = false,
                    sanitizedImgSummary = emptyList(),
                )
            }
            val hasExplicitRemote = sampleObj.containsKey("remoteSignatures")
            val remoteList = if (hasExplicitRemote) {
                sampleObj.stringListOrEmpty("remoteSignatures")
            } else {
                sampleObj.stringListOrEmpty("signatures").filterNot { isLocalPreviewSignature(it) }
            }
            val previewList = if (sampleObj.containsKey("localPreviewSignatures")) {
                sampleObj.stringListOrEmpty("localPreviewSignatures")
            } else if (hasExplicitRemote) {
                emptyList()
            } else {
                sampleObj.stringListOrEmpty("signatures").filter { isLocalPreviewSignature(it) }
            }
            val settledLocalList = if (sampleObj.containsKey("settledLocalSignatures")) {
                sampleObj.stringListOrEmpty("settledLocalSignatures")
            } else {
                previewList.filterNot { isTempUploadSignature(it) }
            }
            val tempPreviewList = if (sampleObj.containsKey("tempPreviewSignatures")) {
                sampleObj.stringListOrEmpty("tempPreviewSignatures")
            } else {
                previewList.filter { isTempUploadSignature(it) }
            }
            return ImageMediaPollSample(
                failureMarkerHit = sampleObj.boolOrDefault("failureMarkerHit", false),
                modalVisible = sampleObj.boolOrDefault("modalVisible", false),
                hasSendingIndicator = sampleObj.boolOrDefault("hasSendingIndicator", false),
                totalBoxes = sampleObj.intOrNull("totalBoxes") ?: 0,
                remoteMultiset = SendConfirmer.toMultiset(remoteList),
                previewMultiset = SendConfirmer.toMultiset(previewList),
                settledLocalMultiset = SendConfirmer.toMultiset(settledLocalList),
                tempPreviewMultiset = SendConfirmer.toMultiset(tempPreviewList),
                imSendSucceeded = sampleObj.boolOrDefault("imSendSucceeded", false),
                uploadOrSendInFlight = sampleObj.boolOrDefault("uploadOrSendInFlight", false),
                uploadOrSendFailed = sampleObj.boolOrDefault("uploadOrSendFailed", false),
                sanitizedImgSummary = sampleObj.stringListOrEmpty("sanitizedImgSummary"),
            )
        }

        private suspend fun logRecentUploadNetEvents(
            transport: ImageSendTransport,
            sinceWallMs: Long,
            stage: String,
        ) {
            val netObj = transport.evalJsObject(DouyinJsScripts.buildReadRecentUploadNetEventsJs(sinceWallMs))
            val events = netObj?.stringListOrEmpty("events").orEmpty()
            safeLogInfo("IMG_NET stage=$stage count=${events.size} events=$events")
        }

        internal fun isValidImageFile(imageFile: File?): Boolean =
            imageFile != null && imageFile.isFile && imageFile.canRead() && imageFile.length() > 0L

        internal fun missingImageTerminalResult(): SendExecutionResult = SendExecutionResult(
            jobStatus = JobStatus.FAILED_TERMINAL,
            failureClass = FailureClass.OTHER,
            inputMethodUsed = "image_upload",
            summaryDetail = "图片模板缺少有效的本地图片文件，请前往「模板」页重新选择",
        )

        internal fun encodeImageFileToPayload(imageFile: File): EncodedImagePayload? {
            if (!isValidImageFile(imageFile)) return null
            return try {
                val bytes = FileInputStream(imageFile).use { input ->
                    TemplateImageStoreUtils.readBoundedBytes(
                        input = input,
                        maxBytes = TemplateImageStoreUtils.MAX_IMPORT_INPUT_BYTES,
                    )
                }
                val (mimeType, ext) = detectImageMimeAndExt(bytes, imageFile.name)
                val safeName = sanitizeUploadFileName(imageFile.name, ext)
                val base64 = java.util.Base64.getEncoder().encodeToString(bytes)
                EncodedImagePayload(
                    base64 = base64,
                    fileName = safeName,
                    mimeType = mimeType,
                )
            } catch (_: Throwable) {
                null
            }
        }

        private fun detectImageMimeAndExt(bytes: ByteArray, fileName: String): Pair<String, String> {
            if (TemplateImageStoreUtils.isGifHeader(bytes)) {
                return "image/gif" to "gif"
            }
            if (bytes.size >= 4 &&
                bytes[0] == 0x89.toByte() &&
                bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() &&
                bytes[3] == 0x47.toByte()
            ) {
                return "image/png" to "png"
            }
            if (bytes.size >= 12 &&
                bytes[0] == 'R'.code.toByte() &&
                bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() &&
                bytes[3] == 'F'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() &&
                bytes[9] == 'E'.code.toByte() &&
                bytes[10] == 'B'.code.toByte() &&
                bytes[11] == 'P'.code.toByte()
            ) {
                return "image/webp" to "webp"
            }
            if (bytes.size >= 3 &&
                bytes[0] == 0xFF.toByte() &&
                bytes[1] == 0xD8.toByte() &&
                bytes[2] == 0xFF.toByte()
            ) {
                return "image/jpeg" to "jpg"
            }
            val lower = fileName.lowercase()
            return when {
                lower.endsWith(".png") -> "image/png" to "png"
                lower.endsWith(".webp") -> "image/webp" to "webp"
                lower.endsWith(".gif") -> "image/gif" to "gif"
                else -> "image/jpeg" to "jpg"
            }
        }

        private fun sanitizeUploadFileName(rawName: String, ext: String): String {
            val trimmed = rawName.trim()
            return if (SAFE_UPLOAD_NAME_REGEX.matches(trimmed)) trimmed else "image.$ext"
        }

        internal suspend fun executeImageSend(
            bundle: SelectorBundle,
            target: ContractTargetEntity,
            imageFile: File?,
            hasContentUri: Boolean,
            transport: ImageSendTransport,
            onStageSending: (suspend () -> Unit)? = null,
            onStageConfirming: (suspend () -> Unit)? = null,
        ): SendExecutionResult {
            if (!isValidImageFile(imageFile) || imageFile == null) {
                return missingImageTerminalResult()
            }

            val opened = transport.openTargetConversation(bundle, target)
            if (!opened.opened || !opened.exact) return opened.lookupFailure()

            onStageSending?.invoke()

            if (!transport.waitForEditorReady(bundle, EDITOR_READY_TIMEOUT_MS)) {
                return SendExecutionResult(
                    jobStatus = JobStatus.FAILED_TERMINAL,
                    failureClass = FailureClass.DOM_CHANGED,
                    coreSkeletonBroken = true,
                    summaryDetail = "核心页面结构缺失：未找到可见聊天输入框",
                )
            }

            transport.waitForMessageListSettled(bundle)

            val probeObj = transport.evalJsObject(DouyinJsScripts.buildProbeImageUploadDomJs(bundle))
            val triggerFound = probeObj?.boolOrDefault("triggerFound", false) == true
            val triggerCount = probeObj?.intOrNull("triggerCount") ?: 0
            val fileInputCount = probeObj?.intOrNull("fileInputCount") ?: 0
            val centerX = (probeObj?.get("centerX") as? Number)?.toFloat()
            val centerY = (probeObj?.get("centerY") as? Number)?.toFloat()
            val viewportW = probeObj?.intOrNull("viewportWidth") ?: 0
            val viewportH = probeObj?.intOrNull("viewportHeight") ?: 0

            if (probeObj == null || (!triggerFound && triggerCount == 0 && fileInputCount == 0)) {
                return SendExecutionResult(
                    jobStatus = JobStatus.FAILED_TERMINAL,
                    failureClass = FailureClass.DOM_CHANGED,
                    coreSkeletonBroken = true,
                    inputMethodUsed = "image_upload",
                    summaryDetail = "核心页面结构缺失：未找到图片上传入口",
                )
            }

            val uploadStartedWallMs = System.currentTimeMillis()
            var uploadMethod: String? = null

            // 方案 A：原生 MotionEvent 点 .semi-upload-add -> onShowFileChooser 回传 content:// URI，依次兜底 JS .click()
            if (hasContentUri) {
                val chooserTriggered = transport.runWithFileChooserArmed { awaitTriggered ->
                    var triggered = false
                    if (triggerFound && centerX != null && centerY != null) {
                        transport.dispatchMotionTap(centerX, centerY, viewportW, viewportH)
                        triggered = awaitTriggered(FILE_CHOOSER_TRIGGER_TIMEOUT_MS)
                    }
                    if (!triggered && (triggerFound || triggerCount > 0)) {
                        transport.evalJsObject(DouyinJsScripts.buildClickImageUploadTriggerJs(bundle))
                        triggered = awaitTriggered(FILE_CHOOSER_FALLBACK_TIMEOUT_MS)
                    }
                    if (!triggered && fileInputCount > 0) {
                        transport.evalJsObject(DouyinJsScripts.buildClickImageFileInputJs(bundle))
                        triggered = awaitTriggered(FILE_CHOOSER_FALLBACK_TIMEOUT_MS)
                    }
                    triggered
                }

                if (chooserTriggered && waitForImageConfirmModalReady(bundle, transport)) {
                    uploadMethod = "image_chooser"
                } else {
                    val dismissed = transport.evalJsObject(DouyinJsScripts.buildDismissImageModalJs())
                    if (dismissed?.boolOrDefault("dismissed", false) == true) {
                        transport.delayMs(250L)
                    }
                }
            }

            // 方案 B：方案 A 未拉起确认弹窗时降级为 JS DataTransfer 注入 File 到 input[type="file"]
            if (uploadMethod == null && fileInputCount > 0) {
                val payload = transport.encodeImageForDataTransfer(imageFile)
                if (payload != null) {
                    val injectRes = transport.evalJsObject(
                        DouyinJsScripts.buildInjectImageDataTransferJs(
                            bundle = bundle,
                            imageBase64 = payload.base64,
                            fileName = payload.fileName,
                            mimeType = payload.mimeType,
                        ),
                    )
                    if (injectRes?.boolOrDefault("injected", false) == true &&
                        waitForImageConfirmModalReady(bundle, transport)
                    ) {
                        uploadMethod = "image_datatransfer"
                    } else {
                        val dismissed = transport.evalJsObject(DouyinJsScripts.buildDismissImageModalJs())
                        if (dismissed?.boolOrDefault("dismissed", false) == true) {
                            transport.delayMs(250L)
                        }
                    }
                }
            }

            if (uploadMethod == null) {
                safeLogInfo("IMG_UPLOAD_NO_MODAL hasContentUri=$hasContentUri triggerFound=$triggerFound fileInputs=$fileInputCount")
                return SendExecutionResult(
                    jobStatus = JobStatus.FAILED_RETRYABLE,
                    failureClass = FailureClass.OTHER,
                    inputMethodUsed = "image_upload",
                    summaryDetail = "图片上传后未弹出确认发送弹窗，未触发发送",
                )
            }

            // 必须在确认弹窗就绪后、点击发送前一刻采样发送前媒体基线
            val beforeMediaObj = transport.evalJsObject(
                DouyinJsScripts.buildSampleOutgoingMediaMultisetJs(bundle, captureBaseline = true),
            )
            if (!SendConfirmer.hasMediaBaseline(beforeMediaObj)) {
                transport.evalJsObject(DouyinJsScripts.buildDismissImageModalJs())
                return SendExecutionResult(
                    jobStatus = JobStatus.FAILED_RETRYABLE,
                    failureClass = FailureClass.OTHER,
                    inputMethodUsed = uploadMethod,
                    summaryDetail = "无法读取图片发送前的消息列表，尚未触发发送",
                )
            }
            val beforeSample = extractImageConfirmSample(beforeMediaObj)
            val beforeRemoteCount = beforeSample.remoteMultiset.values.sum()
            val beforeSettledLocalCount = beforeSample.settledLocalMultiset.values.sum()
            val beforePreviewCount = beforeSample.previewMultiset.values.sum()
            safeLogInfo(
                "IMG_BEFORE method=$uploadMethod modal=${beforeSample.modalVisible} " +
                    "boxes=${beforeSample.totalBoxes} remote=$beforeRemoteCount " +
                    "settledLocal=$beforeSettledLocalCount preview=$beforePreviewCount " +
                    "sending=${beforeSample.hasSendingIndicator} imgs=${beforeSample.sanitizedImgSummary}",
            )

            // 不可逆边界：先落 CONFIRMING 再点确认发送按钮
            onStageConfirming?.invoke()

            val sendClickWallMs = System.currentTimeMillis()
            val clickRes = transport.evalJsObject(DouyinJsScripts.buildClickImageModalSendJs(bundle))
            safeLogInfo(
                "IMG_CLICK clicked=${clickRes?.boolOrDefault("clicked", false)} " +
                    "method=${clickRes?.stringOrNull("method")} " +
                    "btn=${clickRes?.stringOrNull("buttonText")} " +
                    "reason=${clickRes?.stringOrNull("reason")}",
            )
            if (SendConfirmer.classifyIrreversibleClickResult(clickRes) == ClickDispatchOutcome.ABORT_RETRYABLE) {
                transport.evalJsObject(DouyinJsScripts.buildDismissImageModalJs())
                return SendExecutionResult(
                    jobStatus = JobStatus.FAILED_RETRYABLE,
                    failureClass = FailureClass.OTHER,
                    inputMethodUsed = uploadMethod,
                    summaryDetail = "未能点击图片发送确认按钮",
                )
            }

            val confirmStartMs = transport.clockMs()
            val deadline = confirmStartMs + IMAGE_CONFIRM_TIMEOUT_MS
            var pollNo = 0
            var lastLogKey: String? = null
            var lastModalVisible = false
            var lastSendingIndicator = false
            var lastImSendSucceeded = false
            var sawPreviewAdded = false
            var sawSettledLocalAdded = false
            val tracker = MediaConfirmTracker()

            while (true) {
                pollNo += 1
                val nowMs = transport.clockMs()
                val elapsedMs = nowMs - confirmStartMs
                val timedOut = nowMs >= deadline
                val sampleObj = transport.evalJsObject(
                    DouyinJsScripts.buildSampleOutgoingMediaMultisetJs(
                        bundle = bundle,
                        netSinceEpochMs = sendClickWallMs,
                    ),
                )
                val sample = extractImageConfirmSample(sampleObj)
                val remoteAdded = SendConfirmer.diffMediaMultiset(beforeSample.remoteMultiset, sample.remoteMultiset)
                val previewAdded = SendConfirmer.diffMediaMultiset(beforeSample.previewMultiset, sample.previewMultiset)
                val settledLocalAdded = SendConfirmer.diffMediaMultiset(
                    beforeSample.settledLocalMultiset,
                    sample.settledLocalMultiset,
                )
                val tempPreviewAdded = SendConfirmer.diffMediaMultiset(
                    beforeSample.tempPreviewMultiset,
                    sample.tempPreviewMultiset,
                )
                lastModalVisible = sample.modalVisible
                lastSendingIndicator = sample.hasSendingIndicator
                lastImSendSucceeded = sample.imSendSucceeded
                if (previewAdded > 0) {
                    sawPreviewAdded = true
                }
                if (settledLocalAdded > 0) {
                    sawSettledLocalAdded = true
                }

                val logKey = "${sample.failureMarkerHit}|${sample.modalVisible}|${sample.hasSendingIndicator}|" +
                    "${sample.totalBoxes}|$remoteAdded|$settledLocalAdded|$tempPreviewAdded|" +
                    "${sample.imSendSucceeded}|${sample.uploadOrSendInFlight}|${sample.uploadOrSendFailed}|" +
                    "${sample.sanitizedImgSummary}"
                if (pollNo == 1 || timedOut || logKey != lastLogKey) {
                    lastLogKey = logKey
                    safeLogInfo(
                        "IMG_POLL #$pollNo elapsed=${elapsedMs}ms fail=${sample.failureMarkerHit} " +
                            "modal=${sample.modalVisible} sending=${sample.hasSendingIndicator} " +
                            "boxes=${sample.totalBoxes} remoteAdded=$remoteAdded " +
                            "settledLocalAdded=$settledLocalAdded tempAdded=$tempPreviewAdded " +
                            "imSendOk=${sample.imSendSucceeded} netInFlight=${sample.uploadOrSendInFlight} " +
                            "netFail=${sample.uploadOrSendFailed} imgs=${sample.sanitizedImgSummary}",
                    )
                }

                if (sample.failureMarkerHit || sample.uploadOrSendFailed) {
                    logRecentUploadNetEvents(transport, uploadStartedWallMs, "failure_marker")
                    return SendExecutionResult(
                        jobStatus = JobStatus.UNKNOWN_REQUIRES_REVIEW,
                        failureClass = FailureClass.UNKNOWN_OUTCOME,
                        inputMethodUsed = uploadMethod,
                        summaryDetail = "图片发送后出现异常，已阻止自动重发，请到抖音核对",
                    )
                }

                val cleanSettledState = SendConfirmer.hasMediaBaseline(sampleObj) &&
                    !sample.modalVisible && !sample.hasSendingIndicator && !sample.uploadOrSendInFlight
                val confirmedByRemote = cleanSettledState && remoteAdded > 0
                val confirmedBySettledLocalAndAck = cleanSettledState &&
                    settledLocalAdded > 0 &&
                    sample.imSendSucceeded

                // 原先命中一次就盲等 1.5 秒后成功，这段时间内的失败或气泡消失也需要重新检查。
                val candidate = when {
                    confirmedByRemote -> sample.remoteMultiset
                    confirmedBySettledLocalAndAck -> sample.settledLocalMultiset
                    else -> null
                }
                if (tracker.confirmed(candidate)) {
                    val confirmKind = if (confirmedByRemote) "remote" else "settled_local_ack"
                    safeLogInfo(
                        "IMG_CONFIRMED kind=$confirmKind elapsed=${elapsedMs}ms " +
                            "remoteAdded=$remoteAdded settledLocalAdded=$settledLocalAdded " +
                            "imSendOk=${sample.imSendSucceeded} stablePolls=${SendConfirmer.REQUIRED_STABLE_POLLS}",
                    )
                    logRecentUploadNetEvents(transport, uploadStartedWallMs, "succeeded")
                    return SendExecutionResult(
                        jobStatus = JobStatus.SUCCEEDED,
                        inputMethodUsed = uploadMethod,
                        summaryDetail = if (confirmedByRemote) {
                            "图片发送已通过新增非头像远程媒体签名确认"
                        } else {
                            "图片发送已通过正式图片气泡与服务端发送回执确认"
                        },
                        observedPlatformUserId = opened.observedPlatformUserId,
                        observedPlatformHandle = opened.observedPlatformHandle,
                        observedPlatformConversationId = opened.observedPlatformConversationId,
                        observedConversationType = opened.observedConversationType,
                    )
                }

                if (timedOut) {
                    logRecentUploadNetEvents(transport, uploadStartedWallMs, "timeout_unknown")
                    val modalDesc = if (lastModalVisible) "弹窗仍未关闭" else "弹窗已关闭"
                    val previewDesc = when {
                        sawSettledLocalAdded -> "仅观测到本地预览图（未见服务端回执）"
                        sawPreviewAdded -> "仅观测到本地预览图"
                        else -> "未观测到新增本地预览图"
                    }
                    val sendingDesc = if (lastSendingIndicator) "，气泡仍处于发送中" else ""
                    val ackDesc = if (lastImSendSucceeded) "，已见发送回执" else ""
                    return SendExecutionResult(
                        jobStatus = JobStatus.UNKNOWN_REQUIRES_REVIEW,
                        failureClass = FailureClass.UNKNOWN_OUTCOME,
                        inputMethodUsed = uploadMethod,
                        summaryDetail = "已点击图片发送按钮（发送前远程媒体数 $beforeRemoteCount；$modalDesc，$previewDesc$sendingDesc$ackDesc），未确认到最终图片发送成功，已阻止自动重发，请人工核对",
                        observedPlatformUserId = opened.observedPlatformUserId,
                        observedPlatformHandle = opened.observedPlatformHandle,
                        observedPlatformConversationId = opened.observedPlatformConversationId,
                        observedConversationType = opened.observedConversationType,
                    )
                }

                transport.delayMs(SendConfirmer.DEFAULT_POLL_INTERVAL_MS)
            }
        }

        private suspend fun waitForImageConfirmModalReady(
            bundle: SelectorBundle,
            transport: ImageSendTransport,
            timeoutMs: Long = IMAGE_CONFIRM_MODAL_TIMEOUT_MS,
        ): Boolean {
            val deadline = transport.clockMs() + timeoutMs
            val inspectJs = DouyinJsScripts.buildInspectImageConfirmModalJs(bundle)
            while (true) {
                val modal = transport.evalJsObject(inspectJs)
                val ready = modal != null &&
                    modal.boolOrDefault("modalVisible", false) &&
                    modal.boolOrDefault("hasImgPreview", false) &&
                    modal.boolOrDefault("sendButtonFound", false) &&
                    modal.boolOrDefault("sendButtonEnabled", false)
                if (ready) {
                    safeLogInfo(
                        "IMG_MODAL_READY modalCount=${modal?.intOrNull("modalCount")} " +
                            "visibleModals=${modal?.intOrNull("visibleModalCount")} " +
                            "imgCount=${modal?.intOrNull("imgCount")} " +
                            "sendMethod=${modal?.stringOrNull("sendMatchMethod")} " +
                            "sendBtn=${modal?.stringOrNull("sendButtonText")}",
                    )
                    return true
                }
                if (transport.clockMs() >= deadline) return false
                transport.delayMs(IMAGE_MODAL_POLL_INTERVAL_MS)
            }
        }

        internal fun isMessageListSettled(
            previous: MediaSettleSample?,
            current: MediaSettleSample,
            stablePolls: Int,
            elapsedMs: Long,
            minWaitMs: Long,
            emptyMinWaitMs: Long = MESSAGE_LIST_EMPTY_MIN_WAIT_MS,
        ): Boolean =
            previous != null &&
                current.pendingImgCount == 0 &&
                previous.totalBoxes == current.totalBoxes &&
                previous.signatures == current.signatures &&
                stablePolls >= 2 &&
                elapsedMs >= minWaitMs &&
                (current.totalBoxes > 0 || elapsedMs >= emptyMinWaitMs)

        internal fun sanitizeFlameIconVariant(raw: String?): String? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            val withoutQuery = trimmed.substringBefore('?').substringBefore('#')
            val tail = if (withoutQuery.contains("flame_icon/")) {
                withoutQuery.substringAfter("flame_icon/")
            } else if (withoutQuery.contains("://")) {
                return null
            } else {
                withoutQuery
            }.trimStart('/')
            if (tail.isEmpty() || tail.contains("..")) return null
            return if (SAFE_FLAME_ICON_VARIANT_REGEX.matches(tail)) tail else null
        }

        internal fun sanitizeRouteFeature(originPath: String?): String {
            val trimmed = originPath?.trim().orEmpty()
            if (trimmed.isEmpty()) return "empty"
            if (trimmed.startsWith("about:", ignoreCase = true)) return "blank"
            if (trimmed.startsWith("chrome-error:", ignoreCase = true)) return "chrome_error"
            val withoutQuery = trimmed.substringBefore('?').substringBefore('#')
            val pathPart = if (withoutQuery.contains("://")) {
                val afterScheme = withoutQuery.substringAfter("://")
                val slashIdx = afterScheme.indexOf('/')
                if (slashIdx < 0) "/" else afterScheme.substring(slashIdx)
            } else {
                withoutQuery
            }
            val segments = pathPart.split('/')
                .filter { it.isNotBlank() }
                .take(3)
                .map { seg ->
                    if (!SAFE_ROUTE_SEGMENT_REGEX.matches(seg) || LONG_DIGIT_SEGMENT_REGEX.containsMatchIn(seg)) {
                        "id"
                    } else {
                        seg
                    }
                }
            return if (segments.isEmpty()) "/" else "/" + segments.joinToString("/")
        }

        internal suspend fun retryAuthNetworkErrorOnce(
            timeoutMs: Long,
            poll: suspend (timeoutMs: Long, reloadedNetworkErrorOnce: Boolean) -> AuthCheckResult,
            onRetry: () -> Unit = {},
            reload: suspend () -> Unit,
        ): AuthCheckResult {
            val first = poll(timeoutMs, false)
            if (first.outcome != AuthProbeOutcome.NETWORK_ERROR) return first
            onRetry()
            delay(2_000L)
            reload()
            return poll(12_000L, true)
        }

        internal fun shouldReloadForMissingSkeleton(
            hasUserInfo: Boolean,
            isChatRoute: Boolean,
            pageFinished: Boolean,
            elapsedMs: Long,
            remainingMs: Long,
            reloadedSkeletonOnce: Boolean,
            reloadedNetworkErrorOnce: Boolean,
        ): Boolean {
            if (!hasUserInfo || !isChatRoute || reloadedSkeletonOnce || reloadedNetworkErrorOnce) {
                return false
            }
            if (remainingMs < 10_000L) return false
            val thresholdMs = if (pageFinished) {
                SKELETON_RELOAD_AFTER_PAGE_FINISHED_MS
            } else {
                SKELETON_RELOAD_UNFINISHED_MS
            }
            return elapsedMs >= thresholdMs
        }

        internal fun classifyAuthTimeout(
            probe: Map<String, Any?>?,
            mainErr: Pair<Int, String>?,
            httpErr: Pair<Int, String>?,
            webViewVersion: String,
            pageFinished: Boolean = true,
            deviceNetworkUsable: Boolean = true,
        ): AuthCheckResult {
            val isBlank = probe?.boolOrDefault("isBlankPage", false) == true
            if (mainErr != null || (httpErr != null && httpErr.first >= 500) || probe == null ||
                probe.boolOrDefault("isErrorPage", false) || isBlank || !probe.boolOrDefault("isDouyinHost", false)
            ) {
                return AuthCheckResult(
                    outcome = AuthProbeOutcome.NETWORK_ERROR,
                    webViewVersion = webViewVersion,
                    detail = "加载抖音聊天页超时或网络异常",
                )
            }
            if (probe.boolOrDefault("verificationRequired", false)) {
                return AuthCheckResult(
                    outcome = AuthProbeOutcome.VERIFICATION_REQUIRED,
                    webViewVersion = webViewVersion,
                    detail = "检测到抖音安全验证弹窗，请在页面内完成验证",
                )
            }
            val hasLoginSignal = probe.boolOrDefault("hasQrOrLoginSignal", false)
            if (!deviceNetworkUsable && !hasLoginSignal) {
                return AuthCheckResult(
                    outcome = AuthProbeOutcome.NETWORK_ERROR,
                    webViewVersion = webViewVersion,
                    detail = "等待抖音聊天页加载期间网络不可用",
                )
            }
            val readyState = probe.stringOrNull("readyState")
            if (!pageFinished && readyState.equals("loading", ignoreCase = true) && !hasLoginSignal) {
                return AuthCheckResult(
                    outcome = AuthProbeOutcome.NETWORK_ERROR,
                    webViewVersion = webViewVersion,
                    detail = "抖音聊天页加载超时（页面尚未加载完成）",
                )
            }
            val isChatRoute = probe.boolOrDefault("isChatRoute", true)
            if (!isChatRoute) {
                return AuthCheckResult(
                    outcome = AuthProbeOutcome.UNAUTHENTICATED,
                    webViewVersion = webViewVersion,
                    skeletonMissingDespiteSession = false,
                    detail = "页面已跳离聊天页，请重新登录或查看网页",
                )
            }
            // 聊天路由中没加载出来的空页不能证明账号已退出。
            val pageNotReady = !hasLoginSignal
            return AuthCheckResult(
                outcome = AuthProbeOutcome.UNAUTHENTICATED,
                webViewVersion = webViewVersion,
                skeletonMissingDespiteSession = pageNotReady,
                detail = if (pageNotReady) "聊天列表暂时没有加载出来" else "未检测到有效登录态",
            )
        }

        internal fun evaluateAuthPollDecision(
            probe: Map<String, Any?>?,
            mainErr: Pair<Int, String>?,
            pageFinished: Boolean,
            elapsedMs: Long,
            consecutiveVerificationSignals: Int,
            consecutiveLoginSignals: Int,
            reloadedNetworkErrorOnce: Boolean = false,
            requireConversations: Boolean = false,
        ): AuthPollDecision {
            if (probe != null) {
                val isDouyinHost = probe.boolOrDefault("isDouyinHost", false)
                val isBlankPage = probe.boolOrDefault("isBlankPage", false)
                val isErrorPage = probe.boolOrDefault("isErrorPage", false)
                val loggedIn = probe.boolOrDefault("loggedIn", false)
                val verificationRequired = probe.boolOrDefault("verificationRequired", false)
                val verificationSignal = probe.stringOrNull("verificationSignal")
                    ?: if (verificationRequired) "text_verify" else "none"
                val strongCaptchaOverlay = verificationSignal == "iframe_verify" || verificationSignal == "dom_captcha"
                val hasUserInfo = probe.boolOrDefault("hasLocalStorageUserInfo", false)
                val hasLoginSignal = probe.boolOrDefault("hasQrOrLoginSignal", false)

                if (isErrorPage) {
                    // evaluateJavascript may still see the prior error document just after loadUrl.
                    if (reloadedNetworkErrorOnce && mainErr == null && !pageFinished && elapsedMs < 1_500L) {
                        return AuthPollDecision.CONTINUE
                    }
                    return AuthPollDecision.NETWORK_ERROR
                }
                if (isBlankPage && mainErr == null) {
                    return AuthPollDecision.CONTINUE
                }
                if (mainErr != null && !isDouyinHost && (!isBlankPage || pageFinished || elapsedMs >= 1_500L)) {
                    return AuthPollDecision.NETWORK_ERROR
                }
                if (strongCaptchaOverlay) {
                    return if (pageFinished || consecutiveVerificationSignals >= 2) {
                        AuthPollDecision.VERIFICATION_REQUIRED
                    } else AuthPollDecision.CONTINUE
                }
                if (loggedIn && isDouyinHost && probe.boolOrDefault("isChatRoute", false) &&
                    !probe.boolOrDefault("loginOverlay", false) && mainErr == null
                ) {
                    if (requireConversations && (probe.intOrNull("conversationCount") ?: 0) < 1) {
                        return AuthPollDecision.CONTINUE
                    }
                    return AuthPollDecision.AUTHENTICATED
                }
                if (verificationRequired && (pageFinished || consecutiveVerificationSignals >= 2)) {
                    return AuthPollDecision.VERIFICATION_REQUIRED
                }
                if (hasLoginSignal && !hasUserInfo && pageFinished && consecutiveLoginSignals >= 3) {
                    return AuthPollDecision.UNAUTHENTICATED
                }
                return AuthPollDecision.CONTINUE
            }

            if (mainErr != null && (pageFinished || elapsedMs >= 1_500L)) {
                return AuthPollDecision.NETWORK_ERROR
            }
            return AuthPollDecision.CONTINUE
        }
    }
}
