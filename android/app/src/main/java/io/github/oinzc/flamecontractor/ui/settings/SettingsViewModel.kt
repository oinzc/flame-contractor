package io.github.oinzc.flamecontractor.ui.settings

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.room.withTransaction
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.webkit.WebViewCompat
import io.github.oinzc.flamecontractor.core.backup.BackupArchivePayload
import io.github.oinzc.flamecontractor.core.backup.BackupCodec
import io.github.oinzc.flamecontractor.core.backup.BackupImportReport
import io.github.oinzc.flamecontractor.core.backup.BackupInspection
import io.github.oinzc.flamecontractor.core.backup.BackupManager
import io.github.oinzc.flamecontractor.core.backup.BackupZipExportResult
import io.github.oinzc.flamecontractor.core.backup.RoomBackupStore
import io.github.oinzc.flamecontractor.core.diagnostics.DiagnosticLogStore
import io.github.oinzc.flamecontractor.core.diagnostics.SafetyNetHeartbeatSnapshot
import io.github.oinzc.flamecontractor.core.diagnostics.SafetyNetHeartbeatStore
import io.github.oinzc.flamecontractor.core.diagnostics.SystemBackgroundDiagnostics
import io.github.oinzc.flamecontractor.core.diagnostics.SystemBackgroundDiagnosticsCollector
import io.github.oinzc.flamecontractor.core.notify.BarkNotifier
import io.github.oinzc.flamecontractor.core.notify.BarkProbeResult
import io.github.oinzc.flamecontractor.core.notify.BarkUrlNormalizer
import io.github.oinzc.flamecontractor.core.notify.EncryptedSecretStore
import io.github.oinzc.flamecontractor.core.notify.NotifyLevel
import io.github.oinzc.flamecontractor.core.selectors.SelectorBundle
import io.github.oinzc.flamecontractor.core.selectors.SelectorBundleStore
import io.github.oinzc.flamecontractor.core.storage.AndroidTemplateImageStore
import io.github.oinzc.flamecontractor.core.storage.SchedulePreferencesStore
import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.data.db.ContractTargetEntity
import io.github.oinzc.flamecontractor.data.db.DEFAULT_ACCOUNT_ID
import io.github.oinzc.flamecontractor.data.db.FlameDatabase
import io.github.oinzc.flamecontractor.data.db.JobStatus
import io.github.oinzc.flamecontractor.data.db.ScanRunEntity
import io.github.oinzc.flamecontractor.data.db.SendAttemptEntity
import io.github.oinzc.flamecontractor.data.db.SendJobEntity
import io.github.oinzc.flamecontractor.domain.AccountHealthReducer
import io.github.oinzc.flamecontractor.execution.AccountExecutionSnapshot
import io.github.oinzc.flamecontractor.execution.ExecutionCommandKind
import io.github.oinzc.flamecontractor.execution.ExecutionForegroundService
import io.github.oinzc.flamecontractor.execution.ExecutionLiveState
import io.github.oinzc.flamecontractor.execution.ExecutionRuntimeBus
import io.github.oinzc.flamecontractor.execution.StructureProbeReport
import io.github.oinzc.flamecontractor.scheduler.AccountNetworkDeferStore
import io.github.oinzc.flamecontractor.scheduler.DailySchedulePlanner
import io.github.oinzc.flamecontractor.scheduler.ScheduleCoordinator
import io.github.oinzc.flamecontractor.scheduler.WakeSelfTestManager
import io.github.oinzc.flamecontractor.scheduler.WakeSelfTestRecord
import io.github.oinzc.flamecontractor.ui.components.FlameClockTime
import io.github.oinzc.flamecontractor.ui.components.ScheduleTriggerMode
import io.github.oinzc.flamecontractor.ui.components.normalizeWindowPairAfterEndChange
import io.github.oinzc.flamecontractor.ui.components.normalizeWindowPairAfterStartChange
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

interface SettingsAccountRepository {
    fun observeAccount(accountId: String = DEFAULT_ACCOUNT_ID): Flow<AccountEntity?>
    suspend fun getAccount(accountId: String = DEFAULT_ACCOUNT_ID): AccountEntity?
    suspend fun updateAccount(account: AccountEntity)
    suspend fun updateScheduleConfig(
        accountId: String,
        enabled: Boolean,
        sendWindowStart: String,
        sendWindowEnd: String,
        sendTimeHhmm: String?,
        jitterMaxMinutes: Int,
        cooldownMinSec: Int,
        cooldownMaxSec: Int,
        updatedAt: Long,
    ) {
        val latest = getAccount(accountId) ?: error("账号不存在")
        updateAccount(latest.copy(enabled = enabled, sendWindowStart = sendWindowStart, sendWindowEnd = sendWindowEnd, sendTimeHhmm = sendTimeHhmm, jitterMaxMinutes = jitterMaxMinutes, cooldownMinSec = cooldownMinSec, cooldownMaxSec = cooldownMaxSec, updatedAt = updatedAt))
    }
    suspend fun updateAutoScanConfig(
        accountId: String,
        autoScanEnabled: Boolean,
        autoScanIntervalHours: Int,
        updatedAt: Long,
    ) {
        val latest = getAccount(accountId) ?: error("账号不存在")
        updateAccount(latest.copy(autoScanEnabled = autoScanEnabled, autoScanIntervalHours = autoScanIntervalHours, updatedAt = updatedAt))
    }
    suspend fun updateScheduleAndAutoScanConfig(
        accountId: String,
        enabled: Boolean,
        sendWindowStart: String,
        sendWindowEnd: String,
        sendTimeHhmm: String?,
        jitterMaxMinutes: Int,
        cooldownMinSec: Int,
        cooldownMaxSec: Int,
        autoScanEnabled: Boolean,
        autoScanIntervalHours: Int,
        updatedAt: Long,
    ) {
        val latest = getAccount(accountId) ?: error("账号不存在")
        updateAccount(latest.copy(enabled = enabled, sendWindowStart = sendWindowStart, sendWindowEnd = sendWindowEnd, sendTimeHhmm = sendTimeHhmm, jitterMaxMinutes = jitterMaxMinutes, cooldownMinSec = cooldownMinSec, cooldownMaxSec = cooldownMaxSec, autoScanEnabled = autoScanEnabled, autoScanIntervalHours = autoScanIntervalHours, updatedAt = updatedAt))
    }
    suspend fun recoverDomBrokenStatus(accountId: String, updatedAt: Long): AccountEntity? {
        val latest = getAccount(accountId) ?: return null
        if (latest.status != AccountStatus.DOM_BROKEN) return null
        val next = AccountHealthReducer.recoverFromDomBroken(latest, updatedAt)
        updateAccount(next)
        return next
    }
    suspend fun countActiveTargets(accountId: String = DEFAULT_ACCOUNT_ID): Int
    suspend fun listActiveTargets(accountId: String = DEFAULT_ACCOUNT_ID): List<ContractTargetEntity>
    suspend fun listJobsForDate(accountId: String, businessDate: String): List<SendJobEntity>
    suspend fun listRecentAttempts(accountId: String, limit: Int = 50): List<SendAttemptEntity>
    suspend fun getLatestAutoScanRun(accountId: String = DEFAULT_ACCOUNT_ID): ScanRunEntity? = null
    fun observeLatestAutoScanRun(accountId: String = DEFAULT_ACCOUNT_ID): Flow<ScanRunEntity?> = flowOf(null)
    fun observeEnabledTargetCount(accountId: String = DEFAULT_ACCOUNT_ID): Flow<Int> = flowOf(0)
    suspend fun countAccounts(): Int = 1
    suspend fun listAllAccounts(): List<AccountEntity> = emptyList()
}

interface SettingsScheduleGateway {
    suspend fun rescheduleAll(): Instant?
    suspend fun inspectNextScheduledWakeAt(accountId: String = DEFAULT_ACCOUNT_ID): Instant? = null
    suspend fun inspectNextAutoScanAt(accountId: String = DEFAULT_ACCOUNT_ID): Instant? = null
}

interface SettingsBackupGateway {
    suspend fun exportBackupJson(): String
    suspend fun exportBackupZip(outputStream: OutputStream): BackupZipExportResult {
        throw UnsupportedOperationException("当前备份网关不支持 ZIP 完整归档导出")
    }
    fun inspectBackup(rawJson: String): BackupInspection
    fun inspectBackupPayload(payload: BackupArchivePayload): BackupInspection =
        inspectBackup(payload.rawJson)
    suspend fun importBackup(
        rawJson: String,
        selectedSourceAccountId: String,
        includeHistory: Boolean,
    ): BackupImportReport
    suspend fun importBackupPayload(
        payload: BackupArchivePayload,
        selectedSourceAccountId: String,
        includeHistory: Boolean,
    ): BackupImportReport = importBackup(
        rawJson = payload.rawJson,
        selectedSourceAccountId = selectedSourceAccountId,
        includeHistory = includeHistory,
    )
}

interface SettingsSelectorGateway {
    fun digest(): String
    fun hasOverrides(): Boolean
    fun basePrettyJson(): String
    fun editableOverridesPrettyJson(): String
    fun saveOverrides(rawJson: String): SelectorBundle
    fun clearOverrides(): SelectorBundle
}

interface SettingsBarkGateway {
    fun readMaskedBarkUrl(): String?
    fun readRawBarkUrl(): String?
    fun hasBarkUrl(): Boolean
    fun saveBarkUrl(normalizedUrl: String?)
    suspend fun probe(
        title: String,
        body: String,
        level: NotifyLevel = NotifyLevel.ACTIVE,
    ): BarkProbeResult
}

interface SettingsProbeGateway {
    val probeReports: Flow<StructureProbeReport?>
    val runtimeRunning: Flow<Boolean>
    val runtimeMessage: Flow<String?>
    fun triggerStructureProbe(): Boolean
    fun clearLatestProbeReport()
}

interface SettingsSurvivalGateway {
    fun inspect(): RomSurvivalSnapshot
    fun setAutostartConfirmed(confirmed: Boolean)
}

interface SettingsDiagnosticsEnvProvider {
    fun appVersionName(): String
    fun appVersionCode(): Long
    fun androidSdkInt(): Int
    fun androidRelease(): String
    fun webViewVersion(): String?
    fun deviceManufacturer(): String = ""
    fun deviceBrand(): String = ""
    fun deviceModel(): String = ""
    fun romDisplay(): String? = null
}

