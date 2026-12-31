package io.github.oinzc.flamecontractor.execution

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.room.withTransaction
import io.github.oinzc.flamecontractor.app.FlameApplication
import io.github.oinzc.flamecontractor.app.ProcessSessionRuntime
import io.github.oinzc.flamecontractor.core.account.WebViewProfileRegistry
import io.github.oinzc.flamecontractor.core.diagnostics.DiagnosticLogStore
import io.github.oinzc.flamecontractor.core.identity.MatchStatus
import io.github.oinzc.flamecontractor.core.notify.BarkNotifier
import io.github.oinzc.flamecontractor.core.notify.EncryptedSecretStore
import io.github.oinzc.flamecontractor.core.notify.LocalNotifier
import io.github.oinzc.flamecontractor.core.notify.NotifyLevel
import io.github.oinzc.flamecontractor.core.notify.UrgentCategory
import io.github.oinzc.flamecontractor.core.selectors.SelectorBundleStore
import io.github.oinzc.flamecontractor.core.storage.AndroidTemplateImageStore
import io.github.oinzc.flamecontractor.core.storage.DiagnosticScreenshotStore
import io.github.oinzc.flamecontractor.core.storage.OfficialSparkLitStore
import io.github.oinzc.flamecontractor.core.storage.SchedulePreferencesStore
import io.github.oinzc.flamecontractor.data.db.AccountDao
import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.data.db.AttemptStatus
import io.github.oinzc.flamecontractor.data.db.ContractTargetEntity
import io.github.oinzc.flamecontractor.data.db.DEFAULT_ACCOUNT_ID
import io.github.oinzc.flamecontractor.data.db.FailureClass
import io.github.oinzc.flamecontractor.data.db.FlameDatabase
import io.github.oinzc.flamecontractor.data.db.JobStatus
import io.github.oinzc.flamecontractor.data.db.MessageTemplateEntity
import io.github.oinzc.flamecontractor.data.db.ScanRunDao
import io.github.oinzc.flamecontractor.data.db.ScanRunEntity
import io.github.oinzc.flamecontractor.data.db.ScanRunStatus
import io.github.oinzc.flamecontractor.data.db.SendAttemptEntity
import io.github.oinzc.flamecontractor.data.db.SendJobDao
import io.github.oinzc.flamecontractor.data.db.SendJobEntity
import io.github.oinzc.flamecontractor.data.db.StickerObservation
import io.github.oinzc.flamecontractor.data.db.TemplateType
import io.github.oinzc.flamecontractor.domain.AccountHealthReducer
import io.github.oinzc.flamecontractor.domain.AuthProbeOutcome
import io.github.oinzc.flamecontractor.domain.AuthTransitionResult
import io.github.oinzc.flamecontractor.domain.BatchTargetOutcome
import io.github.oinzc.flamecontractor.domain.ManualSendDecision
import io.github.oinzc.flamecontractor.domain.SendGuard
import io.github.oinzc.flamecontractor.domain.SparkDeteriorationAlert
import io.github.oinzc.flamecontractor.domain.SparkDeteriorationDetector
import io.github.oinzc.flamecontractor.domain.TemplatePoolPicker
import io.github.oinzc.flamecontractor.execution.webview.CookieFlushCoordinator
import io.github.oinzc.flamecontractor.scheduler.AccountNetworkDeferStore
import io.github.oinzc.flamecontractor.scheduler.OfflineTargetProof
import io.github.oinzc.flamecontractor.scheduler.AutoScanPlanner
import io.github.oinzc.flamecontractor.scheduler.DailySchedulePlanner
import io.github.oinzc.flamecontractor.scheduler.ExecutionDispatchContract
import io.github.oinzc.flamecontractor.scheduler.LiveScheduledBoundaryFailure
import io.github.oinzc.flamecontractor.scheduler.MultiAccountSchedulePlanner
import io.github.oinzc.flamecontractor.scheduler.ScheduleCoordinator
import io.github.oinzc.flamecontractor.scheduler.ScheduleEvaluation
import io.github.oinzc.flamecontractor.scheduler.ScheduledTarget
import io.github.oinzc.flamecontractor.scheduler.SchedulerDatabaseHolder
import io.github.oinzc.flamecontractor.scheduler.WakeHandoffRegistry
import io.github.oinzc.flamecontractor.scheduler.WakeSelfTestManager
import io.github.oinzc.flamecontractor.scheduler.safeAlarmKind
import io.github.oinzc.flamecontractor.widget.FlameStatusWidgetUpdater
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Runs account-scoped jobs while sharing the process WebView capacity with login. */
class ExecutionForegroundService : Service() {

    private class DispatchLease {
        private val released = AtomicBoolean()

        fun releaseOnce() {
            if (released.compareAndSet(false, true)) ExecutionMutex.leaveExecutionDispatch()
        }
    }

    private data class QueuedServiceCommand(val intent: Intent, val dispatchLease: DispatchLease) {
        val receivedAtEpochMs = System.currentTimeMillis()
    }

    private class ActiveRun(
        val request: CoordinatorRequest<QueuedServiceCommand>,
        val generation: Long,
        val profileName: String,
        val profileToken: ExecutionMutex.SessionToken,
        val startedAtElapsedMs: Long,
        val coldStartDelayMs: Long,
    ) {
        val hardDeadlineElapsedMs = startedAtElapsedMs + HARD_TIMEOUT_MS
        val accountId get() = request.accountId
        val requestId get() = request.requestId
        val kind get() = request.kind
        val selfUid get() = request.selfUid
        val dispatchLease get() = request.payload.dispatchLease
        lateinit var worker: Job
        lateinit var hardTimeoutJob: Job
        val persistenceLock = Mutex()
        var currentJobId: String? = null
        var currentAttemptNo: Int? = null
        val batchOutcomes = mutableListOf<BatchTargetOutcome>()
        var batchStarted = false
        var converged = false
        val sealedForLateCallbacks = AtomicBoolean()
        val inFlightConfirming = AtomicBoolean()
        var interruption: String? = null
        var skippedCount = 0
        var scanRunId: String? = null
        var phase = ExecutionRequestPhase.COMPLETED
        var message: String? = null
        var skipSummary: String? = null
        var errorSummary: String? = null
        var batchMode: String? = null
    }

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(serviceJob + Dispatchers.Default)
    private val coordinator = MultiAccountExecutionCoordinator<QueuedServiceCommand>(slotRegistry = slots)
    private val admissionOrder = Mutex()
    private val activeRuns = LinkedHashMap<String, ActiveRun>()
    private val activeProfiles = mutableSetOf<String>()
    private val preparing = linkedMapOf<String, QueuedServiceCommand>()
    private var pendingAdmissions = 0
    private var activeEvaluations = 0
    private var activeCleanups = 0
    private var admissionClosed = false
    private var capacityRetryJob: Job? = null
    private var idleStopJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var latestStartId = 0
    private val foregroundNotificationGuard = ForegroundNotificationGuard()

    private lateinit var database: FlameDatabase
    private lateinit var selectorStore: SelectorBundleStore
    private lateinit var secretStore: EncryptedSecretStore
    private lateinit var barkNotifier: BarkNotifier
    private lateinit var localNotifier: LocalNotifier
    private lateinit var templateImageStore: AndroidTemplateImageStore
    private lateinit var diagnosticScreenshotStore: DiagnosticScreenshotStore
    private lateinit var officialSparkLitStore: OfficialSparkLitStore
    private lateinit var executor: DouyinWebExecutor

    private val batchSlotLock = Any()
    private var lastManualBatchEpochMs: Long = 0L

    private fun nextManualBatchSlotId(): String {
        val epochMs = synchronized(batchSlotLock) {
            val now = System.currentTimeMillis()
            val unique = if (now > lastManualBatchEpochMs) now else lastManualBatchEpochMs + 1L
            lastManualBatchEpochMs = unique
            unique
        }
        return SendGuard.manualBatchSlotId(epochMs)
    }

