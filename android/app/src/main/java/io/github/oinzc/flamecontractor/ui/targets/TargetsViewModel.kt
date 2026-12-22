package io.github.oinzc.flamecontractor.ui.targets

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import io.github.oinzc.flamecontractor.app.FlameApplication
import io.github.oinzc.flamecontractor.core.identity.MatchStatus
import io.github.oinzc.flamecontractor.core.storage.AndroidTemplateImageStore
import io.github.oinzc.flamecontractor.core.storage.OfficialSparkLitRecord
import io.github.oinzc.flamecontractor.core.storage.OfficialSparkLitStore
import io.github.oinzc.flamecontractor.core.storage.TemplateImageStorage
import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.data.db.ContractTargetEntity
import io.github.oinzc.flamecontractor.data.db.DEFAULT_ACCOUNT_ID
import io.github.oinzc.flamecontractor.data.db.DEFAULT_STICKER_SPARK_TEMPLATE_ID
import io.github.oinzc.flamecontractor.data.db.FlameDatabase
import io.github.oinzc.flamecontractor.data.db.JobStatus
import io.github.oinzc.flamecontractor.data.db.MessageTemplateEntity
import io.github.oinzc.flamecontractor.data.db.ScanRunEntity
import io.github.oinzc.flamecontractor.data.db.SendJobEntity
import io.github.oinzc.flamecontractor.data.db.TemplateType
import io.github.oinzc.flamecontractor.domain.ManualSendDecision
import io.github.oinzc.flamecontractor.domain.SendGuard
import io.github.oinzc.flamecontractor.execution.AccountExecutionSnapshot
import io.github.oinzc.flamecontractor.execution.ExecutionCommandKind
import io.github.oinzc.flamecontractor.execution.ExecutionForegroundService
import io.github.oinzc.flamecontractor.execution.ExecutionLiveState
import io.github.oinzc.flamecontractor.execution.ExecutionRequestPhase
import io.github.oinzc.flamecontractor.execution.ExecutionRuntimeBus
import io.github.oinzc.flamecontractor.execution.ExecutionSnapshot
import io.github.oinzc.flamecontractor.execution.ScanReconciliationBuilder
import io.github.oinzc.flamecontractor.execution.ScanReconciliationCodec
import io.github.oinzc.flamecontractor.execution.ScanReconciliationSnapshot
import io.github.oinzc.flamecontractor.execution.ScannedChatCandidate
import io.github.oinzc.flamecontractor.scheduler.DailySchedulePlanner
import io.github.oinzc.flamecontractor.scheduler.ScheduleCoordinator
import io.github.oinzc.flamecontractor.ui.components.officialSparkKindShortLabel
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 好友与扫描对账仓库接口（纯 Kotlin，支持 JVM 单元测试零 Robolectric 注入假实现）。
 */
interface TargetsRepository {
    fun observeAccount(accountId: String = DEFAULT_ACCOUNT_ID): Flow<AccountEntity?>
    fun observeActiveTargets(accountId: String = DEFAULT_ACCOUNT_ID): Flow<List<ContractTargetEntity>>
    fun observeTemplates(accountId: String = DEFAULT_ACCOUNT_ID): Flow<List<MessageTemplateEntity>>
    fun observeJobsForDate(accountId: String, businessDate: String): Flow<List<SendJobEntity>>
    fun observeLatestScanRun(accountId: String = DEFAULT_ACCOUNT_ID): Flow<ScanRunEntity?>

    suspend fun getAccount(accountId: String = DEFAULT_ACCOUNT_ID): AccountEntity?
    suspend fun listActiveTargets(accountId: String = DEFAULT_ACCOUNT_ID): List<ContractTargetEntity>
    suspend fun listJobsForTargetDate(
        accountId: String,
        targetId: String,
        businessDate: String,
    ): List<SendJobEntity>

    suspend fun findByNicknameIncludingDeleted(
        accountId: String,
        nickname: String,
    ): ContractTargetEntity?

    suspend fun findByPlatformUserIdIncludingDeleted(
        accountId: String,
        platformUserId: String,
    ): ContractTargetEntity?

    suspend fun findByPlatformConversationIdIncludingDeleted(
        accountId: String,
        platformConversationId: String,
    ): ContractTargetEntity?

    suspend fun insertTarget(target: ContractTargetEntity)
    suspend fun updateTarget(target: ContractTargetEntity)
    suspend fun setTargetEnabled(target: ContractTargetEntity, enabled: Boolean, nowMs: Long): Boolean
    suspend fun bindTemplateToTargets(
        targetIds: List<String>,
        templateId: String,
        updatedAtEpochMs: Long,
    ) {}
    suspend fun softDeleteTarget(id: String, deletedAt: Long)

    suspend fun reviveTarget(
        id: String,
        nicknameSnapshot: String,
        platformUserId: String?,
        platformHandle: String?,
        platformConversationId: String?,
        conversationType: String?,
        enabled: Boolean,
        updatedAt: Long,
    )

    suspend fun updateOfficialSparkSnapshot(
        id: String,
        sparkDays: Int?,
        sparkKind: String?,
        sparkLabel: String?,
        scannedAt: Long,
    )

    suspend fun getLatestScanRun(accountId: String = DEFAULT_ACCOUNT_ID): ScanRunEntity?
}

interface TargetExecutionGateway {
    val liveState: StateFlow<ExecutionLiveState>
    val snapshot: StateFlow<ExecutionSnapshot> get() = ExecutionRuntimeBus.snapshot
    fun enqueueManualScan(accountId: String = DEFAULT_ACCOUNT_ID): Boolean
    fun enqueueSingleSend(
        targetId: String,
        overrideText: String? = null,
        accountId: String = DEFAULT_ACCOUNT_ID,
    ): Boolean

    fun enqueueSingleIdentityRepair(
        targetId: String,
        accountId: String = DEFAULT_ACCOUNT_ID,
    ): Boolean

    fun submitManualScan(accountId: String, requestId: String, queuedBusinessDate: String?): String? =
        if (enqueueManualScan(accountId)) requestId else null

    fun submitSingleSend(
        targetId: String,
        overrideText: String?,
        accountId: String,
        requestId: String,
        queuedBusinessDate: String?,
        forceResend: Boolean,
    ): String? = if (enqueueSingleSend(targetId, overrideText, accountId)) requestId else null

    fun submitSingleIdentityRepair(
        targetId: String,
        accountId: String,
        requestId: String,
        queuedBusinessDate: String?,
    ): String? = if (enqueueSingleIdentityRepair(targetId, accountId)) requestId else null

    fun cancelQueuedRequest(accountId: String, requestId: String): Boolean = false
}

interface TargetScheduleGateway {
    suspend fun rescheduleAll(now: Instant = Instant.now()): Instant?
}

internal fun ContractTargetEntity.canChangeEnabledFrom(displayed: ContractTargetEntity): Boolean =
    id == displayed.id && accountId == displayed.accountId && deletedAt == null &&
        displayed.deletedAt == null && enabled == displayed.enabled

class RoomTargetsRepository(
    private val database: FlameDatabase,
) : TargetsRepository {

    private val accountDao = database.accountDao()
    private val targetDao = database.targetDao()
    private val templateDao = database.templateDao()
    private val sendJobDao = database.sendJobDao()
    private val scanRunDao = database.scanRunDao()

    override fun observeAccount(accountId: String): Flow<AccountEntity?> =
        accountDao.observeAccount(accountId)

    override fun observeActiveTargets(accountId: String): Flow<List<ContractTargetEntity>> =
        targetDao.observeActiveTargets(accountId)

    override fun observeTemplates(accountId: String): Flow<List<MessageTemplateEntity>> =
        templateDao.observeTemplates(accountId)

    override fun observeJobsForDate(accountId: String, businessDate: String): Flow<List<SendJobEntity>> =
        sendJobDao.observeJobsForDate(accountId, businessDate)

    override fun observeLatestScanRun(accountId: String): Flow<ScanRunEntity?> =
        scanRunDao.observeLatestScanRun(accountId)

    override suspend fun getAccount(accountId: String): AccountEntity? =
        accountDao.getAccount(accountId)

    override suspend fun listActiveTargets(accountId: String): List<ContractTargetEntity> =
        targetDao.listActiveTargets(accountId)

    override suspend fun listJobsForTargetDate(
        accountId: String,
        targetId: String,
        businessDate: String,
    ): List<SendJobEntity> =
        sendJobDao.listJobsForTargetDate(accountId, targetId, businessDate)

    override suspend fun findByNicknameIncludingDeleted(
        accountId: String,
        nickname: String,
    ): ContractTargetEntity? =
        targetDao.findByNicknameIncludingDeleted(accountId, nickname)

    override suspend fun findByPlatformUserIdIncludingDeleted(
        accountId: String,
        platformUserId: String,
    ): ContractTargetEntity? =
        targetDao.findByPlatformUserIdIncludingDeleted(accountId, platformUserId)

    override suspend fun findByPlatformConversationIdIncludingDeleted(
        accountId: String,
        platformConversationId: String,
    ): ContractTargetEntity? =
        targetDao.findByPlatformConversationIdIncludingDeleted(accountId, platformConversationId)

    override suspend fun insertTarget(target: ContractTargetEntity) {
        targetDao.insert(target)
    }

    override suspend fun updateTarget(target: ContractTargetEntity) {
        targetDao.update(target)
    }

    override suspend fun setTargetEnabled(
        target: ContractTargetEntity,
        enabled: Boolean,
        nowMs: Long,
    ): Boolean = database.withTransaction {
        // 扫描和发送可能已刷新身份、模板或连续天数，只改当前记录的开关。
        val current = targetDao.getById(target.id) ?: return@withTransaction false
        if (!current.canChangeEnabledFrom(target)) return@withTransaction false
        targetDao.update(current.copy(enabled = enabled, updatedAt = nowMs))
        true
    }

    override suspend fun bindTemplateToTargets(
        targetIds: List<String>,
        templateId: String,
        updatedAtEpochMs: Long,
    ) {
        database.withTransaction {
            targetIds.forEach { targetId ->
                val current = targetDao.getById(targetId) ?: return@forEach
                if (current.deletedAt == null) {
                    targetDao.update(
                        current.copy(
                            templateId = templateId,
                            updatedAt = updatedAtEpochMs,
                        ),
                    )
                }
            }
        }
    }

    override suspend fun softDeleteTarget(id: String, deletedAt: Long) {
        targetDao.softDelete(id, deletedAt)
    }

    override suspend fun reviveTarget(
        id: String,
        nicknameSnapshot: String,
        platformUserId: String?,
        platformHandle: String?,
        platformConversationId: String?,
        conversationType: String?,
        enabled: Boolean,
        updatedAt: Long,
    ) {
        targetDao.reviveTarget(
            id = id,
            nicknameSnapshot = nicknameSnapshot,
            platformUserId = platformUserId,
            platformHandle = platformHandle,
            platformConversationId = platformConversationId,
            conversationType = conversationType,
            enabled = enabled,
            updatedAt = updatedAt,
        )
    }

    override suspend fun updateOfficialSparkSnapshot(
        id: String,
        sparkDays: Int?,
        sparkKind: String?,
        sparkLabel: String?,
        scannedAt: Long,
    ) {
        targetDao.updateOfficialSparkSnapshot(
            id = id,
            sparkDays = sparkDays,
            sparkKind = sparkKind,
            sparkLabel = sparkLabel,
            scannedAt = scannedAt,
        )
    }

    override suspend fun getLatestScanRun(accountId: String): ScanRunEntity? =
        scanRunDao.getLatestScanRun(accountId)
}