data class SettingsUiState(
    val isLoading: Boolean = true,
    val accountDisplayName: String = "",
    val accountStatus: AccountStatus = AccountStatus.PENDING_LOGIN,
    val accountTimezone: String = java.time.ZoneId.systemDefault().id,
    val enabledTargetCount: Int = 0,
    val enabledInput: Boolean = true,
    val skipScheduledOfficialLitInput: Boolean = false,
    val sendWindowStartInput: String = "20:00",
    val sendWindowEndInput: String = "22:00",
    val sendTimeHhmmInput: String = "",
    val scheduleTriggerMode: ScheduleTriggerMode = ScheduleTriggerMode.WINDOW,
    val fixedTimeDraftInput: String = "20:30",
    val jitterMaxMinutesInput: String = "15",
    val cooldownMinSecInput: String = "3",
    val cooldownMaxSecInput: String = "8",
    val hasUnsavedScheduleChanges: Boolean = false,
    val isSavingSchedule: Boolean = false,
    val scheduleError: String? = null,
    val scheduleWarning: String? = null,
    val scheduleMessage: String? = null,
    val nextScheduledWakeText: String? = null,

    val autoScanEnabledInput: Boolean = true,
    val autoScanIntervalHoursInput: String = "24",
    val hasUnsavedAutoScanChanges: Boolean = false,
    val isSavingAutoScan: Boolean = false,
    val autoScanError: String? = null,
    val autoScanWarning: String? = null,
    val autoScanMessage: String? = null,
    val latestAutoScanRun: ScanRunEntity? = null,
    val nextAutoScanTimeText: String? = null,

    val isExportingBackup: Boolean = false,
    val isInspectingBackup: Boolean = false,
    val isImportingBackup: Boolean = false,
    val showBackupPreviewDialog: Boolean = false,
    val backupInspection: BackupInspection? = null,
    val selectedBackupAccountId: String? = null,
    val includeBackupHistory: Boolean = true,
    val lastBackupImportReport: BackupImportReport? = null,
    val backupError: String? = null,
    val backupMessage: String? = null,

    val barkConfigured: Boolean = false,
    val maskedBarkUrl: String? = null,
    val barkInputText: String = "",
    val isSavingBark: Boolean = false,
    val isProbingBark: Boolean = false,
    val barkError: String? = null,
    val barkMessage: String? = null,

    val survivalSnapshot: RomSurvivalSnapshot = RomSurvivalChecker.buildSnapshot(
        checkedAtEpochMs = 0L,
        isXiaomiOrHyperOs = false,
        manufacturer = "Android",
        notificationsGranted = false,
        batteryOptimizationIgnored = false,
        exactAlarmAllowed = false,
        autostartGuidanceConfirmed = false,
    ),

    val selectorDigest: String = "",
    val hasSelectorOverrides: Boolean = false,
    val showOverrideDialog: Boolean = false,
    val overrideJsonInput: String = "{}",
    val overrideBaselineReferenceJson: String = "",
    val isSavingOverrides: Boolean = false,
    val overrideError: String? = null,
    val selectorMessage: String? = null,

    val isProbeRunning: Boolean = false,
    val probeRuntimeMessage: String? = null,
    val latestProbeReport: StructureProbeReport? = null,
    val showProbeDialog: Boolean = false,
    val domRecoveryMessage: String? = null,

    val isBuildingDiagnostics: Boolean = false,
    val showDiagnosticsDialog: Boolean = false,
    val diagnosticsReport: SanitizedDiagnosticsReport? = null,
    val diagnosticsError: String? = null,

    val wakeSelfTestRecord: WakeSelfTestRecord? = null,
    val isWakeSelfTestBusy: Boolean = false,
    val wakeSelfTestError: String? = null,
) {
    val isSavingSchedulePage: Boolean get() = isSavingSchedule || isSavingAutoScan
    val hasAnyUnsavedSchedulePageChanges: Boolean get() = hasUnsavedScheduleChanges || hasUnsavedAutoScanChanges
}

