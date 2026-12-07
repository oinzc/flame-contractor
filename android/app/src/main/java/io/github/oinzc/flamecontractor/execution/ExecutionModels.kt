package io.github.oinzc.flamecontractor.execution

import io.github.oinzc.flamecontractor.core.identity.MatchStatus
import io.github.oinzc.flamecontractor.data.db.DEFAULT_ACCOUNT_ID
import java.util.Collections
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

enum class LoginMode {
    PRESERVE_SESSION,
    CLEAR_AND_RELOGIN,
    INSPECT_OR_VERIFY,
}

data class StructureProbeItem(
    val key: String,
    val label: String,
    val hit: Boolean,
    val matchedCount: Int = 0,
    val detail: String? = null,
)

data class StructureProbeReport(
    val checkedAtEpochMs: Long,
    val loggedIn: Boolean,
    val coreSkeletonOk: Boolean,
    val bundleDigest: String,
    val webViewVersion: String,
    val items: List<StructureProbeItem>,
    val summary: String,
)

data class ScannedChatCandidate(
    val displayName: String,
    val conversationType: String,
    val sparkDays: Int?,
    val sparkKind: String?,
    val sparkLabel: String?,
    val matchStatus: MatchStatus,
    val platformUserId: String?,
    val platformHandle: String?,
    val platformConversationId: String?,
    val matchDetail: String?,
    val alreadyImported: Boolean,
    val existingTargetId: String?,
    val preselected: Boolean,
    val sparkLitToday: Boolean? = null,
)

data class ScanReconciliationSnapshot(
    val scanRunId: String,
    val scannedAtEpochMs: Long,
    val discoveredCount: Int,
    val sparkCount: Int,
    val candidates: List<ScannedChatCandidate>,
)

object ScanReconciliationBuilder {

    private val SAFE_ICON_VARIANT_REGEX = Regex("""^[A-Za-z0-9._/-]{1,80}$""")
    private val KNOWN_SPARK_KINDS = setOf("couple", "family", "normal", "soulmate", "mate", "bosom")
    const val UNKNOWN_SPARK_KIND = "unknown"

    fun hasOfficialSpark(candidate: ScannedChatCandidate): Boolean =
        hasOfficialSpark(candidate.sparkDays, candidate.sparkKind, candidate.sparkLabel)

    fun hasOfficialSpark(
        sparkDays: Int?,
        sparkKind: String?,
        sparkLabel: String?,
    ): Boolean {
        val cleanedLabel = sparkLabel?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanedLabel == "无火花") return false
        if (sparkDays != null && sparkDays > 0) return true
        if (cleanedLabel != null) return true
        if (!sparkKind.isNullOrBlank()) return true
        return false
    }

    /**
     * 基于抖音网页端 `flame_icon` 图标路径尾段与火花文本纯函数判定今日官方亮/灰态：
     * - 尾段文件名含 `gray_`（大小写不敏感）-> `false`（灰火：今日未点亮）；
     * - 有效 `flame_icon` 路径尾段不含 `gray_`，且 `sparkDays > 0`，且 `sparkLabel` 不含 `重燃`/`消失`/`点亮中` -> `true`（亮火：今日已点亮）；
     * - 其余情形（无图标、异常标签、天数缺失等）保守返回 `null`（未知）。
     */
    fun inferSparkLitTodayFromIconVariant(
        iconVariant: String?,
        sparkDays: Int?,
        sparkLabel: String?,
    ): Boolean? {
        val tail = normalizeFlameIconTail(iconVariant) ?: return null
        val fileName = tail.substringAfterLast('/').trim()
        if (fileName.isEmpty()) return null
        val lowerFileName = fileName.lowercase(Locale.ROOT)
        if (lowerFileName.contains("gray_")) {
            return false
        }
        val cleanedLabel = sparkLabel?.trim().orEmpty()
        val hasAbnormalLabel = cleanedLabel.contains("重燃") ||
            cleanedLabel.contains("消失") ||
            cleanedLabel.contains("点亮中")
        if (sparkDays != null && sparkDays > 0 && !hasAbnormalLabel) {
            return true
        }
        return null
    }

    fun inferSparkKindFromIconVariant(iconVariant: String?): String? {
        val tail = normalizeFlameIconTail(iconVariant) ?: return null
        val segments = tail.lowercase(Locale.ROOT).split('/')
        for (seg in segments) {
            if (seg in KNOWN_SPARK_KINDS) return seg
        }
        return null
    }

    private fun normalizeFlameIconTail(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val withoutQuery = trimmed.substringBefore('?').substringBefore('#')
        val tail = when {
            withoutQuery.contains("flame_icon/") -> withoutQuery.substringAfter("flame_icon/")
            withoutQuery.contains("://") -> return null
            else -> withoutQuery
        }.trimStart('/')
        if (tail.isEmpty() || tail.contains("..")) return null
        return if (SAFE_ICON_VARIANT_REGEX.matches(tail)) tail else null
    }

    fun sortAndComputePreselection(
        candidates: List<ScannedChatCandidate>,
    ): List<ScannedChatCandidate> {
        val normalized = candidates.map { candidate ->
            val hasSpark = hasOfficialSpark(candidate)
            val preselected = hasSpark &&
                !candidate.alreadyImported &&
                candidate.matchStatus == MatchStatus.BOUND
            if (candidate.preselected == preselected) {
                candidate
            } else {
                candidate.copy(preselected = preselected)
            }
        }

        return normalized
            .withIndex()
            .sortedWith { a, b ->
                val itemA = a.value
                val itemB = b.value
                val tierA = tierOf(itemA)
                val tierB = tierOf(itemB)
                if (tierA != tierB) {
                    return@sortedWith tierA.compareTo(tierB)
                }
                if (tierA <= 1) {
                    val daysCmp = compareSparkDaysDesc(itemA.sparkDays, itemB.sparkDays)
                    if (daysCmp != 0) return@sortedWith daysCmp
                }
                a.index.compareTo(b.index)
            }
            .map { it.value }
    }

    private fun tierOf(candidate: ScannedChatCandidate): Int {
        val hasSpark = hasOfficialSpark(candidate)
        return (if (hasSpark) 0 else 2) + (if (candidate.alreadyImported) 1 else 0)
    }

    private fun compareSparkDaysDesc(aDays: Int?, bDays: Int?): Int = when {
        aDays != null && bDays != null -> bDays.compareTo(aDays)
        aDays != null -> -1
        bDays != null -> 1
        else -> 0
    }
}