class AndroidTargetExecutionGateway(
    context: Context,
) : TargetExecutionGateway {

    private val appContext = context.applicationContext ?: context
    override val liveState: StateFlow<ExecutionLiveState> = ExecutionRuntimeBus.state

    override fun enqueueManualScan(accountId: String): Boolean =
        ExecutionForegroundService.enqueueManualScan(appContext, accountId)

    override fun enqueueSingleSend(
        targetId: String,
        overrideText: String?,
        accountId: String,
    ): Boolean =
        ExecutionForegroundService.enqueueSingleSend(
            context = appContext,
            targetId = targetId,
            overrideText = overrideText,
            accountId = accountId,
        )

    override fun enqueueSingleIdentityRepair(
        targetId: String,
        accountId: String,
    ): Boolean =
        ExecutionForegroundService.enqueueSingleIdentityRepair(
            context = appContext,
            targetId = targetId,
            accountId = accountId,
        )

    override fun submitManualScan(accountId: String, requestId: String, queuedBusinessDate: String?): String? =
        ExecutionForegroundService.submitManualScan(appContext, accountId, requestId, queuedBusinessDate)

    override fun submitSingleSend(
        targetId: String,
        overrideText: String?,
        accountId: String,
        requestId: String,
        queuedBusinessDate: String?,
        forceResend: Boolean,
    ): String? = ExecutionForegroundService.submitSingleSend(
        appContext, targetId, overrideText, accountId, requestId, queuedBusinessDate, forceResend,
    )

    override fun submitSingleIdentityRepair(
        targetId: String,
        accountId: String,
        requestId: String,
        queuedBusinessDate: String?,
    ): String? = ExecutionForegroundService.submitSingleIdentityRepair(
        appContext, targetId, accountId, requestId, queuedBusinessDate,
    )

    override fun cancelQueuedRequest(accountId: String, requestId: String): Boolean =
        ExecutionForegroundService.cancelQueuedRequest(appContext, accountId, requestId)
}

class AndroidTargetScheduleGateway(
    private val scheduleCoordinator: ScheduleCoordinator,
) : TargetScheduleGateway {
    override suspend fun rescheduleAll(now: Instant): Instant? =
        scheduleCoordinator.rescheduleAll(now)
}

enum class TargetFilter(val label: String) {
    ALL("全部"),
    HAS_SPARK("有火花"),
    UNBOUND("未绑身份"),
    DISABLED("已禁用"),
}

data class TargetItemUi(
    val target: ContractTargetEntity,
    val templateName: String?,
    val templateType: TemplateType? = null,
    val isTemplateEnabled: Boolean = true,
    val isTemplateMissingImage: Boolean = false,
    val hasBoundIdentity: Boolean,
    val isAmbiguousInLatestScan: Boolean,
    val hasOfficialSpark: Boolean,
    val officialSparkLitToday: Boolean? = null,
    val todayStatusLabel: String?,
    val hasBlockingTodayJob: Boolean,
    val hasSucceededTodayJob: Boolean,
    val savingEnabled: Boolean = false,
)

data class TargetEditorState(
    val isNew: Boolean,
    val editingTargetId: String?,
    val nickname: String,
    val conversationType: String,
    val typeLockedReason: String? = null,
    val templateId: String?,
    val sendTimeHhmm: String,
    val enabled: Boolean,
    val errorMessage: String? = null,
)

sealed interface SingleSendDialogState {
    data object None : SingleSendDialogState

    data class Blocked(
        val targetId: String,
        val targetName: String,
        val message: String,
    ) : SingleSendDialogState

    data class ConfirmAlreadySucceeded(
        val target: ContractTargetEntity,
        val templateName: String?,
        val templateType: TemplateType? = null,
        val isTemplateMissingImage: Boolean = false,
        val overrideText: String = "",
        val message: String = "今日已发送成功，确认要额外补发一条测试消息吗？",
    ) : SingleSendDialogState

    data class ConfirmSend(
        val target: ContractTargetEntity,
        val templateName: String?,
        val templateType: TemplateType? = null,
        val isTemplateMissingImage: Boolean = false,
        val overrideText: String = "",
    ) : SingleSendDialogState
}

data class ScanCandidateUi(
    val candidate: ScannedChatCandidate,
    val key: String,
    val effectivelyAlreadyImported: Boolean,
    val isAmbiguous: Boolean,
    val hasOfficialSpark: Boolean,
    val selectable: Boolean,
    val selected: Boolean,
    val statusNote: String,
)

data class ScanReconcileState(
    val snapshotKey: String? = null,
    val scanRunId: String? = null,
    val scannedAtEpochMs: Long? = null,
    val discoveredCount: Int = 0,
    val sparkCount: Int = 0,
    val searchQuery: String = "",
    val defaultTemplateId: String? = null,
    val allCandidates: List<ScanCandidateUi> = emptyList(),
    val filteredCandidates: List<ScanCandidateUi> = emptyList(),
    val selectedCount: Int = 0,
    val importableSparkCount: Int = 0,
    val alreadyImportedWithSparkCount: Int = 0,
    val importing: Boolean = false,
    val errorMessage: String? = null,
)

data class TargetsUiState(
    val accountStatus: AccountStatus = AccountStatus.PENDING_LOGIN,
    val searchQuery: String = "",
    val filter: TargetFilter = TargetFilter.ALL,
    val allTargetsCount: Int = 0,
    val unboundEnabledCount: Int = 0,
    val filterCounts: Map<TargetFilter, Int> = emptyMap(),
    val items: List<TargetItemUi> = emptyList(),
    val templates: List<MessageTemplateEntity> = emptyList(),
    val missingImageTemplateIds: Set<String> = emptySet(),
    val scanRunning: Boolean = false,
    val scanDiscoveredCount: Int = 0,
    val scanTaskLabel: String? = null,
    val hasAvailableSnapshot: Boolean = false,
    val isReconcileSheetOpen: Boolean = false,
    val reconcileState: ScanReconcileState = ScanReconcileState(),
    val editorState: TargetEditorState? = null,
    val deleteConfirmTarget: ContractTargetEntity? = null,
    val singleSendDialog: SingleSendDialogState = SingleSendDialogState.None,
    val feedbackMessage: String? = null,
    val isBusy: Boolean = false,
)

private data class SnapshotSelectionState(
    val initializedKey: String? = null,
    val selectedKeys: Set<String> = emptySet(),
    val importedKeys: Set<String> = emptySet(),
)