class SettingsViewModel(
    private val accountRepo: SettingsAccountRepository,
    private val scheduleGateway: SettingsScheduleGateway,
    private val selectorGateway: SettingsSelectorGateway,
    private val barkGateway: SettingsBarkGateway,
    private val probeGateway: SettingsProbeGateway,
    private val survivalGateway: SettingsSurvivalGateway,
    private val envProvider: SettingsDiagnosticsEnvProvider,
    private val backupGateway: SettingsBackupGateway,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val accountId: String = DEFAULT_ACCOUNT_ID,
    coroutineScope: CoroutineScope? = null,
    private val runtimeLogLinesProvider: () -> List<String> = {
        DiagnosticLogStore.globalOrNull()?.recentLines(DIAGNOSTICS_LOG_LINE_LIMIT).orEmpty()
    },
    private val recentSkipSummaryProvider: () -> String? = {
        ExecutionRuntimeBus.currentAccount(accountId).lastReceipt?.skipSummary
    },
    private val schedulePreferencesStore: SchedulePreferencesStore? = SchedulePreferencesStore.globalOrNull(),
    private val accountNetworkDeferStore: AccountNetworkDeferStore? = AccountNetworkDeferStore.globalOrNull(),
    private val wakeSelfTestManager: WakeSelfTestManager? = null,
    private val systemDiagnosticsProvider: () -> SystemBackgroundDiagnostics? = { null },
    private val safetyNetHeartbeatProvider: () -> SafetyNetHeartbeatSnapshot? = { null },
    private val wasForceStoppedProvider: () -> Boolean? = {
        SystemBackgroundDiagnosticsCollector.wasForceStoppedOnLastStart
    },
    private val isExecutionRunningProvider: () -> Boolean = {
        ExecutionRuntimeBus.snapshot.value.summary.hasAnyActiveOrQueued
    },
) : ViewModel() {

    private val scope: CoroutineScope = coroutineScope ?: viewModelScope
    private val reconcileWakeSelfTestInFlight = AtomicBoolean(false)

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private var refreshPlanJob: kotlinx.coroutines.Job? = null
    private var scheduleDraftVersion = 0L
    private var autoScanDraftVersion = 0L
    private var persistedScheduleBaseline: ScheduleDraft? = null
    private var persistedAutoScanBaseline: AutoScanDraft? = null
    private var scheduleFormDirty = false
    private var autoScanFormDirty = false
    private var pendingBackupPayload: BackupArchivePayload? = null
    private var initialProbeSeen = false
    private var initialProbeReportRef: StructureProbeReport? = null
    private var awaitingProbeResult = false
    private var lastHandledProbeReportRef: StructureProbeReport? = null

    init {
        loadInitialSnapshot()
        observeAccountChanges()
        observeEnabledTargetCount()
        observeLatestAutoScanRun()
        observeProbeStream()
        observeWakeSelfTest()
    }

    private fun observeWakeSelfTest() {
        val manager = wakeSelfTestManager ?: return
        scope.launch {
            manager.record.collect { record ->
                _uiState.update { it.copy(wakeSelfTestRecord = record) }
            }
        }
    }

    private fun loadInitialSnapshot() {
        scope.launch {
            val loaded = withContext(ioDispatcher) {
                val survival = survivalGateway.inspect()
                val wakeRecord = runCatching {
                    wakeSelfTestManager?.inspectAndReconcile(
                        nowEpochMs = clockMillis(),
                        wasForceStopped = wasForceStoppedProvider(),
                        observedInForeground = true,
                    )
                }.getOrElse {
                    runCatching { wakeSelfTestManager?.snapshot() }.getOrNull()
                }
                val digest = selectorGateway.digest()
                val hasOverrides = selectorGateway.hasOverrides()
                val baseRef = selectorGateway.basePrettyJson()
                val maskedBark = barkGateway.readMaskedBarkUrl()
                val hasBark = barkGateway.hasBarkUrl()
                InitialSnapshot(
                    survival = survival,
                    wakeSelfTestRecord = wakeRecord,
                    digest = digest,
                    hasOverrides = hasOverrides,
                    baseReferenceJson = baseRef,
                    maskedBark = maskedBark,
                    hasBark = hasBark,
                )
            }
            _uiState.update { state ->
                state.copy(
                    isLoading = false,
                    survivalSnapshot = loaded.survival,
                    wakeSelfTestRecord = loaded.wakeSelfTestRecord ?: state.wakeSelfTestRecord,
                    selectorDigest = loaded.digest,
                    hasSelectorOverrides = loaded.hasOverrides,
                    overrideBaselineReferenceJson = loaded.baseReferenceJson,
                    barkConfigured = loaded.hasBark,
                    maskedBarkUrl = loaded.maskedBark,
                    barkInputText = if (state.barkInputText.isEmpty()) {
                        loaded.maskedBark.orEmpty()
                    } else {
                        state.barkInputText
                    },
                )
            }
        }
    }

    private fun observeAccountChanges() {
        scope.launch {
            accountRepo.observeAccount(accountId).collect { account ->
                if (account == null) return@collect
                persistedScheduleBaseline = scheduleBaseline(account)
                persistedAutoScanBaseline = AutoScanDraft(account.autoScanEnabled, account.autoScanIntervalHours.toString())
                _uiState.update { state ->
                    var next = state.copy(isLoading = false, accountDisplayName = account.displayName,
                        accountStatus = account.status, accountTimezone = account.timezone)
                    if (!scheduleFormDirty && !state.isSavingSchedule) next = applyScheduleBaseline(next)
                    if (!autoScanFormDirty && !state.isSavingAutoScan) next = applyAutoScanBaseline(next)
                    recomputeDirty(next)
                }
                // Do not block baseline/form reconciliation on planner IO. A newer account emission
                // cancels the previous inspection so an old result cannot replace the current plan.
                refreshPlanJob?.cancel()
                refreshPlanJob = scope.launch {
                    val (wake, scan) = withContext(ioDispatcher) {
                        runCatching { scheduleGateway.inspectNextScheduledWakeAt(accountId) }.getOrNull() to
                            runCatching { scheduleGateway.inspectNextAutoScanAt(accountId) }.getOrNull()
                    }
                    _uiState.update { it.copy(
                        nextScheduledWakeText = wake?.let { at -> formatInstantHhmm(at, account.timezone) },
                        nextAutoScanTimeText = scan?.let { at -> formatInstantHhmm(at, account.timezone) }) }
                }
            }
        }
    }

    private data class ScheduleDraft(
        val enabled: Boolean, val skipOfficialLit: Boolean, val start: String, val end: String,
        val fixed: String, val jitter: String, val cooldownMin: String, val cooldownMax: String,
    )
    private data class AutoScanDraft(val enabled: Boolean, val hours: String)

    private fun normalizedNumber(value: String): String = value.trim().toIntOrNull()?.toString() ?: value.trim()
    private fun scheduleDraft(state: SettingsUiState) = ScheduleDraft(
        state.enabledInput, state.skipScheduledOfficialLitInput, state.sendWindowStartInput.trim(),
        state.sendWindowEndInput.trim(), state.sendTimeHhmmInput.trim(), normalizedNumber(state.jitterMaxMinutesInput),
        normalizedNumber(state.cooldownMinSecInput), normalizedNumber(state.cooldownMaxSecInput))
    private fun autoScanDraft(state: SettingsUiState) = AutoScanDraft(state.autoScanEnabledInput,
        normalizedNumber(state.autoScanIntervalHoursInput))
    private fun scheduleBaseline(account: AccountEntity) = ScheduleDraft(account.enabled,
        schedulePreferencesStore?.isSkipOfficialLitToday(accountId) == true, account.sendWindowStart.trim(),
        account.sendWindowEnd.trim(), account.sendTimeHhmm?.trim().orEmpty(), account.jitterMaxMinutes.toString(),
        account.cooldownMinSec.toString(), account.cooldownMaxSec.toString())

    private fun recomputeDirty(state: SettingsUiState): SettingsUiState {
        scheduleFormDirty = persistedScheduleBaseline?.let { scheduleDraft(state) != it } ?: scheduleFormDirty
        autoScanFormDirty = persistedAutoScanBaseline?.let { autoScanDraft(state) != it } ?: autoScanFormDirty
        return state.copy(hasUnsavedScheduleChanges = scheduleFormDirty, hasUnsavedAutoScanChanges = autoScanFormDirty)
    }

    private fun updateScheduleDraft(transform: (SettingsUiState) -> SettingsUiState) {
        scheduleDraftVersion++
        scheduleFormDirty = true
        _uiState.update { recomputeDirty(transform(it).copy(scheduleError = null, scheduleWarning = null, scheduleMessage = null)) }
    }
    private fun updateAutoScanDraft(transform: (SettingsUiState) -> SettingsUiState) {
        autoScanDraftVersion++
        autoScanFormDirty = true
        _uiState.update { recomputeDirty(transform(it).copy(autoScanError = null, autoScanWarning = null, autoScanMessage = null)) }
    }
    private fun applyScheduleBaseline(state: SettingsUiState): SettingsUiState {
        val saved = persistedScheduleBaseline ?: return state
        return state.copy(enabledInput = saved.enabled, skipScheduledOfficialLitInput = saved.skipOfficialLit,
            sendWindowStartInput = saved.start, sendWindowEndInput = saved.end, sendTimeHhmmInput = saved.fixed,
            scheduleTriggerMode = if (saved.fixed.isEmpty()) ScheduleTriggerMode.WINDOW else ScheduleTriggerMode.FIXED_TIME,
            fixedTimeDraftInput = saved.fixed.ifEmpty { "20:30" }, jitterMaxMinutesInput = saved.jitter,
            cooldownMinSecInput = saved.cooldownMin, cooldownMaxSecInput = saved.cooldownMax)
    }
    private fun applyAutoScanBaseline(state: SettingsUiState): SettingsUiState {
        val saved = persistedAutoScanBaseline ?: return state
        return state.copy(autoScanEnabledInput = saved.enabled, autoScanIntervalHoursInput = saved.hours)
    }

    private fun observeEnabledTargetCount() {
        scope.launch {
            accountRepo.observeEnabledTargetCount(accountId)
                .distinctUntilChanged()
                .collect { count ->
                    _uiState.update { it.copy(enabledTargetCount = count) }
                }
        }
    }

    private fun observeLatestAutoScanRun() {
        scope.launch {
            accountRepo.observeLatestAutoScanRun(accountId).collect { scanRun ->
                val nextAutoScan = withContext(ioDispatcher) {
                    scheduleGateway.inspectNextAutoScanAt(accountId)
                }
                _uiState.update { state ->
                    state.copy(
                        latestAutoScanRun = scanRun,
                        nextAutoScanTimeText = nextAutoScan?.let { formatInstantHhmm(it, state.accountTimezone) },
                    )
                }
            }
        }
    }

    private fun observeProbeStream() {
        scope.launch {
            probeGateway.runtimeRunning.collect { running ->
                _uiState.update { it.copy(isProbeRunning = running) }
            }
        }
        scope.launch {
            probeGateway.runtimeMessage.collect { msg ->
                _uiState.update { it.copy(probeRuntimeMessage = msg) }
            }
        }
        scope.launch {
            probeGateway.probeReports.collect { report ->
                if (!initialProbeSeen) {
                    initialProbeSeen = true
                    initialProbeReportRef = report
                    if (!awaitingProbeResult) {
                        _uiState.update { it.copy(latestProbeReport = report) }
                        return@collect
                    }
                }

                if (report == null) {
                    _uiState.update { it.copy(latestProbeReport = null) }
                    return@collect
                }

                val isNewEmission = awaitingProbeResult ||
                    (report !== initialProbeReportRef && report !== lastHandledProbeReportRef)

                _uiState.update {
                    it.copy(
                        latestProbeReport = report,
                        isProbeRunning = if (isNewEmission) false else it.isProbeRunning,
                    )
                }

                if (isNewEmission) {
                    awaitingProbeResult = false
                    lastHandledProbeReportRef = report
                    if (report.coreSkeletonOk) {
                        recoverDomBrokenIfEligible(
                            reason = "网页结构体检核心骨架通过（只读体检），账号已恢复健康运行状态",
                        )
                    }
                }
            }
        }
    }

    fun onAccountEnabledChanged(enabled: Boolean) {
        updateScheduleDraft {
            it.copy(
                enabledInput = enabled,
                scheduleError = null,
                scheduleMessage = null,
            )
        }
    }

    fun onSkipScheduledOfficialLitChanged(enabled: Boolean) {
        updateScheduleDraft {
            it.copy(
                skipScheduledOfficialLitInput = enabled,
                scheduleError = null,
                scheduleMessage = null,
            )
        }
    }

    fun onSendWindowStartChanged(value: String) {
        updateScheduleDraft {
            it.copy(
                sendWindowStartInput = value,
                scheduleError = null,
                scheduleMessage = null,
            )
        }
    }

    fun onSendWindowEndChanged(value: String) {
        updateScheduleDraft {
            it.copy(
                sendWindowEndInput = value,
                scheduleError = null,
                scheduleMessage = null,
            )
        }
    }

    fun onSendTimeHhmmChanged(value: String) {
        val trimmed = value.trim()
        updateScheduleDraft {
            it.copy(
                sendTimeHhmmInput = value,
                scheduleTriggerMode = if (trimmed.isNotEmpty()) {
                    ScheduleTriggerMode.FIXED_TIME
                } else {
                    ScheduleTriggerMode.WINDOW
                },
                fixedTimeDraftInput = if (trimmed.isNotEmpty()) trimmed else it.fixedTimeDraftInput,
                scheduleError = null,
                scheduleMessage = null,
            )
        }
    }

    fun onScheduleTriggerModeChanged(mode: ScheduleTriggerMode) {
        updateScheduleDraft { current ->
            val nextFixedDraft = current.fixedTimeDraftInput.ifBlank { "20:30" }
            current.copy(
                scheduleTriggerMode = mode,
                fixedTimeDraftInput = nextFixedDraft,
                sendTimeHhmmInput = if (mode == ScheduleTriggerMode.FIXED_TIME) nextFixedDraft else "",
                scheduleError = null,
                scheduleMessage = null,
            )
        }
    }

    fun onWindowStartTimePicked(time: FlameClockTime) {
        updateScheduleDraft { current ->
            val currentEnd = FlameClockTime.parseOrDefault(current.sendWindowEndInput, FlameClockTime(22, 0))
            val (nextStart, nextEnd) = normalizeWindowPairAfterStartChange(time, currentEnd)
            current.copy(
                sendWindowStartInput = nextStart.toHhmm(),
                sendWindowEndInput = nextEnd.toHhmm(),
                scheduleError = null,
                scheduleMessage = null,
            )
        }
    }

    fun onWindowEndTimePicked(time: FlameClockTime) {
        updateScheduleDraft { current ->
            val currentStart = FlameClockTime.parseOrDefault(current.sendWindowStartInput, FlameClockTime(20, 0))
            val (nextStart, nextEnd) = normalizeWindowPairAfterEndChange(currentStart, time)
            current.copy(
                sendWindowStartInput = nextStart.toHhmm(),
                sendWindowEndInput = nextEnd.toHhmm(),
                scheduleError = null,
                scheduleMessage = null,
            )
        }
    }

    fun onFixedTimePicked(time: FlameClockTime) {
        val hhmm = time.toHhmm()
        updateScheduleDraft { current ->
            current.copy(
                scheduleTriggerMode = ScheduleTriggerMode.FIXED_TIME,
                fixedTimeDraftInput = hhmm,
                sendTimeHhmmInput = hhmm,
                scheduleError = null,
                scheduleMessage = null,
            )
        }
    }

    fun onJitterMinutesSelected(minutes: Int) {
        updateScheduleDraft {
            it.copy(
                jitterMaxMinutesInput = minutes.coerceIn(0, MAX_JITTER_MINUTES).toString(),
                scheduleError = null,
                scheduleMessage = null,
            )
        }
    }

    fun onCooldownRangeSelected(minSec: Int, maxSec: Int) {
        val safeMin = minSec.coerceIn(1, 60)
        val safeMax = maxSec.coerceIn(safeMin, 60)
        updateScheduleDraft {
            it.copy(
                cooldownMinSecInput = safeMin.toString(),
                cooldownMaxSecInput = safeMax.toString(),
                scheduleError = null,
                scheduleMessage = null,
            )
        }
    }

    fun onRestoreDefaultRhythm() {
        updateScheduleDraft {
            it.copy(
                jitterMaxMinutesInput = "15",
                cooldownMinSecInput = "3",
                cooldownMaxSecInput = "8",
                scheduleError = null,
                scheduleMessage = null,
            )
        }
    }

    fun onJitterMaxMinutesChanged(value: String) {
        updateScheduleDraft {
            it.copy(
                jitterMaxMinutesInput = value,
                scheduleError = null,
                scheduleMessage = null,
            )
        }
    }

    fun onCooldownMinSecChanged(value: String) {
        updateScheduleDraft {
            it.copy(
                cooldownMinSecInput = value,
                scheduleError = null,
                scheduleMessage = null,
            )
        }
    }

    fun onCooldownMaxSecChanged(value: String) {
        updateScheduleDraft {
            it.copy(
                cooldownMaxSecInput = value,
                scheduleError = null,
                scheduleMessage = null,
            )
        }
    }

    fun resetScheduleDraftFromSaved() = restoreSavedDrafts(schedule = true, autoScan = false)

    fun saveScheduleConfig() = saveSchedulePageChanges(schedule = true, autoScan = false)

    fun onAutoScanEnabledChanged(enabled: Boolean) {
        updateAutoScanDraft {
            it.copy(
                autoScanEnabledInput = enabled,
                autoScanError = null,
                autoScanMessage = null,
            )
        }
    }

    fun onAutoScanIntervalHoursChanged(value: String) {
        updateAutoScanDraft {
            it.copy(
                autoScanIntervalHoursInput = value,
                autoScanError = null,
                autoScanMessage = null,
            )
        }
    }

    fun selectAutoScanPresetHours(hours: Int) {
        updateAutoScanDraft {
            it.copy(
                autoScanIntervalHoursInput = hours.coerceIn(
                    MIN_AUTO_SCAN_INTERVAL_HOURS,
                    MAX_AUTO_SCAN_INTERVAL_HOURS,
                ).toString(),
                autoScanError = null,
                autoScanMessage = null,
            )
        }
    }

    fun stepAutoScanIntervalHours(delta: Int) {
        updateAutoScanDraft { current ->
            val base = current.autoScanIntervalHoursInput.trim().toIntOrNull() ?: 24
            val next = (base + delta).coerceIn(
                MIN_AUTO_SCAN_INTERVAL_HOURS,
                MAX_AUTO_SCAN_INTERVAL_HOURS,
            )
            current.copy(
                autoScanIntervalHoursInput = next.toString(),
                autoScanError = null,
                autoScanMessage = null,
            )
        }
    }

    fun resetAutoScanDraftFromSaved() = restoreSavedDrafts(schedule = false, autoScan = true)

    fun discardUnsavedSchedulePageChanges() = restoreSavedDrafts(schedule = true, autoScan = true)

    private fun restoreSavedDrafts(schedule: Boolean, autoScan: Boolean) {
        if (schedule) scheduleDraftVersion++
        if (autoScan) autoScanDraftVersion++
        val scheduleVersion = scheduleDraftVersion
        val scanVersion = autoScanDraftVersion
        fun restore() {
            _uiState.update { current ->
                var next = current
                if (schedule && scheduleDraftVersion == scheduleVersion) next = applyScheduleBaseline(next)
                    .copy(scheduleError = null, scheduleWarning = null, scheduleMessage = null)
                if (autoScan && autoScanDraftVersion == scanVersion) next = applyAutoScanBaseline(next)
                    .copy(autoScanError = null, autoScanWarning = null, autoScanMessage = null)
                recomputeDirty(next)
            }
        }
        if (persistedScheduleBaseline != null && persistedAutoScanBaseline != null) restore()
        else scope.launch {
            val saved = withContext(ioDispatcher) { accountRepo.getAccount(accountId) } ?: return@launch
            persistedScheduleBaseline = scheduleBaseline(saved)
            persistedAutoScanBaseline = AutoScanDraft(saved.autoScanEnabled, saved.autoScanIntervalHours.toString())
            restore()
        }
    }

    fun saveAutoScanConfig() = saveSchedulePageChanges(schedule = false, autoScan = true)

    fun saveAllPendingSchedulePageChanges(onComplete: ((Boolean) -> Unit)? = null) {
        val current = _uiState.value
        saveSchedulePageChanges(current.hasUnsavedScheduleChanges, current.hasUnsavedAutoScanChanges, onComplete)
    }

    private fun validateSchedule(draft: ScheduleDraft): String? {
        validateWindowInputs(draft.start, draft.end)?.let { return it }
        if (draft.fixed.isNotEmpty() && parseStrictLocalTime(draft.fixed) == null)
            return "固定发送时刻格式须为 HH:mm（00:00–23:59），留空则使用每日发送窗口"
        if (draft.jitter.toIntOrNull() !in 0..MAX_JITTER_MINUTES)
            return "抖动上限须为 0 至 $MAX_JITTER_MINUTES 分钟之间的整数"
        val min = draft.cooldownMin.toIntOrNull()
        val max = draft.cooldownMax.toIntOrNull()
        if (min == null || max == null || min < 1 || max < min)
            return "好友间冷却区间须为正整数，且最小秒数不大于最大秒数"
        return null
    }

    private fun saveSchedulePageChanges(schedule: Boolean, autoScan: Boolean, onComplete: ((Boolean) -> Unit)? = null) {
        if (!schedule && !autoScan) { onComplete?.invoke(true); return }
        val current = _uiState.value
        if (current.isSavingSchedulePage) { onComplete?.invoke(false); return }
        val draft = scheduleDraft(current)
        val scanDraft = autoScanDraft(current)
        val scheduleError = if (schedule) validateSchedule(draft) else null
        val scanError = if (autoScan && scanDraft.hours.toIntOrNull() !in MIN_AUTO_SCAN_INTERVAL_HOURS..MAX_AUTO_SCAN_INTERVAL_HOURS)
            "自动同步周期须为 $MIN_AUTO_SCAN_INTERVAL_HOURS 至 $MAX_AUTO_SCAN_INTERVAL_HOURS 小时之间的整数" else null
        if (scheduleError != null || scanError != null) {
            _uiState.update { it.copy(scheduleError = scheduleError, autoScanError = scanError,
                scheduleWarning = null, autoScanWarning = null, scheduleMessage = null, autoScanMessage = null) }
            onComplete?.invoke(false)
            return
        }
        val capturedScheduleVersion = scheduleDraftVersion
        val capturedAutoScanVersion = autoScanDraftVersion
        _uiState.update { it.copy(isSavingSchedule = schedule, isSavingAutoScan = autoScan,
            scheduleError = if (schedule) null else it.scheduleError,
            autoScanError = if (autoScan) null else it.autoScanError,
            scheduleWarning = if (schedule) null else it.scheduleWarning,
            autoScanWarning = if (autoScan) null else it.autoScanWarning,
            scheduleMessage = if (schedule) null else it.scheduleMessage,
            autoScanMessage = if (autoScan) null else it.autoScanMessage) }
        scope.launch {
            var persisted = false
            var completedSuccessfully = false
            try {
                withContext(ioDispatcher) {
                    val now = clockMillis()
                    when {
                        schedule && autoScan -> accountRepo.updateScheduleAndAutoScanConfig(accountId,
                            draft.enabled, draft.start, draft.end, draft.fixed.ifEmpty { null }, draft.jitter.toInt(),
                            draft.cooldownMin.toInt(), draft.cooldownMax.toInt(), scanDraft.enabled, scanDraft.hours.toInt(), now)
                        schedule -> accountRepo.updateScheduleConfig(accountId,
                            draft.enabled, draft.start, draft.end, draft.fixed.ifEmpty { null }, draft.jitter.toInt(),
                            draft.cooldownMin.toInt(), draft.cooldownMax.toInt(), now)
                        else -> accountRepo.updateAutoScanConfig(accountId, scanDraft.enabled, scanDraft.hours.toInt(), now)
                    }
                }
                // Commit the baseline before any fallible alarm/inspection work, while retaining newer edits.
                persisted = true
                if (schedule) persistedScheduleBaseline = draft
                if (autoScan) persistedAutoScanBaseline = scanDraft
                var preferenceFailure: Throwable? = null
                if (schedule) preferenceFailure = runCatching {
                    withContext(ioDispatcher) {
                        schedulePreferencesStore?.setSkipOfficialLitToday(accountId, draft.skipOfficialLit)
                    }
                }.exceptionOrNull()
                if (preferenceFailure != null) {
                    // The Room columns were saved, but this separate preference was not. Keep it dirty for retry.
                    persistedScheduleBaseline = draft.copy(skipOfficialLit = schedulePreferencesStore?.isSkipOfficialLitToday(accountId) == true)
                } else if (schedule) {
                    // Room can emit before the separate preference write finishes.
                    persistedScheduleBaseline = draft
                }
                _uiState.update { recomputeDirty(it) }
                val (alarmResult, wake, scan) = withContext(ioDispatcher) {
                    val alarm = runCatching { scheduleGateway.rescheduleAll() }
                    Triple(alarm, runCatching { scheduleGateway.inspectNextScheduledWakeAt(accountId) }.getOrNull(),
                        runCatching { scheduleGateway.inspectNextAutoScanAt(accountId) }.getOrNull())
                }
                _uiState.update { state ->
                    var next = state
                    if (schedule && capturedScheduleVersion == scheduleDraftVersion) next = applyScheduleBaseline(next)
                    if (autoScan && capturedAutoScanVersion == autoScanDraftVersion) next = applyAutoScanBaseline(next)
                    val warning = if (alarmResult.isFailure) "配置已保存，但刷新系统闹钟失败，请点击重试或重启应用" else null
                    recomputeDirty(next.copy(isSavingSchedule = false, isSavingAutoScan = false,
                        scheduleError = if (schedule && preferenceFailure != null) "调度配置已保存，但跳过策略保存失败，请重试" else next.scheduleError,
                        scheduleWarning = if (schedule) warning else next.scheduleWarning,
                        autoScanWarning = if (autoScan) warning else next.autoScanWarning,
                        scheduleMessage = if (schedule && capturedScheduleVersion == scheduleDraftVersion && warning == null && preferenceFailure == null) "已保存调度配置并刷新定时计划" else null,
                        autoScanMessage = if (autoScan && capturedAutoScanVersion == autoScanDraftVersion && warning == null) "已保存官方火花自动同步配置" else null,
                        nextScheduledWakeText = wake?.let { formatInstantHhmm(it, next.accountTimezone) },
                        nextAutoScanTimeText = scan?.let { formatInstantHhmm(it, next.accountTimezone) }))
                }
                completedSuccessfully = preferenceFailure == null
            } catch (ce: CancellationException) {
                throw ce
            } catch (exc: Throwable) {
                _uiState.update { recomputeDirty(it.copy(isSavingSchedule = false, isSavingAutoScan = false,
                    scheduleError = if (schedule && !persisted) "保存调度配置失败（${exc.javaClass.simpleName}）" else it.scheduleError,
                    autoScanError = if (autoScan && !persisted) "保存自动同步配置失败（${exc.javaClass.simpleName}）" else it.autoScanError)) }
                completedSuccessfully = persisted
            } finally {
                _uiState.update { it.copy(isSavingSchedule = false, isSavingAutoScan = false) }
            }
            onComplete?.invoke(completedSuccessfully)
        }
    }

    suspend fun prepareExportBackupJson(): String {
        _uiState.update {
            it.copy(
                isExportingBackup = true,
                backupError = null,
                backupMessage = null,
            )
        }
        return try {
            val json = withContext(ioDispatcher) {
                backupGateway.exportBackupJson()
            }
            _uiState.update { it.copy(isExportingBackup = false) }
            json
        } catch (ce: CancellationException) {
            _uiState.update { it.copy(isExportingBackup = false) }
            throw ce
        } catch (exc: Throwable) {
            _uiState.update {
                it.copy(
                    isExportingBackup = false,
                    backupError = "导出备份失败：${exc.message ?: exc.javaClass.simpleName}",
                )
            }
            throw exc
        }
    }

    suspend fun exportBackupZipToStream(outputStream: OutputStream): BackupZipExportResult {
        _uiState.update {
            it.copy(
                isExportingBackup = true,
                backupError = null,
                backupMessage = null,
            )
        }
        return try {
            val result = withContext(ioDispatcher) {
                backupGateway.exportBackupZip(outputStream)
            }
            _uiState.update { it.copy(isExportingBackup = false) }
            result
        } catch (ce: CancellationException) {
            _uiState.update { it.copy(isExportingBackup = false) }
            throw ce
        } catch (exc: Throwable) {
            _uiState.update {
                it.copy(
                    isExportingBackup = false,
                    backupError = "导出完整备份失败：${exc.message ?: exc.javaClass.simpleName}",
                )
            }
            throw exc
        }
    }

    fun onBackupExportCompleted() {
        _uiState.update {
            it.copy(
                isExportingBackup = false,
                backupError = null,
                backupMessage = "已导出脱敏 JSON 备份文件（不包含抖音登录态与 Bark 密钥）",
            )
        }
    }

    fun onBackupZipExportCompleted(result: BackupZipExportResult) {
        val message = when {
            result.bundledImageCount > 0 && result.skippedImageCount > 0 ->
                "已导出完整备份包 (.zip)，打包 ${result.bundledImageCount} 张模板图片（另有 ${result.skippedImageCount} 个缺图模板已跳过；不含抖音登录态与 Bark 密钥）"
            result.bundledImageCount > 0 ->
                "已导出完整备份包 (.zip)，含 ${result.bundledImageCount} 张模板图片（不含抖音登录态与 Bark 密钥）"
            result.skippedImageCount > 0 ->
                "已导出备份包 (.zip)，其中 ${result.skippedImageCount} 个图片模板因本地文件缺失未随包打包（不含抖音登录态与 Bark 密钥）"
            else ->
                "已导出完整备份包 (.zip，当前无本地图片模板；不含抖音登录态与 Bark 密钥)"
        }
        _uiState.update {
            it.copy(
                isExportingBackup = false,
                backupError = null,
                backupMessage = message,
            )
        }
    }

    fun onBackupExportFailed(message: String) {
        _uiState.update {
            it.copy(
                isExportingBackup = false,
                backupError = message,
                backupMessage = null,
            )
        }
    }

    fun onBackupReadFailed(message: String) {
        pendingBackupPayload = null
        _uiState.update {
            it.copy(
                isInspectingBackup = false,
                showBackupPreviewDialog = false,
                backupInspection = null,
                selectedBackupAccountId = null,
                backupError = message,
                backupMessage = null,
            )
        }
    }

    fun inspectBackupFile(rawJson: String) {
        inspectBackupPayload(
            BackupArchivePayload(
                rawJson = rawJson,
                bundledImagesByTemplateId = emptyMap(),
                isZipArchive = false,
            ),
        )
    }

    fun inspectBackupPayload(payload: BackupArchivePayload) {
        _uiState.update {
            it.copy(
                isInspectingBackup = true,
                backupError = null,
                backupMessage = null,
            )
        }
        scope.launch {
            try {
                val inspection = withContext(ioDispatcher) {
                    backupGateway.inspectBackupPayload(payload)
                }
                pendingBackupPayload = payload
                _uiState.update {
                    it.copy(
                        isInspectingBackup = false,
                        showBackupPreviewDialog = true,
                        backupInspection = inspection,
                        selectedBackupAccountId = inspection.accounts.firstOrNull()?.sourceId,
                        includeBackupHistory = true,
                        backupError = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (exc: Throwable) {
                pendingBackupPayload = null
                _uiState.update {
                    it.copy(
                        isInspectingBackup = false,
                        showBackupPreviewDialog = false,
                        backupInspection = null,
                        selectedBackupAccountId = null,
                        backupError = exc.message ?: "解析备份文件失败（${exc.javaClass.simpleName}）",
                    )
                }
            }
        }
    }

    fun onSelectBackupAccount(sourceAccountId: String) {
        _uiState.update { it.copy(selectedBackupAccountId = sourceAccountId, backupError = null) }
    }

    fun onIncludeBackupHistoryChanged(include: Boolean) {
        _uiState.update { it.copy(includeBackupHistory = include) }
    }

    fun dismissBackupPreviewDialog() {
        pendingBackupPayload = null
        _uiState.update {
            it.copy(
                showBackupPreviewDialog = false,
                backupInspection = null,
                selectedBackupAccountId = null,
            )
        }
    }

    fun confirmImportBackup(
        expectedAccountId: String? = null,
        expectedIncludeHistory: Boolean? = null,
    ) {
        val payload = pendingBackupPayload
        val stateSnapshot = _uiState.value
        val selectedAccountId = stateSnapshot.selectedBackupAccountId
        if (
            (expectedAccountId != null && selectedAccountId != expectedAccountId) ||
            (expectedIncludeHistory != null && stateSnapshot.includeBackupHistory != expectedIncludeHistory)
        ) {
            return
        }
        if (payload == null || payload.rawJson.isEmpty() || selectedAccountId.isNullOrBlank()) {
            _uiState.update {
                it.copy(
                    showBackupPreviewDialog = false,
                    backupError = "请先选择有效的备份文件与源账号",
                )
            }
            return
        }

        val includeHistory = stateSnapshot.includeBackupHistory
        _uiState.update {
            it.copy(
                isImportingBackup = true,
                backupError = null,
                backupMessage = null,
            )
        }
        scope.launch {
            try {
                val (report, refreshedAccount, nextAutoScan) = withContext(ioDispatcher) {
                    val importReport = backupGateway.importBackupPayload(
                        payload = payload,
                        selectedSourceAccountId = selectedAccountId,
                        includeHistory = includeHistory,
                    )
                    val latestAcc = accountRepo.getAccount(accountId)
                    val nextScan = scheduleGateway.inspectNextAutoScanAt(accountId)
                    Triple(importReport, latestAcc, nextScan)
                }

                pendingBackupPayload = null
                scheduleFormDirty = false
                autoScanFormDirty = false

                _uiState.update { state ->
                    val timezone = refreshedAccount?.timezone ?: state.accountTimezone
                    val nextScanText = nextAutoScan?.let { formatInstantHhmm(it, timezone) }
                    var updated = state.copy(
                        isImportingBackup = false,
                        showBackupPreviewDialog = false,
                        backupInspection = null,
                        selectedBackupAccountId = null,
                        lastBackupImportReport = report,
                        backupError = null,
                        backupMessage = formatBackupImportMessage(report),
                        nextAutoScanTimeText = nextScanText,
                    )
                    if (refreshedAccount != null) {
                        updated = updated.copy(
                            accountDisplayName = refreshedAccount.displayName,
                            accountStatus = refreshedAccount.status,
                            accountTimezone = refreshedAccount.timezone,
                            enabledInput = refreshedAccount.enabled,
                            sendWindowStartInput = refreshedAccount.sendWindowStart,
                            sendWindowEndInput = refreshedAccount.sendWindowEnd,
                            sendTimeHhmmInput = refreshedAccount.sendTimeHhmm.orEmpty(),
                            jitterMaxMinutesInput = refreshedAccount.jitterMaxMinutes.toString(),
                            cooldownMinSecInput = refreshedAccount.cooldownMinSec.toString(),
                            cooldownMaxSecInput = refreshedAccount.cooldownMaxSec.toString(),
                            hasUnsavedScheduleChanges = false,
                            autoScanEnabledInput = refreshedAccount.autoScanEnabled,
                            autoScanIntervalHoursInput = refreshedAccount.autoScanIntervalHours.toString(),
                            hasUnsavedAutoScanChanges = false,
                        )
                    }
                    updated
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (exc: Throwable) {
                pendingBackupPayload = null
                _uiState.update {
                    it.copy(
                        isImportingBackup = false,
                        showBackupPreviewDialog = false,
                        backupInspection = null,
                        selectedBackupAccountId = null,
                        backupError = "导入备份失败：${exc.message ?: exc.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    fun clearBackupFeedback() {
        _uiState.update {
            it.copy(
                backupError = null,
                backupMessage = null,
            )
        }
    }

    private fun formatBackupImportMessage(report: BackupImportReport): String = buildString {
        append("已从「${report.sourceAccountName}」导入：")
        append("模板 +${report.templatesInserted}/更新${report.templatesUpdated}，")
        append("好友 +${report.targetsInserted}/更新${report.targetsUpdated}，")
        append("任务 +${report.jobsInserted}/更新${report.jobsUpdated}")
        if (report.restoredImagesCount > 0) {
            append("；已恢复 ${report.restoredImagesCount} 张模板图片")
        }
        if (report.missingImageTemplateCount > 0) {
            append("；已保留 ${report.missingImageTemplateCount} 个图片模板及好友绑定，请前往「模板」页补选本地图片")
        }
        if (report.skippedProtectedJobs > 0) {
            append("；保留 ${report.skippedProtectedJobs} 条受保护本地任务")
        }
    }

    fun onBarkInputChanged(value: String) {
        _uiState.update {
            it.copy(
                barkInputText = value,
                barkError = null,
                barkMessage = null,
            )
        }
    }

    fun saveBarkConfig() {
        val current = _uiState.value
        val rawInput = current.barkInputText.trim()
        if (rawInput.isEmpty()) {
            _uiState.update {
                it.copy(
                    barkError = "请先输入 Bark 推送地址或粘贴 Bark App 复制的 curl 命令",
                    barkMessage = null,
                )
            }
            return
        }

        if (current.barkConfigured && rawInput == current.maskedBarkUrl) {
            _uiState.update {
                it.copy(
                    barkError = null,
                    barkMessage = "当前已加密保存该配置；如需更换请重新粘贴完整 Bark 地址或 curl 命令",
                )
            }
            return
        }

        val normalized = try {
            BarkUrlNormalizer.normalize(rawInput)
        } catch (exc: IllegalArgumentException) {
            _uiState.update {
                it.copy(
                    barkError = exc.message ?: "Bark 推送地址格式无效",
                    barkMessage = null,
                )
            }
            return
        }

        val masked = BarkUrlNormalizer.mask(normalized).orEmpty()
        _uiState.update { it.copy(isSavingBark = true, barkError = null, barkMessage = null) }

        scope.launch {
            try {
                withContext(ioDispatcher) {
                    barkGateway.saveBarkUrl(normalized)
                }
                // UI 状态中绝不保留明文 URL / key，保存后立刻替换为脱敏回显
                _uiState.update {
                    it.copy(
                        isSavingBark = false,
                        barkConfigured = true,
                        maskedBarkUrl = masked,
                        barkInputText = masked,
                        barkError = null,
                        barkMessage = "Bark 推送地址已加密保存，仅保留脱敏回显",
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (exc: Throwable) {
                _uiState.update {
                    it.copy(
                        isSavingBark = false,
                        barkError = "保存加密 Bark 配置失败（${exc.javaClass.simpleName}）",
                    )
                }
            }
        }
    }

    fun clearBarkConfig() {
        _uiState.update { it.copy(isSavingBark = true, barkError = null, barkMessage = null) }
        scope.launch {
            try {
                withContext(ioDispatcher) {
                    barkGateway.saveBarkUrl(null)
                }
                _uiState.update {
                    it.copy(
                        isSavingBark = false,
                        barkConfigured = false,
                        maskedBarkUrl = null,
                        barkInputText = "",
                        barkError = null,
                        barkMessage = "已清空加密保存的 Bark 配置",
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (exc: Throwable) {
                _uiState.update {
                    it.copy(
                        isSavingBark = false,
                        barkError = "清空 Bark 配置失败（${exc.javaClass.simpleName}）",
                    )
                }
            }
        }
    }

    fun sendBarkTestProbe() {
        val current = _uiState.value
        val trimmedInput = current.barkInputText.trim()
        val expectedMasked = current.maskedBarkUrl.orEmpty()
        if (trimmedInput.isNotEmpty() && trimmedInput != expectedMasked) {
            _uiState.update {
                it.copy(
                    barkError = "检测到尚未保存的新输入内容，请先点击「保存并加密」再发送测试推送",
                    barkMessage = null,
                )
            }
            return
        }
        if (!current.barkConfigured) {
            _uiState.update {
                it.copy(
                    barkError = "尚未配置 Bark 推送地址，请先粘贴并保存",
                    barkMessage = null,
                )
            }
            return
        }

        _uiState.update { it.copy(isProbingBark = true, barkError = null, barkMessage = null) }
        scope.launch {
            val result = try {
                withContext(ioDispatcher) {
                    barkGateway.probe(
                        title = "焰之契约者测试推送",
                        body = "Bark 通知通道配置正常，这是一条测试推送",
                        level = NotifyLevel.ACTIVE,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (exc: Throwable) {
                BarkProbeResult(false, "测试推送失败（${exc.javaClass.simpleName}）")
            }

            val safeDetail = SanitizedDiagnosticsBuilder.redactSensitiveText(result.detail)
            _uiState.update {
                it.copy(
                    isProbingBark = false,
                    barkError = if (result.ok) null else safeDetail,
                    barkMessage = if (result.ok) safeDetail else null,
                )
            }
        }
    }

    fun refreshSurvivalChecks() {
        scope.launch {
            val (snapshot, wakeRecord) = withContext(ioDispatcher) {
                val survival = survivalGateway.inspect()
                val reconciled = runCatching {
                    wakeSelfTestManager?.inspectAndReconcile(
                        nowEpochMs = clockMillis(),
                        wasForceStopped = wasForceStoppedProvider(),
                        observedInForeground = true,
                    )
                }.getOrElse {
                    runCatching { wakeSelfTestManager?.snapshot() }.getOrNull()
                }
                survival to reconciled
            }
            _uiState.update { state ->
                state.copy(
                    survivalSnapshot = snapshot,
                    wakeSelfTestRecord = wakeRecord ?: state.wakeSelfTestRecord,
                )
            }
        }
    }

    fun startWakeSelfTest(delaySeconds: Long = WakeSelfTestManager.DEFAULT_DELAY_SECONDS) {
        val manager = wakeSelfTestManager ?: return
        if (_uiState.value.isWakeSelfTestBusy) return
        _uiState.update { it.copy(isWakeSelfTestBusy = true, wakeSelfTestError = null) }
        scope.launch {
            try {
                val (freshSurvival, record, blockReason) = withContext(ioDispatcher) {
                    val freshSurvival = survivalGateway.inspect()
                    val blockReason = when {
                        !freshSurvival.notificationsGranted ->
                            "请先开启系统通知权限，否则到点后无法看到测试通知"
                        !freshSurvival.dailySummaryChannelEnabled ->
                            "「每日续火摘要」通知通道已关闭，请先开启后再开始唤醒自测"
                        !freshSurvival.exactAlarmAllowed ->
                            "请先允许「精确闹钟」权限后再开始唤醒自测"
                        isExecutionRunningProvider() ->
                            "当前正在执行续火或扫描任务，请等待完成后再发起唤醒自测"
                        else -> null
                    }
                    val record = if (blockReason == null) {
                        manager.scheduleWakeSelfTest(delaySeconds = delaySeconds)
                    } else {
                        null
                    }
                    Triple(freshSurvival, record, blockReason)
                }
                _uiState.update {
                    it.copy(
                        survivalSnapshot = freshSurvival,
                        isWakeSelfTestBusy = false,
                        wakeSelfTestRecord = record ?: it.wakeSelfTestRecord,
                        wakeSelfTestError = blockReason,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (exc: Throwable) {
                _uiState.update {
                    it.copy(
                        isWakeSelfTestBusy = false,
                        wakeSelfTestError = "启动唤醒自测失败（${exc.javaClass.simpleName}）",
                    )
                }
            }
        }
    }

    fun cancelWakeSelfTest() {
        val manager = wakeSelfTestManager ?: return
        _uiState.update { it.copy(isWakeSelfTestBusy = true, wakeSelfTestError = null) }
        scope.launch {
            try {
                val record = withContext(ioDispatcher) {
                    manager.cancelActiveTest()
                    manager.snapshot()
                }
                _uiState.update {
                    it.copy(
                        isWakeSelfTestBusy = false,
                        wakeSelfTestRecord = record,
                        wakeSelfTestError = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (exc: Throwable) {
                _uiState.update {
                    it.copy(
                        isWakeSelfTestBusy = false,
                        wakeSelfTestError = "取消唤醒自测失败（${exc.javaClass.simpleName}）",
                    )
                }
            }
        }
    }

    fun reconcileWakeSelfTest() {
        val manager = wakeSelfTestManager ?: return
        if (!reconcileWakeSelfTestInFlight.compareAndSet(false, true)) return
        // Completion can run after finally; an older job must not unlock a newer reconcile.
        val released = AtomicBoolean(false)
        val releaseInFlight = {
            if (released.compareAndSet(false, true)) reconcileWakeSelfTestInFlight.set(false)
        }
        val job = scope.launch {
            try {
                val record = withContext(ioDispatcher) {
                    runCatching {
                        manager.inspectAndReconcile(
                            nowEpochMs = clockMillis(),
                            wasForceStopped = wasForceStoppedProvider(),
                            observedInForeground = true,
                        )
                    }.getOrElse {
                        runCatching { manager.snapshot() }.getOrNull()
                    }
                }
                _uiState.update { state ->
                    state.copy(wakeSelfTestRecord = record ?: state.wakeSelfTestRecord)
                }
            } finally {
                releaseInFlight()
            }
        }
        // Also release when cancelled before the coroutine body ever starts.
        job.invokeOnCompletion { releaseInFlight() }
        if (job.isCompleted) releaseInFlight()
    }

    fun setAutostartGuidanceConfirmed(confirmed: Boolean) {
        scope.launch {
            val snapshot = withContext(ioDispatcher) {
                survivalGateway.setAutostartConfirmed(confirmed)
                survivalGateway.inspect()
            }
            _uiState.update { it.copy(survivalSnapshot = snapshot) }
        }
    }

    fun triggerStructureProbe() {
        if (_uiState.value.isProbeRunning) return
        awaitingProbeResult = true
        probeGateway.clearLatestProbeReport()
        val launched = probeGateway.triggerStructureProbe()
        if (!launched) {
            awaitingProbeResult = false
        }
        _uiState.update {
            it.copy(
                showProbeDialog = true,
                isProbeRunning = launched,
                domRecoveryMessage = null,
                probeRuntimeMessage = if (launched) {
                    "已请求启动只读网页结构体检…"
                } else {
                    "无法启动前台体检服务，请检查系统后台限制后重试"
                },
            )
        }
    }

    fun openProbeReportDialog() {
        _uiState.update { it.copy(showProbeDialog = true) }
    }

    fun dismissProbeDialog() {
        _uiState.update { it.copy(showProbeDialog = false) }
    }

    fun confirmRecoverDomBrokenFromProbe() {
        val report = _uiState.value.latestProbeReport ?: return
        if (!report.coreSkeletonOk) return
        scope.launch {
            recoverDomBrokenIfEligible(
                reason = "已确认只读结构体检通过，账号已从结构异常恢复健康状态",
            )
        }
    }

    fun openOverrideEditor() {
        scope.launch {
            val (editableJson, baseRef) = withContext(ioDispatcher) {
                selectorGateway.editableOverridesPrettyJson() to selectorGateway.basePrettyJson()
            }
            _uiState.update {
                it.copy(
                    showOverrideDialog = true,
                    overrideJsonInput = editableJson,
                    overrideBaselineReferenceJson = baseRef,
                    overrideError = null,
                )
            }
        }
    }

    fun dismissOverrideDialog() {
        _uiState.update { it.copy(showOverrideDialog = false, overrideError = null) }
    }

    fun onOverrideJsonInputChanged(value: String) {
        _uiState.update { it.copy(overrideJsonInput = value, overrideError = null) }
    }

    fun saveSelectorOverrides() {
        val rawJson = _uiState.value.overrideJsonInput
        _uiState.update { it.copy(isSavingOverrides = true, overrideError = null, selectorMessage = null) }

        scope.launch {
            try {
                val saveOutcome = withContext(ioDispatcher) {
                    selectorGateway.saveOverrides(rawJson)
                    val digest = selectorGateway.digest()
                    val hasOverrides = selectorGateway.hasOverrides()
                    Triple(digest, hasOverrides, true)
                }
                val newDigest = saveOutcome.first
                val hasOverrides = saveOutcome.second

                _uiState.update {
                    it.copy(
                        isSavingOverrides = false,
                        showOverrideDialog = false,
                        selectorDigest = newDigest,
                        hasSelectorOverrides = hasOverrides,
                        overrideError = null,
                        selectorMessage = if (hasOverrides) {
                            "已保存本地定位器覆写（摘要：$newDigest）"
                        } else {
                            "覆写内容与默认基线一致，已清理本地覆写（摘要：$newDigest）"
                        },
                    )
                }

                if (hasOverrides) {
                    recoverDomBrokenIfEligible(
                        reason = "已保存有效定位器覆写，账号已从结构异常恢复健康并重新规划调度",
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (exc: IllegalArgumentException) {
                _uiState.update {
                    it.copy(
                        isSavingOverrides = false,
                        overrideError = exc.message ?: "定位器覆写 JSON 校验失败",
                    )
                }
            } catch (exc: Throwable) {
                _uiState.update {
                    it.copy(
                        isSavingOverrides = false,
                        overrideError = "保存定位器覆写失败（${exc.javaClass.simpleName}）",
                    )
                }
            }
        }
    }

    fun clearSelectorOverrides() {
        _uiState.update { it.copy(isSavingOverrides = true, selectorMessage = null) }
        scope.launch {
            try {
                val (digest, hasOverrides) = withContext(ioDispatcher) {
                    selectorGateway.clearOverrides()
                    selectorGateway.digest() to selectorGateway.hasOverrides()
                }
                _uiState.update {
                    it.copy(
                        isSavingOverrides = false,
                        selectorDigest = digest,
                        hasSelectorOverrides = hasOverrides,
                        selectorMessage = "已恢复默认基线定位器（摘要：$digest）",
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (exc: Throwable) {
                _uiState.update {
                    it.copy(
                        isSavingOverrides = false,
                        selectorMessage = "恢复默认定位器失败（${exc.javaClass.simpleName}）",
                    )
                }
            }
        }
    }

    suspend fun buildDiagnosticsReport(): SanitizedDiagnosticsReport = withContext(ioDispatcher) {
        val account = accountRepo.getAccount(accountId)
        val totalAccountCount = accountRepo.countAccounts().coerceAtLeast(if (account != null) 1 else 0)
        val targets = accountRepo.listActiveTargets(accountId)
        val nowMs = clockMillis()
        val zoneId = DailySchedulePlanner.resolveZoneId(account?.timezone)
        val todayStr = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
            .toLocalDate()
            .toString()
        val todayJobs = accountRepo.listJobsForDate(accountId, todayStr)
        val recentAttempts = accountRepo.listRecentAttempts(accountId, limit = 50)
        val latestAutoScan = accountRepo.getLatestAutoScanRun(accountId)
        val survival = survivalGateway.inspect()
        val digest = selectorGateway.digest()
        val hasOverrides = selectorGateway.hasOverrides()
        val rawBark = barkGateway.readRawBarkUrl()
        val probeReport = _uiState.value.latestProbeReport
        val runtimeLogLines = runtimeLogLinesProvider()
        val recentSkipSummary = recentSkipSummaryProvider()
        val unboundTemplateTargetCount = targets.count {
            it.enabled && it.deletedAt == null && it.templateId.isNullOrBlank()
        }
        val systemDiagnostics = runCatching { systemDiagnosticsProvider() }.getOrNull()
        val safetyNetHeartbeat = runCatching { safetyNetHeartbeatProvider() }.getOrNull()
        val wakeRecord = runCatching {
            wakeSelfTestManager?.inspectAndReconcile(
                nowEpochMs = nowMs,
                wasForceStopped = systemDiagnostics?.wasForceStoppedOnLastStart ?: wasForceStoppedProvider(),
                observedInForeground = true,
            )
        }.getOrElse {
            runCatching { wakeSelfTestManager?.snapshot() }.getOrNull()
        } ?: runCatching { wakeSelfTestManager?.snapshot() }.getOrNull()

        val allAccounts = accountRepo.listAllAccounts()
        val accountOverviews = buildAccountOverviews(accountRepo, allAccounts, nowMs, accountNetworkDeferStore)

        SanitizedDiagnosticsBuilder.build(
            RawDiagnosticsContext(
                generatedAtEpochMs = nowMs,
                appVersionName = envProvider.appVersionName(),
                appVersionCode = envProvider.appVersionCode(),
                androidSdkInt = envProvider.androidSdkInt(),
                androidRelease = envProvider.androidRelease(),
                webViewVersion = envProvider.webViewVersion(),
                selectorDigest = digest,
                hasSelectorOverrides = hasOverrides,
                account = account,
                targets = targets,
                todayJobs = todayJobs,
                recentAttempts = recentAttempts,
                survivalSnapshot = survival,
                rawBarkUrl = rawBark,
                latestProbeReport = probeReport,
                latestAutoScan = latestAutoScan,
                totalAccountCount = maxOf(totalAccountCount, allAccounts.size),
                runtimeLogLines = runtimeLogLines,
                recentSkipSummary = recentSkipSummary,
                unboundTemplateTargetCount = unboundTemplateTargetCount,
                deviceManufacturer = envProvider.deviceManufacturer().takeIf { it.isNotBlank() }
                    ?: survival.manufacturer,
                deviceBrand = envProvider.deviceBrand().takeIf { it.isNotBlank() },
                deviceModel = envProvider.deviceModel().takeIf { it.isNotBlank() },
                romDisplay = envProvider.romDisplay()?.takeIf { it.isNotBlank() },
                systemDiagnostics = systemDiagnostics,
                safetyNetHeartbeat = safetyNetHeartbeat,
                wakeSelfTestSummary = wakeRecord?.diagnosticSummary(),
                autostartDetectionSource = survival.autostartDetectionSource,
                backgroundPopupDetectedBySystem = survival.backgroundPopupDetectedBySystem,
                accountOverviews = accountOverviews,
            ),
        )
    }

    suspend fun buildDiagnosticsReportText(): String = buildDiagnosticsReport().textReport

    fun generateDiagnosticsReport() {
        _uiState.update {
            it.copy(
                isBuildingDiagnostics = true,
                diagnosticsError = null,
            )
        }
        scope.launch {
            try {
                val report = buildDiagnosticsReport()

                _uiState.update {
                    it.copy(
                        isBuildingDiagnostics = false,
                        showDiagnosticsDialog = true,
                        diagnosticsReport = report,
                        diagnosticsError = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (exc: Throwable) {
                _uiState.update {
                    it.copy(
                        isBuildingDiagnostics = false,
                        diagnosticsError = "生成脱敏诊断报告失败（${exc.javaClass.simpleName}）",
                    )
                }
            }
        }
    }

    fun dismissDiagnosticsDialog() {
        _uiState.update { it.copy(showDiagnosticsDialog = false) }
    }

    private suspend fun recoverDomBrokenIfEligible(reason: String): Boolean {
        val recoveredAccount = withContext(ioDispatcher) {
            val next = accountRepo.recoverDomBrokenStatus(accountId, clockMillis()) ?: return@withContext null
            scheduleGateway.rescheduleAll()
            next
        } ?: return false

        _uiState.update {
            it.copy(
                accountStatus = recoveredAccount.status,
                domRecoveryMessage = reason,
            )
        }
        return true
    }

    private fun validateWindowInputs(start: String, end: String): String? {
        val parsedStart = parseStrictLocalTime(start)
        val parsedEnd = parseStrictLocalTime(end)
        if (parsedStart == null || parsedEnd == null) {
            return "发送窗口格式须为 HH:mm（例如 20:00 与 22:00）"
        }
        if (DailySchedulePlanner.validateWindow(start, end)) {
            return null
        }
        if (!parsedStart.isBefore(parsedEnd)) {
            return "不支持跨午夜窗口：开始时间必须严格早于结束时间（00:00 <= 开始 < 结束 <= 23:55）"
        }
        if (parsedEnd.isAfter(DailySchedulePlanner.MAX_WINDOW_END)) {
            return "发送窗口结束时间不得晚于 23:55（首版不支持跨午夜调度）"
        }
        return "发送窗口不合法，须满足 00:00 <= 开始 < 结束 <= 23:55"
    }

    private fun parseStrictLocalTime(raw: String): LocalTime? {
        if (!HHMM_REGEX.matches(raw)) return null
        val hour = raw.substring(0, 2).toIntOrNull() ?: return null
        val minute = raw.substring(3, 5).toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return LocalTime.of(hour, minute)
    }

    private fun formatInstantHhmm(instant: Instant, timezoneId: String): String {
        val zone = DailySchedulePlanner.resolveZoneId(timezoneId)
        val zdt = ZonedDateTime.ofInstant(instant, zone)
        return TIME_DISPLAY_FORMATTER.format(zdt)
    }

    private data class InitialSnapshot(
        val survival: RomSurvivalSnapshot,
        val wakeSelfTestRecord: WakeSelfTestRecord?,
        val digest: String,
        val hasOverrides: Boolean,
        val baseReferenceJson: String,
        val maskedBark: String?,
        val hasBark: Boolean,
    )

    companion object {
        const val MAX_JITTER_MINUTES = 15
        const val MIN_AUTO_SCAN_INTERVAL_HOURS = 1
        const val MAX_AUTO_SCAN_INTERVAL_HOURS = 168
        const val DIAGNOSTICS_LOG_LINE_LIMIT = 120
        val AUTO_SCAN_PRESET_HOURS = listOf(12, 24, 48)
        private val HHMM_REGEX = Regex("^\\d{2}:\\d{2}$")
        private val TIME_DISPLAY_FORMATTER = DateTimeFormatter.ofPattern("MM-dd HH:mm")

        fun factory(
            context: Context,
            database: FlameDatabase,
            selectorBundleStore: SelectorBundleStore,
            secretStore: EncryptedSecretStore,
            barkNotifier: BarkNotifier,
            scheduleCoordinator: ScheduleCoordinator,
            backupManager: BackupManager = BackupManager(
                store = RoomBackupStore(database),
                onScheduleChanged = { scheduleCoordinator.rescheduleAll() },
                templateImageStore = AndroidTemplateImageStore(context.applicationContext ?: context),
            ),
            accountId: String = DEFAULT_ACCOUNT_ID,
            diagnosticLogStore: DiagnosticLogStore? = null,
        ): ViewModelProvider.Factory {
            val appContext = context.applicationContext ?: context
            val resolvedAccountId = accountId.trim().ifEmpty { DEFAULT_ACCOUNT_ID }
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    if (modelClass.isAssignableFrom(SettingsViewModel::class.java)) {
                        return SettingsViewModel(
                            accountRepo = RoomSettingsAccountRepository(database),
                            scheduleGateway = AndroidScheduleGateway(scheduleCoordinator),
                            selectorGateway = StoreSettingsSelectorGateway(selectorBundleStore),
                            barkGateway = AndroidBarkGateway(secretStore, barkNotifier),
                            probeGateway = RuntimeBusProbeGateway(appContext, resolvedAccountId),
                            survivalGateway = AndroidSurvivalGateway(appContext),
                            envProvider = AndroidDiagnosticsEnvProvider(appContext),
                            backupGateway = AndroidBackupGateway(backupManager, resolvedAccountId),
                            accountId = resolvedAccountId,
                            runtimeLogLinesProvider = {
                                (diagnosticLogStore ?: DiagnosticLogStore.globalOrNull())
                                    ?.recentLines(DIAGNOSTICS_LOG_LINE_LIMIT)
                                    .orEmpty()
                            },
                            schedulePreferencesStore = SchedulePreferencesStore.resolve(appContext),
                            accountNetworkDeferStore = AccountNetworkDeferStore.resolve(appContext),
                            wakeSelfTestManager = WakeSelfTestManager.resolve(appContext),
                            systemDiagnosticsProvider = {
                                SystemBackgroundDiagnosticsCollector.collect(appContext)
                            },
                            safetyNetHeartbeatProvider = {
                                SafetyNetHeartbeatStore.resolve(appContext).snapshot()
                            },
                        ) as T
                    }
                    throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
                }
            }
        }

        suspend fun buildQuickSanitizedDiagnosticsText(
            context: Context,
            database: FlameDatabase,
            selectorBundleStore: SelectorBundleStore,
            secretStore: EncryptedSecretStore,
            diagnosticLogStore: DiagnosticLogStore?,
            accountId: String = DEFAULT_ACCOUNT_ID,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): String = withContext(ioDispatcher) {
            val appContext = context.applicationContext ?: context
            val resolvedAccountId = accountId.trim().ifEmpty { DEFAULT_ACCOUNT_ID }
            val repo = RoomSettingsAccountRepository(database)
            val envProvider = AndroidDiagnosticsEnvProvider(appContext)
            val account = repo.getAccount(resolvedAccountId)
            val totalAccountCount = repo.countAccounts().coerceAtLeast(if (account != null) 1 else 0)
            val targets = repo.listActiveTargets(resolvedAccountId)
            val nowMs = System.currentTimeMillis()
            val zoneId = DailySchedulePlanner.resolveZoneId(account?.timezone)
            val todayStr = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
                .toLocalDate()
                .toString()
            val todayJobs = repo.listJobsForDate(resolvedAccountId, todayStr)
            val recentAttempts = repo.listRecentAttempts(resolvedAccountId, limit = 50)
            val latestAutoScan = repo.getLatestAutoScanRun(resolvedAccountId)
            val survival = RomSurvivalChecker.inspect(appContext)
            val execution = ExecutionRuntimeBus.currentAccount(resolvedAccountId)
            val latestProbe = execution.latestProbeReport
            val runtimeLines = (diagnosticLogStore ?: DiagnosticLogStore.globalOrNull())
                ?.recentLines(DIAGNOSTICS_LOG_LINE_LIMIT)
                .orEmpty()
            val unboundTemplateTargetCount = targets.count {
                it.enabled && it.deletedAt == null && it.templateId.isNullOrBlank()
            }
            val systemDiagnostics = runCatching {
                SystemBackgroundDiagnosticsCollector.collect(appContext)
            }.getOrNull()
            val safetyNetHeartbeat = runCatching {
                SafetyNetHeartbeatStore.resolve(appContext).snapshot()
            }.getOrNull()
            val wakeRecord = runCatching {
                WakeSelfTestManager.resolve(appContext).inspectAndReconcile(
                    nowEpochMs = nowMs,
                    wasForceStopped = systemDiagnostics?.wasForceStoppedOnLastStart
                        ?: SystemBackgroundDiagnosticsCollector.wasForceStoppedOnLastStart,
                    observedInForeground = true,
                )
            }.getOrElse {
                runCatching { WakeSelfTestManager.resolve(appContext).snapshot() }.getOrNull()
            }

            val allAccounts = repo.listAllAccounts()
            val accountOverviews = buildAccountOverviews(
                repo,
                allAccounts,
                nowMs,
                AccountNetworkDeferStore.resolve(appContext),
            )

            SanitizedDiagnosticsBuilder.build(
                RawDiagnosticsContext(
                    generatedAtEpochMs = nowMs,
                    appVersionName = envProvider.appVersionName(),
                    appVersionCode = envProvider.appVersionCode(),
                    androidSdkInt = envProvider.androidSdkInt(),
                    androidRelease = envProvider.androidRelease(),
                    webViewVersion = envProvider.webViewVersion(),
                    selectorDigest = selectorBundleStore.digest(),
                    hasSelectorOverrides = selectorBundleStore.hasOverrides(),
                    account = account,
                    targets = targets,
                    todayJobs = todayJobs,
                    recentAttempts = recentAttempts,
                    survivalSnapshot = survival,
                    rawBarkUrl = secretStore.readBarkUrl(),
                    latestProbeReport = latestProbe,
                    latestAutoScan = latestAutoScan,
                    totalAccountCount = maxOf(totalAccountCount, allAccounts.size),
                    runtimeLogLines = runtimeLines,
                    recentSkipSummary = execution.lastReceipt?.skipSummary,
                    unboundTemplateTargetCount = unboundTemplateTargetCount,
                    deviceManufacturer = envProvider.deviceManufacturer().takeIf { it.isNotBlank() }
                        ?: survival.manufacturer,
                    deviceBrand = envProvider.deviceBrand().takeIf { it.isNotBlank() },
                    deviceModel = envProvider.deviceModel().takeIf { it.isNotBlank() },
                    romDisplay = envProvider.romDisplay()?.takeIf { it.isNotBlank() },
                    systemDiagnostics = systemDiagnostics,
                    safetyNetHeartbeat = safetyNetHeartbeat,
                    wakeSelfTestSummary = wakeRecord?.diagnosticSummary(),
                    autostartDetectionSource = survival.autostartDetectionSource,
                    backgroundPopupDetectedBySystem = survival.backgroundPopupDetectedBySystem,
                    accountOverviews = accountOverviews,
                ),
            ).textReport
        }

        private suspend fun buildAccountOverviews(
            repo: SettingsAccountRepository,
            accounts: List<AccountEntity>,
            nowMs: Long,
            deferStore: AccountNetworkDeferStore? = null,
        ): List<RawAccountOverviewItem> {
            if (accounts.isEmpty()) return emptyList()
            return accounts.map { acc ->
                val accZone = DailySchedulePlanner.resolveZoneId(acc.timezone)
                val accToday = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), accZone)
                    .toLocalDate()
                    .toString()
                val accTargets = repo.listActiveTargets(acc.id)
                val accJobs = repo.listJobsForDate(acc.id, accToday)
                val statusCounts = linkedMapOf<String, Int>()
                for (status in JobStatus.entries) {
                    val count = accJobs.count { it.status == status }
                    if (count > 0) statusCounts[status.wireValue] = count
                }
                val deferState = deferStore?.state(accToday, acc.id)
                RawAccountOverviewItem(
                    accountId = acc.id,
                    status = acc.status,
                    enabled = acc.enabled,
                    sendWindowStart = acc.sendWindowStart,
                    sendWindowEnd = acc.sendWindowEnd,
                    sendTimeHhmm = acc.sendTimeHhmm,
                    enabledTargetCount = accTargets.count { it.enabled && it.deletedAt == null },
                    todayJobStatusCounts = statusCounts,
                    networkDeferCount = deferState?.deferCount ?: 0,
                    offlineCatchupPendingCount = deferState?.offlineTargetIds?.size ?: 0,
                )
            }
        }
    }
}

internal fun readUtf8StreamWithLimit(
    input: InputStream,
    maxBytes: Int = BackupCodec.MAX_BACKUP_BYTES,
): String {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    val output = ByteArrayOutputStream()
    var totalBytes = 0L
    val limitPlusOne = maxBytes.toLong() + 1L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        if (read == 0) continue
        totalBytes += read
        if (totalBytes >= limitPlusOne) {
            throw IllegalArgumentException("备份文件超过 20 MB 上限，已停止读取以防止内存溢出")
        }
        output.write(buffer, 0, read)
    }
    return output.toByteArray().toString(Charsets.UTF_8)
}

internal class RoomSettingsAccountRepository(
    private val database: FlameDatabase,
) : SettingsAccountRepository {

    override fun observeAccount(accountId: String): Flow<AccountEntity?> =
        database.accountDao().observeAccount(accountId)

    override suspend fun getAccount(accountId: String): AccountEntity? =
        database.accountDao().getAccount(accountId)

    override suspend fun updateAccount(account: AccountEntity) {
        database.accountDao().update(account)
    }

    override suspend fun updateScheduleConfig(
        accountId: String,
        enabled: Boolean,
        sendWindowStart: String,
        sendWindowEnd: String,
        sendTimeHhmm: String?,
        jitterMaxMinutes: Int,
        cooldownMinSec: Int,
        cooldownMaxSec: Int,
        updatedAt: Long,
    ) {
        database.withTransaction {
            checkNotNull(database.accountDao().getAccount(accountId)) { "账号不存在" }
            database.accountDao().updateScheduleConfig(accountId, enabled, sendWindowStart, sendWindowEnd, sendTimeHhmm, jitterMaxMinutes, cooldownMinSec, cooldownMaxSec, updatedAt)
        }
    }

    override suspend fun updateAutoScanConfig(
        accountId: String,
        autoScanEnabled: Boolean,
        autoScanIntervalHours: Int,
        updatedAt: Long,
    ) {
        database.withTransaction {
            checkNotNull(database.accountDao().getAccount(accountId)) { "账号不存在" }
            database.accountDao().updateAutoScanConfig(accountId, autoScanEnabled, autoScanIntervalHours, updatedAt)
        }
    }

    override suspend fun updateScheduleAndAutoScanConfig(
        accountId: String,
        enabled: Boolean,
        sendWindowStart: String,
        sendWindowEnd: String,
        sendTimeHhmm: String?,
        jitterMaxMinutes: Int,
        cooldownMinSec: Int,
        cooldownMaxSec: Int,
        autoScanEnabled: Boolean,
        autoScanIntervalHours: Int,
        updatedAt: Long,
    ) {
        database.withTransaction {
            checkNotNull(database.accountDao().getAccount(accountId)) { "账号不存在" }
            database.accountDao().updateScheduleAndAutoScanConfig(accountId, enabled, sendWindowStart, sendWindowEnd, sendTimeHhmm, jitterMaxMinutes, cooldownMinSec, cooldownMaxSec, autoScanEnabled, autoScanIntervalHours, updatedAt)
        }
    }

    override suspend fun recoverDomBrokenStatus(accountId: String, updatedAt: Long): AccountEntity? = database.withTransaction {
        val dao = database.accountDao()
        val latest = dao.getAccount(accountId) ?: return@withTransaction null
        if (latest.status != AccountStatus.DOM_BROKEN) return@withTransaction null
        val next = AccountHealthReducer.recoverFromDomBroken(latest, updatedAt)
        if (dao.updateStatusIfMatches(accountId, AccountStatus.DOM_BROKEN, next.status, updatedAt) == 0) return@withTransaction null
        dao.getAccount(accountId)
    }

    override suspend fun countActiveTargets(accountId: String): Int =
        database.targetDao().countActiveTargets(accountId)

    override suspend fun listActiveTargets(accountId: String): List<ContractTargetEntity> =
        database.targetDao().listActiveTargets(accountId)

    override suspend fun listJobsForDate(accountId: String, businessDate: String): List<SendJobEntity> =
        database.sendJobDao().listJobsForDate(accountId, businessDate)

    override suspend fun listRecentAttempts(accountId: String, limit: Int): List<SendAttemptEntity> =
        database.sendJobDao().listRecentAttemptsByAccount(accountId, recentJobLimit = 25, limit = limit)

    override suspend fun getLatestAutoScanRun(accountId: String): ScanRunEntity? =
        database.scanRunDao().getLatestAutoScanRun(accountId)

    override fun observeLatestAutoScanRun(accountId: String): Flow<ScanRunEntity?> =
        database.scanRunDao().observeLatestAutoScanRun(accountId)

    override fun observeEnabledTargetCount(accountId: String): Flow<Int> =
        database.targetDao().observeActiveTargets(accountId).map { list ->
            list.count { it.enabled }
        }

    override suspend fun countAccounts(): Int =
        database.accountDao().listAll().size

    override suspend fun listAllAccounts(): List<AccountEntity> =
        database.accountDao().listAll()
}

internal class AndroidScheduleGateway(
    private val coordinator: ScheduleCoordinator,
) : SettingsScheduleGateway {
    override suspend fun rescheduleAll(): Instant? = coordinator.rescheduleAll()

    override suspend fun inspectNextScheduledWakeAt(accountId: String): Instant? =
        coordinator.inspectNextScheduledWakeAt(accountId)

    override suspend fun inspectNextAutoScanAt(accountId: String): Instant? =
        coordinator.inspectNextAutoScanAt(accountId = accountId)
}

internal class AndroidBackupGateway(
    private val backupManager: BackupManager,
    private val accountId: String = DEFAULT_ACCOUNT_ID,
) : SettingsBackupGateway {

    override suspend fun exportBackupJson(): String = backupManager.exportJson(accountId)

    override suspend fun exportBackupZip(outputStream: OutputStream): BackupZipExportResult =
        backupManager.exportZipToStream(accountId = accountId, outputStream = outputStream)

    override fun inspectBackup(rawJson: String): BackupInspection = backupManager.inspectJson(rawJson)

    override fun inspectBackupPayload(payload: BackupArchivePayload): BackupInspection =
        backupManager.inspectArchive(payload)

    override suspend fun importBackup(
        rawJson: String,
        selectedSourceAccountId: String,
        includeHistory: Boolean,
    ): BackupImportReport {
        val parsed = backupManager.inspectJson(rawJson).parsed
        return backupManager.importBackup(
            parsed = parsed,
            selectedSourceAccountId = selectedSourceAccountId,
            includeHistory = includeHistory,
            targetAccountId = accountId,
        )
    }

    override suspend fun importBackupPayload(
        payload: BackupArchivePayload,
        selectedSourceAccountId: String,
        includeHistory: Boolean,
    ): BackupImportReport {
        val parsed = backupManager.inspectArchive(payload).parsed
        return backupManager.importBackup(
            parsed = parsed,
            selectedSourceAccountId = selectedSourceAccountId,
            includeHistory = includeHistory,
            targetAccountId = accountId,
            bundledImagesByTemplateId = payload.bundledImagesByTemplateId,
        )
    }
}

internal class StoreSettingsSelectorGateway(
    private val store: SelectorBundleStore,
) : SettingsSelectorGateway {

    override fun digest(): String = store.digest()

    override fun hasOverrides(): Boolean = store.hasOverrides()

    override fun basePrettyJson(): String = SelectorBundle.toPrettyJson(store.base().toMap())

    override fun editableOverridesPrettyJson(): String {
        val existing = store.overrides()
        return if (existing.isEmpty()) "{}" else SelectorBundle.toPrettyJson(existing)
    }

    override fun saveOverrides(rawJson: String): SelectorBundle = store.saveOverrides(rawJson)

    override fun clearOverrides(): SelectorBundle = store.clearOverrides()
}

internal class AndroidBarkGateway(
    private val secretStore: EncryptedSecretStore,
    private val barkNotifier: BarkNotifier,
) : SettingsBarkGateway {

    override fun readMaskedBarkUrl(): String? = secretStore.readMaskedBarkUrl()

    override fun readRawBarkUrl(): String? = secretStore.readBarkUrl()

    override fun hasBarkUrl(): Boolean = secretStore.hasBarkUrl()

    override fun saveBarkUrl(normalizedUrl: String?) {
        secretStore.saveBarkUrl(normalizedUrl)
    }

    override suspend fun probe(title: String, body: String, level: NotifyLevel): BarkProbeResult =
        barkNotifier.probe(title = title, body = body, level = level)
}

internal class RuntimeBusProbeGateway(
    private val appContext: Context,
    private val accountId: String = DEFAULT_ACCOUNT_ID,
    private val legacyLiveState: StateFlow<ExecutionLiveState>? = null,
) : SettingsProbeGateway {

    private val accountExecution = ExecutionRuntimeBus.observeAccount(accountId)

    override val probeReports: Flow<StructureProbeReport?> =
        observeField({ it.latestProbeReport }, { it.latestProbeReport }).distinctUntilChanged()

    override val runtimeRunning: Flow<Boolean> =
        observeField({ execution ->
            execution.submitting?.kind == ExecutionCommandKind.MANUAL_PROBE ||
                execution.queued.any { it.kind == ExecutionCommandKind.MANUAL_PROBE } ||
                execution.active?.kind == ExecutionCommandKind.MANUAL_PROBE
        }, { it.running })

    override val runtimeMessage: Flow<String?> =
        observeField({ execution ->
            val active = execution.active?.takeIf { it.kind == ExecutionCommandKind.MANUAL_PROBE }
            val queued = execution.queued.firstOrNull { it.kind == ExecutionCommandKind.MANUAL_PROBE }
            when {
                active != null -> active.currentTask ?: active.stage.userMessage
                queued != null -> queued.queueReason?.userMessage ?: "排队中"
                execution.submitting?.kind == ExecutionCommandKind.MANUAL_PROBE -> "正在提交只读网页结构体检…"
                else -> execution.lastReceipt?.takeIf { it.kind == ExecutionCommandKind.MANUAL_PROBE }?.message
            }
        }, { it.lastMessage }).distinctUntilChanged()

    private fun <T> observeField(
        project: (AccountExecutionSnapshot) -> T,
        projectLegacy: (ExecutionLiveState) -> T,
    ): Flow<T> = legacyLiveState?.let { legacy ->
        combine(ExecutionRuntimeBus.snapshot, legacy) { snapshot, live ->
            if (snapshot.updatedAtEpochMs == 0L) {
                projectLegacy(live.takeIf { it.activeAccountId == accountId } ?: ExecutionLiveState())
            } else {
                project(snapshot.account(accountId))
            }
        }
    } ?: accountExecution.map(project)

    override fun triggerStructureProbe(): Boolean {
        val requestId = UUID.randomUUID().toString()
        if (!ExecutionRuntimeBus.markSubmitting(accountId, requestId, ExecutionCommandKind.MANUAL_PROBE)) return false
        if (ExecutionForegroundService.submitStructureProbe(appContext, accountId, requestId) == null) {
            ExecutionRuntimeBus.rejectSubmitting(accountId, requestId, "未能启动体检服务", System.currentTimeMillis())
            return false
        }
        submissionScope.launch {
            delay(8_000L)
            ExecutionRuntimeBus.rejectSubmitting(accountId, requestId, "服务未响应，请重试", System.currentTimeMillis())
        }
        return true
    }

    override fun clearLatestProbeReport() {
        ExecutionRuntimeBus.clearProbeReport(accountId)
    }

    companion object {
        private val submissionScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}

internal class AndroidSurvivalGateway(
    private val appContext: Context,
) : SettingsSurvivalGateway {

    override fun inspect(): RomSurvivalSnapshot = RomSurvivalChecker.inspect(appContext)

    override fun setAutostartConfirmed(confirmed: Boolean) {
        RomSurvivalChecker.setAutostartGuidanceConfirmed(appContext, confirmed)
    }
}

internal class AndroidDiagnosticsEnvProvider(
    private val appContext: Context,
) : SettingsDiagnosticsEnvProvider {

    override fun appVersionName(): String = try {
        val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        info.versionName?.takeIf { it.isNotBlank() } ?: "unknown"
    } catch (_: Throwable) {
        "unknown"
    }

    override fun appVersionCode(): Long = try {
        val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
    } catch (_: PackageManager.NameNotFoundException) {
        0L
    } catch (_: Throwable) {
        0L
    }

    override fun androidSdkInt(): Int = Build.VERSION.SDK_INT

    override fun androidRelease(): String = Build.VERSION.RELEASE ?: "unknown"

    override fun webViewVersion(): String? = try {
        WebViewCompat.getCurrentWebViewPackage(appContext)?.versionName
    } catch (_: Throwable) {
        null
    }

    override fun deviceManufacturer(): String = Build.MANUFACTURER?.trim().orEmpty()

    override fun deviceBrand(): String = Build.BRAND?.trim().orEmpty()

    override fun deviceModel(): String = Build.MODEL?.trim().orEmpty()

    override fun romDisplay(): String? = resolveRomDisplay(
        propertyReader = ::readSystemPropertySafely,
        fallbackDisplay = Build.DISPLAY,
    )
}

@SuppressLint("PrivateApi")
internal fun readSystemPropertySafely(key: String): String? = runCatching {
    val systemPropertiesClass = Class.forName("android.os.SystemProperties")
    val getMethod = systemPropertiesClass.getMethod("get", String::class.java, String::class.java)
    (getMethod.invoke(null, key, "") as? String)?.trim()?.takeIf { it.isNotEmpty() }
}.getOrNull()

/**
 * 仅读取公开的非个人身份 ROM 展示版本属性（HyperOS / MIUI / ColorOS / OriginOS / MagicOS / HarmonyOS / EMUI），
 * 任何反射或权限异常均安全回退为 Build.DISPLAY 的短摘要；严禁读取任何设备序列号或唯一追踪 ID。
 */
internal fun resolveRomDisplay(
    propertyReader: (String) -> String? = ::readSystemPropertySafely,
    fallbackDisplay: String? = null,
): String? {
    fun readProp(key: String): String? = runCatching {
        propertyReader(key)?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    val miOsName = readProp("ro.mi.os.version.name")
    if (miOsName != null) {
        val miOsIncremental = readProp("ro.mi.os.version.incremental")
        return if (miOsIncremental != null && miOsIncremental.startsWith(miOsName, ignoreCase = true)) {
            miOsIncremental.take(64)
        } else {
            miOsName.take(64)
        }
    }

    val miuiName = readProp("ro.miui.ui.version.name")
    if (miuiName != null) {
        val formatted = if (miuiName.contains("MIUI", ignoreCase = true) || miuiName.startsWith("OS", ignoreCase = true)) {
            miuiName
        } else {
            "MIUI $miuiName"
        }
        return formatted.take(64)
    }

    val oplusRom = readProp("ro.build.version.oplusrom")
    if (oplusRom != null) {
        val formatted = if (oplusRom.contains("ColorOS", ignoreCase = true) ||
            oplusRom.contains("OxygenOS", ignoreCase = true) ||
            oplusRom.contains("Oplus", ignoreCase = true) ||
            oplusRom.contains("Realme", ignoreCase = true)
        ) {
            oplusRom
        } else {
            "ColorOS $oplusRom"
        }
        return formatted.take(64)
    }

    val vivoRom = readProp("ro.vivo.os.build.display.id")
    if (vivoRom != null) {
        return vivoRom.take(64)
    }

    val magicRom = readProp("ro.build.version.magic")
    if (magicRom != null) {
        val formatted = if (magicRom.contains("Magic", ignoreCase = true)) {
            magicRom
        } else {
            "MagicOS $magicRom"
        }
        return formatted.take(64)
    }

    val harmonyRom = readProp("hw_sc.build.platform.version")
    if (harmonyRom != null) {
        val formatted = if (harmonyRom.contains("Harmony", ignoreCase = true)) {
            harmonyRom
        } else {
            "HarmonyOS $harmonyRom"
        }
        return formatted.take(64)
    }

    val emuiRom = readProp("ro.build.version.emui")
    if (emuiRom != null) {
        return emuiRom.take(64)
    }

    return fallbackDisplay
        ?.replace(Regex("""[\r\n\t]+"""), " ")
        ?.replace(Regex("""\s{2,}"""), " ")
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.take(64)
}