/**
 * 纯 Kotlin JSON 编解码器（不依赖 Android Stub 返回 null 的 org.json.JSONObject），
 * 保障 ScanReconciliationSnapshot 在纯 JVM 单元测试与真机环境行为完全一致。
 */
object ScanReconciliationCodec {

    fun encode(snapshot: ScanReconciliationSnapshot): String {
        val map = linkedMapOf<String, Any?>(
            "scanRunId" to snapshot.scanRunId,
            "scannedAtEpochMs" to snapshot.scannedAtEpochMs,
            "discoveredCount" to snapshot.discoveredCount,
            "sparkCount" to snapshot.sparkCount,
            "candidates" to snapshot.candidates.map { c ->
                linkedMapOf<String, Any?>(
                    "displayName" to c.displayName,
                    "conversationType" to c.conversationType,
                    "sparkDays" to c.sparkDays,
                    "sparkKind" to c.sparkKind,
                    "sparkLabel" to c.sparkLabel,
                    "matchStatus" to c.matchStatus.name,
                    "platformUserId" to c.platformUserId,
                    "platformHandle" to c.platformHandle,
                    "platformConversationId" to c.platformConversationId,
                    "matchDetail" to c.matchDetail,
                    "alreadyImported" to c.alreadyImported,
                    "existingTargetId" to c.existingTargetId,
                    "preselected" to c.preselected,
                    "sparkLitToday" to c.sparkLitToday,
                )
            },
        )
        return ExecJson.encode(map)
    }

    fun decode(rawJson: String): ScanReconciliationSnapshot {
        val root = ExecJson.parseObject(rawJson)
        val scanRunId = root.requiredString("scanRunId")
        val scannedAtEpochMs = root.requiredLong("scannedAtEpochMs")
        val discoveredCount = root.requiredInt("discoveredCount")
        val sparkCount = root.requiredInt("sparkCount")
        val rawCandidates = root["candidates"] as? List<*>
            ?: throw IllegalArgumentException("Missing candidates array")

        val candidates = rawCandidates.map { entry ->
            @Suppress("UNCHECKED_CAST")
            val obj = entry as? Map<String, Any?>
                ?: throw IllegalArgumentException("Candidate entry must be a JSON object")
            val statusStr = obj.requiredString("matchStatus")
            val matchStatus = MatchStatus.entries.firstOrNull {
                it.name.equals(statusStr, ignoreCase = true)
            } ?: throw IllegalArgumentException("Unknown MatchStatus: $statusStr")

            ScannedChatCandidate(
                displayName = obj.requiredString("displayName"),
                conversationType = obj.requiredString("conversationType"),
                sparkDays = obj.intOrNull("sparkDays"),
                sparkKind = obj.stringOrNull("sparkKind"),
                sparkLabel = obj.stringOrNull("sparkLabel"),
                matchStatus = matchStatus,
                platformUserId = obj.stringOrNull("platformUserId"),
                platformHandle = obj.stringOrNull("platformHandle"),
                platformConversationId = obj.stringOrNull("platformConversationId"),
                matchDetail = obj.stringOrNull("matchDetail"),
                alreadyImported = obj.boolOrDefault("alreadyImported", false),
                existingTargetId = obj.stringOrNull("existingTargetId"),
                preselected = obj.boolOrDefault("preselected", false),
                sparkLitToday = obj.boolOrNull("sparkLitToday"),
            )
        }

        return ScanReconciliationSnapshot(
            scanRunId = scanRunId,
            scannedAtEpochMs = scannedAtEpochMs,
            discoveredCount = discoveredCount,
            sparkCount = sparkCount,
            candidates = candidates,
        )
    }

    fun decodeOrNull(rawJson: String?): ScanReconciliationSnapshot? {
        if (rawJson.isNullOrBlank()) return null
        return try {
            decode(rawJson)
        } catch (_: Throwable) {
            null
        }
    }