private data class LocalUiControls(
    val searchQuery: String = "",
    val filter: TargetFilter = TargetFilter.ALL,
    val reconcileSearchQuery: String = "",
    val reconcileDefaultTemplateId: String? = null,
    val reconcileDefaultTemplateExplicitlySet: Boolean = false,
    val isReconcileSheetOpen: Boolean = false,
    val importing: Boolean = false,
    val togglingIds: Set<String> = emptySet(),
    val reconcileErrorMessage: String? = null,
    val editorState: TargetEditorState? = null,
    val deleteConfirmTarget: ContractTargetEntity? = null,
    val singleSendDialog: SingleSendDialogState = SingleSendDialogState.None,
    val feedbackMessage: String? = null,
    val isBusy: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
class TargetsViewModel(
    private val repository: TargetsRepository,
    private val executionGateway: TargetExecutionGateway,
    private val scheduleGateway: TargetScheduleGateway,
    private val accountId: String = DEFAULT_ACCOUNT_ID,
    private val imageStore: TemplateImageStorage? = null,
    private val officialSparkLitStore: OfficialSparkLitStore? = OfficialSparkLitStore.globalOrNull(),
    private val nowInstant: () -> Instant = { Instant.now() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val externalScope: CoroutineScope? = null,
    private val calculationDispatcher: CoroutineDispatcher = if (externalScope == null) Dispatchers.Default else ioDispatcher,
    private val currentAccountId: () -> String = { accountId },
) : ViewModel() {

    private val scope: CoroutineScope
        get() = externalScope ?: viewModelScope

    private val selectionTracker = MutableStateFlow(SnapshotSelectionState())
    private val localControls = MutableStateFlow(LocalUiControls())
    private val refreshTick = MutableStateFlow(0L)
    private val dateTick = MutableStateFlow(0L)

    private val _uiState = MutableStateFlow(TargetsUiState())
    val uiState: StateFlow<TargetsUiState> = _uiState.asStateFlow()

    private val executionSnapshots = executionGateway.snapshot
    private val legacyLiveState = executionGateway.liveState.takeIf {
        executionSnapshots === ExecutionRuntimeBus.snapshot && it !== ExecutionRuntimeBus.state
    }
    private val executionFlow: Flow<AccountRuntime> = legacyLiveState?.let { legacy ->
        combine(executionSnapshots, legacy) { snapshot, live ->
            AccountRuntime(snapshot.account(accountId), live.takeIf { snapshot.updatedAtEpochMs == 0L })
        }
    } ?: executionSnapshots.map { AccountRuntime(it.account(accountId)) }

    private var pendingScanRequestId: String? = null
    private var scanOriginRunId: String? = null
    private var legacyScanRequest: LegacyScanRequest? = null
    private var singleSendConfirmation: Job? = null

    init {
        val accountFlow = repository.observeAccount(accountId)
        val targetsFlow = repository.observeActiveTargets(accountId)
        val templatesWithMissingFlow = combine(
            repository.observeTemplates(accountId),
            refreshTick,
        ) { templates, _ ->
            val missingIds = withContext(ioDispatcher) {
                templates.filter { tpl ->
                    tpl.type == TemplateType.IMAGE && if (imageStore != null) {
                        !imageStore.isImageAvailable(tpl.imagePath)
                    } else {
                        tpl.imagePath.isNullOrBlank()
                    }
                }.mapTo(HashSet()) { it.id }
            }
            templates to missingIds
        }
        val timezoneFlow = accountFlow.map { it?.timezone }.distinctUntilChanged()
        val todayJobsFlow = combine(timezoneFlow, dateTick) { timezone, _ ->
            computeBusinessDate(timezone)
        }.distinctUntilChanged().flatMapLatest { todayStr ->
            repository.observeJobsForDate(accountId, todayStr)
        }
        val accountRuntimeFlow = executionFlow.distinctUntilChanged()
        val snapshotFlow = combine(
            accountRuntimeFlow,
            repository.observeLatestScanRun(accountId),
        ) { runtime, scanRun ->
            resolveLatestSnapshot(runtime.latestScanSnapshot, scanRun)
        }.onEach { snapshot ->
            if (snapshot != null) {
                ensureOneTimePreselection(snapshot)
            }
        }

        scope.launch {
            accountRuntimeFlow.collect { runtime ->
                if (runtime.legacy != null) {
                    handleLegacyScanUpdate(runtime.legacy)
                } else {
                    handleScanReceipt(runtime.account)
                }
            }
        }

        scope.launch {
            val dataBundleFlow = combine(
                accountFlow,
                targetsFlow,
                templatesWithMissingFlow,
                todayJobsFlow,
                snapshotFlow,
            ) { account, targets, templatePair, todayJobs, snapshot ->
                DataBundle(
                    account = account,
                    targets = targets,
                    templates = templatePair.first,
                    missingImageTemplateIds = templatePair.second,
                    todayJobs = todayJobs,
                    snapshot = snapshot,
                )
            }

            val officialSparkLitFlow: Flow<Map<String, OfficialSparkLitRecord>> =
                officialSparkLitStore?.records ?: flowOf(emptyMap())

            combine(
                dataBundleFlow,
                accountRuntimeFlow,
                selectionTracker,
                localControls,
                officialSparkLitFlow,
            ) { data, runtime, selection, controls, officialLitRecords ->
                buildUiState(data, runtime, selection, controls, officialLitRecords)
            }.flowOn(calculationDispatcher).collect { state ->
                _uiState.value = state
            }
        }

        if (externalScope == null) {
            scope.launch {
                timezoneFlow.collectLatest { timezone ->
                    while (true) {
                        delay(millisUntilNextBusinessDate(timezone))
                        dateTick.value += 1L
                    }
                }
            }
        }
    }

    fun refreshTemplateStates() {
        refreshTick.value += 1L
        dateTick.value += 1L
    }

    fun refreshBusinessDate() {
        dateTick.value += 1L
    }

    private data class AccountRuntime(
        val account: AccountExecutionSnapshot,
        val legacy: ExecutionLiveState? = null,
    ) {
        val latestScanSnapshot: ScanReconciliationSnapshot?
            get() = if (legacy != null) {
                legacy.latestScanSnapshot.takeIf { legacy.latestScanSnapshotAccountId == account.accountId }
            } else account.latestScanSnapshot
    }

    private data class LegacyScanRequest(
        val originSnapshotKey: String?,
        val busUpdatedAt: Long,
        var sawRunning: Boolean = false,
    )

    private fun handleScanReceipt(account: AccountExecutionSnapshot) {
        val requestId = pendingScanRequestId ?: return
        val receipt = account.receiptFor(requestId)?.takeIf {
            it.accountId == accountId && it.kind.isScan
        } ?: return
        if (receipt.phase != ExecutionRequestPhase.COMPLETED) {
            finishPendingScan(receipt.message)
            return
        }

        val snapshot = account.latestScanSnapshot ?: return
        val matchesScan = receipt.scanRunId?.let { it == snapshot.scanRunId }
            ?: (snapshot.scanRunId != scanOriginRunId)
        if (matchesScan) openCompletedScan(snapshot)
    }

    private fun handleLegacyScanUpdate(live: ExecutionLiveState) {
        val pending = legacyScanRequest ?: return
        if (live.running) {
            if (live.activeAccountId == accountId) pending.sawRunning = true
            return
        }
        val snapshot = live.latestScanSnapshot.takeIf { live.latestScanSnapshotAccountId == accountId }
        if (snapshot != null && snapshotIdentityKey(snapshot) != pending.originSnapshotKey) {
            openCompletedScan(snapshot)
        } else if (live.activeAccountId == accountId &&
            (pending.sawRunning || live.lastUpdatedAtEpochMs != pending.busUpdatedAt)
        ) {
            finishPendingScan(live.lastMessage)
        }
    }

    private fun openCompletedScan(snapshot: ScanReconciliationSnapshot) {
        finishPendingScan(null)
        ensureOneTimePreselection(snapshot)
        openReconcileSheet()
    }

    private fun finishPendingScan(message: String?) {
        pendingScanRequestId = null
        legacyScanRequest = null
        if (!message.isNullOrBlank()) localControls.update { it.copy(feedbackMessage = message) }
    }

    private data class DataBundle(
        val account: AccountEntity?,
        val targets: List<ContractTargetEntity>,
        val templates: List<MessageTemplateEntity>,
        val missingImageTemplateIds: Set<String>,
        val todayJobs: List<SendJobEntity>,
        val snapshot: ScanReconciliationSnapshot?,
    )

    private fun resolveLatestSnapshot(
        liveSnap: ScanReconciliationSnapshot?,
        scanRun: ScanRunEntity?,
    ): ScanReconciliationSnapshot? {
        val dbSnap = scanRun
            ?.takeIf { it.accountId == accountId }
            ?.let { ScanReconciliationCodec.decodeOrNull(it.reconciliationJson) }
        return when {
            liveSnap != null && dbSnap != null -> {
                if (dbSnap.scannedAtEpochMs > liveSnap.scannedAtEpochMs) dbSnap else liveSnap
            }
            liveSnap != null -> liveSnap
            else -> dbSnap
        }
    }

    private fun ensureOneTimePreselection(snapshot: ScanReconciliationSnapshot) {
        val key = snapshotIdentityKey(snapshot)
        selectionTracker.update { current ->
            if (current.initializedKey == key) {
                current
            } else {
                val sorted = ScanReconciliationBuilder.sortAndComputePreselection(snapshot.candidates)
                val initialSelected = sorted
                    .filter { it.preselected }
                    .map(::candidateKey)
                    .toSet()
                SnapshotSelectionState(
                    initializedKey = key,
                    selectedKeys = initialSelected,
                    importedKeys = emptySet(),
                )
            }
        }
    }

    private fun buildUiState(
        data: DataBundle,
        runtime: AccountRuntime,
        selection: SnapshotSelectionState,
        controls: LocalUiControls,
        officialLitRecords: Map<String, OfficialSparkLitRecord>,
    ): TargetsUiState {
        val templateById = data.templates.associateBy { it.id }
        val jobsByTarget = data.todayJobs.groupBy { it.targetId }
        val todayStr = computeBusinessDate(data.account?.timezone)
        val snapshot = data.snapshot
        val snapshotKey = snapshot?.let(::snapshotIdentityKey)

        val sortedCandidates = if (snapshot != null) {
            ScanReconciliationBuilder.sortAndComputePreselection(snapshot.candidates)
        } else {
            emptyList()
        }

        val ambiguousNamesInLatestScan = sortedCandidates
            .filter { it.matchStatus == MatchStatus.AMBIGUOUS }
            .map { it.displayName }
            .toSet()

        val allItemUis = data.targets.map { target ->
            val targetJobs = jobsByTarget[target.id].orEmpty()
            val hasBlocking = SendGuard.hasBlockingUnknownOrInflight(targetJobs)
            val hasSucceeded = targetJobs.any { it.status == JobStatus.SUCCEEDED }
            val hasBound = target.hasBoundIdentity()
            val hasSpark = ScanReconciliationBuilder.hasOfficialSpark(
                sparkDays = target.sparkDays,
                sparkKind = target.sparkKind,
                sparkLabel = target.sparkLabel,
            )
            val officialSparkLitToday = if (hasSpark) {
                officialLitRecords[target.id]
                    ?.takeIf { it.businessDate == todayStr }
                    ?.litToday
            } else {
                null
            }
            val tpl = target.templateId?.let { templateById[it] }
            TargetItemUi(
                target = target,
                templateName = tpl?.name,
                templateType = tpl?.type,
                isTemplateEnabled = tpl?.enabled ?: false,
                isTemplateMissingImage = tpl != null && tpl.id in data.missingImageTemplateIds,
                hasBoundIdentity = hasBound,
                isAmbiguousInLatestScan = !hasBound && target.nicknameSnapshot in ambiguousNamesInLatestScan,
                hasOfficialSpark = hasSpark,
                officialSparkLitToday = officialSparkLitToday,
                todayStatusLabel = resolveTodayStatusLabel(targetJobs, target.enabled, officialSparkLitToday),
                hasBlockingTodayJob = hasBlocking,
                hasSucceededTodayJob = hasSucceeded,
                savingEnabled = target.id in controls.togglingIds,
            )
        }

        val filterCounts = mapOf(
            TargetFilter.ALL to allItemUis.size,
            TargetFilter.HAS_SPARK to allItemUis.count { it.hasOfficialSpark },
            TargetFilter.UNBOUND to allItemUis.count { !it.hasBoundIdentity },
            TargetFilter.DISABLED to allItemUis.count { !it.target.enabled },
        )

        val q = controls.searchQuery.trim()
        val filteredItems = allItemUis.filter { item ->
            val matchesFilter = when (controls.filter) {
                TargetFilter.ALL -> true
                TargetFilter.HAS_SPARK -> item.hasOfficialSpark
                TargetFilter.UNBOUND -> !item.hasBoundIdentity
                TargetFilter.DISABLED -> !item.target.enabled
            }
            if (!matchesFilter) return@filter false
            if (q.isEmpty()) return@filter true
            val t = item.target
            val kindName = officialSparkKindShortLabel(t.sparkKind)
            t.nicknameSnapshot.contains(q, ignoreCase = true) ||
                (t.platformHandle?.contains(q, ignoreCase = true) == true) ||
                (t.sparkLabel?.contains(q, ignoreCase = true) == true) ||
                (kindName != null && kindName.contains(q, ignoreCase = true)) ||
                (item.officialSparkLitToday == true && (q == "已亮" || q == "今日已亮" || q == "亮火")) ||
                (item.officialSparkLitToday == false && (q == "待续" || q == "灰火")) ||
                (item.templateName?.contains(q, ignoreCase = true) == true) ||
                (t.conversationType == "group" && (q == "群" || q == "群聊")) ||
                (t.conversationType != "group" && q == "好友")
        }

        val effectiveSelectedKeys = when {
            snapshot == null -> emptySet()
            selection.initializedKey == snapshotKey -> selection.selectedKeys
            else -> sortedCandidates.filter { it.preselected }.map(::candidateKey).toSet()
        }
        val sessionImportedKeys = if (selection.initializedKey == snapshotKey) {
            selection.importedKeys
        } else {
            emptySet()
        }

        val candidateUis = sortedCandidates.map { c ->
            val cKey = candidateKey(c)
            val isImported = c.alreadyImported || cKey in sessionImportedKeys
            val isAmbiguous = c.matchStatus == MatchStatus.AMBIGUOUS
            val hasSpark = ScanReconciliationBuilder.hasOfficialSpark(c)
            val selectable = !isImported && !isAmbiguous
            val selected = selectable && cKey in effectiveSelectedKeys
            val note = when {
                isAmbiguous -> c.matchDetail ?: "同名对应多个平台账号或群会话，已禁止自动导入"
                isImported -> "已在好友列表中"
                c.matchStatus == MatchStatus.NOT_OBSERVED -> "本次未捕获到稳定 ID，可导入后补采身份"
                else -> c.matchDetail ?: "已唯一匹配，可安全导入"
            }
            ScanCandidateUi(
                candidate = c,
                key = cKey,
                effectivelyAlreadyImported = isImported,
                isAmbiguous = isAmbiguous,
                hasOfficialSpark = hasSpark,
                selectable = selectable,
                selected = selected,
                statusNote = note,
            )
        }

        val rq = controls.reconcileSearchQuery.trim()
        val filteredCandidates = if (rq.isEmpty()) {
            candidateUis
        } else {
            candidateUis.filter { ui ->
                val c = ui.candidate
                val kindName = officialSparkKindShortLabel(c.sparkKind)
                c.displayName.contains(rq, ignoreCase = true) ||
                    (c.platformHandle?.contains(rq, ignoreCase = true) == true) ||
                    (c.sparkLabel?.contains(rq, ignoreCase = true) == true) ||
                    (kindName != null && kindName.contains(rq, ignoreCase = true)) ||
                    (c.sparkLitToday == true && (rq == "已亮" || rq == "今日已亮" || rq == "亮火")) ||
                    (c.sparkLitToday == false && (rq == "待续" || rq == "灰火")) ||
                    (c.sparkDays != null && "${c.sparkDays}天".contains(rq, ignoreCase = true)) ||
                    (c.conversationType == "group" && (rq == "群" || rq == "群聊")) ||
                    (c.conversationType == "friend" && rq == "好友") ||
                    (ui.isAmbiguous && (rq == "冲突" || rq == "同名"))
            }
        }

        val resolvedReconcileTemplateId = resolveEffectiveReconcileTemplateId(
            templates = data.templates,
            explicitlySet = controls.reconcileDefaultTemplateExplicitlySet,
            explicitTemplateId = controls.reconcileDefaultTemplateId,
        )

        val reconcileState = ScanReconcileState(
            snapshotKey = snapshotKey,
            scanRunId = snapshot?.scanRunId,
            scannedAtEpochMs = snapshot?.scannedAtEpochMs,
            discoveredCount = snapshot?.discoveredCount ?: 0,
            sparkCount = snapshot?.sparkCount ?: 0,
            searchQuery = controls.reconcileSearchQuery,
            defaultTemplateId = resolvedReconcileTemplateId,
            allCandidates = candidateUis,
            filteredCandidates = filteredCandidates,
            selectedCount = candidateUis.count { it.selected },
            importableSparkCount = candidateUis.count {
                it.hasOfficialSpark && !it.effectivelyAlreadyImported && it.candidate.matchStatus == MatchStatus.BOUND
            },
            alreadyImportedWithSparkCount = candidateUis.count {
                it.effectivelyAlreadyImported && hasSparkPayload(it.candidate)
            },
            importing = controls.importing,
            errorMessage = controls.reconcileErrorMessage,
        )

        val execution = runtime.account
        val activeScan = execution.active?.takeIf { it.kind.isScan }
        val submittingScan = execution.submitting?.takeIf { it.kind.isScan }
        val queuedScan = execution.queued.firstOrNull { it.kind.isScan }
        val legacy = runtime.legacy?.takeIf { it.activeAccountId == accountId }
        val legacyScanRunning = legacy?.let { it.running && it.currentTask?.contains("扫描") == true } == true
        val scanTaskActive = activeScan != null || submittingScan != null || queuedScan != null ||
            legacyScanRunning || legacyScanRequest != null
        val scanTaskLabel = when {
            activeScan != null -> activeScan.currentTask ?: activeScan.stage.userMessage
            submittingScan != null -> "正在提交…"
            queuedScan != null -> queuedScan.queueReason?.userMessage ?: "排队中"
            legacyScanRunning -> legacy?.currentTask
            else -> null
        }
        val singleSendBusy = execution.active?.kind == ExecutionCommandKind.MANUAL_SINGLE_SEND ||
            execution.submitting?.kind == ExecutionCommandKind.MANUAL_SINGLE_SEND ||
            execution.queued.any { it.kind == ExecutionCommandKind.MANUAL_SINGLE_SEND }

        val enabledTemplateIds = data.templates.filter { it.enabled }.mapTo(HashSet()) { it.id }
        val unboundEnabledCount = data.targets.count { target ->
            target.enabled && target.deletedAt == null &&
                (target.templateId.isNullOrBlank() || target.templateId !in enabledTemplateIds)
        }

        return TargetsUiState(
            accountStatus = data.account?.status ?: AccountStatus.PENDING_LOGIN,
            searchQuery = controls.searchQuery,
            filter = controls.filter,
            allTargetsCount = allItemUis.size,
            unboundEnabledCount = unboundEnabledCount,
            filterCounts = filterCounts,
            items = filteredItems,
            templates = data.templates,
            missingImageTemplateIds = data.missingImageTemplateIds,
            scanRunning = scanTaskActive,
            scanDiscoveredCount = activeScan?.scanDiscoveredCount ?: legacy?.scanDiscoveredCount ?: 0,
            scanTaskLabel = scanTaskLabel,
            hasAvailableSnapshot = snapshot != null,
            isReconcileSheetOpen = controls.isReconcileSheetOpen,
            reconcileState = reconcileState,
            editorState = controls.editorState,
            deleteConfirmTarget = controls.deleteConfirmTarget,
            singleSendDialog = controls.singleSendDialog,
            feedbackMessage = controls.feedbackMessage,
            isBusy = controls.isBusy || singleSendBusy,
        )
    }

    fun onSearchQueryChanged(query: String) {
        localControls.update { it.copy(searchQuery = query) }
    }

    fun onFilterSelected(filter: TargetFilter) {
        localControls.update { it.copy(filter = filter) }
    }

    fun startManualScan() {
        val current = _uiState.value
        if (current.scanRunning) return
        val snapshot = executionSnapshots.value
        val requestId = UUID.randomUUID().toString()
        val legacy = legacyLiveState?.value?.takeIf { snapshot.updatedAtEpochMs == 0L }
        val trackSubmission = executionSnapshots === ExecutionRuntimeBus.snapshot && legacy == null
        if (trackSubmission && !ExecutionRuntimeBus.markSubmitting(accountId, requestId, ExecutionCommandKind.MANUAL_SCAN)) {
            return
        }

        pendingScanRequestId = requestId
        scanOriginRunId = snapshot.account(accountId).latestScanSnapshot?.scanRunId ?: current.reconcileState.scanRunId
        legacyScanRequest = legacy?.let { LegacyScanRequest(current.reconcileState.snapshotKey, it.lastUpdatedAtEpochMs) }
        if (trackSubmission) ExecutionRuntimeBus.clearScanSnapshot(accountId)

        // The service derives the scan date in the selected account's timezone.
        val submitted = executionGateway.submitManualScan(accountId, requestId, queuedBusinessDate = null)
        if (submitted == null) {
            val message = "无法启动前台扫描服务，请检查应用通知与后台运行权限"
            if (trackSubmission) ExecutionRuntimeBus.rejectSubmitting(accountId, requestId, message, System.currentTimeMillis())
            finishPendingScan(message)
            return
        }

        if (pendingScanRequestId == requestId) pendingScanRequestId = submitted
        if (trackSubmission) {
            scanSubmissionScope.launch {
                delay(8_000L)
                ExecutionRuntimeBus.rejectSubmitting(accountId, requestId, "扫描服务未响应，请重试", System.currentTimeMillis())
            }
        }
    }

    fun openReconcileSheet() {
        localControls.update {
            it.copy(
                isReconcileSheetOpen = true,
                reconcileErrorMessage = null,
            )
        }
    }

    fun dismissReconcileSheet() {
        localControls.update {
            it.copy(
                isReconcileSheetOpen = false,
                reconcileErrorMessage = null,
            )
        }
    }

    fun onReconcileSearchChanged(query: String) {
        localControls.update { it.copy(reconcileSearchQuery = query) }
    }

    fun onReconcileDefaultTemplateChanged(templateId: String?) {
        localControls.update {
            it.copy(
                reconcileDefaultTemplateId = templateId,
                reconcileDefaultTemplateExplicitlySet = true,
            )
        }
    }

    fun toggleCandidateSelection(candidate: ScannedChatCandidate) {
        if (candidate.matchStatus == MatchStatus.AMBIGUOUS) return
        val cKey = candidateKey(candidate)
        val currentUi = _uiState.value.reconcileState
        val uiItem = currentUi.allCandidates.firstOrNull { it.key == cKey } ?: return
        if (!uiItem.selectable) return

        val snapKey = currentUi.snapshotKey ?: return
        selectionTracker.update { tracker ->
            val baseKeys = if (tracker.initializedKey == snapKey) {
                tracker.selectedKeys
            } else {
                currentUi.allCandidates.filter { it.selected }.map { it.key }.toSet()
            }
            val nextKeys = if (cKey in baseKeys) baseKeys - cKey else baseKeys + cKey
            tracker.copy(initializedKey = snapKey, selectedKeys = nextKeys)
        }
    }

    fun selectAllImportableSparks() {
        val currentUi = _uiState.value.reconcileState
        val snapKey = currentUi.snapshotKey ?: return
        val pickKeys = currentUi.allCandidates
            .filter {
                it.selectable &&
                    it.hasOfficialSpark &&
                    it.candidate.matchStatus == MatchStatus.BOUND
            }
            .map { it.key }
            .toSet()
        selectionTracker.update { tracker ->
            tracker.copy(initializedKey = snapKey, selectedKeys = pickKeys)
        }
    }

    fun clearCandidateSelection() {
        val currentUi = _uiState.value.reconcileState
        val snapKey = currentUi.snapshotKey ?: return
        selectionTracker.update { tracker ->
            tracker.copy(initializedKey = snapKey, selectedKeys = emptySet())
        }
    }

    fun importSelectedCandidates() {
        val reconcile = _uiState.value.reconcileState
        if (reconcile.importing) return
        val selectedItems = reconcile.allCandidates.filter { it.selected && it.selectable }
        if (selectedItems.isEmpty()) return

        localControls.update { it.copy(importing = true, reconcileErrorMessage = null) }
        val defaultTemplateId = reconcile.defaultTemplateId
        val snapKey = reconcile.snapshotKey

        scope.launch {
            var createdCount = 0
            var revivedCount = 0
            var refreshedCount = 0
            var failedCount = 0
            val newlyImportedKeys = mutableSetOf<String>()
            val litUpdates = LinkedHashMap<String, Boolean?>()
            var lastError: String? = null

            try {
                withContext(ioDispatcher) {
                    val account = repository.getAccount(accountId)
                    for (item in selectedItems) {
                        val candidate = item.candidate
                        val cleanName = candidate.displayName.trim()
                        if (cleanName.isEmpty() || candidate.matchStatus == MatchStatus.AMBIGUOUS) {
                            continue
                        }
                        val nowMs = nowInstant().toEpochMilli()
                        val isBound = candidate.matchStatus == MatchStatus.BOUND
                        val pUserId = if (isBound) candidate.platformUserId?.trim()?.takeIf { it.isNotEmpty() } else null
                        val pHandle = if (isBound) candidate.platformHandle?.trim()?.takeIf { it.isNotEmpty() } else null
                        val pConvId = if (isBound) candidate.platformConversationId?.trim()?.takeIf { it.isNotEmpty() } else null
                        val convType = candidate.conversationType.trim()
                            .takeIf { it == "group" || it == "friend" }
                            ?: when {
                                pConvId != null -> "group"
                                pUserId != null -> "friend"
                                else -> null
                            }

                        try {
                            val byUserId = pUserId?.let {
                                repository.findByPlatformUserIdIncludingDeleted(accountId, it)
                            }
                            val byConvId = if (byUserId == null && pConvId != null) {
                                repository.findByPlatformConversationIdIncludingDeleted(accountId, pConvId)
                            } else {
                                null
                            }
                            val byNickname = if (byUserId == null && byConvId == null) {
                                repository.findByNicknameIncludingDeleted(accountId, cleanName)
                            } else {
                                null
                            }
                            val existing = byUserId ?: byConvId ?: byNickname

                            if (existing != null) {
                                val conflictReason = checkIdentityConflict(existing, pUserId, pConvId)
                                if (conflictReason != null) {
                                    failedCount++
                                    lastError = conflictReason
                                    continue
                                }

                                val nicknameConflict = if (existing.nicknameSnapshot != cleanName) {
                                    repository.findByNicknameIncludingDeleted(accountId, cleanName)
                                } else {
                                    null
                                }
                                val safeNickname = if (nicknameConflict != null && nicknameConflict.id != existing.id) {
                                    existing.nicknameSnapshot
                                } else {
                                    cleanName
                                }

                                val nextUid = pUserId ?: existing.platformUserId
                                val nextHandle = pHandle ?: existing.platformHandle
                                val nextCid = pConvId ?: existing.platformConversationId
                                val nextType = existing.conversationType ?: convType

                                if (existing.deletedAt != null) {
                                    repository.reviveTarget(
                                        id = existing.id,
                                        nicknameSnapshot = safeNickname,
                                        platformUserId = nextUid,
                                        platformHandle = nextHandle,
                                        platformConversationId = nextCid,
                                        conversationType = nextType,
                                        enabled = true,
                                        updatedAt = nowMs,
                                    )
                                    if (defaultTemplateId != null && existing.templateId == null) {
                                        repository.updateTarget(
                                            existing.copy(
                                                deletedAt = null,
                                                enabled = true,
                                                nicknameSnapshot = safeNickname,
                                                platformUserId = nextUid,
                                                platformHandle = nextHandle,
                                                platformConversationId = nextCid,
                                                conversationType = nextType,
                                                templateId = defaultTemplateId,
                                                updatedAt = nowMs,
                                            ),
                                        )
                                    }
                                    if (hasSparkPayload(candidate)) {
                                        repository.updateOfficialSparkSnapshot(
                                            id = existing.id,
                                            sparkDays = candidate.sparkDays,
                                            sparkKind = candidate.sparkKind,
                                            sparkLabel = candidate.sparkLabel,
                                            scannedAt = nowMs,
                                        )
                                        litUpdates[existing.id] = candidate.sparkLitToday
                                    } else {
                                        litUpdates[existing.id] = null
                                    }
                                    revivedCount++
                                } else {
                                    if (safeNickname != existing.nicknameSnapshot ||
                                        nextUid != existing.platformUserId ||
                                        nextHandle != existing.platformHandle ||
                                        nextCid != existing.platformConversationId ||
                                        nextType != existing.conversationType
                                    ) {
                                        // 仅刷新身份信息，严禁覆写本地 streakDays
                                        repository.updateTarget(
                                            existing.copy(
                                                nicknameSnapshot = safeNickname,
                                                platformUserId = nextUid,
                                                platformHandle = nextHandle,
                                                platformConversationId = nextCid,
                                                conversationType = nextType,
                                                updatedAt = nowMs,
                                            ),
                                        )
                                    }
                                    if (hasSparkPayload(candidate)) {
                                        repository.updateOfficialSparkSnapshot(
                                            id = existing.id,
                                            sparkDays = candidate.sparkDays,
                                            sparkKind = candidate.sparkKind,
                                            sparkLabel = candidate.sparkLabel,
                                            scannedAt = nowMs,
                                        )
                                        litUpdates[existing.id] = candidate.sparkLitToday
                                    } else {
                                        litUpdates[existing.id] = null
                                    }
                                    refreshedCount++
                                }
                            } else {
                                val newId = UUID.randomUUID().toString()
                                repository.insertTarget(
                                    ContractTargetEntity(
                                        id = newId,
                                        accountId = accountId,
                                        nicknameSnapshot = cleanName,
                                        platformUserId = pUserId,
                                        platformHandle = pHandle,
                                        platformConversationId = pConvId,
                                        conversationType = convType,
                                        templateId = defaultTemplateId,
                                        enabled = true,
                                        streakDays = 0,
                                        createdAt = nowMs,
                                        updatedAt = nowMs,
                                    ),
                                )
                                if (hasSparkPayload(candidate)) {
                                    repository.updateOfficialSparkSnapshot(
                                        id = newId,
                                        sparkDays = candidate.sparkDays,
                                        sparkKind = candidate.sparkKind,
                                        sparkLabel = candidate.sparkLabel,
                                        scannedAt = nowMs,
                                    )
                                    litUpdates[newId] = candidate.sparkLitToday
                                } else {
                                    litUpdates[newId] = null
                                }
                                createdCount++
                            }
                            newlyImportedKeys.add(item.key)
                        } catch (ex: Throwable) {
                            failedCount++
                            lastError = "导入出现冲突（${ex.javaClass.simpleName}）"
                        }
                    }
                    if (litUpdates.isNotEmpty()) {
                        recordSnapshotOfficialSparkLitIfToday(
                            accountTimezone = account?.timezone,
                            scannedAtEpochMs = reconcile.scannedAtEpochMs,
                            updates = litUpdates,
                        )
                    }
                    scheduleGateway.rescheduleAll(nowInstant())
                }
            } finally {
                if (snapKey != null && newlyImportedKeys.isNotEmpty()) {
                    selectionTracker.update { tracker ->
                        if (tracker.initializedKey == snapKey) {
                            tracker.copy(
                                selectedKeys = tracker.selectedKeys - newlyImportedKeys,
                                importedKeys = tracker.importedKeys + newlyImportedKeys,
                            )
                        } else {
                            tracker
                        }
                    }
                }
                val summary = buildString {
                    val parts = mutableListOf<String>()
                    if (createdCount > 0) parts += "新增 $createdCount 位"
                    if (revivedCount > 0) parts += "恢复 $revivedCount 位"
                    if (refreshedCount > 0) parts += "刷新 $refreshedCount 位"
                    if (parts.isEmpty()) {
                        append("未导入新好友")
                    } else {
                        append("导入完成：")
                        append(parts.joinToString("，"))
                    }
                    if (failedCount > 0) {
                        append("（$failedCount 条因身份冲突跳过）")
                    }
                }
                localControls.update {
                    it.copy(
                        importing = false,
                        isReconcileSheetOpen = failedCount > 0,
                        reconcileErrorMessage = if (failedCount > 0) lastError else null,
                        feedbackMessage = summary,
                    )
                }
            }
        }
    }

    fun syncExistingOfficialSparks() {
        val reconcile = _uiState.value.reconcileState
        if (reconcile.importing) return
        val existingCandidates = reconcile.allCandidates.filter { it.effectivelyAlreadyImported }
        if (existingCandidates.isEmpty()) return

        localControls.update { it.copy(importing = true, reconcileErrorMessage = null) }
        scope.launch {
            var syncedCount = 0
            val litUpdates = LinkedHashMap<String, Boolean?>()
            try {
                withContext(ioDispatcher) {
                    val account = repository.getAccount(accountId)
                    val nowMs = nowInstant().toEpochMilli()
                    for (item in existingCandidates) {
                        val candidate = item.candidate
                        if (candidate.matchStatus == MatchStatus.AMBIGUOUS) continue
                        val isBound = candidate.matchStatus == MatchStatus.BOUND
                        val pUserId = if (isBound) candidate.platformUserId?.trim()?.takeIf { it.isNotEmpty() } else null
                        val pHandle = if (isBound) candidate.platformHandle?.trim()?.takeIf { it.isNotEmpty() } else null
                        val pConvId = if (isBound) candidate.platformConversationId?.trim()?.takeIf { it.isNotEmpty() } else null

                        val target = (pUserId?.let {
                            repository.findByPlatformUserIdIncludingDeleted(accountId, it)
                        } ?: pConvId?.let {
                            repository.findByPlatformConversationIdIncludingDeleted(accountId, it)
                        } ?: repository.findByNicknameIncludingDeleted(accountId, candidate.displayName.trim()))
                            ?.takeIf { it.deletedAt == null }
                            ?: continue

                        if (checkIdentityConflict(target, pUserId, pConvId) != null) continue

                        if ((pUserId != null && target.platformUserId == null) ||
                            (pConvId != null && target.platformConversationId == null) ||
                            (pHandle != null && target.platformHandle != pHandle)
                        ) {
                            repository.updateTarget(
                                target.copy(
                                    platformUserId = target.platformUserId ?: pUserId,
                                    platformHandle = pHandle ?: target.platformHandle,
                                    platformConversationId = target.platformConversationId ?: pConvId,
                                    updatedAt = nowMs,
                                ),
                            )
                        }
                        if (hasSparkPayload(candidate)) {
                            repository.updateOfficialSparkSnapshot(
                                id = target.id,
                                sparkDays = candidate.sparkDays,
                                sparkKind = candidate.sparkKind,
                                sparkLabel = candidate.sparkLabel,
                                scannedAt = nowMs,
                            )
                            litUpdates[target.id] = candidate.sparkLitToday
                        } else {
                            repository.updateOfficialSparkSnapshot(
                                id = target.id,
                                sparkDays = null,
                                sparkKind = null,
                                sparkLabel = "无火花",
                                scannedAt = nowMs,
                            )
                            litUpdates[target.id] = null
                        }
                        syncedCount++
                    }
                    if (litUpdates.isNotEmpty()) {
                        recordSnapshotOfficialSparkLitIfToday(
                            accountTimezone = account?.timezone,
                            scannedAtEpochMs = reconcile.scannedAtEpochMs,
                            updates = litUpdates,
                        )
                    }
                    scheduleGateway.rescheduleAll(nowInstant())
                }
            } finally {
                localControls.update {
                    it.copy(
                        importing = false,
                        feedbackMessage = "已同步 $syncedCount 位现有好友的官方火花快照（本机连续天数不变）",
                    )
                }
            }
        }
    }

    fun openCreateTargetDialog() {
        val defaultTemplateId = resolvePreferredDefaultTemplateId(_uiState.value.templates)
        localControls.update {
            it.copy(
                editorState = TargetEditorState(
                    isNew = true,
                    editingTargetId = null,
                    nickname = "",
                    conversationType = "friend",
                    typeLockedReason = null,
                    templateId = defaultTemplateId,
                    sendTimeHhmm = "",
                    enabled = true,
                ),
            )
        }
    }

    fun openEditTargetDialog(target: ContractTargetEntity) {
        val lockedReason = when {
            !target.platformUserId.isNullOrBlank() -> "已绑定抖音用户 ID，不可切换为群聊"
            !target.platformConversationId.isNullOrBlank() -> "已绑定群会话 ID，不可切换为好友"
            else -> null
        }
        localControls.update {
            it.copy(
                editorState = TargetEditorState(
                    isNew = false,
                    editingTargetId = target.id,
                    nickname = target.nicknameSnapshot,
                    conversationType = target.conversationType ?: "friend",
                    typeLockedReason = lockedReason,
                    templateId = target.templateId,
                    sendTimeHhmm = target.sendTimeHhmm.orEmpty(),
                    enabled = target.enabled,
                ),
            )
        }
    }

    fun dismissTargetEditor() {
        localControls.update { it.copy(editorState = null) }
    }

    fun updateEditorNickname(nickname: String) {
        localControls.update { state ->
            state.copy(
                editorState = state.editorState?.copy(nickname = nickname, errorMessage = null),
            )
        }
    }

    fun updateEditorType(conversationType: String) {
        localControls.update { state ->
            val ed = state.editorState ?: return@update state
            if (ed.typeLockedReason != null) return@update state
            state.copy(editorState = ed.copy(conversationType = conversationType, errorMessage = null))
        }
    }

    fun updateEditorTemplate(templateId: String?) {
        localControls.update { state ->
            state.copy(editorState = state.editorState?.copy(templateId = templateId, errorMessage = null))
        }
    }

    fun updateEditorSendTime(sendTimeHhmm: String) {
        localControls.update { state ->
            state.copy(
                editorState = state.editorState?.copy(sendTimeHhmm = sendTimeHhmm, errorMessage = null),
            )
        }
    }

    fun updateEditorEnabled(enabled: Boolean) {
        localControls.update { state ->
            state.copy(editorState = state.editorState?.copy(enabled = enabled, errorMessage = null))
        }
    }

    fun saveTargetEditor() {
        val editor = localControls.value.editorState ?: return
        val cleanName = editor.nickname.trim()
        if (cleanName.isEmpty()) {
            setEditorError("请输入好友或群聊显示名称")
            return
        }
        val cleanTime = editor.sendTimeHhmm.trim().takeIf { it.isNotEmpty() }
        if (cleanTime != null && !isValidHhmm(cleanTime)) {
            setEditorError("固定发送时刻须为 HH:mm（00:00 – 23:59）")
            return
        }

        localControls.update { it.copy(isBusy = true) }
        scope.launch {
            try {
                val nowMs = nowInstant().toEpochMilli()
                val resultMsg = withContext(ioDispatcher) {
                    val nicknameOwner = repository.findByNicknameIncludingDeleted(accountId, cleanName)
                    if (editor.isNew) {
                        if (nicknameOwner != null) {
                            if (nicknameOwner.deletedAt == null) {
                                return@withContext SaveResult.Error("该昵称已在当前好友列表中")
                            }
                            // 命中软删除记录：自动复活并保留 streakDays / 已有身份
                            val nextType = if (nicknameOwner.platformUserId == null &&
                                nicknameOwner.platformConversationId == null
                            ) {
                                editor.conversationType
                            } else {
                                nicknameOwner.conversationType
                            }
                            repository.reviveTarget(
                                id = nicknameOwner.id,
                                nicknameSnapshot = cleanName,
                                platformUserId = nicknameOwner.platformUserId,
                                platformHandle = nicknameOwner.platformHandle,
                                platformConversationId = nicknameOwner.platformConversationId,
                                conversationType = nextType,
                                enabled = editor.enabled,
                                updatedAt = nowMs,
                            )
                            repository.updateTarget(
                                nicknameOwner.copy(
                                    deletedAt = null,
                                    enabled = editor.enabled,
                                    nicknameSnapshot = cleanName,
                                    conversationType = nextType,
                                    templateId = editor.templateId,
                                    sendTimeHhmm = cleanTime,
                                    updatedAt = nowMs,
                                ),
                            )
                            scheduleGateway.rescheduleAll(nowInstant())
                            return@withContext SaveResult.Success("已恢复历史删除记录并更新配置")
                        }

                        repository.insertTarget(
                            ContractTargetEntity(
                                accountId = accountId,
                                nicknameSnapshot = cleanName,
                                conversationType = editor.conversationType,
                                templateId = editor.templateId,
                                enabled = editor.enabled,
                                sendTimeHhmm = cleanTime,
                                streakDays = 0,
                                createdAt = nowMs,
                                updatedAt = nowMs,
                            ),
                        )
                        scheduleGateway.rescheduleAll(nowInstant())
                        SaveResult.Success("已新增续火对象")
                    } else {
                        val existingId = editor.editingTargetId
                            ?: return@withContext SaveResult.Error("目标 ID 丢失")
                        val existing = repository.listActiveTargets(accountId)
                            .firstOrNull { it.id == existingId }
                            ?: return@withContext SaveResult.Error("目标不存在或已被删除")
                        if (nicknameOwner != null && nicknameOwner.id != existing.id) {
                            return@withContext if (nicknameOwner.deletedAt == null) {
                                SaveResult.Error("该昵称已被其他好友占用")
                            } else {
                                SaveResult.Error("该昵称存在已删除历史记录，请直接新增同名以复活恢复")
                            }
                        }
                        val nextType = if (existing.platformUserId == null &&
                            existing.platformConversationId == null
                        ) {
                            editor.conversationType
                        } else {
                            existing.conversationType
                        }
                        repository.updateTarget(
                            existing.copy(
                                nicknameSnapshot = cleanName,
                                conversationType = nextType,
                                templateId = editor.templateId,
                                sendTimeHhmm = cleanTime,
                                enabled = editor.enabled,
                                updatedAt = nowMs,
                            ),
                        )
                        scheduleGateway.rescheduleAll(nowInstant())
                        SaveResult.Success("已更新好友配置")
                    }
                }

                when (resultMsg) {
                    is SaveResult.Error -> localControls.update { state ->
                        state.copy(
                            isBusy = false,
                            editorState = state.editorState?.copy(errorMessage = resultMsg.message),
                        )
                    }
                    is SaveResult.Success -> localControls.update {
                        it.copy(
                            isBusy = false,
                            editorState = null,
                            feedbackMessage = resultMsg.message,
                        )
                    }
                }
            } catch (ex: Throwable) {
                localControls.update { state ->
                    state.copy(
                        isBusy = false,
                        editorState = state.editorState?.copy(
                            errorMessage = "保存失败（${ex.javaClass.simpleName}）",
                        ),
                    )
                }
            }
        }
    }

    private sealed interface SaveResult {
        data class Success(val message: String) : SaveResult
        data class Error(val message: String) : SaveResult
    }

    private fun setEditorError(message: String) {
        localControls.update { state ->
            state.copy(editorState = state.editorState?.copy(errorMessage = message))
        }
    }

    fun toggleTargetEnabled(target: ContractTargetEntity, enabled: Boolean) {
        if (target.accountId != accountId || currentAccountId() != accountId ||
            target.deletedAt != null || target.enabled == enabled
        ) return
        localControls.update {
            if (target.id in it.togglingIds) return
            it.copy(togglingIds = it.togglingIds + target.id)
        }
        scope.launch {
            var saved = false
            try {
                withContext(ioDispatcher) {
                    if (currentAccountId() != accountId) return@withContext
                    val now = nowInstant()
                    saved = repository.setTargetEnabled(target, enabled, now.toEpochMilli())
                    if (saved) {
                        scheduleGateway.rescheduleAll(now)
                    } else {
                        localControls.update { it.copy(feedbackMessage = "好友状态已变化，请核对后重试") }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                val message = if (saved) "开关已保存，重新排程失败，请检查排程" else "开关保存失败，请重试"
                localControls.update { it.copy(feedbackMessage = message) }
            } finally {
                localControls.update { it.copy(togglingIds = it.togglingIds - target.id) }
            }
        }
    }

    fun bindDefaultTemplateToUnboundEnabledTargets() {
        val currentState = _uiState.value
        val enabledTemplates = currentState.templates.filter { it.enabled }
        val preferredTemplateId = resolvePreferredDefaultTemplateId(enabledTemplates)
        val preferredTemplate = enabledTemplates.firstOrNull { it.id == preferredTemplateId }
        if (preferredTemplate == null) {
            localControls.update {
                it.copy(feedbackMessage = "暂无可用的启用模板，请先前往「模板」页启用")
            }
            return
        }
        val enabledTemplateIds = enabledTemplates.mapTo(HashSet()) { it.id }
        scope.launch {
            val boundCount = withContext(ioDispatcher) {
                val activeTargets = repository.listActiveTargets(accountId)
                val unboundIds = activeTargets
                    .filter { t ->
                        t.enabled && t.deletedAt == null &&
                            (t.templateId.isNullOrBlank() || t.templateId !in enabledTemplateIds)
                    }
                    .map { it.id }
                if (unboundIds.isEmpty()) {
                    0
                } else {
                    repository.bindTemplateToTargets(
                        targetIds = unboundIds,
                        templateId = preferredTemplate.id,
                        updatedAtEpochMs = nowInstant().toEpochMilli(),
                    )
                    scheduleGateway.rescheduleAll(nowInstant())
                    unboundIds.size
                }
            }
            localControls.update {
                it.copy(
                    feedbackMessage = if (boundCount > 0) {
                        "已为 $boundCount 位好友绑定模板「${preferredTemplate.name}」"
                    } else {
                        "所有启用好友均已绑定有效模板"
                    },
                )
            }
        }
    }

    fun requestDeleteTarget(target: ContractTargetEntity) {
        localControls.update { it.copy(deleteConfirmTarget = target) }
    }

    fun dismissDeleteConfirm() {
        localControls.update { it.copy(deleteConfirmTarget = null) }
    }

    fun confirmDeleteTarget() {
        val target = localControls.value.deleteConfirmTarget ?: return
        localControls.update { it.copy(deleteConfirmTarget = null, isBusy = true) }
        scope.launch {
            try {
                withContext(ioDispatcher) {
                    repository.softDeleteTarget(target.id, nowInstant().toEpochMilli())
                    officialSparkLitStore?.clearForTarget(target.id)
                    scheduleGateway.rescheduleAll(nowInstant())
                }
                localControls.update {
                    it.copy(
                        isBusy = false,
                        feedbackMessage = "已移出续火名单（保留发送审计，再次扫码可复活）",
                    )
                }
            } finally {
                localControls.update { it.copy(isBusy = false) }
            }
        }
    }

    fun requestIdentityRepair(target: ContractTargetEntity) {
        val requestId = UUID.randomUUID().toString()
        val submitted = executionGateway.submitSingleIdentityRepair(
            target.id, accountId, requestId, queuedBusinessDate = null,
        )
        localControls.update {
            it.copy(
                feedbackMessage = if (submitted != null) {
                    "已提交身份补采请求"
                } else {
                    "无法启动后台补采服务，请检查应用通知与后台运行权限"
                },
            )
        }
    }

    fun requestSingleSend(target: ContractTargetEntity) {
        scope.launch {
            val (decision, boundTemplate) = withContext(ioDispatcher) {
                val account = repository.getAccount(accountId)
                val todayStr = computeBusinessDate(account?.timezone)
                val todayJobs = repository.listJobsForTargetDate(accountId, target.id, todayStr)
                val d = SendGuard.checkManualSend(todayJobs)
                val tpl = target.templateId?.let { id ->
                    _uiState.value.templates.firstOrNull { it.id == id }
                }
                d to tpl
            }
            val missingImg = boundTemplate != null &&
                boundTemplate.id in _uiState.value.missingImageTemplateIds

            val nextDialog = when (decision) {
                ManualSendDecision.BLOCKED_UNKNOWN_OR_INFLIGHT ->
                    SingleSendDialogState.Blocked(
                        targetId = target.id,
                        targetName = target.nicknameSnapshot,
                        message = "请先在『今日』首页核对未知发送结果或等待进行中任务结束",
                    )

                ManualSendDecision.CONFIRM_ALREADY_SUCCEEDED ->
                    SingleSendDialogState.ConfirmAlreadySucceeded(
                        target = target,
                        templateName = boundTemplate?.name,
                        templateType = boundTemplate?.type,
                        isTemplateMissingImage = missingImg,
                    )

                ManualSendDecision.ALLOWED ->
                    SingleSendDialogState.ConfirmSend(
                        target = target,
                        templateName = boundTemplate?.name,
                        templateType = boundTemplate?.type,
                        isTemplateMissingImage = missingImg,
                    )
            }
            localControls.update { it.copy(singleSendDialog = nextDialog) }
        }
    }

    fun updateSingleSendOverrideText(text: String) {
        localControls.update { state ->
            val updated = when (val dlg = state.singleSendDialog) {
                is SingleSendDialogState.ConfirmAlreadySucceeded -> dlg.copy(overrideText = text)
                is SingleSendDialogState.ConfirmSend -> dlg.copy(overrideText = text)
                else -> dlg
            }
            state.copy(singleSendDialog = updated)
        }
    }

    fun dismissSingleSendDialog() {
        localControls.update { it.copy(singleSendDialog = SingleSendDialogState.None) }
    }

    fun confirmSingleSend() {
        if (singleSendConfirmation?.isActive == true) return
        val dialog = localControls.value.singleSendDialog
        val (target, rawOverrideText) = when (dialog) {
            is SingleSendDialogState.ConfirmAlreadySucceeded -> dialog.target to dialog.overrideText
            is SingleSendDialogState.ConfirmSend -> dialog.target to dialog.overrideText
            is SingleSendDialogState.Blocked,
            SingleSendDialogState.None,
            -> return
        }

        val forceResend = dialog is SingleSendDialogState.ConfirmAlreadySucceeded
        singleSendConfirmation = scope.launch {
            // 二次硬校验 SendGuard：即使在弹窗期间产生了未决任务，也绝不允许绕过发送
            val (rechecked, queuedBusinessDate) = withContext(ioDispatcher) {
                val account = repository.getAccount(accountId)
                val todayStr = computeBusinessDate(account?.timezone)
                val todayJobs = repository.listJobsForTargetDate(accountId, target.id, todayStr)
                SendGuard.checkManualSend(todayJobs) to todayStr
            }

            if (rechecked == ManualSendDecision.BLOCKED_UNKNOWN_OR_INFLIGHT) {
                localControls.update {
                    it.copy(
                        singleSendDialog = SingleSendDialogState.Blocked(
                            targetId = target.id,
                            targetName = target.nicknameSnapshot,
                            message = "请先在『今日』首页核对未知发送结果或等待进行中任务结束",
                        ),
                    )
                }
                return@launch
            }

            val overrideText = rawOverrideText.trim().takeIf { it.isNotEmpty() }
            if (overrideText == null && target.templateId == null) {
                localControls.update {
                    it.copy(feedbackMessage = "该好友未绑定模板，请输入临时测试文本后再发送")
                }
                return@launch
            }

            val submitted = executionGateway.submitSingleSend(
                targetId = target.id,
                overrideText = overrideText,
                accountId = accountId,
                requestId = UUID.randomUUID().toString(),
                queuedBusinessDate = queuedBusinessDate,
                forceResend = forceResend,
            )
            localControls.update {
                it.copy(
                    singleSendDialog = SingleSendDialogState.None,
                    feedbackMessage = if (submitted != null) {
                        "已提交单发测试，请稍候查看发送结果"
                    } else {
                        "无法启动前台发送服务，请检查通知与后台运行权限"
                    },
                )
            }
        }
    }

    fun clearFeedbackMessage() {
        localControls.update { it.copy(feedbackMessage = null) }
    }

    private fun recordSnapshotOfficialSparkLitIfToday(
        accountTimezone: String?,
        scannedAtEpochMs: Long?,
        updates: Map<String, Boolean?>,
    ) {
        val store = officialSparkLitStore ?: return
        if (updates.isEmpty()) return
        val now = nowInstant()
        val todayStr = computeBusinessDate(accountTimezone, now)
        val effectiveScannedAt = scannedAtEpochMs ?: now.toEpochMilli()
        val snapshotDate = computeBusinessDate(accountTimezone, Instant.ofEpochMilli(effectiveScannedAt))
        if (snapshotDate != todayStr) return
        store.recordScanResults(
            accountId = accountId,
            businessDate = todayStr,
            updates = updates,
            scannedAtEpochMs = effectiveScannedAt,
        )
    }

    private fun computeBusinessDate(
        timezone: String?,
        instant: Instant = nowInstant(),
    ): String {
        val zoneId = DailySchedulePlanner.resolveZoneId(timezone)
        return ZonedDateTime.ofInstant(instant, zoneId).toLocalDate().toString()
    }

    private fun millisUntilNextBusinessDate(timezone: String?): Long {
        val zoneId = DailySchedulePlanner.resolveZoneId(timezone)
        val now = nowInstant()
        val nextMidnight = ZonedDateTime.ofInstant(now, zoneId).toLocalDate().plusDays(1).atStartOfDay(zoneId).toInstant()
        return (Duration.between(now, nextMidnight).toMillis() + MIDNIGHT_ROLLOVER_BUFFER_MS)
            .coerceAtLeast(1_000L)
    }

    private fun checkIdentityConflict(
        existing: ContractTargetEntity,
        pUserId: String?,
        pConvId: String?,
    ): String? {
        if (pUserId != null && existing.platformUserId != null && existing.platformUserId != pUserId) {
            return "稳定用户身份与已有记录不一致，已跳过导入"
        }
        if (pConvId != null && existing.platformConversationId != null && existing.platformConversationId != pConvId) {
            return "稳定群会话身份与已有记录不一致，已跳过导入"
        }
        if (pUserId != null && existing.platformConversationId != null) {
            return "用户身份与已有群会话记录冲突，已跳过导入"
        }
        if (pConvId != null && existing.platformUserId != null) {
            return "群会话身份与已有好友记录冲突，已跳过导入"
        }
        return null
    }

    private fun resolveTodayStatusLabel(
        targetJobs: List<SendJobEntity>,
        enabled: Boolean,
        officialSparkLitToday: Boolean?,
    ): String? {
        val latest = targetJobs.maxByOrNull { it.updatedAt }
        return when {
            SendGuard.hasBlockingUnknownOrInflight(targetJobs) -> {
                if (targetJobs.any { it.status == JobStatus.UNKNOWN_REQUIRES_REVIEW }) {
                    "今日待核对"
                } else {
                    "今日发送中"
                }
            }
            latest?.status == JobStatus.SUCCEEDED -> "今日已发送"
            latest?.status == JobStatus.CANCELLED -> "今日已取消"
            latest?.status == JobStatus.FAILED_TERMINAL -> "今日终态失败"
            latest?.status == JobStatus.FAILED_RETRYABLE -> "今日待重试"
            !enabled -> "已暂停"
            officialSparkLitToday == true -> "抖音今日已亮"
            else -> null
        }
    }

    companion object {
        private val scanSubmissionScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private const val DEFAULT_SPARK_TEMPLATE_NAME = "续火花"
        private val STRICT_HHMM_REGEX = Regex("""^\d{2}:\d{2}$""")

        /**
         * 为扫描导入与手工新增解析默认绑定的发送模板：
         * 优先内置「续火花」表情模板（含多账号作用域 ID 与同名表情模板），其次首个启用的表情模板，再其次首个启用模板。
         */
        fun resolvePreferredDefaultTemplateId(
            templates: List<MessageTemplateEntity>,
        ): String? {
            val enabled = templates.filter { it.enabled }
            if (enabled.isEmpty()) return null
            return enabled.firstOrNull {
                it.id == DEFAULT_STICKER_SPARK_TEMPLATE_ID ||
                    it.id.endsWith(":$DEFAULT_STICKER_SPARK_TEMPLATE_ID")
            }?.id
                ?: enabled.firstOrNull {
                    it.type == TemplateType.STICKER && it.name.trim() == DEFAULT_SPARK_TEMPLATE_NAME
                }?.id
                ?: enabled.firstOrNull { it.type == TemplateType.STICKER }?.id
                ?: enabled.firstOrNull()?.id
        }

        internal fun resolveEffectiveReconcileTemplateId(
            templates: List<MessageTemplateEntity>,
            explicitlySet: Boolean,
            explicitTemplateId: String?,
        ): String? {
            if (!explicitlySet) {
                return resolvePreferredDefaultTemplateId(templates)
            }
            if (explicitTemplateId == null) return null
            return if (templates.any { it.id == explicitTemplateId }) {
                explicitTemplateId
            } else {
                resolvePreferredDefaultTemplateId(templates)
            }
        }

        fun isValidHhmm(raw: String): Boolean {
            if (!STRICT_HHMM_REGEX.matches(raw)) return false
            val hour = raw.substring(0, 2).toIntOrNull() ?: return false
            val minute = raw.substring(3, 5).toIntOrNull() ?: return false
            return hour in 0..23 && minute in 0..59
        }

        fun hasSparkPayload(candidate: ScannedChatCandidate): Boolean =
            ScanReconciliationBuilder.hasOfficialSpark(candidate)

        internal fun candidateKey(candidate: ScannedChatCandidate): String =
            buildString {
                append(candidate.displayName)
                append('\u0000')
                append(candidate.conversationType)
                append('\u0000')
                append(candidate.platformUserId.orEmpty())
                append('\u0000')
                append(candidate.platformConversationId.orEmpty())
            }

        internal fun snapshotIdentityKey(snapshot: ScanReconciliationSnapshot): String =
            "${snapshot.scanRunId}:${snapshot.scannedAtEpochMs}"

        private const val MIDNIGHT_ROLLOVER_BUFFER_MS = 250L

        fun factory(
            context: Context,
            database: FlameDatabase,
            scheduleCoordinator: ScheduleCoordinator,
            accountId: String = DEFAULT_ACCOUNT_ID,
            imageStore: TemplateImageStorage = AndroidTemplateImageStore(context),
            officialSparkLitStore: OfficialSparkLitStore? = OfficialSparkLitStore.globalOrNull(),
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return TargetsViewModel(
                    repository = RoomTargetsRepository(database),
                    currentAccountId = (context.applicationContext as FlameApplication)
                        .container.activeAccountStore::currentAccountId,
                    executionGateway = AndroidTargetExecutionGateway(context),
                    scheduleGateway = AndroidTargetScheduleGateway(scheduleCoordinator),
                    accountId = accountId,
                    imageStore = imageStore,
                    officialSparkLitStore = officialSparkLitStore,
                ) as T
            }
        }
    }
}

private fun ContractTargetEntity.hasBoundIdentity(): Boolean =
    when (conversationType) {
        "group" -> !platformConversationId.isNullOrBlank()
        else -> !platformUserId.isNullOrBlank() || !platformConversationId.isNullOrBlank()
    }