    override fun onCreate() {
        super.onCreate()
        val appCtx = applicationContext ?: this
        database = ServiceDatabaseHolder.getInstance(appCtx)
        selectorStore = SelectorBundleStore(appCtx)
        secretStore = EncryptedSecretStore(appCtx)
        barkNotifier = BarkNotifier(baseUrlProvider = { secretStore.readBarkUrl() })
        localNotifier = LocalNotifier(appCtx)
        templateImageStore = AndroidTemplateImageStore(appCtx)
        diagnosticScreenshotStore = (application as? FlameApplication)
            ?.container
            ?.diagnosticScreenshotStore
            ?: DiagnosticScreenshotStore(appCtx)
        officialSparkLitStore = (application as? FlameApplication)
            ?.container
            ?.officialSparkLitStore
            ?: OfficialSparkLitStore.globalOrNull()
            ?: OfficialSparkLitStore(appCtx).also { OfficialSparkLitStore.attachGlobal(it) }
        executor = DouyinWebExecutor(appCtx, selectorStore)
        ensureProgressChannel()
        synchronized(coordinatorLock) { activeService.set(this) }
        serviceScope.launch { slots.changes.collect { pumpDispatcher() } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        synchronized(coordinatorLock) { latestStartId = startId }
        val command = intent ?: Intent(ExecutionDispatchContract.ACTION_RUN_SCHEDULED)
        val action = extractCommandKey(command).action
        val accountId = command.accountId()
        val reason = command.getStringExtra(ExecutionDispatchContract.EXTRA_TRIGGER_REASON) ?: action
        val handoffId = command.getStringExtra(ExecutionDispatchContract.EXTRA_WAKE_HANDOFF_ID)
        val receivedAt = System.currentTimeMillis()
        val isCancel = action == ExecutionDispatchContract.ACTION_CANCEL_QUEUED
        val promoted = synchronized(coordinatorLock) {
            (isCancel && foregroundNotificationGuard.isInForeground) ||
                ensureForegroundPromoted(formatForegroundSummaryNotification(buildSnapshot()), action, accountId, reason)
        }
        if (!promoted) {
            handoffId?.let(WakeHandoffRegistry::failHandoff)
            if (isCancel) {
                command.getStringExtra(ExecutionDispatchContract.EXTRA_REQUEST_ID)?.let { handleCancelQueued(accountId, it) }
            } else {
                recoverDeniedStart(command, action)
            }
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (isCancel) {
            command.getStringExtra(ExecutionDispatchContract.EXTRA_REQUEST_ID)?.let { handleCancelQueued(accountId, it) }
            maybeScheduleStopIfIdle()
            return START_NOT_STICKY
        }
        synchronized(coordinatorLock) {
            if (admissionClosed) {
                val kind = commandKind(action)
                if (intent != null) {
                    val requestId = command.requestId()
                    pendingStarts.remove(requestId)
                    if (!isStale(requestId)) {
                        synchronized(slots.lock) { slots.rememberStale(requestId) }
                        failUnstarted(command, kind)
                    }
                }
                handoffId?.let(WakeHandoffRegistry::failHandoff)
                if (stopSelfResult(startId)) {
                    stopForegroundSafely()
                    releaseWakeLock()
                }
                return START_NOT_STICKY
            }
        }
        val hasWakeLock = synchronized(coordinatorLock) { acquireWakeLock() }
        command.putExtra(EXTRA_SERVICE_PROMOTED_AT_MS, System.currentTimeMillis())
        reportPromotedHandoff(handoffId = handoffId, hasWakeLock = hasWakeLock)
        applicationScope.launch {
            val lag = (receivedAt - command.getLongExtra(ExecutionDispatchContract.EXTRA_RECEIVED_AT_MS, receivedAt))
                .coerceAtLeast(0)
            val shortAction = action.substringAfterLast('.')
            DiagnosticLogStore.recordGlobal("SERVICE", "fgs_received", "INFO", "action=$shortAction lagMs=$lag")
            DiagnosticLogStore.recordGlobal("SERVICE", "fgs_promoted", "INFO", "action=$shortAction")
            if (!hasWakeLock) {
                DiagnosticLogStore.recordGlobal("SERVICE", "fgs_wakelock_unavailable", "WARN", "action=$shortAction")
            }
        }
        when {
            intent == null -> maybeScheduleStopIfIdle()
            action == ExecutionDispatchContract.ACTION_RUN_WAKE_SELF_TEST -> startWakeSelfTestImmediately(command)
            action == ExecutionDispatchContract.ACTION_EVALUATE_SCHEDULE -> startScheduleEvaluation(command)
            else -> admitCommand(command)
        }
        return START_NOT_STICKY
    }

    /**
     * 唤醒自测不创建 WebView，在 FGS 提权后直接异步落库并通知，避免被同账号长批次堵住超过 2 分钟误报失败。
     */
    private fun startWakeSelfTestImmediately(intent: Intent) {
        synchronized(coordinatorLock) {
            if (admissionClosed) {
                applicationScope.launch { notifySelfTestDenied(intent) }
                return
            }
            activeEvaluations++
        }
        serviceScope.launch(Dispatchers.IO) {
            try {
                WakeSelfTestManager.resolve(applicationContext).executeAndNotify(
                    intent.getLongExtra(ExecutionDispatchContract.EXTRA_SELF_TEST_GENERATION, -1),
                    intent.getLongExtra(ExecutionDispatchContract.EXTRA_RECEIVED_AT_MS, System.currentTimeMillis()),
                    intent.getLongExtra(EXTRA_SERVICE_PROMOTED_AT_MS, System.currentTimeMillis()),
                    ProcessSessionRuntime.processSessionId,
                ) { cold, delay -> localNotifier.notifyWakeSelfTestResult(cold, delay) }
            } catch (ex: Exception) {
                logServiceException("wake_self_test_error", null, ex)
            } finally {
                withContext(NonCancellable) {
                    synchronized(coordinatorLock) { activeEvaluations-- }
                    maybeScheduleStopIfIdle()
                }
            }
        }
    }

    private fun recoverDeniedStart(intent: Intent, action: String) {
        val accountId = intent.accountId()
        val kind = commandKind(action)
        if (kind.isManualRequest()) synchronized(coordinatorLock) {
            val requestId = intent.requestId()
            pendingStarts.remove(requestId)
            if (!isStale(requestId)) {
                recordReceipt(accountId, requestId, kind, ExecutionRequestPhase.REJECTED, "无法启动前台执行服务")
            }
        }
        applicationScope.launch {
            logServiceFailure("fgs_recovery_error", accountId) {
                withTimeoutOrNull(8_000L) {
                    when {
                        kind == ExecutionCommandKind.WAKE_SELF_TEST ->
                            notifySelfTestDenied(intent)
                        kind.isAutomatic || action == ExecutionDispatchContract.ACTION_EVALUATE_SCHEDULE -> {
                            if (kind == ExecutionCommandKind.AUTO_SCAN) {
                                val nowMs = System.currentTimeMillis()
                                database.accountDao().updateLastAutoScanAttemptAt(accountId, nowMs, nowMs)
                            }
                            ScheduleCoordinator(applicationContext, database).rescheduleAfterHandoffFailure(source = "fgs_denied")
                        }
                        else -> Unit
                    }
                }
            }
        }
    }

    private suspend fun notifySelfTestDenied(intent: Intent) {
        WakeSelfTestManager.resolve(applicationContext).onFgsDenied(
            intent.getLongExtra(ExecutionDispatchContract.EXTRA_SELF_TEST_GENERATION, -1),
        )
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        DiagnosticLogStore.recordGlobal(category = "SERVICE", event = "task_removed", level = "INFO")
        super.onTaskRemoved(rootIntent)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return
        applicationScope.launch {
            DiagnosticLogStore.recordGlobal("SERVICE", "trim_memory", "INFO", "level=$level")
        }
    }

    override fun onDestroy() {
        closeAdmission("服务中断")
        synchronized(coordinatorLock) {
            val wasCurrent = activeService.compareAndSet(this, null)
            releaseWakeLock()
            if (wasCurrent && foregroundNotificationGuard.isInForeground) stopForegroundSafely()
        }
        serviceJob.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleForegroundTimeout(fgsType)
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    override fun onTimeout(startId: Int) {
        handleForegroundTimeout(ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
    }

    private fun handleForegroundTimeout(fgsType: Int) {
        closeAdmission("系统限制前台服务运行时长，执行已中断")
        synchronized(coordinatorLock) {
            stopForegroundSafely()
            releaseWakeLock()
            stopSelf(latestStartId)
        }
        serviceJob.cancel()
        applicationScope.launch {
            DiagnosticLogStore.recordGlobal("SERVICE", "fgs_timeout", "WARN", "fgsType=$fgsType")
        }
    }

    private fun closeAdmission(message: String) {
        val profiles = synchronized(coordinatorLock) {
            if (admissionClosed) return
            admissionClosed = true
            val queued = coordinator.closeAdmissionAndDrainPending()
            for (request in queued) {
                request.payload.dispatchLease.releaseOnce()
                failUnstarted(request.payload.intent, request.kind)
            }
            for ((requestId, command) in preparing) {
                synchronized(slots.lock) { slots.rememberStale(requestId) }
                command.dispatchLease.releaseOnce()
                failUnstarted(command.intent, commandKind(command.intent.action))
            }
            preparing.clear()
            for (run in activeRuns.values) {
                interruptRunLocked(run, message)
            }
            publishSnapshotAndNotification(refreshWidgets = queued.isNotEmpty())
            activeProfiles.toSet()
        }
        applicationScope.launch { CookieFlushCoordinator.requestFlushProfiles(profiles) }
    }

    private fun failUnstarted(intent: Intent, kind: ExecutionCommandKind) {
        if (kind.isManualRequest()) {
            recordReceipt(intent.accountId(), intent.requestId(), kind, ExecutionRequestPhase.FAILED, "服务中断，未开始")
        }
    }

    private fun admitCommand(intent: Intent) {
        val accountId = intent.accountId()
        val requestId = intent.requestId()
        val kind = commandKind(intent.action)
        val command = synchronized(coordinatorLock) {
            pendingStarts.remove(requestId)
            if (isStale(requestId) || requestId in preparing) {
                maybeScheduleStopIfIdle()
                return
            }
            if (admissionClosed) {
                synchronized(slots.lock) { slots.rememberStale(requestId) }
                failUnstarted(intent, kind)
                return
            }
            if (!ExecutionMutex.tryEnterExecutionDispatch()) {
                when {
                    kind.isAutomatic -> deferForInstallHandoff()
                    kind == ExecutionCommandKind.WAKE_SELF_TEST -> applicationScope.launch { notifySelfTestDenied(intent) }
                    else -> recordReceipt(
                        accountId, requestId, kind, ExecutionRequestPhase.REJECTED, ExecutionMutex.INSTALL_HANDOFF_MESSAGE,
                    )
                }
                maybeScheduleStopIfIdle()
                return
            }
            QueuedServiceCommand(intent, DispatchLease()).also {
                preparing[requestId] = it
                pendingAdmissions++
            }
        }

        // Register before yielding so a later Intent cannot overtake a slow account read.
        serviceScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                admissionOrder.withLock {
                    if (kind != ExecutionCommandKind.WAKE_SELF_TEST && !ProcessSessionRuntime.coldStartRecoveryGate.isReady) {
                        (application as? FlameApplication)?.requestColdStartRecovery()
                        ProcessSessionRuntime.awaitColdStartRecovery()
                    }
                    val account = if (kind == ExecutionCommandKind.WAKE_SELF_TEST) null else withContext(Dispatchers.IO) {
                        database.accountDao().getAccount(accountId)
                    }
                    val request = buildCoordinatorRequest(command, kind, account)
                    synchronized(coordinatorLock) {
                        if (preparing.remove(requestId) !== command) return@withLock
                        enqueueLocked(request)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (ex: Exception) {
                synchronized(coordinatorLock) {
                    if (preparing[requestId] === command && !admissionClosed && !isStale(requestId)) {
                        recordReceipt(accountId, requestId, kind, ExecutionRequestPhase.FAILED, "无法读取待执行任务")
                    }
                }
                logServiceException("admission_error", accountId, ex)
            } finally {
                synchronized(coordinatorLock) {
                    if (preparing[requestId] === command) {
                        preparing.remove(requestId)
                        command.dispatchLease.releaseOnce()
                    }
                    pendingAdmissions--
                }
                pumpDispatcher()
                maybeScheduleStopIfIdle()
            }
        }
    }

    private fun buildCoordinatorRequest(
        command: QueuedServiceCommand,
        kind: ExecutionCommandKind,
        account: AccountEntity?,
    ): CoordinatorRequest<QueuedServiceCommand> {
        val intent = command.intent
        val key = extractCommandKey(intent)
        val submittedAt = intent.getLongExtra(EXTRA_SUBMITTED_AT_MS, command.receivedAtEpochMs)
        return CoordinatorRequest(
            requestId = intent.requestId(),
            accountId = intent.accountId(),
            kind = kind,
            payload = command,
            targetId = key.targetId.takeIf { it.isNotBlank() && kind != ExecutionCommandKind.WAKE_SELF_TEST },
            dedupKey = serviceDedupKey(key, kind),
            selfUid = normalizedUid(account?.selfUid),
            windowEndEpochMs = intent.getLongExtra(ExecutionDispatchContract.EXTRA_WINDOW_END_EPOCH_MS, -1L)
                .takeIf { it > 0L },
            enqueuedAtEpochMs = submittedAt,
            queuedBusinessDate = intent.getStringExtra(ExecutionDispatchContract.EXTRA_QUEUED_BUSINESS_DATE)
                ?: account?.let { businessDate(it, Instant.ofEpochMilli(submittedAt)) },
        )
    }

    private fun enqueueLocked(request: CoordinatorRequest<QueuedServiceCommand>) {
        var enqueued = false
        try {
            val signals = CapacitySignalsReader.read(this)
            val (requestId, accountId, kind, command) = request
            when (val result = coordinator.enqueue(request, signals)) {
                EnqueueOutcome.ENQUEUED -> {
                    enqueued = true
                    acquireWakeLock()
                    publishSnapshotAndNotification(refreshWidgets = true, signals = signals)
                }
                is EnqueueOutcome.DEDUPLICATED -> {
                    if (requestId != result.existingRequestId) {
                        synchronized(slots.lock) { slots.rememberStale(requestId) }
                        ExecutionRuntimeBus.recordRequestAlias(accountId, requestId, result.existingRequestId)
                    }
                }
                EnqueueOutcome.REJECTED_NO_MULTI_PROFILE -> recordReceipt(
                    accountId, requestId, kind, ExecutionRequestPhase.REJECTED,
                    "当前系统 WebView 不支持多账号隔离，请更新 WebView 后重试",
                )
                EnqueueOutcome.REJECTED_STALE -> ExecutionRuntimeBus.clearSubmitting(accountId, requestId)
                EnqueueOutcome.REJECTED_CLOSED -> failUnstarted(command.intent, kind)
            }
        } catch (ex: Exception) {
            if (!enqueued && !isStale(request.requestId)) {
                recordReceipt(request.accountId, request.requestId, request.kind, ExecutionRequestPhase.FAILED, "任务入队失败")
            }
            logServiceException("enqueue_error", request.accountId, ex)
        } finally {
            if (!enqueued) request.payload.dispatchLease.releaseOnce()
        }
    }

    private fun startScheduleEvaluation(intent: Intent) {
        val lease = synchronized(coordinatorLock) {
            if (admissionClosed) return
            if (!ExecutionMutex.tryEnterExecutionDispatch()) {
                deferForInstallHandoff()
                return
            }
            activeEvaluations++
            DispatchLease()
        }
        serviceScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                logServiceFailure("schedule_evaluation_error", null) {
                    if (!ProcessSessionRuntime.coldStartRecoveryGate.isReady) {
                        (application as? FlameApplication)?.requestColdStartRecovery()
                    }
                    if (ProcessSessionRuntime.awaitColdStartRecovery()) {
                        withContext(Dispatchers.IO) { evaluateScheduleInService(intent) }
                    }
                }
            } finally {
                synchronized(coordinatorLock) {
                    lease.releaseOnce()
                    activeEvaluations--
                }
                pumpDispatcher()
                maybeScheduleStopIfIdle()
            }
        }
    }

    private fun deferForInstallHandoff() {
        activeEvaluations++
        serviceScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                logServiceFailure("install_handoff_reschedule_error", null) {
                    withContext(Dispatchers.IO) {
                        val scheduler = ScheduleCoordinator(applicationContext, database)
                        if (!scheduler.deferForInstallHandoff()) {
                            scheduler.rescheduleAll(source = ScheduleCoordinator.INSTALL_HANDOFF_CANCELLED_SOURCE)
                        }
                    }
                }
            } finally {
                synchronized(coordinatorLock) { activeEvaluations-- }
                maybeScheduleStopIfIdle()
            }
        }
    }

    private suspend fun evaluateScheduleInService(intent: Intent) {
        val kind = safeAlarmKind(intent.getStringExtra(ExecutionDispatchContract.EXTRA_ALARM_KIND))
        DiagnosticLogStore.recordGlobal("SERVICE", "task_started", "INFO", "kind=$kind")
        val aggregation = MultiAccountSchedulePlanner.evaluateAllAccounts(
            accountDao = database.accountDao(), targetDao = database.targetDao(),
            sendJobDao = database.sendJobDao(), scanRunDao = database.scanRunDao(), now = Instant.now(),
            officialSparkLitStore = officialSparkLitStore,
            schedulePreferencesStore = SchedulePreferencesStore.resolve(applicationContext),
            templateDao = database.templateDao(),
            accountNetworkDeferStore = AccountNetworkDeferStore.resolve(this),
        )
        val candidates = aggregation.dispatchPlans.mapNotNull { plan ->
            val account = database.accountDao().getAccount(plan.snapshot.accountId) ?: return@mapNotNull null
            val evaluation = plan.snapshot.evaluation
            val command = ExecutionDispatchContract.createExecutionServiceIntent(
                applicationContext, plan.action, account.id, "alarm_$kind",
            ).putExtra(ExecutionDispatchContract.EXTRA_QUEUED_BUSINESS_DATE, evaluation.businessDate.toString())
            evaluation.earliestDueCutoffAt?.let {
                command.putExtra(ExecutionDispatchContract.EXTRA_WINDOW_END_EPOCH_MS, it.toEpochMilli())
            }
            command.requestId()
            command to account
        }
        // One alarm's candidates enter together so dispatch can compare their deadlines.
        admissionOrder.withLock {
            synchronized(coordinatorLock) {
                if (admissionClosed) return
                for ((intent, account) in candidates) {
                    if (!ExecutionMutex.tryEnterExecutionDispatch()) break
                    val lease = DispatchLease()
                    val request = try {
                        buildCoordinatorRequest(QueuedServiceCommand(intent, lease), commandKind(intent.action), account)
                    } catch (ex: Exception) {
                        lease.releaseOnce()
                        throw ex
                    }
                    enqueueLocked(request)
                }
            }
        }
        if (kind == ScheduleCoordinator.KIND_WINDOW_RECOVERY) {
            // Earlier sibling recovery alarm consumed the single OS PendingIntent; immediately re-arm any preserved RUNNING account recovery alarm.
            ScheduleCoordinator(applicationContext, database).rescheduleAll(source = "recovery_relay")
        }
        DiagnosticLogStore.recordGlobal(
            "SCHED", "alarm_fire", "INFO",
            "kind=$kind due=${aggregation.snapshots.sumOf { it.evaluation.dueTargets.size }} " +
                "expired=${aggregation.snapshots.sumOf { it.evaluation.expiredTargets.size }} " +
                "authRecheck=${aggregation.snapshots.any { it.evaluation.shouldTriggerAuthRecheck }}",
        )
    }

    private fun handleCancelQueued(accountId: String, requestId: String): Boolean = synchronized(coordinatorLock) {
        val snapshot = buildSnapshot()
        val account = snapshot.account(accountId)
        val pending = preparing[requestId]
        val owner = snapshot.byAccount.values.firstOrNull { row ->
            row.active?.requestId == requestId || row.queued.any { it.requestId == requestId }
        }
        val busOwner = ExecutionRuntimeBus.snapshot.value.byAccount.values.firstOrNull { it.submitting?.requestId == requestId }
        if (listOfNotNull(owner?.accountId, busOwner?.accountId, pending?.intent?.accountId()).any { it != accountId }) {
            return false
        }
        if (account.active?.requestId == requestId || isStale(requestId)) return false
        val queued = account.queued.firstOrNull { it.requestId == requestId }
        val submitting = busOwner?.submitting
        if (pending == null && queued == null && submitting == null) {
            val cancelled = markUndeliveredRequestStale(accountId, requestId)
            if (cancelled) publishSnapshotAndNotification(refreshWidgets = true)
            maybeScheduleStopIfIdle()
            return cancelled
        }
        when (val outcome = coordinator.cancelQueued(requestId)) {
            CancelQueuedOutcome.ALREADY_RUNNING -> false
            else -> {
                preparing.remove(requestId)?.dispatchLease?.releaseOnce()
                val kind = when (outcome) {
                    is CancelQueuedOutcome.CANCELLED -> {
                        outcome.request.payload.dispatchLease.releaseOnce()
                        outcome.request.kind
                    }
                    else -> queued?.kind ?: submitting?.kind ?: commandKind(pending?.intent?.action)
                }
                recordReceipt(accountId, requestId, kind, ExecutionRequestPhase.CANCELLED, "已取消排队任务")
                publishSnapshotAndNotification(refreshWidgets = true)
                pumpDispatcher()
                maybeScheduleStopIfIdle()
                true
            }
        }
    }

    private fun pumpDispatcher() {
        synchronized(coordinatorLock) {
            if (admissionClosed || !foregroundNotificationGuard.isInForeground) return
            val signals = CapacitySignalsReader.read(this)
            val isAccountLoginLocked = accountLockPredicate(signals)
            while (true) {
                var profileToken: ExecutionMutex.SessionToken? = null
                val dispatched = coordinator.tryDispatchNext(signals, isAccountLoginLocked) { request ->
                    ExecutionMutex.tryAcquireSession(
                        owner = "fgs:${request.accountId}:${request.requestId}",
                        scopeKey = ExecutionMutex.scopeKeyForAccount(request.accountId, signals.multiProfileSupported),
                    ).also { profileToken = it } != null
                } ?: break
                val now = SystemClock.elapsedRealtime()
                val run = ActiveRun(
                    request = dispatched.request,
                    generation = dispatched.generation,
                    profileName = WebViewProfileRegistry.profileNameForAccount(dispatched.request.accountId),
                    profileToken = checkNotNull(profileToken),
                    startedAtElapsedMs = now,
                    coldStartDelayMs = dispatched.webViewColdStartDelayMs,
                )
                activeRuns[run.accountId] = run
                acquireWakeLock()
                startRunLocked(run)
                publishSnapshotAndNotification(refreshWidgets = true, signals = signals)
            }
            val snapshot = publishSnapshotAndNotification(signals = signals)
            // Non-WebView Profile holders and memory recovery may release without a slot event.
            if (snapshot.summary.queuedTaskCount > 0 && capacityRetryJob == null) {
                capacityRetryJob = serviceScope.launch {
                    delay(CAPACITY_RETRY_MS)
                    synchronized(coordinatorLock) { capacityRetryJob = null }
                    pumpDispatcher()
                }
            }
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun startRunLocked(run: ActiveRun) {
        run.worker = serviceScope.launch(start = CoroutineStart.ATOMIC) {
            try {
                // Do not enter the handler until the RUNNING snapshot and timeout job are installed.
                synchronized(coordinatorLock) { Unit }
                checkRunOpen(run)
                handleCommand(run)
            } catch (ce: CancellationException) {
                synchronized(coordinatorLock) { interruptRunLocked(run, "执行已中断") }
                throw ce
            } catch (ex: Exception) {
                logServiceException("cmd_error", run.accountId, ex)
                setRunResult(run, "执行任务发生异常（${ex.javaClass.simpleName}）", ExecutionRequestPhase.FAILED)
            } finally {
                withContext(NonCancellable) { finishRun(run) }
            }
        }
        run.hardTimeoutJob = serviceScope.launch {
            while (true) {
                val remaining = run.hardDeadlineElapsedMs - SystemClock.elapsedRealtime()
                if (remaining <= 0L) break
                delay(remaining)
            }
            synchronized(coordinatorLock) {
                if (activeRuns[run.accountId] === run) interruptRunLocked(run, "执行超过 10 分钟，任务已中断")
            }
        }
    }

    private fun interruptRunLocked(run: ActiveRun, message: String) {
        if (run.sealedForLateCallbacks.compareAndSet(false, true)) {
            run.interruption = message
            run.worker.cancel(CancellationException(message))
            applicationScope.launch {
                logServiceFailure("interrupt_convergence_error", run.accountId) { convergeRun(run) }
            }
        }
    }

    private suspend fun checkRunOpen(run: ActiveRun, session: DouyinWebExecutor.SessionHandle? = null) {
        currentCoroutineContext().ensureActive()
        if (SystemClock.elapsedRealtime() >= run.hardDeadlineElapsedMs) {
            synchronized(coordinatorLock) { interruptRunLocked(run, "执行超过 10 分钟，任务已中断") }
        }
        if (run.sealedForLateCallbacks.get() || session?.isRenderProcessGone == true) {
            throw CancellationException("执行会话已结束")
        }
    }

    private suspend fun <T> withRunSession(run: ActiveRun, block: suspend (DouyinWebExecutor.SessionHandle) -> T): T {
        checkRunOpen(run)
        synchronized(coordinatorLock) {
            if (run.sealedForLateCallbacks.get()) throw CancellationException("执行会话已结束")
            activeProfiles.add(run.profileName)
        }
        return executor.withOffscreenSession(
            accountId = run.accountId,
            coldStartDelayMs = run.coldStartDelayMs,
            onRenderProcessGone = { didCrash, priority ->
                synchronized(coordinatorLock) { interruptRunLocked(run, "抖音 WebView 已退出，执行中断") }
                applicationScope.launch {
                    DiagnosticLogStore.recordGlobal(
                        "SERVICE", "renderer_gone", "WARN", "didCrash=$didCrash priority=$priority",
                        accountTag = DiagnosticLogStore.safeAccountTag(run.accountId),
                    )
                }
            },
            block = block,
        )
    }

    private suspend fun handleCommand(run: ActiveRun) {
        val intent = run.request.payload.intent
        if (run.kind == ExecutionCommandKind.WAKE_SELF_TEST) {
            withContext(Dispatchers.IO) {
                WakeSelfTestManager.resolve(applicationContext).executeAndNotify(
                    intent.getLongExtra(ExecutionDispatchContract.EXTRA_SELF_TEST_GENERATION, -1),
                    intent.getLongExtra(ExecutionDispatchContract.EXTRA_RECEIVED_AT_MS, System.currentTimeMillis()),
                    intent.getLongExtra(EXTRA_SERVICE_PROMOTED_AT_MS, System.currentTimeMillis()),
                    ProcessSessionRuntime.processSessionId,
                ) { cold, delay -> localNotifier.notifyWakeSelfTestResult(cold, delay) }
            }
            return
        }
        if (!ProcessSessionRuntime.awaitColdStartRecovery()) {
            DiagnosticLogStore.recordGlobal("SERVICE", "cold_recovery_not_ready", "WARN")
            setRunResult(run, "启动恢复尚未完成，任务未执行", ExecutionRequestPhase.FAILED)
            return
        }
        val account = database.accountDao().getAccount(run.accountId)
        if (account == null) {
            setRunResult(run, "账号不存在或已删除", ExecutionRequestPhase.FAILED)
            return
        }
        if (run.selfUid != null && normalizedUid(account.selfUid) != run.selfUid) {
            // Concurrent admission was granted against the identity on the queued request.
            setRunResult(run, "排队期间账号身份已变更，请重新提交任务", ExecutionRequestPhase.FAILED)
            return
        }
        recoverCrashedJobsOnStartup(run)
        if (run.kind.isSend && !checkBusinessDate(run, account)) return
        val targetId = run.request.targetId.orEmpty()
        val reason = intent.getStringExtra(ExecutionDispatchContract.EXTRA_TRIGGER_REASON) ?: run.kind.name
        when (run.kind) {
            ExecutionCommandKind.SCHEDULED_SEND -> executeBatchLocked(run, scheduledOnly = true, reason = reason)
            ExecutionCommandKind.MANUAL_RESUME_BATCH -> executeBatchLocked(run, scheduledOnly = false, reason = reason)
            ExecutionCommandKind.MANUAL_FORCE_BATCH -> executeBatchLocked(run, scheduledOnly = false, forceAll = true, reason = reason)
            ExecutionCommandKind.MANUAL_SINGLE_SEND -> runSingleSendCommand(
                run, targetId, intent.getStringExtra(EXTRA_OVERRIDE_TEXT), intent.getBooleanExtra(EXTRA_FORCE_SINGLE_RESEND, false),
            )
            ExecutionCommandKind.AUTH_RECHECK -> runAuthRecheckCommand(run)
            ExecutionCommandKind.MANUAL_SCAN -> if (intent.action == ACTION_REPAIR_IDENTITY) {
                runSingleIdentityRepairCommand(run, targetId)
            } else runManualScanCommand(run)
            ExecutionCommandKind.AUTO_SCAN -> runAutoScanCommand(run)
            ExecutionCommandKind.MANUAL_PROBE -> runStructureProbeCommand(run)
            else -> setRunResult(run, "无法识别执行请求", ExecutionRequestPhase.REJECTED)
        }
    }

    private suspend fun recoverCrashedJobsOnStartup(run: ActiveRun) {
        checkRunOpen(run)
        // The Profile token excludes interactive login and any older service generation for this account.
        val hasUnknown = database.withTransaction {
            ExecutionServiceStoreOps.recoverInterruptedAccountAndJobs(
                accountId = run.accountId,
                accountDao = database.accountDao(),
                sendJobDao = database.sendJobDao(),
                nowMs = System.currentTimeMillis(),
                isMutexLocked = false,
                scanRunDao = database.scanRunDao(),
            )
        }
        if (hasUnknown) {
            sendUrgentBoth(
                accountId = run.accountId,
                category = UrgentCategory.UNKNOWN_REQUIRES_REVIEW,
                title = "发现未确认的发送任务",
                body = "上次执行中断时已有消息进入发送或确认阶段，请到首页核对结果，系统已阻止自动重发。",
            )
        }
    }

    private fun checkBusinessDate(run: ActiveRun, account: AccountEntity): Boolean {
        val queuedDay = run.request.queuedBusinessDate ?: return true
        if (queuedDay == businessDate(account)) return true
        val message = if (run.kind.isAutomatic) "定时发送窗口已失效" else "已跨入新的一天，请重新确认后发送"
        setRunResult(run, message, ExecutionRequestPhase.EXPIRED)
        return false
    }

    private suspend fun finishRun(run: ActiveRun) {
        synchronized(coordinatorLock) {
            activeCleanups++
            run.hardTimeoutJob.cancel()
        }
        try {
            run.persistenceLock.withLock {
                try {
                    convergeRunLocked(run)
                } catch (ex: Exception) {
                    logServiceException("run_convergence_error", run.accountId, ex)
                    setRunResult(run, "执行收尾失败，请核对发送结果", ExecutionRequestPhase.FAILED)
                } finally {
                    // A detached shutdown task must never touch Room after this Profile token is released.
                    run.converged = true
                }
            }
        } finally {
            synchronized(coordinatorLock) {
                run.sealedForLateCallbacks.set(true)
                activeRuns.remove(run.accountId)
                ExecutionMutex.releaseSession(run.profileToken)
                coordinator.completeRun(run.accountId, run.requestId, run.generation)
                run.dispatchLease.releaseOnce()
                activeCleanups--
                val interruption = run.interruption
                val unknownCount = run.batchOutcomes.count { it.status == JobStatus.UNKNOWN_REQUIRES_REVIEW }
                val message = if (interruption != null && unknownCount > 0) {
                    "$interruption，发送结果待核对"
                } else interruption ?: run.message ?: "任务已结束"
                recordReceipt(
                    run.accountId, run.requestId, run.kind,
                    if (interruption == null) run.phase else ExecutionRequestPhase.FAILED,
                    message,
                    skipSummary = run.skipSummary,
                    errorSummary = interruption ?: run.errorSummary,
                    batchMode = run.batchMode,
                    successCount = run.batchOutcomes.count { it.status == JobStatus.SUCCEEDED },
                    skippedCount = run.skippedCount,
                    failedCount = run.batchOutcomes.count { it.status != JobStatus.SUCCEEDED && it.status != JobStatus.UNKNOWN_REQUIRES_REVIEW },
                    unknownReviewCount = unknownCount,
                    scanRunId = run.scanRunId,
                )
                (activeService.get() ?: this).publishSnapshotAndNotification(refreshWidgets = true)
            }
            pumpDispatcher()
            val stillBusy = synchronized(coordinatorLock) { !admissionClosed && !isCompletelyIdleLocked() }
            if (stillBusy) {
                // 单账号收尾但仍有其他账号运行/排队时，立即重算闹钟与窗口补救，避免已结束账号的剩余目标漏重排
                serviceScope.launch(Dispatchers.IO) {
                    logServiceFailure("account_done_resched_error", run.accountId) {
                        ScheduleCoordinator(applicationContext, database).rescheduleAll(source = "account_done")
                    }
                }
            }
            maybeScheduleStopIfIdle()
        }
    }

    private suspend fun convergeRun(run: ActiveRun) = run.persistenceLock.withLock { convergeRunLocked(run) }

    private suspend fun convergeRunLocked(run: ActiveRun) {
        if (run.converged) return
        val jobId = run.currentJobId
        val attemptNo = run.currentAttemptNo
        if (jobId != null && attemptNo != null) {
            val dao = database.sendJobDao()
            val job = dao.getJobById(jobId)
            val recovered = job?.takeIf { it.accountId == run.accountId }?.let {
                SendGuard.recoverCrashedJobs(listOf(it)).singleOrNull()
            }
            if (job != null && recovered != null) {
                val won = dao.finalizeJobAndAttemptCas(
                    accountId = run.accountId,
                    jobId = job.id,
                    attemptNo = attemptNo,
                    expectedStatuses = listOf(job.status),
                    status = recovered.status,
                    failureClass = recovered.failureClass,
                    summaryDetail = recovered.summaryDetail,
                    updatedAt = recovered.updatedAt,
                )
                if (won) {
                    run.batchOutcomes.add(BatchTargetOutcome(recovered.status, recovered.failureClass))
                } else {
                    check(dao.getJobById(job.id)?.status !in SendGuard.CRASH_IN_PROGRESS_STATUSES) {
                        "中断的发送任务仍未收口"
                    }
                }
            }
            run.currentJobId = null
            run.currentAttemptNo = null
            run.inFlightConfirming.set(false)
        }
        if (run.batchStarted) {
            database.withTransaction {
                ExecutionServiceStoreOps.finalizeBatchAccountIfRunning(
                    run.accountId, database.accountDao(), run.batchOutcomes.toList(), System.currentTimeMillis(),
                )
            }
        }
        run.converged = true
    }

    private fun isCompletelyIdleLocked(): Boolean =
        !admissionClosed && activeRuns.isEmpty() && pendingAdmissions == 0 &&
            activeEvaluations == 0 && activeCleanups == 0 && coordinator.isIdle()

    private fun maybeScheduleStopIfIdle() {
        synchronized(coordinatorLock) {
            if (!foregroundNotificationGuard.isInForeground || !isCompletelyIdleLocked() || idleStopJob != null) return
            val generation = coordinator.currentGeneration()
            idleStopJob = serviceScope.launch(Dispatchers.IO) {
                try {
                    logServiceFailure("service_resched_error", null) {
                        ScheduleCoordinator(applicationContext, database).rescheduleAll(source = "service_done")
                    }
                } finally {
                    withContext(NonCancellable + Dispatchers.Main.immediate) {
                        synchronized(coordinatorLock) {
                            idleStopJob = null
                            if (isCompletelyIdleLocked()) {
                                if (coordinator.currentGeneration() != generation) {
                                    maybeScheduleStopIfIdle()
                                } else {
                                    val stopped = stopSelfResult(latestStartId)
                                    if (stopped) {
                                        stopForegroundSafely()
                                        releaseWakeLock()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun accountLockPredicate(signals: CapacitySignals): (String) -> Boolean = {
        ExecutionMutex.isLocked(ExecutionMutex.scopeKeyForAccount(it, signals.multiProfileSupported))
    }

    private fun buildSnapshot(signals: CapacitySignals = CapacitySignalsReader.read(this)): ExecutionSnapshot =
        coordinator.buildSnapshot(signals, accountLockPredicate(signals))

    private fun publishSnapshotAndNotification(
        refreshWidgets: Boolean = false,
        signals: CapacitySignals = CapacitySignalsReader.read(this),
    ): ExecutionSnapshot {
        val snapshot = buildSnapshot(signals)
        val current = activeService.get()
        if (current != null && current !== this) return snapshot
        ExecutionRuntimeBus.applyCoordinatorState(snapshot)
        updateForegroundProgress(formatForegroundSummaryNotification(snapshot))
        // Widget instances follow the selected account through the existing refresh API.
        if (refreshWidgets) applicationScope.launch { FlameStatusWidgetUpdater.requestUpdateAll(applicationContext) }
        return snapshot
    }

    private suspend fun logServiceFailure(event: String, accountId: String?, block: suspend () -> Unit) {
        try {
            block()
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            logServiceException(event, accountId, ex)
        }
    }

    private fun logServiceException(event: String, accountId: String?, ex: Exception) {
        DiagnosticLogStore.recordGlobal(
            "SERVICE", event, "ERROR", "ex=${ex.javaClass.simpleName}",
            accountTag = accountId?.let(DiagnosticLogStore::safeAccountTag),
        )
    }

    private suspend fun executeBatchLocked(
        run: ActiveRun,
        scheduledOnly: Boolean,
        forceAll: Boolean = false,
        reason: String,
        existingSession: DouyinWebExecutor.SessionHandle? = null,
        verifiedAuth: AuthCheckResult? = null,
    ) {
        val accountId = run.accountId
        val account = database.accountDao().getAccount(accountId) ?: return
        val mode = when {
            scheduledOnly -> BATCH_MODE_SCHEDULED
            forceAll -> BATCH_MODE_MANUAL_FORCE_ALL
            else -> BATCH_MODE_MANUAL_MAKEUP
        }
        run.batchMode = mode
        if (!checkBusinessDate(run, account)) return
        if (!account.enabled || account.status != AccountStatus.HEALTHY) {
            setRunResult(run, "账号当前处于非健康/暂停状态，请先按首页提示恢复后再发", ExecutionRequestPhase.FAILED)
            return
        }

        val now = Instant.now()
        val zoneId = DailySchedulePlanner.resolveZoneId(account.timezone)
        val todayStr = now.atZone(zoneId).toLocalDate().toString()
        val enabledTargets = database.targetDao().listEnabledTargets(accountId)
        val todayJobs = database.sendJobDao().listJobsForDate(accountId, todayStr)
        val jobsByTarget = todayJobs.groupBy { it.targetId }
        val litStore = OfficialSparkLitStore.globalOrNull() ?: officialSparkLitStore
        val skipScheduledOfficialLit = scheduledOnly &&
            SchedulePreferencesStore.resolve(applicationContext).isSkipOfficialLitToday(accountId)
        val skipReasons = linkedMapOf<String, Int>()
        val errorReasons = linkedMapOf<String, Int>()
        var officialLitSkipped = 0
        fun skip(reason: String) {
            run.skippedCount++
            ExecutionServiceStoreOps.incrementReasonCount(skipReasons, reason)
        }

        val confirmedResend = run.request.payload.intent.getBooleanExtra(EXTRA_CONFIRMED_RESEND, false)
        if (forceAll && !confirmedResend) {
            val hasSucceededOrLitToday = enabledTargets.any { target ->
                jobsByTarget[target.id].orEmpty().any { it.status == JobStatus.SUCCEEDED } ||
                    litStore.isOfficiallyLitToday(target.id, todayStr)
            }
            if (hasSucceededOrLitToday) {
                setRunResult(
                    run,
                    "排队期间已有好友发送成功，为防重复发送已取消，请重新确认后再续火",
                    ExecutionRequestPhase.EXPIRED,
                )
                return
            }
        }
        val scheduledTargets = if (scheduledOnly) {
            evaluateSendWindow(
                account, now, enabledTargets, todayJobs, skipScheduledOfficialLit,
                networkRestored = reason == "${ScheduleCoordinator.NETWORK_RESTORED_SOURCE}_scheduled",
            )
                .dueTargets.associateBy { it.target.id }
        } else emptyMap()
        val targets = when {
            scheduledOnly -> scheduledTargets.values.map { it.target }
            forceAll -> enabledTargets.filter { target ->
                SendGuard.canDispatchManualBatchForceAll(jobsByTarget[target.id].orEmpty()).also { allowed ->
                    if (!allowed) skip(ExecutionServiceStoreOps.SKIP_REASON_BLOCKED_REVIEW)
                }
            }
            else -> {
                val plan = ExecutionServiceStoreOps.planManualMakeupBatch(enabledTargets, jobsByTarget, todayStr, litStore)
                officialLitSkipped = plan.officialLitSkippedTargets.size
                repeat(officialLitSkipped) { skip(ExecutionServiceStoreOps.SKIP_REASON_OFFICIAL_LIT_TODAY) }
                plan.targetsToRun
            }
        }
        if (targets.isEmpty()) {
            if (scheduledOnly) {
                if (verifiedAuth == null) setRunResult(run, "当前没有符合发送窗口的好友", ExecutionRequestPhase.EXPIRED)
            } else {
                val skipSummary = ExecutionServiceStoreOps.formatSkipSummary(skipReasons)
                val message = ExecutionServiceStoreOps.resolveManualBatchNoopMessage(
                    enabledTargets, jobsByTarget, todayStr, forceAll, run.skippedCount, skipSummary, litStore,
                )
                val blocked = enabledTargets.any { SendGuard.hasBlockingUnknownOrInflight(jobsByTarget[it.id].orEmpty()) }
                setRunResult(run, message, skipSummary = if (blocked) ExecutionServiceStoreOps.SKIP_REASON_BLOCKED_REVIEW else skipSummary)
            }
            return
        }

        val slotId = if (forceAll) nextManualBatchSlotId() else SendGuard.DAILY_SLOT_ID
        val taskLabel = when (mode) {
            BATCH_MODE_SCHEDULED -> "正在执行今日自动续火…"
            BATCH_MODE_MANUAL_FORCE_ALL -> "正在执行今日续火…"
            else -> "正在补发今日未发好友…"
        }
        val accountTag = DiagnosticLogStore.safeAccountTag(accountId)
        DiagnosticLogStore.recordGlobal(
            "BATCH", "batch_start", "INFO", "mode=$mode enabled=${enabledTargets.size} run=${targets.size}",
            accountTag = accountTag,
        )
        updateProgressState(run, taskLabel, 0, targets.size, ExecutionRunStage.AUTH)

        val networkDeferStore = AccountNetworkDeferStore.resolve(this)
        val hadOfflineCatchup = scheduledTargets.values.any { it.isOfflineCatchup }
        fun deferScheduledNetwork(deviceConfirmedOffline: Boolean, observedOfflineAt: Instant = Instant.now()) {
            val deferredAt = Instant.now()
            if (!scheduledOnly || deferredAt.atZone(zoneId).toLocalDate().toString() != todayStr) return
            val offlineProofs = if (deviceConfirmedOffline &&
                observedOfflineAt.atZone(zoneId).toLocalDate().toString() == todayStr
            ) {
                scheduledTargets.values.filter {
                    // A coalesced future slot or an outage observed after cutoff never earns out-of-window eligibility.
                    !observedOfflineAt.isBefore(it.schedule.dueAt) &&
                        observedOfflineAt.isBefore(it.schedule.cutoffAt) &&
                        !observedOfflineAt.isBefore(it.effectiveDueAt)
                }.associate { it.target.id to OfflineTargetProof.fromSchedule(it.schedule) }
            } else {
                emptyMap()
            }
            networkDeferStore.recordScheduledNetworkDefer(
                businessDate = todayStr,
                accountId = accountId,
                dueProofs = offlineProofs,
                nowEpochMs = deferredAt.toEpochMilli(),
                waitingForConnectivity = deviceConfirmedOffline,
            )
            if (deviceConfirmedOffline && offlineProofs.isNotEmpty()) {
                ScheduleCoordinator(this, database).enqueueNetworkRestoredCatchupWork()
            }
        }

        if (existingSession == null && verifiedAuth == null) {
            val precheckObservedAt = Instant.now()
            val network = DeviceNetworkReadiness.awaitUsableNetwork(this)
            checkRunOpen(run)
            if (network is NetworkReadinessResult.Offline) {
                DiagnosticLogStore.recordGlobal(
                    "AUTH", "auth_offline_precheck", "WARN",
                    "mode=$mode scheduled=$scheduledOnly wifiDisabled=${network.wifiDisabled} " +
                        "waitedMs=${network.waitedMs} targets=${targets.size}",
                    accountTag = accountTag,
                )
                deferScheduledNetwork(deviceConfirmedOffline = true, observedOfflineAt = precheckObservedAt)
                val message = when {
                    !scheduledOnly -> "当前设备无可用网络，请联网后重试"
                    network.wifiDisabled -> "当前设备 Wi-Fi 已关闭且无可用网络，已整批顺延并在今日联网后自动补发"
                    else -> "当前网络不可用，已整批顺延等待网络恢复"
                }
                setRunResult(run, message, ExecutionRequestPhase.FAILED, errorSummary = message)
                return
            }
        }

        val executeInSession: suspend (DouyinWebExecutor.SessionHandle) -> Unit = execute@{ session ->
            val auth = verifiedAuth ?: checkAccountPage(session, account)
            checkRunOpen(run, session)
            if (verifiedAuth == null) {
                val transition = applyAuthProbeTransition(
                    accountId = accountId,
                    outcome = auth.outcome,
                    nowEpochMs = System.currentTimeMillis(),
                    skeletonMissingDespiteSession = auth.skeletonMissingDespiteSession,
                )
                if (auth.outcome != AuthProbeOutcome.AUTHENTICATED) {
                    if (auth.outcome == AuthProbeOutcome.NETWORK_ERROR && scheduledOnly) {
                        val observedAt = Instant.now()
                        val deviceOfflineNow = !DeviceNetworkReadiness.snapshot(this).usable
                        deferScheduledNetwork(deviceConfirmedOffline = deviceOfflineNow, observedOfflineAt = observedAt)
                    }
                    handleAuthFailureTransition(
                        run = run,
                        transition = transition,
                        authResult = auth,
                        scheduledOnly = scheduledOnly,
                    )
                    return@execute
                }
                if (!verifySendIdentity(run, account, auth)) {
                    networkDeferStore.clearAllForAccountDate(todayStr, accountId)
                    return@execute
                }
            }

            val runningAccount = run.persistenceLock.withLock {
                checkRunOpen(run, session)
                withContext(NonCancellable) {
                    database.withTransaction {
                        val latest = database.accountDao().getAccount(accountId) ?: return@withTransaction null
                        if (!latest.enabled || latest.status != AccountStatus.HEALTHY) return@withTransaction null
                        val running = latest.copy(status = AccountStatus.RUNNING, updatedAt = System.currentTimeMillis())
                        database.accountDao().updateStatus(accountId, running.status, running.updatedAt)
                        running
                    }?.also { run.batchStarted = true }
                }
            }
            if (runningAccount == null) {
                setRunResult(run, "账号已暂停或状态已变更，任务未发送", ExecutionRequestPhase.FAILED)
                return@execute
            }
            val minCooldown = runningAccount.cooldownMinSec.coerceIn(0, 60)
            val maxCooldown = runningAccount.cooldownMaxSec.coerceIn(minCooldown, 120)
            val eligibleTargets = if (skipScheduledOfficialLit) {
                updateProgressState(run, "正在实时核对抖音今日火花状态…", 0, targets.size, ExecutionRunStage.SCANNING)
                val activeTargets = database.targetDao().listActiveTargets(accountId)
                val scan = try {
                    executor.scanAllChats(existingTargets = activeTargets, session = session, accountId = accountId, skipAuthCheck = true)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (ex: Exception) {
                    logServiceException("pre_scan_error", accountId, ex)
                    null
                }
                checkRunOpen(run, session)
                if (scan is ScanExecutionResult.Success) {
                    syncOfficialSparkLitFromScan(
                        accountId, runningAccount.timezone, activeTargets, scan.snapshot.candidates, scan.snapshot.scannedAtEpochMs,
                    )
                }
                val plan = ExecutionServiceStoreOps.filterScheduledTargetsByOfficialLit(targets, jobsByTarget, todayStr, litStore)
                officialLitSkipped += plan.officialLitSkippedTargets.size
                repeat(plan.officialLitSkippedTargets.size) { skip(ExecutionServiceStoreOps.SKIP_REASON_OFFICIAL_LIT_TODAY) }
                networkDeferStore.removeOfflineTargets(todayStr, accountId, plan.officialLitSkippedTargets.map { it.id })
                plan.targetsToRun
            } else targets

            for ((index, target) in eligibleTargets.withIndex()) {
                if (index > 0 && maxCooldown > 0) {
                    updateProgressState(run, "冷却等待中（$index/${eligibleTargets.size}）…", index, eligibleTargets.size)
                    delay(Random.nextLong(minCooldown * 1000L, maxCooldown * 1000L + 1L))
                }

                checkRunOpen(run, session)
                val latest = database.accountDao().getAccount(accountId)
                if (latest == null || !latest.enabled || latest.status != AccountStatus.RUNNING) {
                    setRunResult(run, "账号状态已变更，已停止派发", ExecutionRequestPhase.FAILED)
                    break
                }
                if (DailySchedulePlanner.resolveZoneId(latest.timezone) != zoneId || businessDate(latest) != todayStr) {
                    val message = if (scheduledOnly) "定时发送窗口已失效" else "已跨入新的一天，请重新确认后发送"
                    setRunResult(run, message, ExecutionRequestPhase.EXPIRED)
                    break
                }
                val scheduledBoundary = if (scheduledOnly) {
                    resolveScheduledTargetBoundary(latest, scheduledTargets.getValue(target.id), skipScheduledOfficialLit)
                } else {
                    null
                }
                if (scheduledOnly && scheduledBoundary == null) {
                    skip("当前好友已不在可发送窗口")
                    continue
                }

                val progress = "正在执行今日续火任务 ${index + 1}/${eligibleTargets.size}"
                updateProgressState(run, progress, index, eligibleTargets.size, ExecutionRunStage.LOCATING)
                val outcome = executeSingleTargetJob(
                    run = run,
                    session = session,
                    account = latest,
                    target = target,
                    businessDate = todayStr,
                    slotId = slotId,
                    zoneId = zoneId,
                    overrideText = null,
                    skipIfOfficiallyLitToday = (!scheduledOnly && !forceAll) || skipScheduledOfficialLit,
                    scheduledBoundary = scheduledBoundary,
                )
                networkDeferStore.removeOfflineTargets(todayStr, accountId, listOf(target.id))
                when (outcome.outcomeType) {
                    TargetRunKind.SKIPPED -> skip(ExecutionServiceStoreOps.normalizeSkipReason(outcome.message))
                    TargetRunKind.UNKNOWN -> ExecutionServiceStoreOps.incrementReasonCount(errorReasons, "发送结果待核对")
                    TargetRunKind.FAILED -> ExecutionServiceStoreOps.incrementReasonCount(
                        errorReasons, ExecutionServiceStoreOps.formatFailureClassLabel(outcome.failureClass),
                    )
                    TargetRunKind.SUCCEEDED -> Unit
                }
                DiagnosticLogStore.recordGlobal(
                    "SEND", targetOutcomeEvent(outcome.outcomeType),
                    if (outcome.outcomeType == TargetRunKind.SUCCEEDED) "INFO" else "WARN",
                    "mode=$mode status=${outcome.finalJobStatus?.wireValue.orEmpty()} reason=${outcome.skipCode}" +
                        outcome.payloadKind?.let { " kind=$it" }.orEmpty() + outcome.stickerDetail,
                    accountTag = accountTag,
                )
                updateProgressState(run, progress, index + 1, eligibleTargets.size)
                if (outcome.skipCode == "crossed_midnight") {
                    val expiredMsg = if (scheduledOnly) "定时发送窗口已跨日失效" else "已跨入新的一天，请重新确认后发送"
                    setRunResult(run, expiredMsg, ExecutionRequestPhase.EXPIRED)
                    break
                }
                if (outcome.coreSkeletonBroken || outcome.failureClass == FailureClass.DOM_CHANGED) break
            }

            val finalizedAccount = run.persistenceLock.withLock {
                checkRunOpen(run, session)
                database.withTransaction {
                    ExecutionServiceStoreOps.finalizeBatchAccountIfRunning(
                        accountId, database.accountDao(), run.batchOutcomes, System.currentTimeMillis(),
                    )
                }
            }
            when (finalizedAccount?.status) {
                AccountStatus.DOM_BROKEN -> sendUrgentBoth(
                    accountId, UrgentCategory.DOM_BROKEN, "抖音页面核心结构异常",
                    "检测到聊天页核心元素失效，已停止自动发送。请前往设置页运行「网页结构体检」。", finalizedAccount,
                )
                AccountStatus.COOLDOWN -> sendUrgentBoth(
                    accountId, UrgentCategory.COOLDOWN, "连续失败熔断保护已触发",
                    "连续 ${finalizedAccount.failureStreak} 轮批处理均以终态失败收场，请打开 App 核对目标与模板后解除熔断。",
                    finalizedAccount,
                )
                else -> Unit
            }

            val outcomes = run.persistenceLock.withLock {
                checkRunOpen(run, session)
                run.batchOutcomes.toList()
            }
            val succeededCount = outcomes.count { it.status == JobStatus.SUCCEEDED }
            val unknownCount = outcomes.count { it.status == JobStatus.UNKNOWN_REQUIRES_REVIEW }
            val failedCount = outcomes.size - succeededCount - unknownCount
            val skipSummary = ExecutionServiceStoreOps.formatSkipSummary(skipReasons)
            val errorSummary = ExecutionServiceStoreOps.formatErrorSummary(errorReasons)
            val summary = ExecutionServiceStoreOps.formatBatchSummary(
                succeededCount, run.skippedCount, failedCount, unknownCount, skipSummary,
            ) + if (hadOfflineCatchup && succeededCount > 0) "（含断网恢复自动补发）" else ""
            if (run.phase == ExecutionRequestPhase.COMPLETED) {
                setRunResult(run, summary, skipSummary = skipSummary, errorSummary = errorSummary)
            }
            if (outcomes.isNotEmpty() || (scheduledOnly && officialLitSkipped > 0)) {
                sendDailySummaryBoth(accountId, "焰之契约者执行汇总", summary, account)
            }
            DiagnosticLogStore.recordGlobal(
                "BATCH", "batch_done", if (failedCount + unknownCount + run.skippedCount > 0) "WARN" else "INFO",
                "mode=$mode ok=$succeededCount skip=${run.skippedCount} fail=$failedCount unk=$unknownCount" +
                    ExecutionServiceStoreOps.batchStickerDetail(outcomes),
                accountTag = accountTag,
            )
            Log.i(TAG, "Batch finished reason=$reason mode=$mode ok=$succeededCount")
        }
        if (existingSession == null) withRunSession(run, executeInSession) else executeInSession(existingSession)
    }

    private suspend fun evaluateSendWindow(
        account: AccountEntity,
        now: Instant,
        targets: List<ContractTargetEntity>,
        jobs: List<SendJobEntity>,
        skipOfficialLit: Boolean,
        networkRestored: Boolean = false,
    ): ScheduleEvaluation {
        val zoneId = DailySchedulePlanner.resolveZoneId(account.timezone)
        val todayStr = now.atZone(zoneId).toLocalDate().toString()
        val litIds = if (skipOfficialLit) {
            (OfficialSparkLitStore.globalOrNull() ?: officialSparkLitStore)
                .todayLitTargetIds(account.id, todayStr)
        } else emptySet()
        return DailySchedulePlanner.evaluateNow(
            now = now,
            account = account,
            targets = targets,
            todayJobs = jobs,
            zoneId = zoneId,
            networkDeferCountToday = countNetworkDefers(jobs),
            skipOfficialLitTargetIds = litIds,
            validTemplateIds = database.templateDao().listTemplates(account.id).filter { it.enabled }.map { it.id }.toSet(),
            accountNetworkDefer = AccountNetworkDeferStore.resolve(this).stateForScheduling(todayStr, account.id, networkRestored),
        )
    }

    private data class ScheduledTargetBoundary(
        val original: ScheduledTarget,
        val cutoffAtEpochMs: Long,
        val windowStartAtEpochMs: Long?,
    )

    private suspend fun resolveScheduledTargetBoundary(
        account: AccountEntity,
        original: ScheduledTarget,
        skipOfficialLit: Boolean,
    ): ScheduledTargetBoundary? {
        val now = Instant.now()
        if (!now.isBefore(original.cutoffAt)) return null
        if (original.schedule.windowStartAt != null && now.isBefore(original.schedule.windowStartAt)) return null
        val enabledTargets = database.targetDao().listEnabledTargets(account.id)
        if (enabledTargets.none { it.id == original.target.id }) return null
        val jobs = database.sendJobDao().listJobsForDate(account.id, original.schedule.businessDate.toString())
        val evaluation = evaluateSendWindow(account.copy(status = AccountStatus.HEALTHY), now, enabledTargets, jobs, skipOfficialLit)
        if (evaluation.businessDate != original.schedule.businessDate) return null
        val latestDue = evaluation.dueTargets.firstOrNull { it.target.id == original.target.id }
        if (latestDue != null) {
            val effectiveCutoff = minOf(original.cutoffAt, latestDue.cutoffAt)
            val effectiveWinStart = listOfNotNull(original.schedule.windowStartAt, latestDue.schedule.windowStartAt).maxOrNull()
            if (!now.isBefore(effectiveCutoff)) return null
            if (effectiveWinStart != null && now.isBefore(effectiveWinStart)) return null
            return ScheduledTargetBoundary(
                original = original,
                cutoffAtEpochMs = effectiveCutoff.toEpochMilli(),
                windowStartAtEpochMs = effectiveWinStart?.toEpochMilli(),
            )
        }
        // Preserve the original five-minute coalescing decision only while the planned slot is unchanged.
        val preserved = evaluation.pendingTargets.firstOrNull {
            it.target.id == original.target.id &&
                it.effectiveDueAt == original.effectiveDueAt &&
                it.cutoffAt == original.cutoffAt
        } ?: return null
        val effectiveWinStart = listOfNotNull(original.schedule.windowStartAt, preserved.schedule.windowStartAt).maxOrNull()
        if (effectiveWinStart != null && now.isBefore(effectiveWinStart)) return null
        return ScheduledTargetBoundary(
            original = original,
            cutoffAtEpochMs = original.cutoffAt.toEpochMilli(),
            windowStartAtEpochMs = effectiveWinStart?.toEpochMilli(),
        )
    }

    private suspend fun checkAccountPage(
        session: DouyinWebExecutor.SessionHandle,
        account: AccountEntity,
    ): AuthCheckResult = AccountSwitchGuard.requireComparableIdentity(
        account, executor.checkAuthAndIdentity(session = session, accountId = account.id),
    )

    private suspend fun verifySendIdentity(run: ActiveRun, account: AccountEntity, auth: AuthCheckResult): Boolean {
        if (auth.selfUid == null && auth.douyinNickname == null) return true
        val hasTargets = database.targetDao().countActiveTargets(account.id) > 0
        val decision = AccountSwitchGuard.checkLoginIdentity(
            prevUid = account.selfUid,
            newUid = auth.selfUid,
            prevNick = account.douyinNickname,
            newNick = auth.douyinNickname,
            hasTargets = hasTargets,
        )
        if (decision != SwitchDecision.REQUIRE_USER_CHOICE) {
            syncProbeIdentity(account.id, auth.selfUid, auth.douyinNickname, System.currentTimeMillis())
            return true
        }
        val now = System.currentTimeMillis()
        database.accountDao().updateStatus(account.id, AccountStatus.PAUSED, now)
        synchronized(coordinatorLock) {
            if (!run.sealedForLateCallbacks.get()) ExecutionRuntimeBus.setLoginChoicePrompt(account.id, true, now)
        }
        val message = "检测到当前登录的抖音号与历史名单不一致，已暂停发送等待确认"
        setRunResult(run, message, ExecutionRequestPhase.FAILED, errorSummary = message)
        sendUrgentBoth(
            account.id, UrgentCategory.AUTH_EXPIRED, "检测到抖音账号变更",
            "当前网页登录账号与此前绑定账号不一致，已暂停自动续火，请打开 App 确认处理。", account,
        )
        return false
    }

    private suspend fun applyAuthProbeTransition(
        accountId: String,
        outcome: AuthProbeOutcome,
        nowEpochMs: Long,
        skeletonMissingDespiteSession: Boolean = false,
        deferNetworkRecheck: Boolean = false,
    ): AuthTransitionResult {
        val transition = database.withTransaction {
            val dao = database.accountDao()
            val latest = checkNotNull(dao.getAccount(accountId)) { "账号不存在" }
            val result = AccountHealthReducer.onAuthProbeResult(
                account = latest,
                outcome = outcome,
                nowEpochMs = nowEpochMs,
                skeletonMissingDespiteSession = skeletonMissingDespiteSession,
                deferNetworkRecheck = deferNetworkRecheck,
            )
            val next = result.account
            dao.updateAuthProbeTransition(
                accountId, next.status, next.authFailCount, next.lastVerifiedAt, next.updatedAt,
                next.pageLoadFailures, next.pageRecheckAt,
            )
            result
        }
        if (outcome != AuthProbeOutcome.NETWORK_ERROR) {
            val store = AccountNetworkDeferStore.resolve(this)
            val zoneId = DailySchedulePlanner.resolveZoneId(transition.account.timezone)
            val todayStr = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId).toLocalDate().toString()
            if (outcome == AuthProbeOutcome.AUTHENTICATED) {
                // Keep offline eligibility available to live checks for each remaining target in the batch.
                store.clearOnNetworkRecovered(todayStr, accountId)
            } else if (transition.recheckDelayMinutes == null) {
                store.clearAllForAccountDate(todayStr, accountId)
            }
        }
        return transition
    }

    private suspend fun syncProbeIdentity(
        accountId: String, selfUid: String?, douyinNickname: String?, verifiedAt: Long,
    ) = database.withTransaction {
        val dao = database.accountDao()
        val latest = dao.getAccount(accountId) ?: return@withTransaction
        dao.updateLoginIdentity(accountId, selfUid ?: latest.selfUid, douyinNickname ?: latest.douyinNickname, verifiedAt)
    }

    private suspend fun handleAuthFailureTransition(
        run: ActiveRun,
        transition: AuthTransitionResult,
        authResult: AuthCheckResult,
        scheduledOnly: Boolean,
    ) {
        val account = transition.account
        val now = Instant.now()
        val accountTag = DiagnosticLogStore.safeAccountTag(account.id)
        DiagnosticLogStore.recordGlobal(
            category = "AUTH",
            event = "auth_gate",
            level = "WARN",
            detail = "outcome=${authResult.outcome.name} skelMiss=${authResult.skeletonMissingDespiteSession} " +
                "fails=${account.authFailCount} pageFails=${account.pageLoadFailures} " +
                "recheckMin=${transition.recheckDelayMinutes ?: 0} status=${account.status.wireValue}",
            accountTag = accountTag,
        )

        when (authResult.outcome) {
            AuthProbeOutcome.NETWORK_ERROR -> {
                val msg = if (scheduledOnly) "当前网络异常，已整批顺延等待网络恢复" else "当前网络异常，请联网后重试"
                setRunResult(run, msg, ExecutionRequestPhase.FAILED, errorSummary = msg)
            }

            AuthProbeOutcome.VERIFICATION_REQUIRED -> {
                if (transition.shouldNotifyUrgent) {
                    sendUrgentBoth(
                        accountId = account.id,
                        category = UrgentCategory.VERIFICATION_REQUIRED,
                        title = "抖音触发身份验证",
                        body = "检测到风控身份验证弹窗，已立即停止发送。请打开 App 进入保留态验证页完成校验。",
                        knownAccount = account,
                    )
                }
                val msg = "检测到身份验证风控弹窗，已停发等待人工完成验证"
                setRunResult(run, msg, ExecutionRequestPhase.FAILED, errorSummary = msg)
            }

            AuthProbeOutcome.UNAUTHENTICATED -> {
                val delay = transition.recheckDelayMinutes
                if (delay != null && account.enabled) {
                    // 主闹钟按全账号最早的复查时间重排。页面复查不能覆盖其他账号的登录复查。
                    val coordinator = ScheduleCoordinator(this@ExecutionForegroundService, database)
                    coordinator.rescheduleAll(now)
                    if (account.pageRecheckAt == null) coordinator.scheduleAuthRecheckIn10Minutes(now)
                    val msg = if (account.pageRecheckAt != null) {
                        "抖音聊天页还没加载好，${delay} 分钟后自动检查"
                    } else {
                        "暂时没能确认登录状态，${delay} 分钟后自动检查"
                    }
                    if (transition.shouldNotifyUrgent) {
                        sendUrgentBoth(
                            account.id, UrgentCategory.CHAT_NOT_READY, "抖音聊天页多次没加载好",
                            "$msg。也可以打开「设置 → 网页诊断与定位器维护 → 运行网页结构体检」。", account,
                        )
                    }
                    setRunResult(run, msg, ExecutionRequestPhase.FAILED, errorSummary = msg)
                } else if (transition.shouldNotifyUrgent) {
                    sendUrgentBoth(
                        accountId = account.id,
                        category = UrgentCategory.AUTH_EXPIRED,
                        title = "抖音登录态已失效",
                        body = "连续两次确认未检测到已登录会话列表，请打开 App 重新扫码登录。",
                        knownAccount = account,
                    )
                    val msg = "连续 2 次确认登录态失效，请重新扫码"
                    setRunResult(run, msg, ExecutionRequestPhase.FAILED, errorSummary = msg)
                } else {
                    val msg = authResult.detail ?: "未检测到有效登录态"
                    setRunResult(run, msg, ExecutionRequestPhase.FAILED, errorSummary = msg)
                }
            }

            AuthProbeOutcome.AUTHENTICATED -> Unit
        }
    }

    private suspend fun runAuthRecheckCommand(run: ActiveRun) {
        val accountId = run.accountId
        val account = database.accountDao().getAccount(accountId) ?: return
        if (!account.enabled || account.status != AccountStatus.HEALTHY) return
        val due = DailySchedulePlanner.authRecheckAt(account) ?: return
        if (Instant.now().isBefore(due)) return
        updateProgressState(run, "正在检查抖音聊天页…", 0, 1, ExecutionRunStage.AUTH)
        val network = DeviceNetworkReadiness.awaitUsableNetwork(this)
        checkRunOpen(run)
        if (network is NetworkReadinessResult.Offline) {
            DiagnosticLogStore.recordGlobal(
                "AUTH", "auth_offline_precheck", "WARN",
                "mode=auth_recheck scheduled=true wifiDisabled=${network.wifiDisabled} waitedMs=${network.waitedMs}",
                accountTag = DiagnosticLogStore.safeAccountTag(accountId),
            )
            ScheduleCoordinator(this, database).enqueueNetworkRestoredCatchupWork()
            val msg = if (network.wifiDisabled) {
                "当前设备 Wi-Fi 已关闭，待联网后自动继续复判"
            } else {
                "当前网络不可用，待联网后自动继续复判"
            }
            setRunResult(run, msg, ExecutionRequestPhase.FAILED, errorSummary = msg)
            return
        }
        withRunSession(run) { session ->
            val auth = checkAccountPage(session, account)
            checkRunOpen(run, session)
            val now = Instant.now()
            val deferNetworkRecheck = auth.outcome == AuthProbeOutcome.NETWORK_ERROR &&
                DeviceNetworkReadiness.snapshot(this).usable
            val transition = applyAuthProbeTransition(
                accountId = accountId,
                outcome = auth.outcome,
                nowEpochMs = now.toEpochMilli(),
                skeletonMissingDespiteSession = auth.skeletonMissingDespiteSession,
                deferNetworkRecheck = deferNetworkRecheck,
            )
            when (auth.outcome) {
                AuthProbeOutcome.AUTHENTICATED -> {
                    if (!verifySendIdentity(run, account, auth)) return@withRunSession
                    setRunResult(run, "登录态复判通过，已恢复正常调度")
                    executeBatchLocked(
                        run, scheduledOnly = true, reason = "auth_recheck_recovered",
                        existingSession = session, verifiedAuth = auth,
                    )
                }
                AuthProbeOutcome.VERIFICATION_REQUIRED,
                AuthProbeOutcome.UNAUTHENTICATED,
                -> handleAuthFailureTransition(
                    run = run,
                    transition = transition,
                    authResult = auth,
                    scheduledOnly = true,
                )
                AuthProbeOutcome.NETWORK_ERROR -> {
                    DiagnosticLogStore.recordGlobal(
                        category = "AUTH",
                        event = "auth_gate",
                        level = "WARN",
                        detail = "outcome=NETWORK_ERROR skelMiss=false fails=${transition.account.authFailCount} " +
                            "recheckMin=${transition.recheckDelayMinutes ?: 0} status=${transition.account.status.wireValue}",
                        accountTag = DiagnosticLogStore.safeAccountTag(accountId),
                    )
                    val scheduler = ScheduleCoordinator(applicationContext, database)
                    if (deferNetworkRecheck) {
                        scheduler.rescheduleAll(now)
                    } else {
                        scheduler.enqueueNetworkRestoredCatchupWork()
                    }
                    val msg = auth.detail ?: "网络异常，登录复检未完成"
                    setRunResult(run, msg, ExecutionRequestPhase.FAILED, errorSummary = msg)
                }
            }
        }
    }

    private suspend fun runSingleSendCommand(
        run: ActiveRun,
        targetId: String,
        overrideText: String?,
        forceResend: Boolean,
    ) {
        val accountId = run.accountId
        val account = database.accountDao().getAccount(accountId) ?: return
        if (!checkBusinessDate(run, account)) return
        val target = database.targetDao().getById(targetId)
        if (target == null || target.deletedAt != null || target.accountId != accountId) {
            setRunResult(run, "好友不存在或已删除", ExecutionRequestPhase.FAILED)
            return
        }
        val zoneId = DailySchedulePlanner.resolveZoneId(account.timezone)
        val todayStr = businessDate(account)
        val todayJobs = database.sendJobDao().listJobsForTargetDate(accountId, targetId, todayStr)
        val decision = SendGuard.checkManualSend(todayJobs)
        if (decision == ManualSendDecision.BLOCKED_UNKNOWN_OR_INFLIGHT) {
            val message = "请先在首页横幅核对今日未知发送结果"
            run.skippedCount++
            setRunResult(run, message, skipSummary = message)
            return
        }
        if (!forceResend && decision == ManualSendDecision.CONFIRM_ALREADY_SUCCEEDED) {
            val message = "已被前序任务发送完成"
            run.skippedCount++
            setRunResult(run, message, skipSummary = message)
            return
        }
        updateProgressState(run, "正在执行单发测试…", 0, 1, ExecutionRunStage.AUTH)
        withRunSession(run) { session ->
            val auth = checkAccountPage(session, account)
            checkRunOpen(run, session)
            val transition = applyAuthProbeTransition(
                accountId = accountId,
                outcome = auth.outcome,
                nowEpochMs = System.currentTimeMillis(),
                skeletonMissingDespiteSession = auth.skeletonMissingDespiteSession,
            )
            if (auth.outcome != AuthProbeOutcome.AUTHENTICATED) {
                handleAuthFailureTransition(run, transition, auth, scheduledOnly = false)
                return@withRunSession
            }
            if (!verifySendIdentity(run, account, auth) || !checkBusinessDate(run, transition.account)) return@withRunSession

            val latestTargetJobs = database.sendJobDao().listJobsForTargetDate(accountId, target.id, todayStr)
            if (!forceResend && latestTargetJobs.any { it.status == JobStatus.SUCCEEDED }) {
                val message = "已被前序任务发送完成"
                run.skippedCount++
                setRunResult(run, message, skipSummary = message)
                return@withRunSession
            }
            val slotId = when {
                forceResend -> SendGuard.manualSlotId(System.currentTimeMillis())
                SendGuard.canDispatchDaily(latestTargetJobs) -> SendGuard.DAILY_SLOT_ID
                // 当日 daily 已终止（FAILED_TERMINAL / CANCELLED）且无待核对/在途/已成功记录时，
                // 用户显式触发的手动单发改用独立手动槽位，避免与 SendGuard.checkManualSend 冲突导致空跳过。
                !SendGuard.hasBlockingUnknownOrInflight(latestTargetJobs) ->
                    SendGuard.manualSlotId(System.currentTimeMillis())
                else -> SendGuard.DAILY_SLOT_ID
            }
            val outcome = executeSingleTargetJob(
                run, session, transition.account, target, todayStr, slotId, zoneId, overrideText,
            )
            val latestAccount = database.withTransaction {
                val dao = database.accountDao()
                val latest = dao.getAccount(accountId) ?: return@withTransaction null
                val next = when {
                    outcome.outcomeType == TargetRunKind.SUCCEEDED ->
                        AccountHealthReducer.onSingleSendSucceeded(latest, System.currentTimeMillis())
                    outcome.coreSkeletonBroken || outcome.failureClass == FailureClass.DOM_CHANGED ->
                        AccountHealthReducer.onBatchFinished(
                            latest, listOf(BatchTargetOutcome(outcome.finalJobStatus ?: JobStatus.FAILED_TERMINAL, outcome.failureClass, true)),
                        )
                    else -> return@withTransaction latest
                }
                dao.updateBatchOutcomeHealth(accountId, next.status, next.failureStreak, next.lastSuccessAt, next.updatedAt)
                next
            }
            if (outcome.coreSkeletonBroken || outcome.failureClass == FailureClass.DOM_CHANGED) {
                sendUrgentBoth(
                    accountId, UrgentCategory.DOM_BROKEN, "抖音页面核心结构异常",
                    "单发测试检测到核心定位缺失，请到设置页运行「网页结构体检」。", latestAccount,
                )
            }
            val skipped = outcome.outcomeType == TargetRunKind.SKIPPED
            val failed = outcome.outcomeType == TargetRunKind.FAILED || outcome.outcomeType == TargetRunKind.UNKNOWN
            if (skipped) run.skippedCount++
            val message = if (!forceResend && outcome.skipCode == "already_done_today") "已被前序任务发送完成" else outcome.message
            setRunResult(
                run, message,
                phase = if (failed) ExecutionRequestPhase.FAILED else ExecutionRequestPhase.COMPLETED,
                skipSummary = message.takeIf { skipped },
                errorSummary = message.takeIf { failed },
            )
            updateProgressState(run, message, 1, 1, ExecutionRunStage.FINISHING)
            DiagnosticLogStore.recordGlobal(
                "SEND", "single_send_done", if (outcome.outcomeType == TargetRunKind.SUCCEEDED) "INFO" else "WARN",
                "kind=${outcome.outcomeType.name} class=${outcome.failureClass?.wireValue ?: "none"} skip=${outcome.skipCode}" +
                    outcome.stickerDetail,
                accountTag = DiagnosticLogStore.safeAccountTag(accountId),
            )
        }
    }

    private suspend fun runManualScanCommand(run: ActiveRun) {
        val account = database.accountDao().getAccount(run.accountId) ?: return
        runScan(run, account, database.targetDao().listActiveTargets(run.accountId), automatic = false)
    }

    private suspend fun runAutoScanCommand(run: ActiveRun) {
        val accountId = run.accountId
        val account = database.accountDao().getAccount(accountId) ?: return
        val activeTargets = database.targetDao().listActiveTargets(accountId)
        val scanDao = database.scanRunDao()
        val now = Instant.now()
        val evaluation = AutoScanPlanner.evaluate(
            now = now,
            account = account,
            enabledTargets = activeTargets,
            latestCompletedScan = scanDao.getLatestCompletedScanRun(accountId),
            latestAnyScan = scanDao.getLatestScanRun(accountId),
            zoneId = DailySchedulePlanner.resolveZoneId(account.timezone),
        )
        if (!evaluation.shouldTriggerNow) {
            setRunResult(run, "当前无需自动扫描", ExecutionRequestPhase.EXPIRED)
            return
        }
        checkRunOpen(run)
        val startedAt = now.toEpochMilli()
        database.accountDao().updateLastAutoScanAttemptAt(accountId, startedAt, startedAt)
        runScan(run, account, activeTargets, automatic = true)
    }

    private suspend fun runScan(
        run: ActiveRun,
        account: AccountEntity,
        targets: List<ContractTargetEntity>,
        automatic: Boolean,
    ) {
        val accountId = account.id
        val scanId = UUID.randomUUID().toString()
        val scan = ScanRunEntity(
            id = scanId,
            accountId = accountId,
            source = if (automatic) "automatic" else "manual",
            status = ScanRunStatus.RUNNING,
            startedAt = System.currentTimeMillis(),
        )
        val scanDao = database.scanRunDao()
        run.scanRunId = scanId
        ExecutionServiceStoreOps.runWithScanRecovery(scan, scanDao) {
            scanDao.insert(scan)
            val task = if (automatic) "正在自动同步抖音会话…" else "正在扫描抖音会话…"
            updateProgressState(run, task, 0, 0, ExecutionRunStage.SCANNING, scanDiscoveredCount = 0)
            val result = withRunSession(run) { session ->
                executor.scanAllChats(
                    existingTargets = targets,
                    scanRunId = scanId,
                    onProgress = { count ->
                        updateProgressState(run, "已扫描发现 $count 条会话…", 0, 0, scanDiscoveredCount = count)
                    },
                    session = session,
                    accountId = accountId,
                ).also { checkRunOpen(run, session) }
            }
            checkRunOpen(run)
            val finishedAt = System.currentTimeMillis()
            when (result) {
                is ScanExecutionResult.Success -> {
                    val auth = AccountSwitchGuard.requireComparableIdentity(
                        account, AuthCheckResult(AuthProbeOutcome.AUTHENTICATED, result.selfUid, result.douyinNickname),
                    )
                    if (auth.outcome != AuthProbeOutcome.AUTHENTICATED) {
                        scanDao.update(scan.copy(status = ScanRunStatus.FAILED, finishedAt = finishedAt))
                        val transition = applyAuthProbeTransition(
                            accountId, auth.outcome, finishedAt, auth.skeletonMissingDespiteSession,
                        )
                        handleAuthFailureTransition(run, transition, auth, scheduledOnly = false)
                        return@runWithScanRecovery
                    }
                    if (!verifySendIdentity(run, account, auth)) {
                        scanDao.update(scan.copy(status = ScanRunStatus.FAILED, finishedAt = finishedAt))
                        return@runWithScanRecovery
                    }
                    val evaluated = SparkDeteriorationDetector.evaluate(targets, result.snapshot.candidates, finishedAt)
                    val encoded = ScanReconciliationCodec.encode(result.snapshot)
                    database.withTransaction {
                        for (update in evaluated.updates) {
                            database.targetDao().updateOfficialSparkSnapshot(
                                update.targetId, update.sparkDays, update.sparkKind, update.sparkLabel, update.scannedAtEpochMs,
                            )
                        }
                        scanDao.update(
                            scan.copy(
                                status = ScanRunStatus.COMPLETED,
                                discoveredCount = result.snapshot.discoveredCount,
                                sparkCount = result.snapshot.sparkCount,
                                reconciliationJson = encoded,
                                finishedAt = finishedAt,
                                alertSummary = if (automatic) ExecutionServiceStoreOps.formatSparkDeteriorationAlertSummary(evaluated.alerts) else null,
                            ),
                        )
                        applyAuthProbeTransition(accountId, AuthProbeOutcome.AUTHENTICATED, finishedAt)
                    }
                    checkRunOpen(run)
                    syncOfficialSparkLitFromScan(accountId, account.timezone, targets, result.snapshot.candidates, finishedAt)
                    synchronized(coordinatorLock) {
                        if (!run.sealedForLateCallbacks.get()) {
                            ExecutionRuntimeBus.recordAccountScanSnapshot(accountId, result.snapshot, finishedAt)
                        }
                    }
                    val summary = if (automatic && evaluated.alerts.isNotEmpty()) {
                        "自动同步完成：发现 ${evaluated.alerts.size} 位好友火花告急"
                    } else {
                        val prefix = if (automatic) "自动同步完成" else "扫描完成"
                        "$prefix：共 ${result.snapshot.discoveredCount} 条会话，含官方火花 ${result.snapshot.sparkCount} 条"
                    }
                    setRunResult(run, summary)
                    if (automatic && evaluated.alerts.isNotEmpty()) {
                        sendUrgentBoth(
                            accountId, UrgentCategory.SPARK_DETERIORATING, "好友火花告急",
                            ExecutionServiceStoreOps.formatSparkDeteriorationAlertBody(evaluated.alerts), account,
                        )
                    }
                }
                is ScanExecutionResult.AuthOrGateFailure -> {
                    scanDao.update(scan.copy(status = ScanRunStatus.FAILED, finishedAt = finishedAt))
                    val transition = applyAuthProbeTransition(
                        accountId = accountId,
                        outcome = result.outcome,
                        nowEpochMs = finishedAt,
                        skeletonMissingDespiteSession = result.skeletonMissingDespiteSession,
                    )
                    handleAuthFailureTransition(
                        run, transition,
                        AuthCheckResult(
                            outcome = result.outcome,
                            detail = result.detail,
                            skeletonMissingDespiteSession = result.skeletonMissingDespiteSession,
                        ),
                        scheduledOnly = false,
                    )
                }
                is ScanExecutionResult.Error -> {
                    scanDao.update(scan.copy(status = ScanRunStatus.FAILED, finishedAt = finishedAt))
                    setRunResult(run, result.detail, ExecutionRequestPhase.FAILED)
                }
            }
        }
    }

    private suspend fun runSingleIdentityRepairCommand(run: ActiveRun, targetId: String) {
        val accountId = run.accountId
        val target = database.targetDao().getById(targetId)
        if (target == null || target.deletedAt != null || target.accountId != accountId) {
            setRunResult(run, "目标不存在或已删除", ExecutionRequestPhase.FAILED)
            return
        }
        updateProgressState(run, "正在补采目标身份…", 0, 1, ExecutionRunStage.LOCATING)
        val account = database.accountDao().getAccount(accountId) ?: return
        withRunSession(run) { session ->
            val auth = checkAccountPage(session, account)
            checkRunOpen(run, session)
            if (auth.outcome != AuthProbeOutcome.AUTHENTICATED) {
                setRunResult(run, auth.detail ?: "当前未登录，无法补采身份", ExecutionRequestPhase.FAILED)
                return@withRunSession
            }
            if (!verifySendIdentity(run, account, auth)) return@withRunSession
            val repair = executor.repairTargetIdentityInSession(session, target)
            checkRunOpen(run, session)
            if (repair.repaired) {
                try {
                    database.targetDao().update(
                        target.copy(
                            platformUserId = repair.platformUserId ?: target.platformUserId,
                            platformHandle = repair.platformHandle ?: target.platformHandle,
                            platformConversationId = repair.platformConversationId ?: target.platformConversationId,
                            conversationType = repair.conversationType ?: target.conversationType,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                } catch (ex: android.database.sqlite.SQLiteConstraintException) {
                    logServiceException("identity_repair_conflict", accountId, ex)
                    setRunResult(run, "目标身份与现有好友记录冲突", ExecutionRequestPhase.FAILED)
                    return@withRunSession
                }
            }
            setRunResult(run, repair.detail, if (repair.repaired) ExecutionRequestPhase.COMPLETED else ExecutionRequestPhase.FAILED)
        }
    }

    private suspend fun runStructureProbeCommand(run: ActiveRun) {
        val accountId = run.accountId
        updateProgressState(run, "正在执行网页结构体检…", 0, 1, ExecutionRunStage.SCANNING)
        val sample = database.targetDao().listEnabledTargets(accountId).firstOrNull()
        val report = withRunSession(run) { session ->
            executor.probeStructure(sampleTarget = sample, session = session, accountId = accountId)
                .also { checkRunOpen(run, session) }
        }
        synchronized(coordinatorLock) {
            if (!run.sealedForLateCallbacks.get()) {
                ExecutionRuntimeBus.recordAccountProbeReport(accountId, report, System.currentTimeMillis())
            }
        }
        setRunResult(run, report.summary)
    }

    private fun syncOfficialSparkLitFromScan(
        accountId: String,
        accountTimezone: String?,
        existingTargets: List<ContractTargetEntity>,
        candidates: List<ScannedChatCandidate>,
        scannedAtEpochMs: Long,
    ) {
        val zoneId = DailySchedulePlanner.resolveZoneId(accountTimezone)
        val businessDate = ZonedDateTime.ofInstant(
            Instant.ofEpochMilli(scannedAtEpochMs),
            zoneId,
        ).toLocalDate().toString()
        val updates = ExecutionServiceStoreOps.extractOfficialSparkLitUpdates(
            existingTargets = existingTargets,
            candidates = candidates,
        )
        val store = OfficialSparkLitStore.globalOrNull() ?: officialSparkLitStore
        store.recordScanResults(
            accountId = accountId,
            businessDate = businessDate,
            updates = updates,
            scannedAtEpochMs = scannedAtEpochMs,
        )
    }

    private enum class TargetRunKind {
        SKIPPED,
        SUCCEEDED,
        FAILED,
        UNKNOWN,
    }

    private data class TargetRunOutcome(
        val outcomeType: TargetRunKind,
        val finalJobStatus: JobStatus? = null,
        val failureClass: FailureClass? = null,
        val coreSkeletonBroken: Boolean = false,
        val message: String = "",
        val skipCode: String = "",
        val payloadKind: String? = null,
        val stickerObservation: StickerObservation? = null,
    ) {
        val stickerDetail: String get() = stickerObservation?.let { " stickerObs=${it.wireValue}" }.orEmpty()
    }

    private class PreClickBoundaryExpiredException(
        val userMessage: String,
        val skipCode: String,
        val deferForReschedule: Boolean = false,
    ) : Exception(userMessage)

    private suspend fun executeSingleTargetJob(
        run: ActiveRun,
        session: DouyinWebExecutor.SessionHandle,
        account: AccountEntity,
        target: ContractTargetEntity,
        businessDate: String,
        slotId: String,
        zoneId: ZoneId,
        overrideText: String?,
        skipIfOfficiallyLitToday: Boolean = false,
        scheduledBoundary: ScheduledTargetBoundary? = null,
    ): TargetRunOutcome {
        checkRunOpen(run, session)
        val sendJobDao = database.sendJobDao()
        val freshTarget = database.targetDao().getById(target.id)
        val isBatchSlot = run.kind != ExecutionCommandKind.MANUAL_SINGLE_SEND
        if (freshTarget == null || freshTarget.deletedAt != null ||
            freshTarget.accountId != account.id ||
            (isBatchSlot && !freshTarget.enabled)
        ) {
            return TargetRunOutcome(
                outcomeType = TargetRunKind.SKIPPED,
                message = ExecutionServiceStoreOps.SKIP_REASON_PAUSED_OR_DELETED,
                skipCode = "paused_or_deleted",
            )
        }

        val todayJobs = sendJobDao.listJobsForTargetDate(account.id, freshTarget.id, businessDate)
        if (slotId == SendGuard.DAILY_SLOT_ID) {
            if (SendGuard.hasBlockingUnknownOrInflight(todayJobs)) {
                return TargetRunOutcome(
                    outcomeType = TargetRunKind.SKIPPED,
                    message = ExecutionServiceStoreOps.SKIP_REASON_BLOCKED_REVIEW,
                    skipCode = "blocked_review",
                )
            }
            if (!SendGuard.canDispatchDaily(todayJobs)) {
                return TargetRunOutcome(
                    outcomeType = TargetRunKind.SKIPPED,
                    message = ExecutionServiceStoreOps.SKIP_REASON_ALREADY_DONE_TODAY,
                    skipCode = if (todayJobs.any { it.status == JobStatus.SUCCEEDED }) "already_done_today" else "slot_not_dispatchable",
                )
            }
            if (skipIfOfficiallyLitToday &&
                (OfficialSparkLitStore.globalOrNull() ?: officialSparkLitStore)
                    .isOfficiallyLitToday(freshTarget.id, businessDate)
            ) {
                return TargetRunOutcome(
                    outcomeType = TargetRunKind.SKIPPED,
                    message = ExecutionServiceStoreOps.SKIP_REASON_OFFICIAL_LIT_TODAY,
                    skipCode = "official_lit_today",
                )
            }
        } else {
            if (SendGuard.hasBlockingUnknownOrInflight(todayJobs)) {
                return TargetRunOutcome(
                    outcomeType = TargetRunKind.SKIPPED,
                    message = ExecutionServiceStoreOps.SKIP_REASON_BLOCKED_REVIEW,
                    skipCode = "blocked_review",
                )
            }
        }

        val payloadResult = resolveSendPayload(
            target = freshTarget,
            overrideText = overrideText,
            zoneId = zoneId,
        )
        val resolved = when (payloadResult) {
            is PayloadResolution.Ready -> payloadResult.payload
            PayloadResolution.UnboundOrDisabledTemplate -> return TargetRunOutcome(
                outcomeType = TargetRunKind.SKIPPED,
                message = ExecutionServiceStoreOps.SKIP_REASON_UNBOUND_TEMPLATE,
                skipCode = "unbound_template",
            )
            PayloadResolution.PoolEmptyToday -> return TargetRunOutcome(
                outcomeType = TargetRunKind.SKIPPED,
                message = ExecutionServiceStoreOps.SKIP_REASON_POOL_EMPTY,
                skipCode = "pool_empty_today",
            )
        }

        val allocated = run.persistenceLock.withLock {
            checkRunOpen(run, session)
            withContext(NonCancellable) {
                database.withTransaction {
                    ExecutionServiceStoreOps.allocateJobAndAttemptForSend(
                        accountId = account.id,
                        target = freshTarget,
                        templateId = resolved.templateId,
                        businessDate = businessDate,
                        slotId = slotId,
                        sendJobDao = sendJobDao,
                        nowMs = System.currentTimeMillis(),
                    )
                }?.also {
                    run.currentJobId = it.job.id
                    run.currentAttemptNo = it.nextAttemptRowNo
                }
            }
        } ?: return TargetRunOutcome(
            TargetRunKind.SKIPPED, message = ExecutionServiceStoreOps.SKIP_REASON_ALREADY_DONE_TODAY,
            skipCode = "slot_not_dispatchable",
        )
        val jobId = allocated.job.id
        val attemptNo = allocated.nextAttemptRowNo
        resolved.poolItemId?.let { database.templateDao().markPoolItemUsed(it, System.currentTimeMillis()) }

        val liveCutoffAtEpochMs = AtomicReference<Long?>(scheduledBoundary?.cutoffAtEpochMs)
        val liveWindowStartAtEpochMs = AtomicReference<Long?>(scheduledBoundary?.windowStartAtEpochMs)
        val expectedLocalDate = LocalDate.parse(businessDate)

        fun isWithinPreClickTimeBoundary(): Boolean {
            val nowMs = System.currentTimeMillis()
            val liveDate = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate().toString()
            if (liveDate != businessDate) return false
            val winStart = liveWindowStartAtEpochMs.get()
            if (winStart != null && nowMs < winStart) return false
            val cutoff = liveCutoffAtEpochMs.get()
            return cutoff == null || nowMs < cutoff
        }

        suspend fun verifyPreClickTimeBoundary(refreshLiveConfig: Boolean) {
            val nowInstant = Instant.now()
            val nowMs = nowInstant.toEpochMilli()
            val liveDate = nowInstant.atZone(zoneId).toLocalDate().toString()
            if (liveDate != businessDate) {
                throw PreClickBoundaryExpiredException(
                    userMessage = "已跨入新的一天，未触发发送，请重新确认",
                    skipCode = "crossed_midnight",
                )
            }
            if (scheduledBoundary != null && refreshLiveConfig) {
                val liveAccount = database.accountDao().getAccount(account.id)
                val liveEnabledTargets = database.targetDao().listEnabledTargets(account.id)
                val validTemplateIds = database.templateDao().listTemplates(account.id)
                    .asSequence()
                    .filter { it.enabled }
                    .map { it.id }
                    .toSet()
                val check = DailySchedulePlanner.verifyLiveScheduledBoundary(
                    now = nowInstant,
                    expectedBusinessDate = expectedLocalDate,
                    original = scheduledBoundary.original,
                    liveAccount = liveAccount,
                    liveEnabledTargets = liveEnabledTargets,
                    validTemplateIds = validTemplateIds,
                )
                check.effectiveCutoffAt?.toEpochMilli()?.let { latestCutoff ->
                    val prev = liveCutoffAtEpochMs.get()
                    liveCutoffAtEpochMs.set(if (prev == null) latestCutoff else minOf(prev, latestCutoff))
                }
                check.effectiveWindowStartAt?.toEpochMilli()?.let { latestStart ->
                    val prev = liveWindowStartAtEpochMs.get()
                    liveWindowStartAtEpochMs.set(if (prev == null) latestStart else maxOf(prev, latestStart))
                }
                if (!check.allowed) {
                    when (check.failure) {
                        LiveScheduledBoundaryFailure.CROSSED_MIDNIGHT -> throw PreClickBoundaryExpiredException(
                            userMessage = "已跨入新的一天，未触发发送，请重新确认",
                            skipCode = "crossed_midnight",
                        )
                        LiveScheduledBoundaryFailure.WINDOW_NOT_STARTED -> throw PreClickBoundaryExpiredException(
                            userMessage = "尚未进入今日定时发送窗口，未触发发送",
                            skipCode = "window_not_started",
                            deferForReschedule = slotId == SendGuard.DAILY_SLOT_ID,
                        )
                        LiveScheduledBoundaryFailure.CONFIG_DISABLED -> throw PreClickBoundaryExpiredException(
                            userMessage = "账号或好友定时配置已变更，未触发发送",
                            skipCode = "window_expired",
                        )
                        LiveScheduledBoundaryFailure.RESCHEDULED_FUTURE -> throw PreClickBoundaryExpiredException(
                            userMessage = "定时发送时间已顺延调整，未触发发送",
                            skipCode = "window_expired",
                            deferForReschedule = slotId == SendGuard.DAILY_SLOT_ID,
                        )
                        LiveScheduledBoundaryFailure.WINDOW_EXPIRED, null -> throw PreClickBoundaryExpiredException(
                            userMessage = "已超过今日定时发送截止时间，未触发发送",
                            skipCode = "window_expired",
                        )
                    }
                }
            }
            val winStart = liveWindowStartAtEpochMs.get()
            if (winStart != null && nowMs < winStart) {
                throw PreClickBoundaryExpiredException(
                    userMessage = "尚未进入今日定时发送窗口，未触发发送",
                    skipCode = "window_not_started",
                    deferForReschedule = slotId == SendGuard.DAILY_SLOT_ID,
                )
            }
            val cutoff = liveCutoffAtEpochMs.get()
            if (cutoff != null && nowMs >= cutoff) {
                throw PreClickBoundaryExpiredException(
                    userMessage = "已超过今日定时发送截止时间，未触发发送",
                    skipCode = "window_expired",
                )
            }
        }

        val markStageSending: suspend () -> Unit = {
            run.persistenceLock.withLock {
                checkRunOpen(run, session)
                val advanced = database.withTransaction {
                    verifyPreClickTimeBoundary(refreshLiveConfig = true)
                    val changed = sendJobDao.updateJobStatusIfExpected(
                        account.id, jobId, listOf(JobStatus.OPENING_CHAT), JobStatus.SENDING, System.currentTimeMillis(),
                    )
                    if (changed == 0) return@withTransaction false
                    check(sendJobDao.updateAttemptOutcomeIfStatus(
                        account.id, jobId, attemptNo, listOf(AttemptStatus.RUNNING), AttemptStatus.RUNNING,
                        failureClass = null, inputMethodUsed = null, errorCode = null, finishedAt = null, stage = "sending",
                    ) == 1)
                    true
                }
                if (!advanced) throw CancellationException("发送任务的阶段已变更")
                checkRunOpen(run, session)
            }
            updateRunStage(run, ExecutionRunStage.SENDING)
        }
        val markStageConfirming: suspend (String) -> Unit = { method ->
            run.persistenceLock.withLock {
                checkRunOpen(run, session)
                // 配置读取、边界校验与 CONFIRMING 阶段落库置于同一 Room 事务，与并发修改定时配置串行化
                val advanced = database.withTransaction {
                    verifyPreClickTimeBoundary(refreshLiveConfig = true)
                    sendJobDao.transitionJobAndAttemptToConfirming(
                        accountId = account.id,
                        jobId = jobId,
                        attemptNo = attemptNo,
                        expectedStatuses = listOf(JobStatus.SENDING),
                        inputMethodUsed = method,
                        updatedAt = System.currentTimeMillis(),
                    )
                }
                if (!advanced) throw CancellationException("发送任务已失去确认阶段所有权")
                run.inFlightConfirming.set(true)
                checkRunOpen(run, session)
            }
            updateRunStage(run, ExecutionRunStage.CONFIRMING)
            checkRunOpen(run, session)
            // Room 落库挂起返回后、不可逆点击执行前再做一次零挂起同步时间边界复核；此时尚未执行任何 JS 点击，若已跨日/超窗可安全取消
            verifyPreClickTimeBoundary(refreshLiveConfig = false)
        }

        checkRunOpen(run, session)
        val sendResult = try {
            when {
                resolved.image != null -> {
                    templateImageStore.acquireInFlightPin(resolved.image.imagePath).use {
                        val file = resolved.image.imageFile
                        if (file == null || !file.isFile || file.length() <= 0L) {
                            ExecutionServiceStoreOps.missingTemplateImageResult()
                        } else {
                            executor.sendImage(
                                session = session,
                                target = freshTarget,
                                imageFile = file,
                                imageContentUri = resolved.image.imageContentUri,
                                onStageSending = markStageSending,
                                onStageConfirming = { markStageConfirming("image_upload") },
                                accountId = account.id,
                            )
                        }
                    }
                }
                resolved.sticker != null -> executor.sendSticker(
                    target = freshTarget,
                    stickerName = resolved.sticker.stickerName,
                    stickerLabel = resolved.sticker.stickerLabel,
                    stickerCategory = resolved.sticker.stickerCategory,
                    fallbackIndex = resolved.sticker.fallbackIndex,
                    session = session,
                    onStageSending = markStageSending,
                    onStageConfirming = { markStageConfirming("sticker_click") },
                    canDispatchFallbackClick = ::isWithinPreClickTimeBoundary,
                )
                else -> executor.sendText(
                    target = freshTarget,
                    text = resolved.text.orEmpty(),
                    isVisibleActivity = false,
                    session = session,
                    onStageSending = markStageSending,
                    onStageConfirming = { markStageConfirming("js_execCommand") },
                )
            }
        } catch (expired: PreClickBoundaryExpiredException) {
            val cancelMs = System.currentTimeMillis()
            val canDeferDaily = expired.deferForReschedule && slotId == SendGuard.DAILY_SLOT_ID
            run.persistenceLock.withLock {
                withContext(NonCancellable) {
                    val won = if (canDeferDaily) {
                        sendJobDao.deferJobAndAttemptCas(
                            accountId = account.id,
                            jobId = jobId,
                            attemptNo = attemptNo,
                            expectedStatuses = listOf(JobStatus.OPENING_CHAT, JobStatus.SENDING, JobStatus.CONFIRMING),
                            restoreStatus = allocated.previousStatus,
                            restoreAttemptCount = allocated.previousAttemptCount,
                            restoreFailureClass = allocated.previousFailureClass,
                            restoreUpdatedAt = allocated.previousUpdatedAt ?: cancelMs,
                            summaryDetail = expired.userMessage,
                            errorCode = expired.skipCode,
                            finishedAt = cancelMs,
                        )
                    } else {
                        sendJobDao.finalizeJobAndAttemptCas(
                            accountId = account.id,
                            jobId = jobId,
                            attemptNo = attemptNo,
                            expectedStatuses = listOf(JobStatus.OPENING_CHAT, JobStatus.SENDING, JobStatus.CONFIRMING),
                            status = JobStatus.CANCELLED,
                            failureClass = null,
                            summaryDetail = expired.userMessage,
                            updatedAt = cancelMs,
                            errorCode = expired.skipCode,
                        )
                    }
                    if (won) {
                        run.currentJobId = null
                        run.currentAttemptNo = null
                        run.inFlightConfirming.set(false)
                    }
                }
            }
            return TargetRunOutcome(
                outcomeType = TargetRunKind.SKIPPED,
                finalJobStatus = if (canDeferDaily) allocated.previousStatus else JobStatus.CANCELLED,
                message = expired.userMessage,
                skipCode = expired.skipCode,
            )
        }
        val doneMs = System.currentTimeMillis()
        val execResult = ExecutionServiceStoreOps.checkStickerConfirmationDate(sendResult, expectedLocalDate, zoneId, doneMs)
        val finalStatus = when (execResult.jobStatus) {
            JobStatus.FAILED_RETRYABLE -> SendGuard.classifyRetryableFailure(allocated.nextRetryAttemptCount)
            else -> execResult.jobStatus
        }
        val stickerObservation = execResult.stickerObservation?.takeIf {
            resolved.sticker != null && finalStatus == JobStatus.UNKNOWN_REQUIRES_REVIEW &&
                execResult.failureClass == FailureClass.UNKNOWN_OUTCOME && execResult.inputMethodUsed == "sticker_click"
        }
        val committed = run.persistenceLock.withLock {
            checkRunOpen(run, session)
            // Commit and update the in-memory ownership together, even if cancellation lands just after commit.
            withContext(NonCancellable) {
                checkRunOpen(run, session)
                val won = if (finalStatus == JobStatus.SUCCEEDED) {
                    sendJobDao.finalizeConfirmedSuccessCas(
                        accountId = account.id,
                        jobId = jobId,
                        attemptNo = attemptNo,
                        expectedStatuses = listOf(JobStatus.CONFIRMING),
                        summaryDetail = execResult.summaryDetail,
                        confirmedAt = doneMs,
                        zoneId = zoneId,
                        targetDao = database.targetDao(),
                        inputMethodUsed = execResult.inputMethodUsed,
                    )
                } else {
                    val expected = if (run.inFlightConfirming.get()) listOf(JobStatus.CONFIRMING)
                        else listOf(JobStatus.OPENING_CHAT, JobStatus.SENDING)
                    sendJobDao.finalizeJobAndAttemptCas(
                        accountId = account.id,
                        jobId = jobId,
                        attemptNo = attemptNo,
                        expectedStatuses = expected,
                        status = finalStatus,
                        failureClass = execResult.failureClass,
                        summaryDetail = execResult.summaryDetail,
                        updatedAt = doneMs,
                        inputMethodUsed = execResult.inputMethodUsed,
                        errorCode = execResult.attemptErrorCode(session.webViewVersion),
                        stickerObservation = stickerObservation,
                    )
                }
                if (won) {
                    run.batchOutcomes.add(
                        BatchTargetOutcome(finalStatus, execResult.failureClass, execResult.coreSkeletonBroken, stickerObservation),
                    )
                    run.currentJobId = null
                    run.currentAttemptNo = null
                    run.inFlightConfirming.set(false)
                }
                won
            }
        }
        if (!committed) throw CancellationException("发送任务的终态已由其他路径处理")
        checkRunOpen(run, session)
        backfillObservedIdentityIfNeeded(freshTarget, execResult, doneMs)
        if (finalStatus != JobStatus.SUCCEEDED) {
            val skipForMemoryPressure =
                slots.effectiveCapacity(CapacitySignalsReader.read(this)).degradedReason == QueueReason.LOW_MEMORY
            try {
                diagnosticScreenshotStore.captureFromWebView(
                    webView = session.webView,
                    jobId = jobId,
                    attemptId = allocated.attempt.id,
                    skipForMemoryPressure = skipForMemoryPressure,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (ex: Exception) {
                logServiceException("screenshot_error", account.id, ex)
            }
        }

        // 反馈只携带固定分类，区分三条确认路径，不记录模板、聊天内容或对象标识。
        val payloadKind = when {
            resolved.image != null -> "image"
            resolved.sticker != null -> "sticker"
            else -> "text"
        }
        return when (finalStatus) {
            JobStatus.SUCCEEDED -> {
                database.accountDao().updateLastSuccessAt(account.id, doneMs)
                TargetRunOutcome(
                    TargetRunKind.SUCCEEDED, finalStatus,
                    message = execResult.summaryDetail ?: "发送已确认成功",
                    payloadKind = payloadKind,
                )
            }
            JobStatus.UNKNOWN_REQUIRES_REVIEW -> {
                sendUrgentBoth(
                    accountId = account.id,
                    category = UrgentCategory.UNKNOWN_REQUIRES_REVIEW,
                    title = "发送结果未明，待人工核对",
                    body = "发送后无法确认结果，已阻止自动重发，请到抖音核对后再处理。",
                    knownAccount = account,
                )
                TargetRunOutcome(
                    TargetRunKind.UNKNOWN, finalStatus, FailureClass.UNKNOWN_OUTCOME,
                    message = execResult.summaryDetail ?: "发送结果未确认，已阻止重发",
                    payloadKind = payloadKind,
                    stickerObservation = stickerObservation,
                )
            }
            else -> TargetRunOutcome(
                outcomeType = TargetRunKind.FAILED,
                finalJobStatus = finalStatus,
                failureClass = execResult.failureClass,
                coreSkeletonBroken = execResult.coreSkeletonBroken,
                message = execResult.summaryDetail ?: "发送失败",
                payloadKind = payloadKind,
            )
        }
    }

    private data class StickerPayload(
        val stickerName: String,
        val stickerLabel: String?,
        val stickerCategory: String?,
        val fallbackIndex: Int?,
    )

    private data class ImagePayload(
        val imagePath: String?,
        val imageFile: File?,
        val imageContentUri: Uri?,
    )

    private data class ResolvedPayload(
        val templateId: String?,
        val text: String? = null,
        val poolItemId: String? = null,
        val sticker: StickerPayload? = null,
        val image: ImagePayload? = null,
    )

    private sealed interface PayloadResolution {
        data class Ready(val payload: ResolvedPayload) : PayloadResolution
        data object UnboundOrDisabledTemplate : PayloadResolution
        data object PoolEmptyToday : PayloadResolution
    }

    private suspend fun resolveSendPayload(
        target: ContractTargetEntity,
        overrideText: String?,
        zoneId: ZoneId,
    ): PayloadResolution {
        if (!overrideText.isNullOrBlank()) {
            return PayloadResolution.Ready(
                ResolvedPayload(
                    templateId = null,
                    text = renderTemplateMessage(
                        template = overrideText,
                        targetName = target.nicknameSnapshot,
                        streakDays = target.streakDays,
                        zoneId = zoneId,
                    ),
                ),
            )
        }
        val templateId = target.templateId ?: return PayloadResolution.UnboundOrDisabledTemplate
        val template: MessageTemplateEntity = database.templateDao().getTemplateById(templateId)
            ?: return PayloadResolution.UnboundOrDisabledTemplate
        if (!template.enabled || template.accountId != target.accountId) {
            return PayloadResolution.UnboundOrDisabledTemplate
        }

        return when (template.type) {
            TemplateType.TEXT -> {
                val content = template.content.trim()
                if (content.isEmpty()) {
                    PayloadResolution.UnboundOrDisabledTemplate
                } else {
                    PayloadResolution.Ready(
                        ResolvedPayload(
                            templateId = template.id,
                            text = renderTemplateMessage(
                                template = content,
                                targetName = target.nicknameSnapshot,
                                streakDays = target.streakDays,
                                zoneId = zoneId,
                            ),
                        ),
                    )
                }
            }
            TemplateType.POOL -> {
                val items = database.templateDao().listEnabledPoolItems(template.id)
                val weekdayIndex = TemplatePoolPicker.weekdayIndexOf(ZonedDateTime.now(zoneId).dayOfWeek)
                val picked = TemplatePoolPicker.pick(items, weekdayIndex)
                    ?: return PayloadResolution.PoolEmptyToday
                PayloadResolution.Ready(
                    ResolvedPayload(
                        templateId = template.id,
                        text = renderTemplateMessage(
                            template = picked.content,
                            targetName = target.nicknameSnapshot,
                            streakDays = target.streakDays,
                            zoneId = zoneId,
                        ),
                        poolItemId = picked.id,
                    ),
                )
            }
            TemplateType.STICKER -> {
                val name = template.stickerName?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return PayloadResolution.UnboundOrDisabledTemplate
                PayloadResolution.Ready(
                    ResolvedPayload(
                        templateId = template.id,
                        sticker = StickerPayload(
                            stickerName = name,
                            stickerLabel = template.stickerLabel,
                            stickerCategory = template.stickerCategory,
                            fallbackIndex = template.stickerFallbackIndex,
                        ),
                    ),
                )
            }
            TemplateType.IMAGE -> {
                val imageFile = templateImageStore.resolveExistingFile(template.imagePath)
                val imageContentUri = imageFile?.let { templateImageStore.contentUriFor(it) }
                PayloadResolution.Ready(
                    ResolvedPayload(
                        templateId = template.id,
                        image = ImagePayload(
                            imagePath = template.imagePath,
                            imageFile = imageFile,
                            imageContentUri = imageContentUri,
                        ),
                    ),
                )
            }
        }
    }

    private suspend fun backfillObservedIdentityIfNeeded(
        target: ContractTargetEntity,
        result: SendExecutionResult,
        nowMs: Long,
    ) {
        val newUid = if (target.platformUserId == null) result.observedPlatformUserId else null
        val newHandle = if (target.platformHandle == null) result.observedPlatformHandle else null
        val newCid = if (target.platformConversationId == null) result.observedPlatformConversationId else null
        val newType = if (target.conversationType == null) result.observedConversationType else null
        if (newUid == null && newCid == null && newHandle == null) return
        try {
            database.withTransaction {
                val dao = database.targetDao()
                val latest = dao.getById(target.id) ?: return@withTransaction
                if (latest.accountId != target.accountId || latest.deletedAt != null) return@withTransaction
                // The success CAS may have advanced streak_days after the target was read.
                dao.update(
                    latest.copy(
                        platformUserId = latest.platformUserId ?: newUid,
                        platformHandle = latest.platformHandle ?: newHandle,
                        platformConversationId = latest.platformConversationId ?: newCid,
                        conversationType = latest.conversationType ?: newType,
                        updatedAt = maxOf(nowMs, latest.updatedAt),
                    ),
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            logServiceException("identity_backfill_error", target.accountId, ex)
        }
    }

    private suspend fun countNetworkDefers(todayJobs: List<SendJobEntity>): Int {
        var count = 0
        val sendJobDao = database.sendJobDao()
        for (job in todayJobs) {
            val attempts = sendJobDao.listAttemptsForJob(job.id)
            val failedNetwork = attempts.count {
                it.failureClass == FailureClass.NETWORK && it.status == AttemptStatus.FAILED
            }
            count += if (failedNetwork > 0) {
                failedNetwork
            } else if (job.status == JobStatus.FAILED_RETRYABLE && job.failureClass == FailureClass.NETWORK) {
                1
            } else {
                0
            }
        }
        return count
    }

    private suspend fun resolveNotificationPrefixArgs(
        accountId: String,
        knownAccount: AccountEntity?,
    ): Pair<String?, Boolean> {
        val allAccounts = try {
            database.accountDao().listAll()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            emptyList()
        }
        val account = knownAccount
            ?: allAccounts.firstOrNull { it.id == accountId }
            ?: try {
                database.accountDao().getAccount(accountId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                null
            }
        val totalAccounts = if (allAccounts.isNotEmpty()) allAccounts.size else if (account != null) 1 else 0
        val isMulti = ExecutionServiceStoreOps.isMultiAccountMode(
            accountId = accountId,
            totalAccounts = totalAccounts,
        )
        return account?.displayName to isMulti
    }

    private suspend fun sendDailySummaryBoth(
        accountId: String,
        title: String,
        body: String,
        knownAccount: AccountEntity? = null,
    ) {
        val (displayName, isMulti) = resolveNotificationPrefixArgs(accountId, knownAccount)
        currentCoroutineContext().ensureActive()
        val formattedTitle = LocalNotifier.formatWithAccountPrefix(title, displayName, isMulti)
        val formattedBody = LocalNotifier.formatWithAccountPrefix(body, displayName, isMulti)
        localNotifier.notifyDailySummary(
            title = formattedTitle,
            body = formattedBody,
            accountId = accountId,
        )
        barkNotifier.send(
            title = formattedTitle,
            body = formattedBody,
            level = NotifyLevel.ACTIVE,
        )
    }

    private suspend fun sendUrgentBoth(
        accountId: String,
        category: UrgentCategory,
        title: String,
        body: String,
        knownAccount: AccountEntity? = null,
    ) {
        val (displayName, isMulti) = resolveNotificationPrefixArgs(accountId, knownAccount)
        currentCoroutineContext().ensureActive()
        val formattedTitle = LocalNotifier.formatWithAccountPrefix(title, displayName, isMulti)
        val formattedBody = LocalNotifier.formatWithAccountPrefix(body, displayName, isMulti)
        localNotifier.notifyUrgentAlert(
            category = category,
            title = formattedTitle,
            body = formattedBody,
            accountId = accountId,
        )
        barkNotifier.send(
            title = formattedTitle,
            body = formattedBody,
            level = NotifyLevel.TIME_SENSITIVE,
        )
    }

    private fun updateProgressState(
        run: ActiveRun,
        task: String,
        current: Int,
        total: Int,
        stage: ExecutionRunStage? = null,
        scanDiscoveredCount: Int? = null,
    ) {
        synchronized(coordinatorLock) {
            if (run.sealedForLateCallbacks.get()) return
            ExecutionRuntimeBus.updateActiveProgress(
                run.accountId, run.requestId, stage, task, current, total, scanDiscoveredCount,
            )
        }
    }

    private fun updateRunStage(run: ActiveRun, stage: ExecutionRunStage) {
        synchronized(coordinatorLock) {
            if (!run.sealedForLateCallbacks.get()) {
                ExecutionRuntimeBus.updateActiveProgress(run.accountId, run.requestId, stage)
            }
        }
    }

    private fun setRunResult(
        run: ActiveRun,
        message: String?,
        phase: ExecutionRequestPhase = ExecutionRequestPhase.COMPLETED,
        skipSummary: String? = null,
        errorSummary: String? = null,
    ) {
        synchronized(coordinatorLock) {
            if (run.sealedForLateCallbacks.get()) return
            run.message = message
            run.phase = phase
            run.skipSummary = skipSummary
            run.errorSummary = errorSummary
        }
    }

    private fun targetOutcomeEvent(kind: TargetRunKind): String = when (kind) {
        TargetRunKind.SKIPPED -> "target_skip"
        TargetRunKind.SUCCEEDED -> "target_ok"
        TargetRunKind.FAILED -> "target_fail"
        TargetRunKind.UNKNOWN -> "target_unknown"
    }

    private fun ensureForegroundPromoted(contentText: String, action: String, accountId: String, reason: String): Boolean =
        foregroundNotificationGuard.ensurePromoted(
            start = {
                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                } else {
                    0
                }
                ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(contentText), type)
            },
            notify = { notifyForegroundProgress(contentText) },
            onDenied = { ex ->
                DiagnosticLogStore.recordGlobal(
                    category = "SERVICE", event = "fgs_promote_denied", level = "ERROR",
                    detail = "action=${action.substringAfterLast('.')} reason=$reason ex=${ex.javaClass.simpleName}",
                    accountTag = DiagnosticLogStore.safeAccountTag(accountId),
                )
            },
        )

    private fun updateForegroundProgress(contentText: String) {
        foregroundNotificationGuard.update { notifyForegroundProgress(contentText) }
    }

    private fun notifyForegroundProgress(contentText: String) {
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification(contentText))
    }

    private fun stopForegroundSafely() {
        foregroundNotificationGuard.stop {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
    }

    private fun buildNotification(contentText: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("焰之契约者执行中")
            .setContentText(contentText)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .build()

    private fun ensureProgressChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "后台续火执行进度",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
                description = "定时自动续火与手动扫描期间的短时前台保活提示"
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun acquireWakeLock(): Boolean {
        return try {
            val lock = wakeLock ?: run {
                val manager = getSystemService(PowerManager::class.java) ?: return false
                manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).also {
                    it.setReferenceCounted(false)
                    wakeLock = it
                }
            }
            lock.acquire(HARD_TIMEOUT_MS + 60_000L)
            lock.isHeld
        } catch (_: SecurityException) {
            false
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let {
                if (it.isHeld) it.release()
            }
        } catch (_: Throwable) {
        } finally {
            wakeLock = null
        }
    }

    private fun renderTemplateMessage(
        template: String,
        targetName: String,
        streakDays: Int,
        zoneId: ZoneId,
    ): String {
        val now = ZonedDateTime.now(zoneId)
        val weekdayChar = "一二三四五六日"[now.dayOfWeek.value - 1]
        val values = mapOf(
            "target_name" to targetName,
            "streak_days" to streakDays.toString(),
            "weekday" to "星期$weekdayChar",
            "date" to DATE_FORMATTER.format(now),
        )
        return TEMPLATE_TOKEN_REGEX.replace(template) { match ->
            val key = match.groupValues[1]
            values[key] ?: match.value
        }
    }

    companion object {
        private const val EXTRA_SERVICE_PROMOTED_AT_MS = "service_promoted_at_ms"
        private const val TAG = "ExecutionFgService"
        private const val CHANNEL_ID = "flame_execution_progress"
        private const val NOTIFICATION_ID = 2002
        private const val WAKE_LOCK_TAG = "FlameContractor::ExecutionWakeLock"
        private const val HARD_TIMEOUT_MS = 10L * 60L * 1000L
        private const val CAPACITY_RETRY_MS = 5_000L
        private const val MAX_PENDING_STARTS = 1024
        private const val EXTRA_SUBMITTED_AT_MS = "execution_submitted_at_ms"
        private const val EXTRA_FORCE_SINGLE_RESEND = "force_single_resend"
        private const val EXTRA_CONFIRMED_RESEND = "confirmed_resend"
        private val slots = ProcessWebViewSlotRegistry.shared
        private val coordinatorLock = Any()
        private val activeService = AtomicReference<ExecutionForegroundService?>()
        private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val pendingStarts = linkedMapOf<String, Pair<String, ExecutionCommandKind>>()

        const val ACTION_RUN_MANUAL_BATCH = "io.github.oinzc.flamecontractor.action.RUN_MANUAL_BATCH"
        const val ACTION_MANUAL_BATCH_FORCE_ALL = "io.github.oinzc.flamecontractor.action.MANUAL_BATCH_FORCE_ALL"
        const val ACTION_RUN_SINGLE_SEND = "io.github.oinzc.flamecontractor.action.RUN_SINGLE_SEND"
        const val ACTION_RUN_MANUAL_SCAN = "io.github.oinzc.flamecontractor.action.RUN_MANUAL_SCAN"
        const val ACTION_REPAIR_IDENTITY = "io.github.oinzc.flamecontractor.action.REPAIR_IDENTITY"
        const val ACTION_PROBE_STRUCTURE = "io.github.oinzc.flamecontractor.action.PROBE_STRUCTURE"

        const val BATCH_MODE_SCHEDULED = "scheduled"
        const val BATCH_MODE_MANUAL_MAKEUP = "manual_makeup"
        const val BATCH_MODE_MANUAL_FORCE_ALL = "manual_force_all"

        const val EXTRA_TARGET_ID = "extra_target_id"
        const val EXTRA_OVERRIDE_TEXT = "extra_override_text"

        private val TEMPLATE_TOKEN_REGEX = Regex("""\{\{\s*([a-z_]+)\s*\}\}""")
        private val DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy/MM/dd")

        fun attachDatabase(database: FlameDatabase) {
            ServiceDatabaseHolder.attach(database)
        }

        fun enqueueScheduledRun(
            context: Context,
            accountId: String = DEFAULT_ACCOUNT_ID,
            reason: String = "manual_trigger",
            requestId: String = UUID.randomUUID().toString(),
            queuedBusinessDate: String? = null,
        ): Boolean = submitAction(
            context, ExecutionDispatchContract.ACTION_RUN_SCHEDULED, accountId, reason, requestId, queuedBusinessDate,
        ) != null

        fun submitManualResumeBatch(
            context: Context,
            accountId: String,
            reason: String = "manual_resume",
            requestId: String = UUID.randomUUID().toString(),
            queuedBusinessDate: String? = null,
        ): String? = submitAction(context, ACTION_RUN_MANUAL_BATCH, accountId, reason, requestId, queuedBusinessDate)

        fun enqueueManualBatch(
            context: Context,
            accountId: String = DEFAULT_ACCOUNT_ID,
            requestId: String = UUID.randomUUID().toString(),
            queuedBusinessDate: String? = null,
        ): Boolean = submitManualResumeBatch(context, accountId, "ui_manual_batch", requestId, queuedBusinessDate) != null

        fun submitManualForceBatch(
            context: Context,
            accountId: String,
            reason: String = "ui_manual_batch_force_all",
            requestId: String = UUID.randomUUID().toString(),
            queuedBusinessDate: String? = null,
            confirmedResend: Boolean = false,
        ): String? = submitAction(context, ACTION_MANUAL_BATCH_FORCE_ALL, accountId, reason, requestId, queuedBusinessDate) {
            putExtra(EXTRA_CONFIRMED_RESEND, confirmedResend)
        }

        fun enqueueManualBatchForceAll(
            context: Context,
            accountId: String = DEFAULT_ACCOUNT_ID,
            requestId: String = UUID.randomUUID().toString(),
            queuedBusinessDate: String? = null,
        ): Boolean = submitManualForceBatch(context, accountId, requestId = requestId, queuedBusinessDate = queuedBusinessDate) != null

        fun submitSingleSend(
            context: Context,
            targetId: String,
            overrideText: String? = null,
            accountId: String = DEFAULT_ACCOUNT_ID,
            requestId: String = UUID.randomUUID().toString(),
            queuedBusinessDate: String? = null,
            forceResend: Boolean = false,
        ): String? = submitAction(context, ACTION_RUN_SINGLE_SEND, accountId, "ui_single_send", requestId, queuedBusinessDate) {
            putExtra(EXTRA_TARGET_ID, targetId)
            overrideText?.let { putExtra(EXTRA_OVERRIDE_TEXT, it) }
            putExtra(EXTRA_FORCE_SINGLE_RESEND, forceResend)
        }

        fun enqueueSingleSend(
            context: Context,
            targetId: String,
            overrideText: String? = null,
            accountId: String = DEFAULT_ACCOUNT_ID,
            requestId: String = UUID.randomUUID().toString(),
            queuedBusinessDate: String? = null,
            forceResend: Boolean = false,
        ): Boolean = submitSingleSend(context, targetId, overrideText, accountId, requestId, queuedBusinessDate, forceResend) != null

        fun submitManualScan(
            context: Context,
            accountId: String,
            requestId: String = UUID.randomUUID().toString(),
            queuedBusinessDate: String? = null,
        ): String? = submitAction(context, ACTION_RUN_MANUAL_SCAN, accountId, "ui_manual_scan", requestId, queuedBusinessDate)

        fun enqueueManualScan(
            context: Context,
            accountId: String = DEFAULT_ACCOUNT_ID,
            requestId: String = UUID.randomUUID().toString(),
            queuedBusinessDate: String? = null,
        ): Boolean = submitManualScan(context, accountId, requestId, queuedBusinessDate) != null

        fun submitSingleIdentityRepair(
            context: Context,
            targetId: String,
            accountId: String = DEFAULT_ACCOUNT_ID,
            requestId: String = UUID.randomUUID().toString(),
            queuedBusinessDate: String? = null,
        ): String? = submitAction(context, ACTION_REPAIR_IDENTITY, accountId, "ui_repair_identity", requestId, queuedBusinessDate) {
            putExtra(EXTRA_TARGET_ID, targetId)
        }

        fun enqueueSingleIdentityRepair(
            context: Context,
            targetId: String,
            accountId: String = DEFAULT_ACCOUNT_ID,
            requestId: String = UUID.randomUUID().toString(),
            queuedBusinessDate: String? = null,
        ): Boolean = submitSingleIdentityRepair(context, targetId, accountId, requestId, queuedBusinessDate) != null

        fun submitStructureProbe(
            context: Context,
            accountId: String,
            requestId: String = UUID.randomUUID().toString(),
            queuedBusinessDate: String? = null,
        ): String? = submitAction(context, ACTION_PROBE_STRUCTURE, accountId, "ui_structure_probe", requestId, queuedBusinessDate)

        fun enqueueStructureProbe(
            context: Context,
            accountId: String = DEFAULT_ACCOUNT_ID,
            requestId: String = UUID.randomUUID().toString(),
            queuedBusinessDate: String? = null,
        ): Boolean = submitStructureProbe(context, accountId, requestId, queuedBusinessDate) != null

        @Suppress("UNUSED_PARAMETER")
        fun cancelQueuedRequest(context: Context, accountId: String, requestId: String): Boolean {
            if (requestId.isBlank()) return false
            val account = accountId.trim().ifEmpty { DEFAULT_ACCOUNT_ID }
            return synchronized(coordinatorLock) {
                activeService.get()?.handleCancelQueued(account, requestId) ?: markUndeliveredRequestStale(account, requestId)
            }
        }

        private fun submitAction(
            context: Context,
            action: String,
            accountId: String,
            reason: String,
            requestId: String,
            queuedBusinessDate: String?,
            extras: Intent.() -> Unit = {},
        ): String? {
            if (requestId.isBlank()) return null
            val account = accountId.trim().ifEmpty { DEFAULT_ACCOUNT_ID }
            val intent = ExecutionDispatchContract.createExecutionServiceIntent(context, action, account, reason).apply {
                putExtra(ExecutionDispatchContract.EXTRA_REQUEST_ID, requestId)
                putExtra(EXTRA_SUBMITTED_AT_MS, System.currentTimeMillis())
                queuedBusinessDate?.let { putExtra(ExecutionDispatchContract.EXTRA_QUEUED_BUSINESS_DATE, it) }
                extras()
            }
            return synchronized(coordinatorLock) {
                if (isStale(requestId)) return null
                if (!startServiceSafe(context, intent)) return null
                pendingStarts[requestId] = account to commandKind(action)
                if (pendingStarts.size > MAX_PENDING_STARTS) pendingStarts.remove(pendingStarts.keys.first())
                requestId
            }
        }

        private fun markUndeliveredRequestStale(accountId: String, requestId: String): Boolean {
            if (requestId.isBlank()) return false
            val started = pendingStarts[requestId]
            val submitting = ExecutionRuntimeBus.snapshot.value.byAccount.values
                .firstOrNull { it.submitting?.requestId == requestId }
            if (started?.first?.let { it != accountId } == true ||
                submitting?.accountId?.let { it != accountId } == true
            ) return false
            val cancelled = synchronized(slots.lock) {
                if (slots.isStale(requestId) || ExecutionRuntimeBus.isRequestStaleOrRejected(requestId) ||
                    slots.activeOffscreen.values.any { it.request.requestId == requestId }
                ) false else {
                    slots.rememberStale(requestId)
                    true
                }
            }
            if (!cancelled) return false
            pendingStarts.remove(requestId)
            val kind = submitting?.submitting?.kind ?: started?.second ?: ExecutionCommandKind.OTHER
            recordReceipt(accountId, requestId, kind, ExecutionRequestPhase.CANCELLED, "已取消排队任务")
            return true
        }

        private fun isStale(requestId: String): Boolean = synchronized(slots.lock) {
            slots.isStale(requestId) || ExecutionRuntimeBus.isRequestStaleOrRejected(requestId)
        }

        private fun Intent.accountId(): String =
            getStringExtra(ExecutionDispatchContract.EXTRA_ACCOUNT_ID)?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_ACCOUNT_ID

        private fun Intent.requestId(): String =
            getStringExtra(ExecutionDispatchContract.EXTRA_REQUEST_ID)?.takeIf { it.isNotBlank() }
                ?: UUID.randomUUID().toString().also { putExtra(ExecutionDispatchContract.EXTRA_REQUEST_ID, it) }

        private fun businessDate(account: AccountEntity, at: Instant = Instant.now()): String =
            at.atZone(DailySchedulePlanner.resolveZoneId(account.timezone)).toLocalDate().toString()

        private fun normalizedUid(uid: String?): String? = uid?.trim()?.takeIf { it.isNotEmpty() }

        private fun ExecutionCommandKind.isManualRequest(): Boolean =
            !isAutomatic && this != ExecutionCommandKind.WAKE_SELF_TEST

        private fun recordReceipt(
            accountId: String,
            requestId: String,
            kind: ExecutionCommandKind,
            phase: ExecutionRequestPhase,
            message: String,
            skipSummary: String? = null,
            errorSummary: String? = null,
            batchMode: String? = null,
            successCount: Int = 0,
            skippedCount: Int = 0,
            failedCount: Int = 0,
            unknownReviewCount: Int = 0,
            scanRunId: String? = null,
        ) {
            ExecutionRuntimeBus.recordReceipt(
                ExecutionReceipt(
                    requestId, accountId, kind, phase, message, skipSummary, errorSummary, batchMode,
                    successCount, skippedCount, failedCount, unknownReviewCount, scanRunId, System.currentTimeMillis(),
                ),
            )
        }

        private fun startServiceSafe(context: Context, intent: Intent): Boolean {
            val appContext = context.applicationContext ?: context
            return try {
                ContextCompat.startForegroundService(appContext, intent)
                true
            } catch (ex: SecurityException) {
                Log.w(TAG, "Cannot start foreground service: ${ex.javaClass.simpleName}")
                false
            } catch (ex: IllegalStateException) {
                Log.w(TAG, "Foreground service start disallowed: ${ex.javaClass.simpleName}")
                false
            }
        }

        internal fun extractCommandKey(intent: Intent): PendingCommandKey {
            val action = intent.action?.takeIf { it.isNotBlank() }
                ?: ExecutionDispatchContract.ACTION_RUN_SCHEDULED
            val accountId = intent.getStringExtra(ExecutionDispatchContract.EXTRA_ACCOUNT_ID)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: DEFAULT_ACCOUNT_ID
            val targetId = intent.getStringExtra(EXTRA_TARGET_ID)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: ""
            return commandKey(action, accountId, targetId,
                intent.getLongExtra(ExecutionDispatchContract.EXTRA_SELF_TEST_GENERATION, -1))
        }

        internal fun commandKey(action: String, accountId: String, targetId: String = "", generationId: Long = -1): PendingCommandKey =
            when (action) {
                ExecutionDispatchContract.ACTION_EVALUATE_SCHEDULE -> PendingCommandKey(action, "__all_accounts__")
                ExecutionDispatchContract.ACTION_RUN_WAKE_SELF_TEST -> PendingCommandKey(action, "__self_test__", generationId.toString())
                else -> PendingCommandKey(action, accountId, targetId)
            }
    }
}

internal fun formatForegroundSummaryNotification(snapshot: ExecutionSnapshot): String {
    val running = snapshot.summary.runningAccountCount
    val queued = snapshot.summary.queuedTaskCount
    return when {
        running > 0 && queued > 0 -> "$running 个账号执行中 · $queued 个排队中"
        running > 0 -> "$running 个账号执行中"
        queued > 0 -> "$queued 个任务排队中"
        else -> "正在准备执行任务…"
    }
}

private fun commandKind(action: String?): ExecutionCommandKind = when (action) {
    null, ExecutionDispatchContract.ACTION_RUN_SCHEDULED -> ExecutionCommandKind.SCHEDULED_SEND
    ExecutionForegroundService.ACTION_RUN_MANUAL_BATCH -> ExecutionCommandKind.MANUAL_RESUME_BATCH
    ExecutionForegroundService.ACTION_MANUAL_BATCH_FORCE_ALL -> ExecutionCommandKind.MANUAL_FORCE_BATCH
    ExecutionForegroundService.ACTION_RUN_SINGLE_SEND -> ExecutionCommandKind.MANUAL_SINGLE_SEND
    ExecutionForegroundService.ACTION_RUN_MANUAL_SCAN, ExecutionForegroundService.ACTION_REPAIR_IDENTITY -> ExecutionCommandKind.MANUAL_SCAN
    ExecutionForegroundService.ACTION_PROBE_STRUCTURE -> ExecutionCommandKind.MANUAL_PROBE
    ExecutionDispatchContract.ACTION_AUTH_RECHECK -> ExecutionCommandKind.AUTH_RECHECK
    ExecutionDispatchContract.ACTION_RUN_AUTO_SCAN -> ExecutionCommandKind.AUTO_SCAN
    ExecutionDispatchContract.ACTION_RUN_WAKE_SELF_TEST -> ExecutionCommandKind.WAKE_SELF_TEST
    else -> ExecutionCommandKind.OTHER
}

internal fun serviceDedupKey(key: PendingCommandKey, kind: ExecutionCommandKind): String = when {
    key.action == ExecutionForegroundService.ACTION_REPAIR_IDENTITY -> "MANUAL_REPAIR_IDENTITY:${key.targetId}"
    kind == ExecutionCommandKind.MANUAL_SINGLE_SEND || kind == ExecutionCommandKind.WAKE_SELF_TEST ->
        "${kind.name}:${key.targetId}"
    else -> kind.name
}

internal data class PendingCommandKey(
    val action: String,
    val accountId: String,
    val targetId: String = "",
)

/**
 * 基于 `(action, accountId, targetId)` 联合键的串行队列：
 * - 同账号同动作同目标尚在排队中时自动去重，避免闹钟或双击重复入队；
 * - 不同账号的同类任务互不吞并，严格按 FIFO 依次排队执行。
 */
internal class DeduplicatingCommandQueue<T>(
    private val keyExtractor: (T) -> PendingCommandKey,
) {
    private val queue = ArrayDeque<T>()
    private val queuedKeys = HashSet<PendingCommandKey>()

    fun enqueue(item: T): Boolean {
        val key = keyExtractor(item)
        if (!queuedKeys.add(key)) {
            return false
        }
        queue.addLast(item)
        return true
    }

    fun dequeue(): T? {
        if (queue.isEmpty()) return null
        val item = queue.removeFirst()
        queuedKeys.remove(keyExtractor(item))
        return item
    }

    fun clear() {
        queue.clear()
        queuedKeys.clear()
    }

    fun isEmpty(): Boolean = queue.isEmpty()

    fun isNotEmpty(): Boolean = queue.isNotEmpty()

    fun size(): Int = queue.size
}

internal data class AllocatedSendAttempt(
    val job: SendJobEntity,
    val attempt: SendAttemptEntity,
    val nextRetryAttemptCount: Int,
    val nextAttemptRowNo: Int,
    val previousStatus: JobStatus = JobStatus.SCHEDULED,
    val previousAttemptCount: Int = 0,
    val previousFailureClass: FailureClass? = null,
    val previousUpdatedAt: Long? = null,
)

/**
 * 与服务持久化相关的纯接口逻辑抽离，便于在纯 JVM 单元测试下用内存 DAO 验证唯一约束与状态收敛。
 */
internal object ExecutionServiceStoreOps {

    // 成功事务按 confirmedAt 更新当天记录。点击后跨日不能把昨天的表情计入今天，也不能重试。
    fun checkStickerConfirmationDate(
        result: SendExecutionResult,
        businessDate: LocalDate,
        zoneId: ZoneId,
        confirmedAt: Long,
    ): SendExecutionResult {
        if (result.inputMethodUsed != "sticker_click" || result.jobStatus != JobStatus.SUCCEEDED ||
            Instant.ofEpochMilli(confirmedAt).atZone(zoneId).toLocalDate() == businessDate
        ) return result
        return result.copy(
            jobStatus = JobStatus.UNKNOWN_REQUIRES_REVIEW,
            failureClass = FailureClass.UNKNOWN_OUTCOME,
            summaryDetail = "表情发送确认已跨日，已阻止重复点击，请核对聊天记录",
        )
    }

    suspend fun runWithScanRecovery(
        scanEntity: ScanRunEntity,
        scanRunDao: ScanRunDao,
        nowMillis: () -> Long = System::currentTimeMillis,
        block: suspend () -> Unit,
    ) {
        try {
            block()
        } catch (ex: Throwable) {
            withContext(NonCancellable) {
                val current = scanRunDao.getById(scanEntity.id)
                if (current?.status == ScanRunStatus.RUNNING) {
                    scanRunDao.update(current.copy(
                        status = if (ex is CancellationException) ScanRunStatus.INTERRUPTED else ScanRunStatus.FAILED,
                        finishedAt = nowMillis(),
                    ))
                }
            }
            throw ex
        }
    }

    @JvmOverloads
    suspend fun recoverInterruptedAccountAndJobs(
        accountId: String,
        accountDao: AccountDao,
        sendJobDao: SendJobDao,
        nowMs: Long,
        isMutexLocked: Boolean,
        scanRunDao: ScanRunDao? = null,
    ): Boolean {
        val inProgress = sendJobDao.listJobsByStatuses(
            accountId = accountId,
            statuses = SendGuard.CRASH_IN_PROGRESS_STATUSES.toList(),
        )
        var hasUnknown = false
        if (inProgress.isNotEmpty()) {
            val recovered = SendGuard.recoverCrashedJobs(inProgress, nowMs)
            for (job in recovered) {
                sendJobDao.updateJob(job)
                val attempts = sendJobDao.listAttemptsForJob(job.id)
                for (attempt in attempts) {
                    if (attempt.status == AttemptStatus.RUNNING) {
                        sendJobDao.updateAttempt(
                            attempt.copy(
                                status = AttemptStatus.FAILED,
                                failureClass = job.failureClass,
                                finishedAt = nowMs,
                            ),
                        )
                    }
                }
                if (job.status == JobStatus.UNKNOWN_REQUIRES_REVIEW) {
                    hasUnknown = true
                }
            }
        }

        if (!isMutexLocked) {
            scanRunDao?.markRunningScansInterrupted(accountId = accountId, finishedAt = nowMs)
            val account = accountDao.getAccount(accountId)
            if (account != null && account.status == AccountStatus.RUNNING) {
                accountDao.updateStatusIfMatches(accountId, AccountStatus.RUNNING, AccountStatus.HEALTHY, nowMs)
            }
        }

        return hasUnknown
    }

    suspend fun recordNetworkDeferAttempt(
        accountId: String,
        target: ContractTargetEntity,
        todayStr: String,
        sendJobDao: SendJobDao,
        nowMs: Long,
    ): SendAttemptEntity {
        val existing = sendJobDao.getJobBySlot(
            accountId = accountId,
            targetId = target.id,
            businessDate = todayStr,
            slotId = SendGuard.DAILY_SLOT_ID,
        )
        val job = if (existing != null) {
            existing
        } else {
            val inserted = SendJobEntity(
                accountId = accountId,
                targetId = target.id,
                templateId = target.templateId,
                businessDate = todayStr,
                messageSlotId = SendGuard.DAILY_SLOT_ID,
                status = JobStatus.FAILED_RETRYABLE,
                failureClass = FailureClass.NETWORK,
                summaryDetail = "网络异常，等待自动顺延重检",
                createdAt = nowMs,
                updatedAt = nowMs,
            )
            sendJobDao.insertIgnore(inserted)
            sendJobDao.getJobBySlot(
                accountId = accountId,
                targetId = target.id,
                businessDate = todayStr,
                slotId = SendGuard.DAILY_SLOT_ID,
            ) ?: inserted
        }
        sendJobDao.updateJob(
            job.copy(
                status = JobStatus.FAILED_RETRYABLE,
                failureClass = FailureClass.NETWORK,
                summaryDetail = "网络不可用，等待 10 分钟后顺延重检",
                updatedAt = nowMs,
            ),
        )
        val nextAttemptRowNo = (sendJobDao.listAttemptsForJob(job.id).maxOfOrNull { it.attemptNo } ?: 0) + 1
        val attempt = SendAttemptEntity(
            jobId = job.id,
            attemptNo = nextAttemptRowNo,
            stage = "auth_probe",
            status = AttemptStatus.FAILED,
            failureClass = FailureClass.NETWORK,
            errorCode = "network_unavailable",
            startedAt = nowMs,
            finishedAt = nowMs,
        )
        sendJobDao.insertAttempt(attempt)
        return attempt
    }

    suspend fun allocateJobAndAttemptForSend(
        accountId: String,
        target: ContractTargetEntity,
        templateId: String?,
        businessDate: String,
        slotId: String,
        sendJobDao: SendJobDao,
        nowMs: Long,
    ): AllocatedSendAttempt? {
        var previousStatus = JobStatus.SCHEDULED
        var previousAttemptCount = 0
        var previousFailureClass: FailureClass? = null
        var previousUpdatedAt: Long? = null
        val job = if (slotId == SendGuard.DAILY_SLOT_ID) {
            val existing = sendJobDao.getJobBySlot(accountId, target.id, businessDate, slotId)
            if (existing != null) {
                if (!SendGuard.canDispatchDaily(listOf(existing))) {
                    return null
                }
                previousStatus = existing.status
                previousAttemptCount = existing.attemptCount
                previousFailureClass = existing.failureClass
                previousUpdatedAt = existing.updatedAt
                existing
            } else {
                val created = SendJobEntity(
                    accountId = accountId,
                    targetId = target.id,
                    templateId = templateId,
                    businessDate = businessDate,
                    messageSlotId = slotId,
                    status = JobStatus.LEASED,
                    scheduledAt = nowMs,
                    createdAt = nowMs,
                    updatedAt = nowMs,
                )
                sendJobDao.insertIgnore(created)
                sendJobDao.getJobBySlot(accountId, target.id, businessDate, slotId) ?: created
            }
        } else {
            val created = SendJobEntity(
                accountId = accountId,
                targetId = target.id,
                templateId = templateId,
                businessDate = businessDate,
                messageSlotId = slotId,
                status = JobStatus.LEASED,
                scheduledAt = nowMs,
                createdAt = nowMs,
                updatedAt = nowMs,
            )
            sendJobDao.insertIgnore(created)
            sendJobDao.getJobBySlot(accountId, target.id, businessDate, slotId) ?: created
        }

        val nextRetryAttemptCount = job.attemptCount + 1
        // send_attempts.attempt_no 在单据维度严格单调递增，与受 RETRY_MAX_COUNT 约束的 job.attemptCount 解耦
        val nextAttemptRowNo = (sendJobDao.listAttemptsForJob(job.id).maxOfOrNull { it.attemptNo } ?: 0) + 1
        val attempt = SendAttemptEntity(
            jobId = job.id,
            attemptNo = nextAttemptRowNo,
            stage = "opening_chat",
            status = AttemptStatus.RUNNING,
            startedAt = nowMs,
        )
        sendJobDao.insertAttempt(attempt)

        val updatedJob = job.copy(
            templateId = templateId,
            status = JobStatus.OPENING_CHAT,
            attemptCount = nextRetryAttemptCount,
            updatedAt = nowMs,
        )
        sendJobDao.updateJob(updatedJob)
        val persistedJob = sendJobDao.getJobById(job.id) ?: updatedJob
        return AllocatedSendAttempt(
            job = persistedJob,
            attempt = attempt,
            nextRetryAttemptCount = nextRetryAttemptCount,
            nextAttemptRowNo = nextAttemptRowNo,
            previousStatus = previousStatus,
            previousAttemptCount = previousAttemptCount,
            previousFailureClass = previousFailureClass,
            previousUpdatedAt = previousUpdatedAt,
        )
    }

    suspend fun finalizeBatchAccountIfRunning(
        accountId: String,
        accountDao: AccountDao,
        outcomes: List<BatchTargetOutcome>,
        nowMs: Long,
    ): AccountEntity? {
        val latest = accountDao.getAccount(accountId) ?: return null
        if (latest.status != AccountStatus.RUNNING) return null
        val finalized = AccountHealthReducer.onBatchFinished(
            account = latest,
            outcomes = outcomes,
            nowEpochMs = nowMs,
        )
        accountDao.updateBatchOutcomeHealth(accountId, finalized.status, finalized.failureStreak, finalized.lastSuccessAt, finalized.updatedAt)
        return finalized
    }

    private const val AUTO_SCAN_NOTIFY_NAME_LIMIT = 3

    fun formatSparkDeteriorationAlertSummary(alerts: List<SparkDeteriorationAlert>): String? =
        if (alerts.isEmpty()) {
            null
        } else {
            "发现 ${alerts.size} 位好友火花告急"
        }

    fun formatSparkDeteriorationAlertBody(alerts: List<SparkDeteriorationAlert>): String {
        val shown = alerts.take(AUTO_SCAN_NOTIFY_NAME_LIMIT)
            .joinToString("、") { "${it.displayName}（${it.summary}）" }
        val suffix = if (alerts.size > AUTO_SCAN_NOTIFY_NAME_LIMIT) {
            " 等 ${alerts.size} 位好友"
        } else {
            ""
        }
        return "自动同步发现火花状态告急：$shown$suffix。" +
            "可能对方尚未回复消息，请留意提醒（仅只读预警，不会自动重发）。"
    }

    fun isMultiAccountMode(
        accountId: String,
        totalAccounts: Int,
    ): Boolean = totalAccounts > 1 || accountId != DEFAULT_ACCOUNT_ID

    const val SKIP_REASON_UNBOUND_TEMPLATE = "未绑定可用模板，请到「好友」页绑定"
    const val SKIP_REASON_POOL_EMPTY = "文案池今日无候选"
    const val SKIP_REASON_BLOCKED_REVIEW = "存在待核对记录，已硬禁止拦截"
    const val SKIP_REASON_ALREADY_DONE_TODAY = "当日已完成"
    const val SKIP_REASON_OFFICIAL_LIT_TODAY = "今日抖音已点亮火花"
    const val SKIP_REASON_PAUSED_OR_DELETED = "好友已暂停或删除"

    data class ManualMakeupBatchPlan(
        val targetsToRun: List<ContractTargetEntity>,
        val officialLitSkippedTargets: List<ContractTargetEntity>,
    )

    fun extractOfficialSparkLitUpdates(
        existingTargets: List<ContractTargetEntity>,
        candidates: List<ScannedChatCandidate>,
    ): Map<String, Boolean?> {
        val activeIds = existingTargets
            .asSequence()
            .filter { it.deletedAt == null }
            .map { it.id }
            .toHashSet()
        if (activeIds.isEmpty()) return emptyMap()

        val updates = LinkedHashMap<String, Boolean?>()
        for (candidate in candidates) {
            if (candidate.matchStatus == MatchStatus.AMBIGUOUS) continue
            if (!candidate.alreadyImported) continue
            val targetId = candidate.existingTargetId?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (targetId !in activeIds || updates.containsKey(targetId)) continue
            updates[targetId] = if (ScanReconciliationBuilder.hasOfficialSpark(candidate)) {
                candidate.sparkLitToday
            } else {
                null
            }
        }
        return updates
    }

    fun planManualMakeupBatch(
        enabledTargets: List<ContractTargetEntity>,
        jobsByTarget: Map<String, List<SendJobEntity>>,
        businessDate: String,
        officialSparkLitStore: OfficialSparkLitStore?,
    ): ManualMakeupBatchPlan {
        val runnable = ArrayList<ContractTargetEntity>(enabledTargets.size)
        val officialLitSkipped = ArrayList<ContractTargetEntity>()
        for (target in enabledTargets) {
            val targetJobs = jobsByTarget[target.id].orEmpty()
            // 安全底线：UNKNOWN_REQUIRES_REVIEW / SENDING / CONFIRMING 永远最先拦截
            if (SendGuard.hasBlockingUnknownOrInflight(targetJobs)) {
                continue
            }
            if (!SendGuard.canDispatchDaily(targetJobs)) {
                continue
            }
            if (officialSparkLitStore?.isOfficiallyLitToday(target.id, businessDate) == true) {
                officialLitSkipped.add(target)
                continue
            }
            runnable.add(target)
        }
        return ManualMakeupBatchPlan(
            targetsToRun = runnable,
            officialLitSkippedTargets = officialLitSkipped,
        )
    }

    /**
     * 定时发送在「定时跳过今日抖音已亮火花」开启并完成实时预检后的二级过滤：
     * - 安全底线：若存在 `UNKNOWN_REQUIRES_REVIEW` / `SENDING` / `CONFIRMING`，绝不按“已亮”跳过，交由下游闸门显式拦截；
     * - 仅当 `officialSparkLitStore` 明确记录今日已亮（`litToday == true`）时归入跳过名单，其余（灰火/未观察到）一律保守发送。
     */
    fun filterScheduledTargetsByOfficialLit(
        dueTargets: List<ContractTargetEntity>,
        jobsByTarget: Map<String, List<SendJobEntity>>,
        businessDate: String,
        officialSparkLitStore: OfficialSparkLitStore?,
    ): ManualMakeupBatchPlan {
        val runnable = ArrayList<ContractTargetEntity>(dueTargets.size)
        val officialLitSkipped = ArrayList<ContractTargetEntity>()
        for (target in dueTargets) {
            val targetJobs = jobsByTarget[target.id].orEmpty()
            if (SendGuard.hasBlockingUnknownOrInflight(targetJobs)) {
                continue
            }
            if (officialSparkLitStore?.isOfficiallyLitToday(target.id, businessDate) == true) {
                officialLitSkipped.add(target)
                continue
            }
            runnable.add(target)
        }
        return ManualMakeupBatchPlan(
            targetsToRun = runnable,
            officialLitSkippedTargets = officialLitSkipped,
        )
    }

    fun resolveManualBatchNoopMessage(
        enabledTargets: List<ContractTargetEntity>,
        jobsByTarget: Map<String, List<SendJobEntity>>,
        businessDate: String,
        forceAll: Boolean,
        preSkippedCount: Int,
        preSkipSummary: String?,
        officialSparkLitStore: OfficialSparkLitStore?,
    ): String {
        val hasBlocking = enabledTargets.any { target ->
            SendGuard.hasBlockingUnknownOrInflight(jobsByTarget[target.id].orEmpty())
        }
        val allLocalSucceededToday = enabledTargets.isNotEmpty() && enabledTargets.all { target ->
            jobsByTarget[target.id].orEmpty().any { it.status == JobStatus.SUCCEEDED }
        }
        val allDoneIncludingOfficialLit = enabledTargets.isNotEmpty() && enabledTargets.all { target ->
            val targetJobs = jobsByTarget[target.id].orEmpty()
            targetJobs.any { it.status == JobStatus.SUCCEEDED } ||
                officialSparkLitStore?.isOfficiallyLitToday(target.id, businessDate) == true
        }
        return when {
            enabledTargets.isEmpty() ->
                "暂无启用的续火好友，请先到「好友」页导入或启用"

            forceAll && preSkippedCount > 0 ->
                formatBatchSummary(
                    succeededCount = 0,
                    skippedCount = preSkippedCount,
                    failedCount = 0,
                    unknownCount = 0,
                    skipSummary = preSkipSummary,
                )

            !forceAll && !hasBlocking && allLocalSucceededToday ->
                "今日启用好友已全部续过火，无需补发"

            !forceAll && !hasBlocking && allDoneIncludingOfficialLit ->
                "今日启用好友已全部续过火（含抖音已点亮），无需补发"

            hasBlocking ->
                "存在待核对或进行中任务，请先在首页核对结果后再发"

            else ->
                "今日启用好友已全部处理或存在待核对记录，无需补发"
        }
    }

    fun normalizeSkipReason(rawReason: String): String {
        val trimmed = rawReason.trim()
        return when {
            trimmed.contains("未绑定可用模板") -> SKIP_REASON_UNBOUND_TEMPLATE
            trimmed.contains("文案池") -> SKIP_REASON_POOL_EMPTY
            trimmed.contains("待核对") || trimmed.contains("硬禁止") -> SKIP_REASON_BLOCKED_REVIEW
            trimmed.contains("今日抖音已点亮") || trimmed.contains("抖音已点亮") -> SKIP_REASON_OFFICIAL_LIT_TODAY
            trimmed.contains("当日已完成") || trimmed.contains("不可再次派发") -> SKIP_REASON_ALREADY_DONE_TODAY
            trimmed.contains("已暂停") || trimmed.contains("删除") -> SKIP_REASON_PAUSED_OR_DELETED
            trimmed.isEmpty() -> "状态不满足发送条件"
            else -> trimmed.take(48)
        }
    }

    fun batchStickerDetail(outcomes: List<BatchTargetOutcome>): String {
        val counts = outcomes.asSequence()
            .filter { it.status == JobStatus.UNKNOWN_REQUIRES_REVIEW && it.failureClass == FailureClass.UNKNOWN_OUTCOME }
            .mapNotNull { it.stickerObservation }
            .groupingBy { it }.eachCount()
        if (counts.isEmpty()) return ""
        return counts.entries.joinToString(",", prefix = " stickerObs=") { (signal, n) -> "${signal.wireValue}:$n" }
    }

    fun incrementReasonCount(counts: MutableMap<String, Int>, reason: String) {
        if (reason.isBlank()) return
        counts[reason] = (counts[reason] ?: 0) + 1
    }

    fun formatSkipSummary(reasonCounts: Map<String, Int>): String? {
        val nonEmpty = reasonCounts.filterValues { it > 0 }
        if (nonEmpty.isEmpty()) return null
        return nonEmpty.entries.joinToString("；") { (reason, count) ->
            "$count 位$reason"
        }
    }

    fun formatFailureClassLabel(failureClass: FailureClass?): String = when (failureClass) {
        FailureClass.TARGET_UNCERTAIN -> "目标会话定位或核验失败"
        FailureClass.DOM_CHANGED -> "页面核心结构异常"
        FailureClass.AUTH -> "登录态校验未通过"
        FailureClass.VERIFICATION -> "触发安全验证弹窗"
        FailureClass.NETWORK -> "网络连接异常"
        FailureClass.UNKNOWN_OUTCOME -> "发送结果待核对"
        FailureClass.OTHER, null -> "发送执行失败"
    }

    fun formatErrorSummary(errorCounts: Map<String, Int>): String? {
        val nonEmpty = errorCounts.filterValues { it > 0 }
        if (nonEmpty.isEmpty()) return null
        return nonEmpty.entries.joinToString("；") { (label, count) ->
            "$label ×$count"
        }
    }

    fun formatBatchSummary(
        succeededCount: Int,
        skippedCount: Int,
        failedCount: Int,
        unknownCount: Int,
        skipSummary: String?,
    ): String = buildString {
        append("今日续火完成：成功 ")
        append(succeededCount)
        append(" / 跳过 ")
        append(skippedCount)
        append(" / 失败 ")
        append(failedCount)
        if (unknownCount > 0) {
            append(" / 待核对 ")
            append(unknownCount)
        }
        if (skippedCount > 0 && !skipSummary.isNullOrBlank()) {
            append("（")
            append(skipSummary)
            append("）")
        }
    }

    fun missingTemplateImageResult(): SendExecutionResult = SendExecutionResult(
        jobStatus = JobStatus.FAILED_TERMINAL,
        failureClass = FailureClass.OTHER,
        inputMethodUsed = "image_upload",
        summaryDetail = "图片模板缺少有效的本地图片文件，请前往「模板」页重新选择",
    )
}

internal fun <T> acquireManagedWakeLock(
    currentLock: T?,
    isHeld: (T) -> Boolean,
    createAndAcquire: () -> T?,
    onLockUpdated: (T?) -> Unit,
): Boolean {
    if (currentLock != null && runCatching { isHeld(currentLock) }.getOrDefault(false)) {
        return true
    }
    val acquired = runCatching { createAndAcquire() }.getOrNull()
    if (acquired == null) {
        onLockUpdated(null)
        return false
    }
    val held = runCatching { isHeld(acquired) }.getOrDefault(false)
    onLockUpdated(if (held) acquired else null)
    return held
}

internal fun reportPromotedHandoff(
    handoffId: String?,
    hasWakeLock: Boolean,
    onConfirmed: (String) -> Unit = WakeHandoffRegistry::confirmHandoff,
    onConfirmedWithoutWakeLock: (String) -> Unit = WakeHandoffRegistry::confirmWithoutWakeLock,
) {
    if (handoffId == null) return
    if (hasWakeLock) onConfirmed(handoffId) else onConfirmedWithoutWakeLock(handoffId)
}

internal object ServiceDatabaseHolder {
    @Volatile
    private var instance: FlameDatabase? = null

    fun attach(db: FlameDatabase) = synchronized(this) {
        if (instance == null) instance = db
    }

    fun getInstance(context: Context): FlameDatabase {
        val existing = instance
        if (existing != null) return existing
        return synchronized(this) {
            instance ?: SchedulerDatabaseHolder.getInstance(context).also { instance = it }
        }
    }
}