    private fun Map<String, Any?>.requiredString(key: String): String =
        (this[key] as? String)
            ?: throw IllegalArgumentException("Missing string field: $key")

    private fun Map<String, Any?>.requiredLong(key: String): Long =
        (this[key] as? Number)?.toLong()
            ?: throw IllegalArgumentException("Missing numeric field: $key")

    private fun Map<String, Any?>.requiredInt(key: String): Int =
        (this[key] as? Number)?.toInt()
            ?: throw IllegalArgumentException("Missing int field: $key")
}

data class ExecutionLiveState(
    val running: Boolean = false,
    val activeAccountId: String? = null,
    val currentTask: String? = null,
    val progressCurrent: Int = 0,
    val progressTotal: Int = 0,
    val scanDiscoveredCount: Int = 0,
    val latestScanSnapshotAccountId: String? = null,
    val latestScanSnapshot: ScanReconciliationSnapshot? = null,
    val latestProbeReport: StructureProbeReport? = null,
    val lastMessage: String? = null,
    val needsLoginChoicePrompt: Boolean = false,
    val lastUpdatedAtEpochMs: Long = 0L,
    val lastSkipSummary: String? = null,
    val lastErrorSummary: String? = null,
    val lastBatchMode: String? = null,
)

enum class ExecutionCommandKind(
    val defaultLabel: String,
    val isSend: Boolean = false,
    val isAutomatic: Boolean = false,
    val isScan: Boolean = false,
) {
    MANUAL_RESUME_BATCH("补发未完成", isSend = true),
    MANUAL_FORCE_BATCH("全量强制重发", isSend = true),
    MANUAL_SINGLE_SEND("单发", isSend = true),
    MANUAL_SCAN("扫描会话", isScan = true),
    MANUAL_PROBE("结构体检"),
    SCHEDULED_SEND("定时续火", isSend = true, isAutomatic = true),
    AUTH_RECHECK("登录复检", isAutomatic = true),
    AUTO_SCAN("自动扫描", isAutomatic = true, isScan = true),
    WAKE_SELF_TEST("唤醒自测"),
    OTHER("执行任务"),
}

enum class ExecutionRequestPhase {
    SUBMITTING, QUEUED, RUNNING, COMPLETED, FAILED, REJECTED, CANCELLED, EXPIRED,
}

enum class ExecutionRunStage(val userMessage: String) {
    PREPARING("准备中"),
    AUTH("鉴权中"),
    LOCATING("定位好友"),
    SENDING("发送中"),
    CONFIRMING("确认中"),
    SCANNING("扫描中"),
    FINISHING("收尾中"),
}

enum class QueueReason(val userMessage: String) {
    SLOTS_FULL("2 个账号正在执行，等待空位"),
    SAME_ACCOUNT_BUSY("等待本账号当前任务完成"),
    ACCOUNT_LOGIN_ACTIVE("等待该账号登录完成"),
    LOGIN_WAITING_PRIORITY("等待登录页优先使用空位"),
    AUTO_SLOT_LIMIT("已有定时任务执行中，排队等待空位"),
    LOW_MEMORY("设备可用内存紧张，临时单账号执行，等待空位"),
    RENDERER_COOLDOWN("WebView 刚恢复，临时单账号执行，等待空位"),
    NO_MULTI_PROFILE("当前 WebView 不支持多账号隔离，排队串行中"),
    DUPLICATE_SELF_UID("疑似与运行中账号绑定同一抖音号，等待串行执行"),
    IDENTITY_UNVERIFIED("账号身份尚未核验，等待串行执行"),
}

data class QueuedTaskInfo(
    val requestId: String,
    val accountId: String,
    val kind: ExecutionCommandKind,
    val label: String = kind.defaultLabel,
    val phase: ExecutionRequestPhase = ExecutionRequestPhase.QUEUED,
    val queueReason: QueueReason? = null,
    val aheadCount: Int = 0,
    val enqueuedAtEpochMs: Long = 0L,
    val queuedBusinessDate: String? = null,
    val targetId: String? = null,
)

data class ActiveRunSummary(
    val requestId: String,
    val accountId: String,
    val kind: ExecutionCommandKind,
    val label: String = kind.defaultLabel,
    val stage: ExecutionRunStage = ExecutionRunStage.PREPARING,
    val currentTask: String? = null,
    val progressCurrent: Int = 0,
    val progressTotal: Int = 0,
    val scanDiscoveredCount: Int = 0,
    val startedAtEpochMs: Long = 0L,
    val isAutomatic: Boolean = kind.isAutomatic,
)

data class ExecutionReceipt(
    val requestId: String,
    val accountId: String,
    val kind: ExecutionCommandKind,
    val phase: ExecutionRequestPhase,
    val message: String? = null,
    val skipSummary: String? = null,
    val errorSummary: String? = null,
    val batchMode: String? = null,
    val successCount: Int = 0,
    val skippedCount: Int = 0,
    val failedCount: Int = 0,
    val unknownReviewCount: Int = 0,
    val scanRunId: String? = null,
    val finishedAtEpochMs: Long,
)

data class AccountExecutionSnapshot(
    val accountId: String,
    val submitting: QueuedTaskInfo? = null,
    val active: ActiveRunSummary? = null,
    val queued: List<QueuedTaskInfo> = emptyList(),
    val lastReceipt: ExecutionReceipt? = null,
    val recentReceipts: Map<String, ExecutionReceipt> = emptyMap(),
    val requestAliases: Map<String, String> = emptyMap(),
    val latestScanSnapshot: ScanReconciliationSnapshot? = null,
    val latestProbeReport: StructureProbeReport? = null,
    val needsLoginChoicePrompt: Boolean = false,
    val duplicateSelfUidWarning: String? = null,
    val lastUpdatedAtEpochMs: Long = 0L,
) {
    val isBusy: Boolean get() = isSubmitting || isRunning || isQueued
    val isRunning: Boolean get() = active != null
    val isQueued: Boolean get() = queued.isNotEmpty()
    val isSubmitting: Boolean get() = submitting != null
    val primaryQueued: QueuedTaskInfo? get() = queued.firstOrNull()
    fun receiptFor(requestId: String): ExecutionReceipt? {
        var current = requestId
        val visited = HashSet<String>(4)
        while (visited.add(current)) {
            recentReceipts[current]?.let { return it }
            lastReceipt?.takeIf { it.requestId == current }?.let { return it }
            current = requestAliases[current] ?: break
        }
        return null
    }
}

data class ExecutionSummary(
    val runningAccountCount: Int = 0,
    val queuedTaskCount: Int = 0,
    val activeLoginCount: Int = 0,
    val waitingLoginCount: Int = 0,
    val effectiveCapacity: Int = 2,
    val capacityDegradedReason: QueueReason? = null,
    val hasAnyActiveOrQueued: Boolean = runningAccountCount > 0 || queuedTaskCount > 0 ||
        activeLoginCount > 0 || waitingLoginCount > 0,
)

data class ExecutionSnapshot(
    val byAccount: Map<String, AccountExecutionSnapshot> = emptyMap(),
    val summary: ExecutionSummary = ExecutionSummary(),
    val updatedAtEpochMs: Long = 0L,
) {
    fun account(accountId: String): AccountExecutionSnapshot =
        byAccount[accountId] ?: AccountExecutionSnapshot(accountId)
}

object ExecutionRuntimeBus {
    private const val RECENT_STALE_REQUEST_LIMIT = 1024
    private const val RECENT_RECEIPTS_PER_ACCOUNT_LIMIT = 16
    private const val RECENT_REQUEST_ALIASES_PER_ACCOUNT_LIMIT = 32
    private val lock = Any()
    // Coordinator admission consults only this lock. A snapshot observer can call the
    // coordinator while publishing under the state lock without reversing the lock order.
    private val requestLock = Any()
    private val staleRequestIds = LinkedHashSet<String>()
    private val submittingIds = HashSet<String>()
    private val acknowledgedSubmissions = HashSet<String>()
    private val _snapshot = MutableStateFlow(ExecutionSnapshot())
    val snapshot: StateFlow<ExecutionSnapshot> = _snapshot.asStateFlow()
    private val _state = MutableStateFlow(ExecutionLiveState())
    val state: StateFlow<ExecutionLiveState> = _state.asStateFlow()

    /** Legacy writers continue to own this projection until their callers migrate. */
    fun update(transform: (ExecutionLiveState) -> ExecutionLiveState) {
        synchronized(lock) { _state.value = transform(_state.value) }
    }

    fun observeAccount(accountId: String): Flow<AccountExecutionSnapshot> =
        snapshot.map { it.account(accountId) }.distinctUntilChanged()

    fun currentAccount(accountId: String): AccountExecutionSnapshot = snapshot.value.account(accountId)

    fun markSubmitting(
        accountId: String,
        requestId: String,
        kind: ExecutionCommandKind,
        label: String = kind.defaultLabel,
        nowMs: Long = System.currentTimeMillis(),
        queuedBusinessDate: String? = null,
        targetId: String? = null,
    ): Boolean = synchronized(lock) {
        val account = currentAccount(accountId)
        if (account.isSubmitting || account.lastReceipt?.requestId == requestId ||
            account.active?.requestId == requestId || account.queued.any { it.requestId == requestId }
        ) return false
        synchronized(requestLock) {
            if (requestId in staleRequestIds || !submittingIds.add(requestId)) return false
        }
        val task = QueuedTaskInfo(
            requestId, accountId, kind, label, ExecutionRequestPhase.SUBMITTING,
            enqueuedAtEpochMs = nowMs, queuedBusinessDate = queuedBusinessDate, targetId = targetId,
        )
        replaceAccount(account.copy(submitting = task), nowMs)
        true
    }

    /** Linearizes service acceptance against a UI timeout without clearing the visible placeholder early. */
    internal fun acknowledgeRequest(requestId: String): Boolean = synchronized(requestLock) {
        if (requestId in staleRequestIds) return false
        if (requestId in submittingIds) acknowledgedSubmissions.add(requestId)
        true
    }

    fun rejectSubmitting(accountId: String, requestId: String, message: String, nowMs: Long): Boolean =
        synchronized(lock) {
            val account = currentAccount(accountId)
            val item = account.submitting?.takeIf { it.requestId == requestId } ?: return false
            synchronized(requestLock) {
                if (requestId in acknowledgedSubmissions) return false
                finishSubmissionLocked(requestId, stale = true)
            }
            publishReceipt(ExecutionReceipt(
                requestId, accountId, item.kind, ExecutionRequestPhase.REJECTED, message, finishedAtEpochMs = nowMs,
            ))
            true
        }

    fun clearSubmitting(accountId: String, requestId: String): Boolean = synchronized(lock) {
        val account = currentAccount(accountId)
        if (account.submitting?.requestId != requestId) return false
        synchronized(requestLock) { finishSubmissionLocked(requestId, stale = false) }
        replaceAccount(account.copy(submitting = null), System.currentTimeMillis())
        true
    }

    /** Records that a deduplicated request shares the lifecycle and terminal receipt of [existingRequestId]. */
    fun recordRequestAlias(
        accountId: String,
        duplicateRequestId: String,
        existingRequestId: String,
        nowMs: Long = System.currentTimeMillis(),
    ) = synchronized(lock) {
        if (duplicateRequestId == existingRequestId) return@synchronized
        val account = currentAccount(accountId)
        val submitting = account.submitting?.takeUnless { it.requestId == duplicateRequestId }
        if (submitting == null && account.submitting != null) {
            synchronized(requestLock) { finishSubmissionLocked(duplicateRequestId, stale = false) }
        }
        val nextAliases = LinkedHashMap<String, String>(account.requestAliases)
        nextAliases.remove(duplicateRequestId)
        nextAliases[duplicateRequestId] = existingRequestId
        while (nextAliases.size > RECENT_REQUEST_ALIASES_PER_ACCOUNT_LIMIT) {
            nextAliases.remove(nextAliases.keys.first())
        }
        replaceAccount(
            account.copy(
                submitting = submitting,
                requestAliases = Collections.unmodifiableMap(nextAliases),
            ),
            nowMs,
        )
    }

    fun isRequestStaleOrRejected(requestId: String): Boolean = synchronized(requestLock) { requestId in staleRequestIds }

    fun applyCoordinatorState(
        activeByAccount: Map<String, ActiveRunSummary>,
        queuedByAccount: Map<String, List<QueuedTaskInfo>>,
        summary: ExecutionSummary,
        nowMs: Long,
        duplicateSelfUidWarnings: Map<String, String> = emptyMap(),
    ) = synchronized(lock) {
        val previous = _snapshot.value
        val accounts = previous.byAccount.keys + activeByAccount.keys + queuedByAccount.keys
        val merged = accounts.associateWith { id ->
            val before = previous.account(id)
            val incoming = activeByAccount[id]
            val active = before.active?.takeIf { it.requestId == incoming?.requestId } ?: incoming
            val queued = Collections.unmodifiableList(queuedByAccount[id].orEmpty().filterNot {
                isRequestStaleOrRejected(it.requestId)
            })
            val acknowledged = before.submitting?.takeIf { item ->
                active?.requestId == item.requestId || queued.any { it.requestId == item.requestId }
            }
            if (acknowledged != null) synchronized(requestLock) {
                finishSubmissionLocked(acknowledged.requestId, stale = false)
            }
            val warning = duplicateSelfUidWarnings[id] ?: queued.firstOrNull {
                it.queueReason == QueueReason.DUPLICATE_SELF_UID
            }?.queueReason?.userMessage
            val after = before.copy(
                submitting = if (acknowledged != null) null else before.submitting,
                active = active,
                queued = queued,
                duplicateSelfUidWarning = warning,
            )
            if (before == after) before else after.copy(lastUpdatedAtEpochMs = maxOf(before.lastUpdatedAtEpochMs, nowMs))
        }
        publish(merged, summary.copy(queuedTaskCount = merged.values.sumOf { it.queued.size }), nowMs)
    }

    fun applyCoordinatorState(coordinatorSnapshot: ExecutionSnapshot) {
        val accounts = coordinatorSnapshot.byAccount
        applyCoordinatorState(
            activeByAccount = accounts.mapNotNull { (id, value) -> value.active?.let { id to it } }.toMap(),
            queuedByAccount = accounts.mapValues { it.value.queued },
            summary = coordinatorSnapshot.summary,
            nowMs = coordinatorSnapshot.updatedAtEpochMs,
            duplicateSelfUidWarnings = accounts.mapNotNull { (id, value) ->
                value.duplicateSelfUidWarning?.let { id to it }
            }.toMap(),
        )
    }

    fun updateActiveProgress(
        accountId: String,
        requestId: String,
        stage: ExecutionRunStage? = null,
        currentTask: String? = null,
        progressCurrent: Int? = null,
        progressTotal: Int? = null,
        scanDiscoveredCount: Int? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = synchronized(lock) {
        val account = currentAccount(accountId)
        val active = account.active?.takeIf { it.requestId == requestId } ?: return false
        replaceAccount(account.copy(active = active.copy(
            stage = stage ?: active.stage,
            currentTask = currentTask ?: active.currentTask,
            progressCurrent = progressCurrent ?: active.progressCurrent,
            progressTotal = progressTotal ?: active.progressTotal,
            scanDiscoveredCount = scanDiscoveredCount ?: active.scanDiscoveredCount,
        )), nowMs)
        true
    }

    fun recordReceipt(receipt: ExecutionReceipt) = synchronized(lock) {
        val stale = when (receipt.phase) {
            ExecutionRequestPhase.REJECTED, ExecutionRequestPhase.CANCELLED, ExecutionRequestPhase.EXPIRED -> true
            ExecutionRequestPhase.COMPLETED, ExecutionRequestPhase.FAILED -> false
            else -> error("Receipt requires a terminal phase")
        }
        synchronized(requestLock) { finishSubmissionLocked(receipt.requestId, stale) }
        publishReceipt(receipt)
    }

    private fun finishSubmissionLocked(requestId: String, stale: Boolean) {
        submittingIds.remove(requestId)
        acknowledgedSubmissions.remove(requestId)
        if (stale) {
            staleRequestIds.add(requestId)
            if (staleRequestIds.size > RECENT_STALE_REQUEST_LIMIT) staleRequestIds.remove(staleRequestIds.first())
        }
    }

    private fun publishReceipt(receipt: ExecutionReceipt) {
        val account = currentAccount(receipt.accountId)
        val submitting = account.submitting?.takeUnless { it.requestId == receipt.requestId }
        val latest = account.lastReceipt?.takeIf { it.finishedAtEpochMs > receipt.finishedAtEpochMs } ?: receipt
        val nextRecent = LinkedHashMap<String, ExecutionReceipt>(account.recentReceipts)
        nextRecent.remove(receipt.requestId)
        nextRecent[receipt.requestId] = receipt
        while (nextRecent.size > RECENT_RECEIPTS_PER_ACCOUNT_LIMIT) {
            nextRecent.remove(nextRecent.keys.first())
        }
        replaceAccount(
            account.copy(
                submitting = submitting,
                lastReceipt = latest,
                recentReceipts = Collections.unmodifiableMap(nextRecent),
            ),
            receipt.finishedAtEpochMs,
        )
    }

    fun recordAccountScanSnapshot(accountId: String, snapshot: ScanReconciliationSnapshot, nowMs: Long) = synchronized(lock) {
        val copy = snapshot.copy(candidates = Collections.unmodifiableList(snapshot.candidates.toList()))
        replaceAccount(currentAccount(accountId).copy(latestScanSnapshot = copy), nowMs)
    }

    fun clearScanSnapshot() = clearScanSnapshot(null)

    fun clearScanSnapshot(accountId: String?) = clearAccountField(accountId, { state ->
        if (accountId == null || (state.latestScanSnapshotAccountId ?: DEFAULT_ACCOUNT_ID) == accountId) {
            state.copy(latestScanSnapshot = null)
        } else state
    }) { it.copy(latestScanSnapshot = null) }

    fun recordAccountProbeReport(accountId: String, report: StructureProbeReport, nowMs: Long) = synchronized(lock) {
        val copy = report.copy(items = Collections.unmodifiableList(report.items.toList()))
        replaceAccount(currentAccount(accountId).copy(latestProbeReport = copy), nowMs)
    }

    fun clearProbeReport() = clearProbeReport(null)

    fun clearProbeReport(accountId: String?) = clearAccountField(accountId, { state ->
        if (accountId == null || (state.activeAccountId ?: DEFAULT_ACCOUNT_ID) == accountId) {
            state.copy(latestProbeReport = null)
        } else state
    }) { it.copy(latestProbeReport = null) }

    fun setLoginChoicePrompt(accountId: String, needed: Boolean, nowMs: Long) = synchronized(lock) {
        replaceAccount(currentAccount(accountId).copy(needsLoginChoicePrompt = needed), nowMs)
    }

    fun clearLoginChoicePrompt() = clearLoginChoicePrompt(null)

    fun clearLoginChoicePrompt(accountId: String?) = clearAccountField(accountId, { state ->
        if (accountId == null || (state.activeAccountId ?: DEFAULT_ACCOUNT_ID) == accountId) {
            state.copy(needsLoginChoicePrompt = false)
        } else state
    }) { it.copy(needsLoginChoicePrompt = false) }

    fun setDuplicateSelfUidWarning(accountId: String, warning: String?, nowMs: Long) = synchronized(lock) {
        replaceAccount(currentAccount(accountId).copy(duplicateSelfUidWarning = warning), nowMs)
    }

    fun resetForTest() = synchronized(lock) {
        synchronized(requestLock) {
            staleRequestIds.clear()
            submittingIds.clear()
            acknowledgedSubmissions.clear()
        }
        _snapshot.value = ExecutionSnapshot()
        _state.value = ExecutionLiveState()
    }

    private fun clearAccountField(
        accountId: String?,
        clearLegacy: (ExecutionLiveState) -> ExecutionLiveState,
        clear: (AccountExecutionSnapshot) -> AccountExecutionSnapshot,
    ) = synchronized(lock) {
        val previous = _snapshot.value
        val nowMs = System.currentTimeMillis()
        val accounts = previous.byAccount.mapValues { (id, current) ->
            if (accountId != null && accountId != id) return@mapValues current
            val cleared = clear(current)
            if (cleared == current) current else cleared.copy(lastUpdatedAtEpochMs = nowMs)
        }
        if (accounts != previous.byAccount) {
            publish(accounts, previous.summary, nowMs)
        } else {
            _state.value = clearLegacy(_state.value)
        }
    }

    private fun replaceAccount(account: AccountExecutionSnapshot, nowMs: Long) {
        val previous = _snapshot.value
        val before = previous.account(account.accountId)
        if (before == account) return
        val updated = account.copy(lastUpdatedAtEpochMs = maxOf(before.lastUpdatedAtEpochMs, nowMs))
        publish(previous.byAccount + (account.accountId to updated), previous.summary, nowMs)
    }

    private fun publish(accounts: Map<String, AccountExecutionSnapshot>, summary: ExecutionSummary, nowMs: Long) {
        val next = ExecutionSnapshot(
            byAccount = Collections.unmodifiableMap(accounts),
            summary = summary.copy(
                hasAnyActiveOrQueued = summary.runningAccountCount > 0 || summary.queuedTaskCount > 0 ||
                    summary.activeLoginCount > 0 || summary.waitingLoginCount > 0 || accounts.values.any { it.isBusy },
            ),
            updatedAtEpochMs = maxOf(_snapshot.value.updatedAtEpochMs, nowMs),
        )
        if (_snapshot.value == next) return
        _snapshot.value = next
        if (_snapshot.value === next) _state.value = next.toLegacyState()
    }

    private fun ExecutionSnapshot.toLegacyState(): ExecutionLiveState {
        // Legacy consumers can represent only one account. Keep all projected fields on the same account.
        val focus = byAccount.values.filter { it.isRunning }
            .minWithOrNull(compareBy({ it.active?.startedAtEpochMs }, { it.accountId }))
            ?: byAccount.values.filter {
                it.lastReceipt != null || it.latestScanSnapshot != null || it.latestProbeReport != null || it.needsLoginChoicePrompt
            }.maxByOrNull { it.lastUpdatedAtEpochMs }
        val active = focus?.active
        val receipt = focus?.lastReceipt
        return ExecutionLiveState(
            running = active != null,
            activeAccountId = focus?.accountId,
            currentTask = active?.currentTask ?: active?.stage?.userMessage,
            progressCurrent = active?.progressCurrent ?: 0,
            progressTotal = active?.progressTotal ?: 0,
            scanDiscoveredCount = active?.scanDiscoveredCount ?: 0,
            latestScanSnapshotAccountId = focus?.latestScanSnapshot?.let { focus.accountId },
            latestScanSnapshot = focus?.latestScanSnapshot,
            latestProbeReport = focus?.latestProbeReport,
            lastMessage = receipt?.message,
            needsLoginChoicePrompt = focus?.needsLoginChoicePrompt ?: false,
            lastUpdatedAtEpochMs = focus?.lastUpdatedAtEpochMs ?: updatedAtEpochMs,
            lastSkipSummary = receipt?.skipSummary,
            lastErrorSummary = receipt?.errorSummary,
            lastBatchMode = receipt?.batchMode,
        )
    }
}

internal object ExecJson {

    private const val MAX_DEPTH = 64

    fun parseOrNull(raw: String?): Any? {
        if (raw.isNullOrBlank()) return null
        return try {
            val parser = Parser(raw)
            val result = parser.parseValue(0)
            parser.skipWhitespace()
            if (!parser.isAtEnd()) null else result
        } catch (_: Throwable) {
            null
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun parseObjectOrNull(raw: String?): Map<String, Any?>? =
        parseOrNull(raw) as? Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    fun parseObject(raw: String): Map<String, Any?> {
        val parsed = Parser(raw).let { p ->
            val v = p.parseValue(0)
            p.skipWhitespace()
            if (!p.isAtEnd()) throw IllegalArgumentException("Trailing JSON content")
            v
        }
        return parsed as? Map<String, Any?>
            ?: throw IllegalArgumentException("Expected JSON object")
    }

    fun unwrapEvaluateResult(raw: String?): Any? {
        val parsed = parseOrNull(raw) ?: return null
        if (parsed is String) {
            val trimmed = parsed.trim()
            if ((trimmed.startsWith("{") && trimmed.endsWith("}")) ||
                (trimmed.startsWith("[") && trimmed.endsWith("]"))
            ) {
                return parseOrNull(trimmed) ?: parsed
            }
        }
        return parsed
    }

    fun encode(value: Any?): String {
        val sb = StringBuilder()
        appendValue(sb, value)
        return sb.toString()
    }

    private fun appendValue(sb: StringBuilder, value: Any?) {
        when (value) {
            null -> sb.append("null")
            is Boolean -> sb.append(if (value) "true" else "false")
            is Number -> sb.append(value.toString())
            is String -> appendString(sb, value)
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) sb.append(',')
                    first = false
                    appendString(sb, k.toString())
                    sb.append(':')
                    appendValue(sb, v)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (item in value) {
                    if (!first) sb.append(',')
                    first = false
                    appendValue(sb, item)
                }
                sb.append(']')
            }
            else -> appendString(sb, value.toString())
        }
    }

    fun appendString(sb: StringBuilder, text: String) {
        sb.append('"')
        for (ch in text) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append(String.format(Locale.ROOT, "\\u%04x", ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
    }

    private class Parser(private val src: String) {
        private var pos = 0

        fun isAtEnd(): Boolean = pos >= src.length

        fun skipWhitespace() {
            while (pos < src.length && src[pos] in charArrayOf(' ', '\t', '\r', '\n')) {
                pos++
            }
        }

        fun parseValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw IllegalArgumentException("JSON depth exceeded")
            skipWhitespace()
            if (isAtEnd()) throw IllegalArgumentException("Unexpected end of JSON")
            return when (src[pos]) {
                '{' -> parseObject(depth + 1)
                '[' -> parseArray(depth + 1)
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected JSON char at $pos")
            }
        }

        private fun parseObject(depth: Int): Map<String, Any?> {
            pos++
            skipWhitespace()
            val map = LinkedHashMap<String, Any?>()
            if (!isAtEnd() && src[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                if (isAtEnd() || src[pos] != '"') throw IllegalArgumentException("Expected object key")
                val key = parseString()
                skipWhitespace()
                if (isAtEnd() || src[pos] != ':') throw IllegalArgumentException("Expected colon")
                pos++
                map[key] = parseValue(depth)
                skipWhitespace()
                if (isAtEnd()) throw IllegalArgumentException("Unclosed JSON object")
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}'")
                }
            }
        }

        private fun parseArray(depth: Int): List<Any?> {
            pos++
            skipWhitespace()
            val list = ArrayList<Any?>()
            if (!isAtEnd() && src[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue(depth))
                skipWhitespace()
                if (isAtEnd()) throw IllegalArgumentException("Unclosed JSON array")
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']'")
                }
            }
        }

        private fun parseString(): String {
            pos++
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                when {
                    ch == '"' -> return sb.toString()
                    ch == '\\' -> {
                        if (pos >= src.length) throw IllegalArgumentException("Truncated escape")
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) throw IllegalArgumentException("Truncated unicode")
                                val code = src.substring(pos, pos + 4).toIntOrNull(16)
                                    ?: throw IllegalArgumentException("Invalid unicode")
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException("Invalid escape: $esc")
                        }
                    }
                    ch.code < 0x20 -> throw IllegalArgumentException("Unescaped control char")
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unclosed string")
        }

        private fun parseLiteral(token: String, value: Any?): Any? {
            if (!src.startsWith(token, pos)) throw IllegalArgumentException("Invalid literal")
            pos += token.length
            return value
        }

        private fun parseNumber(): Number {
            val start = pos
            if (src[pos] == '-') pos++
            if (isAtEnd()) throw IllegalArgumentException("Invalid number")
            if (src[pos] == '0') {
                pos++
            } else if (src[pos] in '1'..'9') {
                while (!isAtEnd() && src[pos] in '0'..'9') pos++
            } else {
                throw IllegalArgumentException("Invalid number")
            }
            var floating = false
            if (!isAtEnd() && src[pos] == '.') {
                floating = true
                pos++
                if (isAtEnd() || src[pos] !in '0'..'9') throw IllegalArgumentException("Invalid fraction")
                while (!isAtEnd() && src[pos] in '0'..'9') pos++
            }
            if (!isAtEnd() && (src[pos] == 'e' || src[pos] == 'E')) {
                floating = true
                pos++
                if (!isAtEnd() && (src[pos] == '+' || src[pos] == '-')) pos++
                if (isAtEnd() || src[pos] !in '0'..'9') throw IllegalArgumentException("Invalid exponent")
                while (!isAtEnd() && src[pos] in '0'..'9') pos++
            }
            val token = src.substring(start, pos)
            return if (floating) {
                token.toDoubleOrNull() ?: throw IllegalArgumentException("Float overflow")
            } else {
                token.toLongOrNull() ?: token.toDoubleOrNull()
                    ?: throw IllegalArgumentException("Number overflow")
            }
        }
    }
}

internal fun Map<String, Any?>.stringOrNull(key: String): String? =
    (this[key] as? String)?.takeIf { it.isNotEmpty() }

internal fun Map<String, Any?>.rawStringOrNull(key: String): String? =
    this[key] as? String

internal fun Map<String, Any?>.intOrNull(key: String): Int? =
    (this[key] as? Number)?.toInt()

internal fun Map<String, Any?>.longOrNull(key: String): Long? =
    (this[key] as? Number)?.toLong()

internal fun Map<String, Any?>.boolOrNull(key: String): Boolean? =
    this[key] as? Boolean

internal fun Map<String, Any?>.boolOrDefault(key: String, default: Boolean = false): Boolean =
    (this[key] as? Boolean) ?: default

internal fun Map<String, Any?>.stringListOrEmpty(key: String): List<String> =
    (this[key] as? List<*>)?.mapNotNull { it as? String } ?: emptyList()
