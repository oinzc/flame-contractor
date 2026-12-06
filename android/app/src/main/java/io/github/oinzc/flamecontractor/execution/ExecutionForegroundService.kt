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
import android.util.Log
import android.widget.Toast
import android.webkit.CookieManager
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.room.withTransaction
import io.github.oinzc.flamecontractor.app.FlameApplication
import io.github.oinzc.flamecontractor.app.ProcessSessionRuntime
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
import io.github.oinzc.flamecontractor.data.db.TemplateType
import io.github.oinzc.flamecontractor.domain.AccountHealthReducer
import io.github.oinzc.flamecontractor.domain.AuthProbeOutcome
import io.github.oinzc.flamecontractor.domain.BatchTargetOutcome
import io.github.oinzc.flamecontractor.domain.ManualSendDecision
import io.github.oinzc.flamecontractor.domain.SendGuard
import io.github.oinzc.flamecontractor.domain.SparkDeteriorationAlert
import io.github.oinzc.flamecontractor.domain.SparkDeteriorationDetector
import io.github.oinzc.flamecontractor.domain.TemplatePoolPicker
import io.github.oinzc.flamecontractor.scheduler.DailySchedulePlanner
import io.github.oinzc.flamecontractor.scheduler.ExecutionDispatchContract
import io.github.oinzc.flamecontractor.scheduler.ScheduleCoordinator
import io.github.oinzc.flamecontractor.scheduler.SchedulerDatabaseHolder
import io.github.oinzc.flamecontractor.scheduler.MultiAccountSchedulePlanner
import io.github.oinzc.flamecontractor.scheduler.WakeHandoffRegistry
import io.github.oinzc.flamecontractor.scheduler.WakeSelfTestManager
import io.github.oinzc.flamecontractor.scheduler.safeAlarmKind
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 限时代价的 `dataSync` 离屏前台执行服务：
 * - 单次运行受 `ExecutionMutex` 互斥锁与 `10 分钟` `PARTIAL_WAKE_LOCK` 硬超时约束；
 * - 启动即先执行 `SendGuard.recoverCrashedJobs` 收敛僵尸单；
 * - 严格贯彻 `SendGuard`、`TemplatePoolPicker`、`AccountHealthReducer` 与双通道通知；
 * - 结束或异常退出时强制收敛进行中 `CONFIRMING` 为 `UNKNOWN_REQUIRES_REVIEW`，
 *   冲刷 Cookie、销毁 WebView 并调用 `ScheduleCoordinator.rescheduleAll()`。
 */
class ExecutionForegroundService : Service() {

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(serviceJob + Dispatchers.Default)
    private val queueLock = Any()
    private val pendingIntents = DeduplicatingCommandQueue(::extractCommandKey)

    private var wakeLock: PowerManager.WakeLock? = null
    private var hardTimeoutJob: Job? = null
    private var workerJob: Job? = null
    private var latestStartId: Int = 0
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

    @Volatile
    private var activeConfirmingJobId: String? = null

    @Volatile
    private var activeConfirmingAttemptNo: Int? = null

    @Volatile
    private var activeRunningAccountId: String? = null

    @Volatile
    private var activeBatchOutcomes: List<BatchTargetOutcome> = emptyList()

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
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        val action = intent?.action ?: ExecutionDispatchContract.ACTION_RUN_SCHEDULED
        val accountId = intent?.getStringExtra(ExecutionDispatchContract.EXTRA_ACCOUNT_ID)
            ?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_ACCOUNT_ID
        val reason = intent?.getStringExtra(ExecutionDispatchContract.EXTRA_TRIGGER_REASON) ?: action
        val handoffId = intent?.getStringExtra(ExecutionDispatchContract.EXTRA_WAKE_HANDOFF_ID)
        val receivedAt = System.currentTimeMillis()
        val promoted = ensureForegroundPromoted("正在准备执行任务…", action, accountId, reason)
        if (!promoted) {
            handoffId?.let(WakeHandoffRegistry::failHandoff)
            if (action == ExecutionDispatchContract.ACTION_RUN_WAKE_SELF_TEST) {
                val generation = intent?.getLongExtra(ExecutionDispatchContract.EXTRA_SELF_TEST_GENERATION, -1) ?: -1
                CoroutineScope(Dispatchers.IO).launch {
                    runCatching { WakeSelfTestManager.resolve(applicationContext).onFgsDenied(generation) }
                }
            }
            if (action == ExecutionDispatchContract.ACTION_RUN_AUTO_SCAN ||
                action == ExecutionDispatchContract.ACTION_EVALUATE_SCHEDULE ||
                action == ExecutionDispatchContract.ACTION_RUN_SCHEDULED ||
                action == ExecutionDispatchContract.ACTION_AUTH_RECHECK
            ) {
                // This bounded DB-only recovery must survive immediate service destruction.
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        withTimeoutOrNull(8_000L) {
                            if (action == ExecutionDispatchContract.ACTION_RUN_AUTO_SCAN) {
                                val nowMs = System.currentTimeMillis()
                                database.accountDao().updateLastAutoScanAttemptAt(accountId, nowMs, nowMs)
                            }
                            ScheduleCoordinator(applicationContext, database)
                                .rescheduleAfterHandoffFailure(source = "fgs_denied")
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (ex: Exception) {
                        DiagnosticLogStore.recordGlobal(
                            category = "SERVICE", event = "fgs_recovery_error", level = "ERROR",
                            detail = "ex=${ex.javaClass.simpleName}",
                            accountTag = DiagnosticLogStore.safeAccountTag(accountId),
                        )
                    }
                }
            }
            releaseWakeLock()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val hasWakeLock = acquireWakeLock()
        val promotedAt = System.currentTimeMillis()
        intent?.putExtra(EXTRA_SERVICE_PROMOTED_AT_MS, promotedAt)
        reportPromotedHandoff(handoffId = handoffId, hasWakeLock = hasWakeLock)
        CoroutineScope(Dispatchers.IO).launch {
            DiagnosticLogStore.recordGlobal("SERVICE", "fgs_received", "INFO",
                "action=${action.substringAfterLast('.')} lagMs=${(receivedAt - (intent?.getLongExtra(ExecutionDispatchContract.EXTRA_RECEIVED_AT_MS, receivedAt) ?: receivedAt)).coerceAtLeast(0)}")
            DiagnosticLogStore.recordGlobal("SERVICE", "fgs_promoted", "INFO", "action=${action.substringAfterLast('.')}")
            if (!hasWakeLock) {
                DiagnosticLogStore.recordGlobal("SERVICE", "fgs_wakelock_unavailable", "WARN", "action=${action.substringAfterLast('.')}")
            }
        }
        armHardTimeout()
        synchronized(queueLock) {
            if (intent != null) {
                pendingIntents.enqueue(intent)
            }
            if (workerJob?.isActive != true) {
                startWorkerLoopLocked()
            }
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        DiagnosticLogStore.recordGlobal(category = "SERVICE", event = "task_removed", level = "INFO")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        convergeInterruptState(includeRunningAccount = true)
        hardTimeoutJob?.cancel()
        synchronized(queueLock) {
            pendingIntents.clear()
            workerJob?.cancel()
            workerJob = null
        }
        serviceJob.cancel()
        releaseWakeLock()
        stopForegroundSafely()
        try {
            CookieManager.getInstance().flush()
        } catch (_: Throwable) {
        }
        ExecutionRuntimeBus.update {
            it.copy(
                running = false,
                activeAccountId = null,
                currentTask = null,
                lastUpdatedAtEpochMs = System.currentTimeMillis(),
            )
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleForegroundTimeout(startId, fgsType)
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    override fun onTimeout(startId: Int) {
        handleForegroundTimeout(startId, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
    }

    private fun handleForegroundTimeout(startId: Int, fgsType: Int) {
        DiagnosticLogStore.recordGlobal(
            category = "SERVICE", event = "fgs_timeout", level = "WARN", detail = "fgsType=$fgsType",
        )
        convergeInterruptState(includeRunningAccount = true)
        synchronized(queueLock) {
            pendingIntents.clear()
            workerJob?.cancel()
        }
        hardTimeoutJob?.cancel()
        releaseWakeLock()
        stopForegroundSafely()
        stopSelf(startId)
    }

    private fun startWorkerLoopLocked() {
        workerJob = serviceScope.launch {
            drainCommandQueue(
                dequeue = { synchronized(queueLock) { pendingIntents.dequeue() } },
                handle = ::handleCommandSafely,
                reschedule = {
                    try {
                        withContext(Dispatchers.IO) {
                            ScheduleCoordinator(this@ExecutionForegroundService, database).rescheduleAll(source = "service_done")
                        }
                    } catch (ce: CancellationException) { throw ce }
                    catch (ex: Throwable) {
                        DiagnosticLogStore.recordGlobal("SERVICE", "service_resched_error", "ERROR", "ex=${ex.javaClass.simpleName}")
                    }
                },
                finishIfEmpty = {
                    // onStartCommand is on Main. Keep this worker alive during rescheduling and
                    // recheck the queue there before stopping this specific service start.
                    withContext(Dispatchers.Main.immediate) {
                        synchronized(queueLock) {
                            if (pendingIntents.isNotEmpty()) false else {
                                workerJob = null
                                hardTimeoutJob?.cancel()
                                releaseWakeLock()
                                stopForegroundSafely()
                                stopSelfResult(latestStartId)
                                true
                            }
                        }
                    }
                },
            )
        }
    }

    private suspend fun handleCommandSafely(intent: Intent) {
        val action = intent.action ?: ExecutionDispatchContract.ACTION_RUN_SCHEDULED
        val accountId = intent.getStringExtra(ExecutionDispatchContract.EXTRA_ACCOUNT_ID)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_ACCOUNT_ID
        val reason = intent.getStringExtra(ExecutionDispatchContract.EXTRA_TRIGGER_REASON)
            ?: action

        var admitted = false
        try {
            // Self-test must branch before recovery, account access or any business/WebView logic.
            if (action == ExecutionDispatchContract.ACTION_RUN_WAKE_SELF_TEST) {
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
            admitted = ExecutionMutex.tryEnterExecutionDispatch()
            if (!admitted) {
                val scheduled = action == ExecutionDispatchContract.ACTION_EVALUATE_SCHEDULE ||
                    action == ExecutionDispatchContract.ACTION_RUN_SCHEDULED ||
                    action == ExecutionDispatchContract.ACTION_RUN_AUTO_SCAN ||
                    action == ExecutionDispatchContract.ACTION_AUTH_RECHECK
                if (scheduled) {
                    withContext(Dispatchers.IO) {
                        val coordinator = ScheduleCoordinator(this@ExecutionForegroundService, database)
                        if (!coordinator.deferForInstallHandoff()) {
                            coordinator.rescheduleAll(source = "install_handoff_cancelled")
                        }
                    }
                } else {
                    withContext(Dispatchers.Main.immediate) {
                        Toast.makeText(this@ExecutionForegroundService, ExecutionMutex.INSTALL_HANDOFF_MESSAGE, Toast.LENGTH_SHORT).show()
                    }
                    ExecutionRuntimeBus.update { it.copy(lastMessage = ExecutionMutex.INSTALL_HANDOFF_MESSAGE) }
                }
                return
            }

            if (!ProcessSessionRuntime.awaitColdStartRecovery()) {
                DiagnosticLogStore.recordGlobal("SERVICE", "cold_recovery_not_ready", "WARN")
                return // fail closed: do not evaluate or send after a recovery timeout/failure
            }
            if (action == ExecutionDispatchContract.ACTION_EVALUATE_SCHEDULE) {
                evaluateScheduleInService(intent)
                return
            }
            recoverCrashedJobsOnStartup(accountId)

            when (action) {
                ExecutionDispatchContract.ACTION_RUN_SCHEDULED ->
                    runBatchCommand(accountId = accountId, scheduledOnly = true, forceAll = false, reason = reason)

                ACTION_RUN_MANUAL_BATCH ->
                    runBatchCommand(accountId = accountId, scheduledOnly = false, forceAll = false, reason = reason)

                ACTION_MANUAL_BATCH_FORCE_ALL ->
                    runBatchCommand(accountId = accountId, scheduledOnly = false, forceAll = true, reason = reason)

                ExecutionDispatchContract.ACTION_AUTH_RECHECK ->
                    runAuthRecheckCommand(accountId = accountId)

                ACTION_RUN_SINGLE_SEND -> {
                    val targetId = intent.getStringExtra(EXTRA_TARGET_ID).orEmpty()
                    val overrideText = intent.getStringExtra(EXTRA_OVERRIDE_TEXT)
                    if (targetId.isNotBlank()) {
                        runSingleSendCommand(accountId, targetId, overrideText)
                    }
                }

                ACTION_RUN_MANUAL_SCAN ->
                    runManualScanCommand(accountId = accountId)

                ExecutionDispatchContract.ACTION_RUN_AUTO_SCAN ->
                    runAutoScanCommand(accountId = accountId)

                ACTION_REPAIR_IDENTITY -> {
                    val targetId = intent.getStringExtra(EXTRA_TARGET_ID).orEmpty()
                    if (targetId.isNotBlank()) {
                        runSingleIdentityRepairCommand(accountId, targetId)
                    }
                }

                ACTION_PROBE_STRUCTURE ->
                    runStructureProbeCommand(accountId = accountId)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (exc: Throwable) {
            Log.e(TAG, "Command failed action=$action type=${exc.javaClass.simpleName}")
            val errSummary = "执行任务发生异常（${exc.javaClass.simpleName}）"
            DiagnosticLogStore.recordGlobal(
                category = "SERVICE",
                event = "cmd_error",
                level = "ERROR",
                detail = "action=${action.substringAfterLast('.')} ex=${exc.javaClass.simpleName}",
                accountTag = DiagnosticLogStore.safeAccountTag(accountId),
            )
            ExecutionRuntimeBus.update {
                it.copy(
                    running = false,
                    activeAccountId = null,
                    currentTask = null,
                    lastMessage = errSummary,
                    lastErrorSummary = errSummary,
                    lastUpdatedAtEpochMs = System.currentTimeMillis(),
                )
            }
        } finally {
            if (admitted) ExecutionMutex.leaveExecutionDispatch()
        }
    }

    private suspend fun evaluateScheduleInService(intent: Intent) = withContext(Dispatchers.IO) {
        val kind = safeAlarmKind(intent.getStringExtra(ExecutionDispatchContract.EXTRA_ALARM_KIND))
        DiagnosticLogStore.recordGlobal("SERVICE", "task_started", "INFO", "kind=$kind")
        val now = Instant.now()
        val aggregation = MultiAccountSchedulePlanner.evaluateAllAccounts(
            accountDao = database.accountDao(), targetDao = database.targetDao(),
            sendJobDao = database.sendJobDao(), scanRunDao = database.scanRunDao(), now = now,
            officialSparkLitStore = officialSparkLitStore,
            schedulePreferencesStore = SchedulePreferencesStore.resolve(applicationContext),
            templateDao = database.templateDao(),
        )
        for (plan in aggregation.dispatchPlans) {
            val accountId = plan.snapshot.accountId
            recoverCrashedJobsOnStartup(accountId)
            when (plan.action) {
                ExecutionDispatchContract.ACTION_AUTH_RECHECK -> runAuthRecheckCommand(accountId)
                ExecutionDispatchContract.ACTION_RUN_SCHEDULED -> runBatchCommand(accountId,
                    scheduledOnly = true, forceAll = false, reason = "alarm_$kind")
                ExecutionDispatchContract.ACTION_RUN_AUTO_SCAN -> MultiAccountSchedulePlanner.claimAndDispatchAutoScan(
                    plan, database.accountDao(), now,
                ) { runAutoScanCommand(accountId) }
            }
        }
        DiagnosticLogStore.recordGlobal("SCHED", "alarm_fire", "INFO",
            "kind=$kind due=${aggregation.snapshots.sumOf { it.evaluation.dueTargets.size }} " +
                "expired=${aggregation.snapshots.sumOf { it.evaluation.expiredTargets.size }} " +
                "authRecheck=${aggregation.snapshots.any { it.evaluation.shouldTriggerAuthRecheck }}")
    }

    private suspend fun recoverCrashedJobsOnStartup(accountId: String) {
        val nowMs = System.currentTimeMillis()
        val scopeKey = ExecutionMutex.scopeKeyForAccount(accountId)
        val hasUnknown = ExecutionServiceStoreOps.recoverInterruptedAccountAndJobs(
            accountId = accountId,
            accountDao = database.accountDao(),
            sendJobDao = database.sendJobDao(),
            nowMs = nowMs,
            isMutexLocked = ExecutionMutex.isLocked(scopeKey),
            scanRunDao = database.scanRunDao(),
        )
        if (hasUnknown) {
            sendUrgentBoth(
                accountId = accountId,
                category = UrgentCategory.UNKNOWN_REQUIRES_REVIEW,
                title = "发现未确认的发送任务",
                body = "上次执行中断时已有消息进入发送或确认阶段，请到首页核对结果，系统已阻止自动重发。",
            )
        }
    }

    private suspend fun runBatchCommand(
        accountId: String,
        scheduledOnly: Boolean,
        forceAll: Boolean = false,
        reason: String,
    ) {
        val lockTimeout = if (scheduledOnly) SCHEDULED_LOCK_WAIT_MS else MANUAL_LOCK_WAIT_MS
        val owner = when {
            scheduledOnly -> "scheduled_batch"
            forceAll -> "manual_batch_force_all"
            else -> "manual_batch"
        }
        val scopeKey = ExecutionMutex.scopeKeyForAccount(accountId)

        val acquired = ExecutionMutex.tryWithLock(
            owner = owner,
            timeoutMs = lockTimeout,
            scopeKey = scopeKey,
        ) {
            executeBatchLocked(
                accountId = accountId,
                scheduledOnly = scheduledOnly,
                forceAll = forceAll,
                reason = reason,
            )
        }
        if (acquired == null) {
            Log.i(TAG, "Batch skipped due to ExecutionMutex busy scheduled=$scheduledOnly forceAll=$forceAll")
            DiagnosticLogStore.recordGlobal(
                category = "BATCH",
                event = "batch_mutex_busy",
                level = "WARN",
                detail = "owner=$owner",
                accountTag = DiagnosticLogStore.safeAccountTag(accountId),
            )
            ExecutionRuntimeBus.update {
                it.copy(
                    running = false,
                    activeAccountId = null,
                    currentTask = null,
                    lastMessage = if (scheduledOnly) {
                        "当前正在扫码或扫描，定时任务已延后等待下轮检查"
                    } else {
                        "当前已有任务正在执行，请稍后再试"
                    },
                    lastUpdatedAtEpochMs = System.currentTimeMillis(),
                )
            }
        }
    }

    private suspend fun executeBatchLocked(
        accountId: String,
        scheduledOnly: Boolean,
        forceAll: Boolean = false,
        reason: String,
    ) {
        val accountTag = DiagnosticLogStore.safeAccountTag(accountId)
        val batchMode = when {
            scheduledOnly -> BATCH_MODE_SCHEDULED
            forceAll -> BATCH_MODE_MANUAL_FORCE_ALL
            else -> BATCH_MODE_MANUAL_MAKEUP
        }
        val account = database.accountDao().getAccount(accountId) ?: return
        if (!account.enabled || account.status != AccountStatus.HEALTHY) {
            DiagnosticLogStore.recordGlobal(
                category = "BATCH",
                event = "batch_acct_gate",
                level = "WARN",
                detail = "mode=$batchMode status=${account.status.wireValue} enabled=${account.enabled}",
                accountTag = accountTag,
            )
            if (!scheduledOnly) {
                val msg = "账号当前处于非健康/暂停状态，请先按首页提示恢复后再发"
                ExecutionRuntimeBus.update {
                    it.copy(
                        running = false,
                        activeAccountId = null,
                        currentTask = null,
                        lastMessage = msg,
                        lastSkipSummary = null,
                        lastErrorSummary = msg,
                        lastBatchMode = batchMode,
                        lastUpdatedAtEpochMs = System.currentTimeMillis(),
                    )
                }
            }
            return
        }

        val now = Instant.now()
        val zoneId = DailySchedulePlanner.resolveZoneId(account.timezone)
        val today = ZonedDateTime.ofInstant(now, zoneId).toLocalDate()
        val todayStr = today.toString()

        val enabledTargets = database.targetDao().listEnabledTargets(accountId)
        val todayJobs = database.sendJobDao().listJobsForDate(accountId, todayStr)
        val jobsByTarget = todayJobs.groupBy { it.targetId }
        val activeLitStore = OfficialSparkLitStore.globalOrNull() ?: officialSparkLitStore
        val activeSchedulePrefs = SchedulePreferencesStore.resolve(applicationContext)
        val skipScheduledOfficialLit = scheduledOnly && activeSchedulePrefs.isSkipOfficialLitToday(accountId)

        val skipReasonCounts = LinkedHashMap<String, Int>()
        val errorReasonCounts = LinkedHashMap<String, Int>()
        var preSkippedCount = 0
        var officialLitSkippedCount = 0

        val targetsToRun: List<ContractTargetEntity> = when {
            scheduledOnly -> {
                val networkDeferCountToday = countNetworkDefers(todayJobs)
                val knownOfficialLitIds = if (skipScheduledOfficialLit) {
                    activeLitStore.todayLitTargetIds(accountId, todayStr)
                } else {
                    emptySet()
                }
                val validTemplateIds = database.templateDao().listTemplates(accountId)
                    .asSequence()
                    .filter { it.enabled }
                    .map { it.id }
                    .toHashSet()
                val evaluation = DailySchedulePlanner.evaluateNow(
                    now = now,
                    account = account,
                    targets = enabledTargets,
                    todayJobs = todayJobs,
                    zoneId = zoneId,
                    networkDeferCountToday = networkDeferCountToday,
                    skipOfficialLitTargetIds = knownOfficialLitIds,
                    validTemplateIds = validTemplateIds,
                )
                evaluation.dueTargets.map { it.target }
            }

            forceAll -> {
                val runnable = ArrayList<ContractTargetEntity>(enabledTargets.size)
                for (target in enabledTargets) {
                    val targetJobs = jobsByTarget[target.id].orEmpty()
                    if (SendGuard.canDispatchManualBatchForceAll(targetJobs)) {
                        runnable.add(target)
                    } else {
                        preSkippedCount++
                        ExecutionServiceStoreOps.incrementReasonCount(
                            skipReasonCounts,
                            ExecutionServiceStoreOps.SKIP_REASON_BLOCKED_REVIEW,
                        )
                        DiagnosticLogStore.recordGlobal(
                            category = "SEND",
                            event = "target_skip",
                            level = "WARN",
                            detail = "mode=$batchMode reason=blocked_review",
                            accountTag = accountTag,
                        )
                    }
                }
                runnable
            }

            else -> {
                val plan = ExecutionServiceStoreOps.planManualMakeupBatch(
                    enabledTargets = enabledTargets,
                    jobsByTarget = jobsByTarget,
                    businessDate = todayStr,
                    officialSparkLitStore = activeLitStore,
                )
                officialLitSkippedCount = plan.officialLitSkippedTargets.size
                for (skippedTarget in plan.officialLitSkippedTargets) {
                    preSkippedCount++
                    ExecutionServiceStoreOps.incrementReasonCount(
                        skipReasonCounts,
                        ExecutionServiceStoreOps.SKIP_REASON_OFFICIAL_LIT_TODAY,
                    )
                    DiagnosticLogStore.recordGlobal(
                        category = "SEND",
                        event = "target_skip",
                        level = "INFO",
                        detail = "mode=$batchMode reason=official_lit_today",
                        accountTag = accountTag,
                    )
                }
                plan.targetsToRun
            }
        }

        if (targetsToRun.isEmpty()) {
            if (!scheduledOnly) {
                val hasBlocking = enabledTargets.any { target ->
                    SendGuard.hasBlockingUnknownOrInflight(jobsByTarget[target.id].orEmpty())
                }
                val preSkipSummary = ExecutionServiceStoreOps.formatSkipSummary(skipReasonCounts)
                val noopMessage = ExecutionServiceStoreOps.resolveManualBatchNoopMessage(
                    enabledTargets = enabledTargets,
                    jobsByTarget = jobsByTarget,
                    businessDate = todayStr,
                    forceAll = forceAll,
                    preSkippedCount = preSkippedCount,
                    preSkipSummary = preSkipSummary,
                    officialSparkLitStore = activeLitStore,
                )
                DiagnosticLogStore.recordGlobal(
                    category = "BATCH",
                    event = "batch_noop",
                    level = if (hasBlocking) "WARN" else "INFO",
                    detail = "mode=$batchMode enabled=${enabledTargets.size} blocking=$hasBlocking officialLitSkip=$officialLitSkippedCount preSkip=$preSkippedCount",
                    accountTag = accountTag,
                )
                ExecutionRuntimeBus.update {
                    it.copy(
                        running = false,
                        activeAccountId = null,
                        currentTask = null,
                        lastMessage = noopMessage,
                        lastSkipSummary = if (hasBlocking) {
                            ExecutionServiceStoreOps.SKIP_REASON_BLOCKED_REVIEW
                        } else {
                            preSkipSummary
                        },
                        lastErrorSummary = null,
                        lastBatchMode = batchMode,
                        lastUpdatedAtEpochMs = System.currentTimeMillis(),
                    )
                }
            }
            return
        }

        val batchSlotId = if (forceAll) nextManualBatchSlotId() else SendGuard.DAILY_SLOT_ID
        val taskLabel = when {
            scheduledOnly -> "正在执行今日自动续火…"
            forceAll -> "正在执行今日续火…"
            else -> "正在补发今日未发好友…"
        }
        DiagnosticLogStore.recordGlobal(
            category = "BATCH",
            event = "batch_start",
            level = "INFO",
            detail = "mode=$batchMode enabled=${enabledTargets.size} run=${targetsToRun.size} preSkip=$preSkippedCount",
            accountTag = accountTag,
        )
        ExecutionRuntimeBus.update {
            it.copy(
                running = true,
                activeAccountId = accountId,
                currentTask = taskLabel,
                progressCurrent = 0,
                progressTotal = targetsToRun.size,
                lastSkipSummary = null,
                lastErrorSummary = null,
                lastBatchMode = batchMode,
                lastUpdatedAtEpochMs = System.currentTimeMillis(),
            )
        }
        updateForegroundProgress("正在检查抖音登录态…")

        val outcomes = mutableListOf<BatchTargetOutcome>()
        var succeededCount = 0
        var skippedCount = preSkippedCount
        var failedCount = 0
        var unknownCount = 0
        var abortedByAuth = false

        executor.withOffscreenSession(accountId = accountId) { session ->
            val authResult = executor.checkAuthAndIdentity(session = session, accountId = accountId)
            val authTransition = applyAuthProbeTransition(accountId = accountId,
                outcome = authResult.outcome,
                nowEpochMs = System.currentTimeMillis())

            if (authResult.outcome != AuthProbeOutcome.AUTHENTICATED) {
                abortedByAuth = true
                handleAuthFailureTransition(
                    account = authTransition.account,
                    authResult = authResult,
                    targetsToRun = targetsToRun,
                    todayStr = todayStr,
                    scheduleRecheckIn10Min = authTransition.scheduleRecheckIn10Min,
                    shouldNotifyUrgent = authTransition.shouldNotifyUrgent,
                )
                return@withOffscreenSession
            }

            if (authResult.selfUid != null || authResult.douyinNickname != null) {
                val activeCount = database.targetDao().countActiveTargets(accountId)
                val switchDecision = AccountSwitchGuard.checkLoginIdentity(
                    prevUid = account.selfUid,
                    newUid = authResult.selfUid,
                    prevNick = account.douyinNickname,
                    newNick = authResult.douyinNickname,
                    hasTargets = activeCount > 0,
                )
                if (switchDecision == SwitchDecision.REQUIRE_USER_CHOICE) {
                    abortedByAuth = true
                    DiagnosticLogStore.recordGlobal(
                        category = "AUTH",
                        event = "acct_switch_gate",
                        level = "WARN",
                        detail = "mode=$batchMode action=paused",
                        accountTag = accountTag,
                    )
                    database.withTransaction {
                        database.accountDao().getAccount(accountId)?.let {
                            database.accountDao().updateStatus(it.id, AccountStatus.PAUSED, System.currentTimeMillis())
                        }
                    }
                    ScheduleCoordinator(this@ExecutionForegroundService, database).rescheduleAll()
                    val switchMsg = "检测到当前登录的抖音号与历史名单不一致，已暂停发送等待确认"
                    ExecutionRuntimeBus.update {
                        it.copy(
                            running = false,
                            activeAccountId = null,
                            currentTask = null,
                            needsLoginChoicePrompt = true,
                            lastMessage = switchMsg,
                            lastErrorSummary = switchMsg,
                            lastBatchMode = batchMode,
                            lastUpdatedAtEpochMs = System.currentTimeMillis(),
                        )
                    }
                    sendUrgentBoth(
                        accountId = accountId,
                        category = UrgentCategory.AUTH_EXPIRED,
                        title = "检测到抖音账号变更",
                        body = "当前网页登录账号与此前绑定账号不一致，已暂停自动续火，请打开 App 确认处理。",
                        knownAccount = authTransition.account,
                    )
                    return@withOffscreenSession
                }
                syncProbeIdentity(
                    accountId = accountId,
                    selfUid = authResult.selfUid,
                    douyinNickname = authResult.douyinNickname,
                    verifiedAt = System.currentTimeMillis(),
                )
            }

            val runningAccount = database.withTransaction {
                val latest = checkNotNull(database.accountDao().getAccount(accountId))
                val running = latest.copy(status = AccountStatus.RUNNING, updatedAt = System.currentTimeMillis())
                database.accountDao().updateStatus(accountId, running.status, running.updatedAt)
                running
            }
            activeRunningAccountId = accountId
            activeBatchOutcomes = emptyList()

            val minCooldownMs = runningAccount.cooldownMinSec.coerceIn(0, 60) * 1000L
            val maxCooldownMs = runningAccount.cooldownMaxSec.coerceIn(
                runningAccount.cooldownMinSec.coerceIn(0, 60),
                120,
            ) * 1000L

            var batchFinalizedNormally = false
            try {
                // 可选策略「定时跳过今日抖音已亮火花」：同会话先做一次只读实时核对，再剔除已亮好友；
                // 核对失败或未观察到时保守回退为继续发送，绝不因预检失败误漏续。
                val effectiveTargetsToRun: List<ContractTargetEntity> = if (skipScheduledOfficialLit) {
                    updateForegroundProgress("正在实时核对抖音今日火花状态…")
                    val allActiveTargets = database.targetDao().listActiveTargets(accountId)
                    val preScanResult = try {
                        executor.scanAllChats(
                            existingTargets = allActiveTargets,
                            session = session,
                            accountId = accountId,
                            skipAuthCheck = true,
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (exc: Throwable) {
                        DiagnosticLogStore.recordGlobal(
                            category = "BATCH",
                            event = "pre_scan_error",
                            level = "WARN",
                            detail = "mode=$batchMode ex=${exc.javaClass.simpleName}",
                            accountTag = accountTag,
                        )
                        null
                    }
                    when (preScanResult) {
                        is ScanExecutionResult.Success -> {
                            syncOfficialSparkLitFromScan(
                                accountId = accountId,
                                accountTimezone = runningAccount.timezone,
                                existingTargets = allActiveTargets,
                                candidates = preScanResult.snapshot.candidates,
                                scannedAtEpochMs = preScanResult.snapshot.scannedAtEpochMs,
                            )
                            val litTotal = preScanResult.snapshot.candidates.count { it.sparkLitToday == true }
                            DiagnosticLogStore.recordGlobal(
                                category = "BATCH",
                                event = "pre_scan_ok",
                                level = "INFO",
                                detail = "mode=$batchMode discovered=${preScanResult.snapshot.discoveredCount} lit=$litTotal",
                                accountTag = accountTag,
                            )
                        }

                        else -> {
                            DiagnosticLogStore.recordGlobal(
                                category = "BATCH",
                                event = "pre_scan_fallback",
                                level = "WARN",
                                detail = "mode=$batchMode fallback=send_conservatively",
                                accountTag = accountTag,
                            )
                        }
                    }

                    val filteredPlan = ExecutionServiceStoreOps.filterScheduledTargetsByOfficialLit(
                        dueTargets = targetsToRun,
                        jobsByTarget = jobsByTarget,
                        businessDate = todayStr,
                        officialSparkLitStore = activeLitStore,
                    )
                    for (skippedTarget in filteredPlan.officialLitSkippedTargets) {
                        skippedCount++
                        officialLitSkippedCount++
                        ExecutionServiceStoreOps.incrementReasonCount(
                            skipReasonCounts,
                            ExecutionServiceStoreOps.SKIP_REASON_OFFICIAL_LIT_TODAY,
                        )
                        DiagnosticLogStore.recordGlobal(
                            category = "SEND",
                            event = "target_skip",
                            level = "INFO",
                            detail = "mode=$batchMode reason=official_lit_today",
                            accountTag = accountTag,
                        )
                    }
                    if (filteredPlan.targetsToRun.size != targetsToRun.size) {
                        updateProgressState(taskLabel, 0, filteredPlan.targetsToRun.size, accountId)
                    }
                    filteredPlan.targetsToRun
                } else {
                    targetsToRun
                }

                for ((index, target) in effectiveTargetsToRun.withIndex()) {
                    if (index > 0 && maxCooldownMs > 0L) {
                        val waitMs = if (maxCooldownMs == minCooldownMs) {
                            minCooldownMs
                        } else {
                            Random.nextLong(minCooldownMs, maxCooldownMs + 1L)
                        }
                        updateForegroundProgress("冷却等待中（${index}/${effectiveTargetsToRun.size}）…")
                        delay(waitMs)
                    }

                    val progressText = "正在执行今日续火任务 ${index + 1}/${effectiveTargetsToRun.size}"
                    updateForegroundProgress(progressText)
                    updateProgressState(progressText, index, effectiveTargetsToRun.size, accountId)

                    val outcome = executeSingleTargetJob(
                        session = session,
                        account = runningAccount,
                        target = target,
                        businessDate = todayStr,
                        slotId = batchSlotId,
                        zoneId = zoneId,
                        overrideText = null,
                        isVisibleActivity = false,
                        skipIfOfficiallyLitToday = (!scheduledOnly && !forceAll) || skipScheduledOfficialLit,
                    )

                    when (outcome.outcomeType) {
                        TargetRunKind.SKIPPED -> {
                            skippedCount++
                            val normalizedReason = ExecutionServiceStoreOps.normalizeSkipReason(outcome.message)
                            ExecutionServiceStoreOps.incrementReasonCount(skipReasonCounts, normalizedReason)
                            DiagnosticLogStore.recordGlobal(
                                category = "SEND",
                                event = "target_skip",
                                level = "WARN",
                                detail = "mode=$batchMode reason=${outcome.skipCode.ifBlank { "other" }}",
                                accountTag = accountTag,
                            )
                        }
                        TargetRunKind.SUCCEEDED -> {
                            succeededCount++
                            outcomes.add(BatchTargetOutcome(JobStatus.SUCCEEDED))
                            DiagnosticLogStore.recordGlobal(
                                category = "SEND",
                                event = "target_ok",
                                level = "INFO",
                                detail = "mode=$batchMode",
                                accountTag = accountTag,
                            )
                        }
                        TargetRunKind.UNKNOWN -> {
                            unknownCount++
                            ExecutionServiceStoreOps.incrementReasonCount(errorReasonCounts, "发送结果待核对")
                            outcomes.add(
                                BatchTargetOutcome(
                                    status = JobStatus.UNKNOWN_REQUIRES_REVIEW,
                                    failureClass = FailureClass.UNKNOWN_OUTCOME,
                                ),
                            )
                            DiagnosticLogStore.recordGlobal(
                                category = "SEND",
                                event = "target_unknown",
                                level = "ERROR",
                                detail = "mode=$batchMode",
                                accountTag = accountTag,
                            )
                        }
                        TargetRunKind.FAILED -> {
                            failedCount++
                            val errLabel = ExecutionServiceStoreOps.formatFailureClassLabel(outcome.failureClass)
                            ExecutionServiceStoreOps.incrementReasonCount(errorReasonCounts, errLabel)
                            outcomes.add(
                                BatchTargetOutcome(
                                    status = outcome.finalJobStatus ?: JobStatus.FAILED_TERMINAL,
                                    failureClass = outcome.failureClass,
                                    coreSkeletonBroken = outcome.coreSkeletonBroken,
                                ),
                            )
                            DiagnosticLogStore.recordGlobal(
                                category = "SEND",
                                event = "target_fail",
                                level = "WARN",
                                detail = "mode=$batchMode status=${outcome.finalJobStatus?.wireValue ?: "failed"} class=${outcome.failureClass?.wireValue ?: "other"}",
                                accountTag = accountTag,
                            )
                        }
                    }
                    activeBatchOutcomes = outcomes.toList()

                    updateProgressState(progressText, index + 1, effectiveTargetsToRun.size, accountId)

                    if (outcome.coreSkeletonBroken || outcome.failureClass == FailureClass.DOM_CHANGED) {
                        break
                    }
                }

                val finalizedAccount = database.withTransaction {
                    ExecutionServiceStoreOps.finalizeBatchAccountIfRunning(
                        accountId = accountId,
                        accountDao = database.accountDao(),
                        outcomes = outcomes,
                        nowMs = System.currentTimeMillis(),
                    )
                }
                batchFinalizedNormally = true

                when (finalizedAccount?.status) {
                    AccountStatus.DOM_BROKEN -> sendUrgentBoth(
                        accountId = accountId,
                        category = UrgentCategory.DOM_BROKEN,
                        title = "抖音页面核心结构异常",
                        body = "检测到聊天页核心元素失效，已停止自动发送。请前往设置页运行「网页结构体检」。",
                        knownAccount = finalizedAccount,
                    )
                    AccountStatus.COOLDOWN -> sendUrgentBoth(
                        accountId = accountId,
                        category = UrgentCategory.COOLDOWN,
                        title = "连续失败熔断保护已触发",
                        body = "连续 ${finalizedAccount.failureStreak} 轮批处理均以终态失败收场，请打开 App 核对目标与模板后解除熔断。",
                        knownAccount = finalizedAccount,
                    )
                    else -> Unit
                }
            } finally {
                withContext(NonCancellable) {
                    activeRunningAccountId = null
                    activeBatchOutcomes = emptyList()
                    if (!batchFinalizedNormally) {
                        database.withTransaction {
                            ExecutionServiceStoreOps.finalizeBatchAccountIfRunning(
                                accountId = accountId,
                                accountDao = database.accountDao(),
                                outcomes = outcomes,
                                nowMs = System.currentTimeMillis(),
                            )
                        }
                    }
                }
            }
        }

        if (!abortedByAuth) {
            val skipSummary = ExecutionServiceStoreOps.formatSkipSummary(skipReasonCounts)
            val errorSummary = ExecutionServiceStoreOps.formatErrorSummary(errorReasonCounts)
            val summary = ExecutionServiceStoreOps.formatBatchSummary(
                succeededCount = succeededCount,
                skippedCount = skippedCount,
                failedCount = failedCount,
                unknownCount = unknownCount,
                skipSummary = skipSummary,
            )
            if (succeededCount + failedCount + unknownCount > 0 ||
                (scheduledOnly && officialLitSkippedCount > 0)
            ) {
                sendDailySummaryBoth(
                    accountId = accountId,
                    title = "焰之契约者执行汇总",
                    body = summary,
                    knownAccount = account,
                )
            }
            DiagnosticLogStore.recordGlobal(
                category = "BATCH",
                event = "batch_done",
                level = if (failedCount + unknownCount > 0 || skippedCount > 0) "WARN" else "INFO",
                detail = "mode=$batchMode ok=$succeededCount skip=$skippedCount fail=$failedCount unk=$unknownCount",
                accountTag = accountTag,
            )
            ExecutionRuntimeBus.update {
                it.copy(
                    running = false,
                    activeAccountId = null,
                    currentTask = null,
                    lastMessage = summary,
                    lastSkipSummary = skipSummary,
                    lastErrorSummary = errorSummary,
                    lastBatchMode = batchMode,
                    lastUpdatedAtEpochMs = System.currentTimeMillis(),
                )
            }
        }
        Log.i(TAG, "Batch finished reason=$reason mode=$batchMode ok=$succeededCount skip=$skippedCount fail=$failedCount unk=$unknownCount")
    }

    private suspend fun applyAuthProbeTransition(
        accountId: String, outcome: AuthProbeOutcome, nowEpochMs: Long,
    ) = database.withTransaction {
        val dao = database.accountDao()
        val latest = checkNotNull(dao.getAccount(accountId)) { "账号不存在" }
        val transition = AccountHealthReducer.onAuthProbeResult(latest, outcome, nowEpochMs)
        val next = transition.account
        dao.updateAuthProbeTransition(accountId, next.status, next.authFailCount, next.lastVerifiedAt, next.updatedAt)
        transition
    }

    private suspend fun syncProbeIdentity(
        accountId: String, selfUid: String?, douyinNickname: String?, verifiedAt: Long,
    ) = database.withTransaction {
        val dao = database.accountDao()
        val latest = dao.getAccount(accountId) ?: return@withTransaction
        dao.updateLoginIdentity(accountId, selfUid ?: latest.selfUid, douyinNickname ?: latest.douyinNickname, verifiedAt)
    }

    private suspend fun handleAuthFailureTransition(
        account: AccountEntity,
        authResult: AuthCheckResult,
        targetsToRun: List<ContractTargetEntity>,
        todayStr: String,
        scheduleRecheckIn10Min: Boolean,
        shouldNotifyUrgent: Boolean,
    ) {
        val now = Instant.now()
        val nowMs = now.toEpochMilli()
        val accountTag = DiagnosticLogStore.safeAccountTag(account.id)
        DiagnosticLogStore.recordGlobal(
            category = "AUTH",
            event = "auth_gate",
            level = "WARN",
            detail = "outcome=${authResult.outcome.name} skelMiss=${authResult.skeletonMissingDespiteSession} fails=${account.authFailCount} recheck=$scheduleRecheckIn10Min",
            accountTag = accountTag,
        )

        when (authResult.outcome) {
            AuthProbeOutcome.NETWORK_ERROR -> {
                // 记录一条不递增 retry attemptCount 的 NETWORK 尝试，供 DailySchedulePlanner 顺延 10 分钟（最多 5 次）
                val firstTarget = targetsToRun.firstOrNull()
                if (firstTarget != null) {
                    ExecutionServiceStoreOps.recordNetworkDeferAttempt(
                        accountId = account.id,
                        target = firstTarget,
                        todayStr = todayStr,
                        sendJobDao = database.sendJobDao(),
                        nowMs = nowMs,
                    )
                }
                val msg = "当前网络异常，本轮不计入鉴权失败并等待 10 分钟顺延"
                ExecutionRuntimeBus.update {
                    it.copy(
                        running = false,
                        activeAccountId = null,
                        currentTask = null,
                        lastMessage = msg,
                        lastErrorSummary = msg,
                        lastUpdatedAtEpochMs = nowMs,
                    )
                }
            }

            AuthProbeOutcome.VERIFICATION_REQUIRED -> {
                if (shouldNotifyUrgent) {
                    sendUrgentBoth(
                        accountId = account.id,
                        category = UrgentCategory.VERIFICATION_REQUIRED,
                        title = "抖音触发身份验证",
                        body = "检测到风控身份验证弹窗，已立即停止发送。请打开 App 进入保留态验证页完成校验。",
                        knownAccount = account,
                    )
                }
                val msg = "检测到身份验证风控弹窗，已停发等待人工完成验证"
                ExecutionRuntimeBus.update {
                    it.copy(
                        running = false,
                        activeAccountId = null,
                        currentTask = null,
                        lastMessage = msg,
                        lastErrorSummary = msg,
                        lastUpdatedAtEpochMs = nowMs,
                    )
                }
            }

            AuthProbeOutcome.UNAUTHENTICATED -> {
                if (authResult.skeletonMissingDespiteSession) {
                    val broken = database.withTransaction {
                        val latest = checkNotNull(database.accountDao().getAccount(account.id))
                        val next = AccountHealthReducer.onBatchFinished(latest,
                            listOf(BatchTargetOutcome(JobStatus.FAILED_TERMINAL, FailureClass.DOM_CHANGED, true)), nowMs)
                        database.accountDao().updateAuthProbeTransition(account.id, next.status, 0, latest.lastVerifiedAt, nowMs)
                        next.copy(authFailCount = 0)
                    }
                    sendUrgentBoth(
                        accountId = account.id,
                        category = UrgentCategory.DOM_BROKEN,
                        title = "抖音页面核心结构异常",
                        body = "已登录状态下未能渲染会话列表骨架，请到设置页运行「网页结构体检」。",
                        knownAccount = broken,
                    )
                    val msg = "检测到页面核心骨架未渲染，已标记结构异常待体检"
                    ExecutionRuntimeBus.update {
                        it.copy(
                            running = false,
                            activeAccountId = null,
                            currentTask = null,
                            lastMessage = msg,
                            lastErrorSummary = msg,
                            lastUpdatedAtEpochMs = nowMs,
                        )
                    }
                    return
                }

                if (scheduleRecheckIn10Min) {
                    val coordinator = ScheduleCoordinator(this@ExecutionForegroundService, database)
                    coordinator.rescheduleAll(now)
                    coordinator.scheduleAuthRecheckIn10Minutes(now)
                    val msg = authResult.detail?.takeIf { it.contains("跳离") }
                        ?: "首次未检出登录态，已预约 10 分钟后自动复判"
                    ExecutionRuntimeBus.update {
                        it.copy(
                            running = false,
                            activeAccountId = null,
                            currentTask = null,
                            lastMessage = msg,
                            lastErrorSummary = msg,
                            lastUpdatedAtEpochMs = nowMs,
                        )
                    }
                } else if (shouldNotifyUrgent) {
                    sendUrgentBoth(
                        accountId = account.id,
                        category = UrgentCategory.AUTH_EXPIRED,
                        title = "抖音登录态已失效",
                        body = "连续两次确认未检测到已登录会话列表，请打开 App 重新扫码登录。",
                        knownAccount = account,
                    )
                    val msg = "连续 2 次确认登录态失效，请重新扫码"
                    ExecutionRuntimeBus.update {
                        it.copy(
                            running = false,
                            activeAccountId = null,
                            currentTask = null,
                            lastMessage = msg,
                            lastErrorSummary = msg,
                            lastUpdatedAtEpochMs = nowMs,
                        )
                    }
                }
            }

            AuthProbeOutcome.AUTHENTICATED -> Unit
        }
    }

    private suspend fun runAuthRecheckCommand(accountId: String) {
        val scopeKey = ExecutionMutex.scopeKeyForAccount(accountId)
        val acquired = ExecutionMutex.tryWithLock(
            owner = "auth_recheck",
            timeoutMs = SCHEDULED_LOCK_WAIT_MS,
            scopeKey = scopeKey,
        ) {
            val account = database.accountDao().getAccount(accountId) ?: return@tryWithLock
            if (!account.enabled || account.status != AccountStatus.HEALTHY) return@tryWithLock

            updateForegroundProgress("正在复判抖音登录状态…")
            updateProgressState("正在复判登录态…", 0, 1, accountId)

            val authResult = executor.checkAuthAndIdentity(accountId = accountId)
            val now = Instant.now()
            val nowMs = now.toEpochMilli()
            val transition = applyAuthProbeTransition(accountId = accountId,
                outcome = authResult.outcome,
                nowEpochMs = nowMs)

            when (authResult.outcome) {
                AuthProbeOutcome.AUTHENTICATED -> {
                    if (authResult.selfUid != null || authResult.douyinNickname != null) {
                        syncProbeIdentity(
                            accountId = accountId,
                            selfUid = authResult.selfUid,
                            douyinNickname = authResult.douyinNickname,
                            verifiedAt = nowMs,
                        )
                    }
                    ExecutionRuntimeBus.update {
                        it.copy(
                            running = false,
                            activeAccountId = null,
                            currentTask = null,
                            lastMessage = "登录态复判通过，已恢复正常调度",
                            lastUpdatedAtEpochMs = nowMs,
                        )
                    }
                    executeBatchLocked(
                        accountId = accountId,
                        scheduledOnly = true,
                        reason = "auth_recheck_recovered",
                    )
                }
                AuthProbeOutcome.VERIFICATION_REQUIRED -> {
                    sendUrgentBoth(
                        accountId = accountId,
                        category = UrgentCategory.VERIFICATION_REQUIRED,
                        title = "抖音触发身份验证",
                        body = "复判期间检测到安全验证弹窗，请打开 App 完成身份验证。",
                        knownAccount = transition.account,
                    )
                    ExecutionRuntimeBus.update {
                        it.copy(
                            running = false,
                            activeAccountId = null,
                            currentTask = null,
                            lastMessage = authResult.detail ?: "复判期间检测到安全验证弹窗",
                            lastUpdatedAtEpochMs = nowMs,
                        )
                    }
                }
                AuthProbeOutcome.UNAUTHENTICATED -> {
                    if (transition.shouldNotifyUrgent) {
                        sendUrgentBoth(
                            accountId = accountId,
                            category = UrgentCategory.AUTH_EXPIRED,
                            title = "抖音登录态已失效",
                            body = "10 分钟延迟复判仍未检出登录态，请重新扫码登录。",
                            knownAccount = transition.account,
                        )
                    } else if (transition.scheduleRecheckIn10Min) {
                        val coordinator = ScheduleCoordinator(this@ExecutionForegroundService, database)
                        coordinator.rescheduleAll(now)
                        coordinator.scheduleAuthRecheckIn10Minutes(now)
                    }
                    ExecutionRuntimeBus.update {
                        it.copy(
                            running = false,
                            activeAccountId = null,
                            currentTask = null,
                            lastMessage = authResult.detail ?: "延迟复判未检出登录态",
                            lastUpdatedAtEpochMs = nowMs,
                        )
                    }
                }
                AuthProbeOutcome.NETWORK_ERROR -> {
                    ExecutionRuntimeBus.update {
                        it.copy(
                            running = false,
                            activeAccountId = null,
                            currentTask = null,
                            lastUpdatedAtEpochMs = nowMs,
                        )
                    }
                }
            }
        }
        if (acquired == null) {
            Log.i(TAG, "Auth recheck deferred: ExecutionMutex busy")
        }
    }

    private suspend fun runSingleSendCommand(
        accountId: String,
        targetId: String,
        overrideText: String?,
    ) {
        val scopeKey = ExecutionMutex.scopeKeyForAccount(accountId)
        val acquired = ExecutionMutex.tryWithLock(
            owner = "single_send",
            timeoutMs = MANUAL_LOCK_WAIT_MS,
            scopeKey = scopeKey,
        ) {
            val account = database.accountDao().getAccount(accountId) ?: return@tryWithLock
            val target = database.targetDao().getById(targetId)
            if (target == null || target.deletedAt != null || target.accountId != accountId) {
                ExecutionRuntimeBus.update {
                    it.copy(
                        running = false,
                        activeAccountId = null,
                        currentTask = null,
                        lastMessage = "好友不存在或已删除",
                    )
                }
                return@tryWithLock
            }

            val zoneId = DailySchedulePlanner.resolveZoneId(account.timezone)
            val todayStr = ZonedDateTime.ofInstant(Instant.now(), zoneId).toLocalDate().toString()
            val todayJobs = database.sendJobDao().listJobsForTargetDate(accountId, targetId, todayStr)
            if (SendGuard.checkManualSend(todayJobs) == ManualSendDecision.BLOCKED_UNKNOWN_OR_INFLIGHT) {
                ExecutionRuntimeBus.update {
                    it.copy(
                        running = false,
                        activeAccountId = null,
                        currentTask = null,
                        lastMessage = "请先在首页横幅核对今日未知发送结果",
                        lastUpdatedAtEpochMs = System.currentTimeMillis(),
                    )
                }
                return@tryWithLock
            }

            updateForegroundProgress("正在执行单发测试…")
            updateProgressState("正在执行单发测试…", 0, 1, accountId)

            executor.withOffscreenSession(accountId = accountId) { session ->
                val auth = executor.checkAuthAndIdentity(session = session, accountId = accountId)
                val transition = applyAuthProbeTransition(accountId = accountId,
                    outcome = auth.outcome,
                    nowEpochMs = System.currentTimeMillis())
                if (auth.outcome != AuthProbeOutcome.AUTHENTICATED) {
                    if (transition.shouldNotifyUrgent) {
                        val cat = if (auth.outcome == AuthProbeOutcome.VERIFICATION_REQUIRED) {
                            UrgentCategory.VERIFICATION_REQUIRED
                        } else {
                            UrgentCategory.AUTH_EXPIRED
                        }
                        sendUrgentBoth(
                            accountId = accountId,
                            category = cat,
                            title = "登录校验未通过",
                            body = auth.detail ?: "请检查登录态或网络",
                            knownAccount = transition.account,
                        )
                    }
                    ExecutionRuntimeBus.update {
                        it.copy(
                            running = false,
                            activeAccountId = null,
                            currentTask = null,
                            lastMessage = auth.detail ?: "登录态或网络检查未通过",
                            lastUpdatedAtEpochMs = System.currentTimeMillis(),
                        )
                    }
                    return@withOffscreenSession
                }

                val slotId = SendGuard.manualSlotId(System.currentTimeMillis())
                val outcome = executeSingleTargetJob(
                    session = session,
                    account = transition.account,
                    target = target,
                    businessDate = todayStr,
                    slotId = slotId,
                    zoneId = zoneId,
                    overrideText = overrideText,
                    isVisibleActivity = false,
                )

                val latestAccount = database.withTransaction {
                    val latest = checkNotNull(database.accountDao().getAccount(accountId))
                    val next = when {
                        outcome.outcomeType == TargetRunKind.SUCCEEDED -> AccountHealthReducer.onSingleSendSucceeded(latest, System.currentTimeMillis())
                        outcome.coreSkeletonBroken || outcome.failureClass == FailureClass.DOM_CHANGED -> AccountHealthReducer.onBatchFinished(
                            latest, listOf(BatchTargetOutcome(outcome.finalJobStatus ?: JobStatus.FAILED_TERMINAL, outcome.failureClass, true)))
                        else -> latest
                    }
                    database.accountDao().updateBatchOutcomeHealth(accountId, next.status, next.failureStreak, next.lastSuccessAt, next.updatedAt)
                    next
                }
                if (outcome.outcomeType != TargetRunKind.SUCCEEDED &&
                    (outcome.coreSkeletonBroken || outcome.failureClass == FailureClass.DOM_CHANGED)) {
                    sendUrgentBoth(
                        accountId = accountId,
                        category = UrgentCategory.DOM_BROKEN,
                        title = "抖音页面核心结构异常",
                        body = "单发测试检测到核心定位缺失，请到设置页运行「网页结构体检」。",
                        knownAccount = latestAccount,
                    )
                }

                DiagnosticLogStore.recordGlobal(
                    category = "SEND",
                    event = "single_send_done",
                    level = if (outcome.outcomeType == TargetRunKind.SUCCEEDED) "INFO" else "WARN",
                    detail = "kind=${outcome.outcomeType.name} class=${outcome.failureClass?.wireValue ?: "none"} skip=${outcome.skipCode.ifBlank { "none" }}",
                    accountTag = DiagnosticLogStore.safeAccountTag(accountId),
                )
                ExecutionRuntimeBus.update {
                    it.copy(
                        running = false,
                        activeAccountId = null,
                        currentTask = null,
                        progressCurrent = 1,
                        progressTotal = 1,
                        lastMessage = outcome.message,
                        lastSkipSummary = if (outcome.outcomeType == TargetRunKind.SKIPPED) outcome.message else null,
                        lastErrorSummary = if (outcome.outcomeType == TargetRunKind.FAILED || outcome.outcomeType == TargetRunKind.UNKNOWN) outcome.message else null,
                        lastUpdatedAtEpochMs = System.currentTimeMillis(),
                    )
                }
            }
        }
        if (acquired == null) {
            ExecutionRuntimeBus.update {
                it.copy(
                    running = false,
                    activeAccountId = null,
                    currentTask = null,
                    lastMessage = "当前有其他 WebView 任务正在运行，请稍后再试",
                    lastUpdatedAtEpochMs = System.currentTimeMillis(),
                )
            }
        }
    }

    private suspend fun runManualScanCommand(accountId: String) {
        val scopeKey = ExecutionMutex.scopeKeyForAccount(accountId)
        val acquired = ExecutionMutex.tryWithLock(
            owner = "manual_scan",
            timeoutMs = MANUAL_LOCK_WAIT_MS,
            scopeKey = scopeKey,
        ) {
            val scanId = UUID.randomUUID().toString()
            val startedAt = System.currentTimeMillis()
            val scanEntity = ScanRunEntity(
                id = scanId,
                accountId = accountId,
                source = "manual",
                status = ScanRunStatus.RUNNING,
                startedAt = startedAt,
            )
            database.scanRunDao().insert(scanEntity)
            ExecutionServiceStoreOps.runWithScanRecovery(scanEntity, database.scanRunDao()) {
                updateForegroundProgress("正在扫描抖音会话与官方火花…")
                ExecutionRuntimeBus.update {
                    it.copy(
                        running = true,
                        activeAccountId = accountId,
                        currentTask = "正在扫描抖音会话…",
                        scanDiscoveredCount = 0,
                        lastUpdatedAtEpochMs = startedAt,
                    )
                }

                val allTargets = database.targetDao().listActiveTargets(accountId)
                val result = executor.scanAllChats(
                    existingTargets = allTargets,
                    scanRunId = scanId,
                    onProgress = { count ->
                        updateForegroundProgress("已扫描发现 $count 条会话…")
                        ExecutionRuntimeBus.update {
                            it.copy(
                                activeAccountId = accountId,
                                scanDiscoveredCount = count,
                                lastUpdatedAtEpochMs = System.currentTimeMillis(),
                            )
                        }
                    },
                    accountId = accountId,
                )

                val finishedAt = System.currentTimeMillis()
                when (result) {
                    is ScanExecutionResult.Success -> {
                        val sparkEvaluation = SparkDeteriorationDetector.evaluate(
                            existingTargets = allTargets,
                            candidates = result.snapshot.candidates,
                            scannedAtEpochMs = finishedAt,
                        )
                        for (update in sparkEvaluation.updates) {
                            database.targetDao().updateOfficialSparkSnapshot(
                                id = update.targetId,
                                sparkDays = update.sparkDays,
                                sparkKind = update.sparkKind,
                                sparkLabel = update.sparkLabel,
                                scannedAt = update.scannedAtEpochMs,
                            )
                        }

                        val account = database.accountDao().getAccount(accountId)
                        syncOfficialSparkLitFromScan(
                            accountId = accountId,
                            accountTimezone = account?.timezone,
                            existingTargets = allTargets,
                            candidates = result.snapshot.candidates,
                            scannedAtEpochMs = finishedAt,
                        )

                        val encoded = ScanReconciliationCodec.encode(result.snapshot)
                        database.scanRunDao().update(
                            scanEntity.copy(
                                status = ScanRunStatus.COMPLETED,
                                discoveredCount = result.snapshot.discoveredCount,
                                sparkCount = result.snapshot.sparkCount,
                                reconciliationJson = encoded,
                                finishedAt = finishedAt,
                            ),
                        )
                        account?.let {
                            applyAuthProbeTransition(accountId = accountId,
                                AuthProbeOutcome.AUTHENTICATED,
                                finishedAt)
                            if (result.selfUid != null || result.douyinNickname != null) {
                                syncProbeIdentity(
                                    accountId = accountId,
                                    selfUid = result.selfUid,
                                    douyinNickname = result.douyinNickname,
                                    verifiedAt = finishedAt,
                                )
                            }
                        }
                        ExecutionRuntimeBus.update {
                            it.copy(
                                running = false,
                                activeAccountId = null,
                                currentTask = null,
                                scanDiscoveredCount = result.snapshot.discoveredCount,
                                latestScanSnapshotAccountId = accountId,
                                latestScanSnapshot = result.snapshot,
                                lastMessage = "扫描完成：共 ${result.snapshot.discoveredCount} 条会话，含官方火花 ${result.snapshot.sparkCount} 条",
                                lastUpdatedAtEpochMs = finishedAt,
                            )
                        }
                    }

                    is ScanExecutionResult.AuthOrGateFailure -> {
                        database.scanRunDao().update(
                            scanEntity.copy(
                                status = ScanRunStatus.FAILED,
                                finishedAt = finishedAt,
                            ),
                        )
                        database.accountDao().getAccount(accountId)?.let {
                            val transition = applyAuthProbeTransition(accountId = accountId, result.outcome, finishedAt)
                            if (transition.shouldNotifyUrgent) {
                                val cat = if (result.outcome == AuthProbeOutcome.VERIFICATION_REQUIRED) {
                                    UrgentCategory.VERIFICATION_REQUIRED
                                } else {
                                    UrgentCategory.AUTH_EXPIRED
                                }
                                sendUrgentBoth(
                                    accountId = accountId,
                                    category = cat,
                                    title = "扫描前登录校验未通过",
                                    body = result.detail,
                                    knownAccount = transition.account,
                                )
                            }
                        }
                        ExecutionRuntimeBus.update {
                            it.copy(
                                running = false,
                                activeAccountId = null,
                                currentTask = null,
                                lastMessage = result.detail,
                                lastUpdatedAtEpochMs = finishedAt,
                            )
                        }
                    }

                    is ScanExecutionResult.Error -> {
                        database.scanRunDao().update(
                            scanEntity.copy(
                                status = ScanRunStatus.FAILED,
                                finishedAt = finishedAt,
                            ),
                        )
                        ExecutionRuntimeBus.update {
                            it.copy(
                                running = false,
                                activeAccountId = null,
                                currentTask = null,
                                lastMessage = result.detail,
                                lastUpdatedAtEpochMs = finishedAt,
                            )
                        }
                    }
                }
            }
        }
        if (acquired == null) {
            ExecutionRuntimeBus.update {
                it.copy(
                    running = false,
                    activeAccountId = null,
                    currentTask = null,
                    lastMessage = "当前有其他 WebView 任务正在运行，请稍后再试",
                    lastUpdatedAtEpochMs = System.currentTimeMillis(),
                )
            }
        }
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

    private suspend fun runAutoScanCommand(accountId: String) {
        val scopeKey = ExecutionMutex.scopeKeyForAccount(accountId)
        val acquired = ExecutionMutex.tryWithLock(
            owner = "auto_scan",
            timeoutMs = SCHEDULED_LOCK_WAIT_MS,
            scopeKey = scopeKey,
        ) {
            val account = database.accountDao().getAccount(accountId) ?: return@tryWithLock
            if (!account.enabled ||
                !account.autoScanEnabled ||
                account.status != AccountStatus.HEALTHY ||
                account.authFailCount != 0
            ) {
                return@tryWithLock
            }
            val activeTargets = database.targetDao().listActiveTargets(accountId)
            if (activeTargets.none { it.enabled }) {
                return@tryWithLock
            }

            val startedAt = System.currentTimeMillis()
            database.accountDao().updateLastAutoScanAttemptAt(
                accountId = accountId,
                attemptAt = startedAt,
                updatedAt = startedAt,
            )

            val scanId = UUID.randomUUID().toString()
            val scanEntity = ScanRunEntity(
                id = scanId,
                accountId = accountId,
                source = "automatic",
                status = ScanRunStatus.RUNNING,
                startedAt = startedAt,
            )
            database.scanRunDao().insert(scanEntity)
            ExecutionServiceStoreOps.runWithScanRecovery(scanEntity, database.scanRunDao()) {
                updateForegroundProgress("正在自动同步抖音会话与官方火花…")
                ExecutionRuntimeBus.update {
                    it.copy(
                        running = true,
                        activeAccountId = accountId,
                        currentTask = "正在自动同步抖音会话…",
                        scanDiscoveredCount = 0,
                        lastUpdatedAtEpochMs = startedAt,
                    )
                }

                val result = executor.scanAllChats(
                    existingTargets = activeTargets,
                    scanRunId = scanId,
                    onProgress = { count ->
                        updateForegroundProgress("自动同步已发现 $count 条会话…")
                        ExecutionRuntimeBus.update {
                            it.copy(
                                activeAccountId = accountId,
                                scanDiscoveredCount = count,
                                lastUpdatedAtEpochMs = System.currentTimeMillis(),
                            )
                        }
                    },
                    accountId = accountId,
                )

                val finishedAt = System.currentTimeMillis()
                when (result) {
                    is ScanExecutionResult.Success -> {
                        val sparkEvaluation = SparkDeteriorationDetector.evaluate(
                            existingTargets = activeTargets,
                            candidates = result.snapshot.candidates,
                            scannedAtEpochMs = finishedAt,
                        )
                        for (update in sparkEvaluation.updates) {
                            database.targetDao().updateOfficialSparkSnapshot(
                                id = update.targetId,
                                sparkDays = update.sparkDays,
                                sparkKind = update.sparkKind,
                                sparkLabel = update.sparkLabel,
                                scannedAt = update.scannedAtEpochMs,
                            )
                        }

                        syncOfficialSparkLitFromScan(
                            accountId = accountId,
                            accountTimezone = account.timezone,
                            existingTargets = activeTargets,
                            candidates = result.snapshot.candidates,
                            scannedAtEpochMs = finishedAt,
                        )

                        val alertSummary = ExecutionServiceStoreOps.formatSparkDeteriorationAlertSummary(
                            sparkEvaluation.alerts,
                        )
                        val encoded = ScanReconciliationCodec.encode(result.snapshot)
                        database.scanRunDao().update(
                            scanEntity.copy(
                                status = ScanRunStatus.COMPLETED,
                                discoveredCount = result.snapshot.discoveredCount,
                                sparkCount = result.snapshot.sparkCount,
                                reconciliationJson = encoded,
                                finishedAt = finishedAt,
                                alertSummary = alertSummary,
                            ),
                        )

                        database.accountDao().getAccount(accountId)?.let {
                            applyAuthProbeTransition(accountId = accountId,
                                AuthProbeOutcome.AUTHENTICATED,
                                finishedAt)
                            if (result.selfUid != null || result.douyinNickname != null) {
                                syncProbeIdentity(
                                    accountId = accountId,
                                    selfUid = result.selfUid,
                                    douyinNickname = result.douyinNickname,
                                    verifiedAt = finishedAt,
                                )
                            }
                        }

                        ExecutionRuntimeBus.update {
                            it.copy(
                                running = false,
                                activeAccountId = null,
                                currentTask = null,
                                scanDiscoveredCount = result.snapshot.discoveredCount,
                                latestScanSnapshotAccountId = accountId,
                                latestScanSnapshot = result.snapshot,
                                lastMessage = if (sparkEvaluation.alerts.isNotEmpty()) {
                                    "自动同步完成：发现 ${sparkEvaluation.alerts.size} 位好友火花告急"
                                } else {
                                    "自动同步完成：共 ${result.snapshot.discoveredCount} 条会话，含官方火花 ${result.snapshot.sparkCount} 条"
                                },
                                lastUpdatedAtEpochMs = finishedAt,
                            )
                        }

                        if (sparkEvaluation.alerts.isNotEmpty()) {
                            val body = ExecutionServiceStoreOps.formatSparkDeteriorationAlertBody(
                                sparkEvaluation.alerts,
                            )
                            sendUrgentBoth(
                                accountId = accountId,
                                category = UrgentCategory.SPARK_DETERIORATING,
                                title = "好友火花告急",
                                body = body,
                                knownAccount = account,
                            )
                        }
                    }

                    is ScanExecutionResult.AuthOrGateFailure -> {
                        database.scanRunDao().update(
                            scanEntity.copy(
                                status = ScanRunStatus.FAILED,
                                finishedAt = finishedAt,
                            ),
                        )
                        database.accountDao().getAccount(accountId)?.let {
                            val transition = applyAuthProbeTransition(accountId = accountId,
                                result.outcome,
                                finishedAt)
                            if (transition.shouldNotifyUrgent) {
                                val cat = if (result.outcome == AuthProbeOutcome.VERIFICATION_REQUIRED) {
                                    UrgentCategory.VERIFICATION_REQUIRED
                                } else {
                                    UrgentCategory.AUTH_EXPIRED
                                }
                                val title = if (cat == UrgentCategory.VERIFICATION_REQUIRED) {
                                    "抖音触发身份验证"
                                } else {
                                    "抖音登录态已失效"
                                }
                                sendUrgentBoth(
                                    accountId = accountId,
                                    category = cat,
                                    title = title,
                                    body = result.detail,
                                    knownAccount = transition.account,
                                )
                            }
                        }
                        ExecutionRuntimeBus.update {
                            it.copy(
                                running = false,
                                activeAccountId = null,
                                currentTask = null,
                                lastMessage = result.detail,
                                lastUpdatedAtEpochMs = finishedAt,
                            )
                        }
                    }

                    is ScanExecutionResult.Error -> {
                        database.scanRunDao().update(
                            scanEntity.copy(
                                status = ScanRunStatus.FAILED,
                                finishedAt = finishedAt,
                            ),
                        )
                        ExecutionRuntimeBus.update {
                            it.copy(
                                running = false,
                                activeAccountId = null,
                                currentTask = null,
                                lastMessage = result.detail,
                                lastUpdatedAtEpochMs = finishedAt,
                            )
                        }
                    }
                }
            }
        }
        if (acquired == null) {
            Log.i(TAG, "Auto scan skipped due to ExecutionMutex busy")
            val nowMs = System.currentTimeMillis()
            if (database.accountDao().getAccount(accountId) != null) {
                database.accountDao().updateLastAutoScanAttemptAt(
                    accountId = accountId,
                    attemptAt = nowMs,
                    updatedAt = nowMs,
                )
            }
        }
    }

    private suspend fun runSingleIdentityRepairCommand(
        accountId: String,
        targetId: String,
    ) {
        val scopeKey = ExecutionMutex.scopeKeyForAccount(accountId)
        val acquired = ExecutionMutex.tryWithLock(
            owner = "identity_repair",
            timeoutMs = MANUAL_LOCK_WAIT_MS,
            scopeKey = scopeKey,
        ) {
            val target = database.targetDao().getById(targetId)
            if (target == null || target.deletedAt != null || target.accountId != accountId) {
                ExecutionRuntimeBus.update {
                    it.copy(
                        running = false,
                        activeAccountId = null,
                        currentTask = null,
                        lastMessage = "目标不存在或已删除",
                    )
                }
                return@tryWithLock
            }

            updateForegroundProgress("正在补采目标唯一身份…")
            updateProgressState("正在补采目标身份…", 0, 1, accountId)

            executor.withOffscreenSession(accountId = accountId) { session ->
                val auth = executor.checkAuthAndIdentity(session = session, accountId = accountId)
                if (auth.outcome != AuthProbeOutcome.AUTHENTICATED) {
                    ExecutionRuntimeBus.update {
                        it.copy(
                            running = false,
                            activeAccountId = null,
                            currentTask = null,
                            lastMessage = auth.detail ?: "当前未登录，无法补采身份",
                            lastUpdatedAtEpochMs = System.currentTimeMillis(),
                        )
                    }
                    return@withOffscreenSession
                }

                val repair = executor.repairTargetIdentityInSession(session, target)
                if (repair.repaired) {
                    val nowMs = System.currentTimeMillis()
                    try {
                        database.targetDao().update(
                            target.copy(
                                platformUserId = repair.platformUserId ?: target.platformUserId,
                                platformHandle = repair.platformHandle ?: target.platformHandle,
                                platformConversationId = repair.platformConversationId ?: target.platformConversationId,
                                conversationType = repair.conversationType ?: target.conversationType,
                                updatedAt = nowMs,
                            ),
                        )
                    } catch (_: Throwable) {
                        // 唯一索引冲突时保留原记录，绝不覆写其它目标
                    }
                }

                ExecutionRuntimeBus.update {
                    it.copy(
                        running = false,
                        activeAccountId = null,
                        currentTask = null,
                        progressCurrent = 1,
                        progressTotal = 1,
                        lastMessage = repair.detail,
                        lastUpdatedAtEpochMs = System.currentTimeMillis(),
                    )
                }
            }
        }
        if (acquired == null) {
            ExecutionRuntimeBus.update {
                it.copy(
                    running = false,
                    activeAccountId = null,
                    currentTask = null,
                    lastMessage = "当前有其他 WebView 任务正在运行，请稍后再试",
                    lastUpdatedAtEpochMs = System.currentTimeMillis(),
                )
            }
        }
    }

    private suspend fun runStructureProbeCommand(accountId: String) {
        val scopeKey = ExecutionMutex.scopeKeyForAccount(accountId)
        val acquired = ExecutionMutex.tryWithLock(
            owner = "structure_probe",
            timeoutMs = MANUAL_LOCK_WAIT_MS,
            scopeKey = scopeKey,
        ) {
            updateForegroundProgress("正在执行只读网页结构体检…")
            updateProgressState("正在执行网页结构体检…", 0, 1, accountId)
            val sampleTarget = database.targetDao().listEnabledTargets(accountId).firstOrNull()
            val report = executor.probeStructure(sampleTarget = sampleTarget, accountId = accountId)
            ExecutionRuntimeBus.update {
                it.copy(
                    running = false,
                    activeAccountId = null,
                    currentTask = null,
                    progressCurrent = 1,
                    progressTotal = 1,
                    latestProbeReport = report,
                    lastMessage = report.summary,
                    lastUpdatedAtEpochMs = System.currentTimeMillis(),
                )
            }
        }
        if (acquired == null) {
            ExecutionRuntimeBus.update {
                it.copy(
                    running = false,
                    activeAccountId = null,
                    currentTask = null,
                    lastMessage = "当前有其他 WebView 任务正在运行，请稍后再试",
                    lastUpdatedAtEpochMs = System.currentTimeMillis(),
                )
            }
        }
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
    )

    private suspend fun executeSingleTargetJob(
        session: DouyinWebExecutor.SessionHandle,
        account: AccountEntity,
        target: ContractTargetEntity,
        businessDate: String,
        slotId: String,
        zoneId: ZoneId,
        overrideText: String?,
        isVisibleActivity: Boolean,
        skipIfOfficiallyLitToday: Boolean = false,
    ): TargetRunOutcome {
        val sendJobDao = database.sendJobDao()
        val freshTarget = database.targetDao().getById(target.id)
        val isBatchSlot = slotId == SendGuard.DAILY_SLOT_ID ||
            slotId.startsWith(SendGuard.MANUAL_BATCH_SLOT_PREFIX)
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
                    skipCode = "already_done_today",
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

        val nowMs = System.currentTimeMillis()
        val allocated = ExecutionServiceStoreOps.allocateJobAndAttemptForSend(
            accountId = account.id,
            target = freshTarget,
            templateId = resolved.templateId,
            businessDate = businessDate,
            slotId = slotId,
            sendJobDao = sendJobDao,
            nowMs = nowMs,
        ) ?: return TargetRunOutcome(
            outcomeType = TargetRunKind.SKIPPED,
            message = ExecutionServiceStoreOps.SKIP_REASON_ALREADY_DONE_TODAY,
            skipCode = "slot_not_dispatchable",
        )

        if (resolved.poolItemId != null) {
            // 仅在真正准备触发发送前更新文案池 LRU，列表预览绝不消耗
            database.templateDao().markPoolItemUsed(resolved.poolItemId, nowMs)
        }

        var currentAttempt = allocated.attempt
        var currentJob = allocated.job
        val attemptRowNo = allocated.nextAttemptRowNo

        val markStageSending: suspend () -> Unit = {
            val ts = System.currentTimeMillis()
            activeConfirmingJobId = currentJob.id
            activeConfirmingAttemptNo = attemptRowNo
            currentJob = currentJob.copy(status = JobStatus.SENDING, updatedAt = ts)
            currentAttempt = currentAttempt.copy(stage = "sending")
            sendJobDao.updateJob(currentJob)
            sendJobDao.updateAttempt(currentAttempt)
        }
        val markStageConfirming: suspend (String) -> Unit = { method ->
            val ts = System.currentTimeMillis()
            activeConfirmingJobId = currentJob.id
            activeConfirmingAttemptNo = attemptRowNo
            currentJob = currentJob.copy(status = JobStatus.CONFIRMING, updatedAt = ts)
            currentAttempt = currentAttempt.copy(stage = "confirming", inputMethodUsed = method)
            sendJobDao.updateJob(currentJob)
            sendJobDao.updateAttempt(currentAttempt)
        }

        val execResult = try {
            when {
                resolved.image != null -> {
                    val imageFile = resolved.image.imageFile
                    val imageContentUri = resolved.image.imageContentUri
                    if (imageFile == null || !imageFile.isFile || imageFile.length() <= 0L) {
                        ExecutionServiceStoreOps.missingTemplateImageResult()
                    } else {
                        executor.sendImage(
                            session = session,
                            target = freshTarget,
                            imageFile = imageFile,
                            imageContentUri = imageContentUri,
                            onStageSending = markStageSending,
                            onStageConfirming = { markStageConfirming("image_upload") },
                            accountId = account.id,
                        )
                    }
                }
                resolved.sticker != null -> {
                    executor.sendSticker(
                        target = freshTarget,
                        stickerName = resolved.sticker.stickerName,
                        stickerLabel = resolved.sticker.stickerLabel,
                        stickerCategory = resolved.sticker.stickerCategory,
                        fallbackIndex = resolved.sticker.fallbackIndex,
                        session = session,
                        onStageSending = markStageSending,
                        onStageConfirming = { markStageConfirming("sticker_click") },
                    )
                }
                else -> {
                    executor.sendText(
                        target = freshTarget,
                        text = resolved.text.orEmpty(),
                        isVisibleActivity = isVisibleActivity,
                        session = session,
                        onStageSending = markStageSending,
                        onStageConfirming = { markStageConfirming("js_execCommand") },
                    )
                }
            }
        } catch (ce: CancellationException) {
            if (currentJob.status == JobStatus.CONFIRMING || currentJob.status == JobStatus.SENDING) {
                withContext(NonCancellable) {
                    val cancelMs = System.currentTimeMillis()
                    sendJobDao.updateJobOutcome(
                        id = currentJob.id,
                        status = JobStatus.UNKNOWN_REQUIRES_REVIEW,
                        failureClass = FailureClass.UNKNOWN_OUTCOME,
                        summaryDetail = "执行协程被取消时任务已进入发送确认期，请人工核对结果",
                        confirmedAt = null,
                        updatedAt = cancelMs,
                    )
                    sendJobDao.updateAttempt(
                        currentAttempt.copy(
                            status = AttemptStatus.FAILED,
                            failureClass = FailureClass.UNKNOWN_OUTCOME,
                            finishedAt = cancelMs,
                        ),
                    )
                    runCatching {
                        diagnosticScreenshotStore.captureFromWebView(
                            webView = session.webView,
                            jobId = currentJob.id,
                            attemptId = currentAttempt.id,
                        )
                    }
                }
            }
            throw ce
        } finally {
            activeConfirmingJobId = null
            activeConfirmingAttemptNo = null
        }

        val doneMs = System.currentTimeMillis()
        backfillObservedIdentityIfNeeded(freshTarget, execResult, doneMs)

        val finalStatus = when (execResult.jobStatus) {
            JobStatus.FAILED_RETRYABLE -> SendGuard.classifyRetryableFailure(allocated.nextRetryAttemptCount)
            else -> execResult.jobStatus
        }
        val confirmedAt = if (finalStatus == JobStatus.SUCCEEDED) doneMs else null

        sendJobDao.updateJob(
            currentJob.copy(
                status = finalStatus,
                failureClass = execResult.failureClass,
                summaryDetail = execResult.summaryDetail,
                confirmedAt = confirmedAt,
                updatedAt = doneMs,
            ),
        )
        sendJobDao.updateAttempt(
            currentAttempt.copy(
                status = if (finalStatus == JobStatus.SUCCEEDED) AttemptStatus.SUCCEEDED else AttemptStatus.FAILED,
                failureClass = execResult.failureClass,
                inputMethodUsed = execResult.inputMethodUsed ?: currentAttempt.inputMethodUsed,
                errorCode = execResult.failureClass?.wireValue,
                finishedAt = doneMs,
            ),
        )

        if (finalStatus != JobStatus.SUCCEEDED) {
            runCatching {
                diagnosticScreenshotStore.captureFromWebView(
                    webView = session.webView,
                    jobId = currentJob.id,
                    attemptId = currentAttempt.id,
                )
            }
        }

        return when (finalStatus) {
            JobStatus.SUCCEEDED -> {
                val accountZone = DailySchedulePlanner.resolveZoneId(account.timezone)
                database.targetDao().recordSendConfirmedOncePerDay(
                    id = freshTarget.id,
                    confirmedAt = doneMs,
                    zoneId = accountZone,
                )
                database.accountDao().updateLastSuccessAt(account.id, doneMs)
                TargetRunOutcome(
                    outcomeType = TargetRunKind.SUCCEEDED,
                    finalJobStatus = JobStatus.SUCCEEDED,
                    message = execResult.summaryDetail ?: "发送已确认成功",
                )
            }
            JobStatus.UNKNOWN_REQUIRES_REVIEW -> {
                sendUrgentBoth(
                    accountId = account.id,
                    category = UrgentCategory.UNKNOWN_REQUIRES_REVIEW,
                    title = "发送结果未明，待人工核对",
                    body = "已触发发送动作但页面确认超时，系统已硬禁止自动重发，请打开 App 核对。",
                    knownAccount = account,
                )
                TargetRunOutcome(
                    outcomeType = TargetRunKind.UNKNOWN,
                    finalJobStatus = JobStatus.UNKNOWN_REQUIRES_REVIEW,
                    failureClass = FailureClass.UNKNOWN_OUTCOME,
                    message = execResult.summaryDetail ?: "发送结果未确认，已阻止重发",
                )
            }
            else -> TargetRunOutcome(
                outcomeType = TargetRunKind.FAILED,
                finalJobStatus = finalStatus,
                failureClass = execResult.failureClass,
                coreSkeletonBroken = execResult.coreSkeletonBroken,
                message = execResult.summaryDetail ?: "发送失败",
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
            database.targetDao().update(
                target.copy(
                    platformUserId = newUid ?: target.platformUserId,
                    platformHandle = newHandle ?: target.platformHandle,
                    platformConversationId = newCid ?: target.platformConversationId,
                    conversationType = newType ?: target.conversationType,
                    updatedAt = nowMs,
                ),
            )
        } catch (_: Throwable) {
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
        } catch (_: Throwable) {
            emptyList()
        }
        val account = knownAccount
            ?: allAccounts.firstOrNull { it.id == accountId }
            ?: try {
                database.accountDao().getAccount(accountId)
            } catch (_: Throwable) {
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
        task: String,
        current: Int,
        total: Int,
        accountId: String,
    ) {
        ExecutionRuntimeBus.update {
            it.copy(
                running = true,
                activeAccountId = accountId,
                currentTask = task,
                progressCurrent = current,
                progressTotal = total,
                lastUpdatedAtEpochMs = System.currentTimeMillis(),
            )
        }
    }

    private fun convergeInterruptState(includeRunningAccount: Boolean) {
        val jobId = activeConfirmingJobId
        val attemptNo = activeConfirmingAttemptNo
        val runningAccId = if (includeRunningAccount) activeRunningAccountId else null
        val outcomesSnapshot = if (includeRunningAccount) activeBatchOutcomes else emptyList()
        if (jobId == null && runningAccId == null) return

        activeConfirmingJobId = null
        activeConfirmingAttemptNo = null
        if (includeRunningAccount) {
            activeRunningAccountId = null
            activeBatchOutcomes = emptyList()
        }

        try {
            runBlocking(Dispatchers.IO) {
                withTimeoutOrNull(2_000L) {
                    val nowMs = System.currentTimeMillis()
                    if (jobId != null) {
                        val dao = database.sendJobDao()
                        val job = dao.getJobById(jobId)
                        if (job != null && (job.status == JobStatus.CONFIRMING || job.status == JobStatus.SENDING)) {
                            dao.updateJobOutcome(
                                id = job.id,
                                status = JobStatus.UNKNOWN_REQUIRES_REVIEW,
                                failureClass = FailureClass.UNKNOWN_OUTCOME,
                                summaryDetail = "服务中断时任务已进入发送确认期，请人工核对结果",
                                confirmedAt = null,
                                updatedAt = nowMs,
                            )
                            if (attemptNo != null) {
                                dao.listAttemptsForJob(job.id)
                                    .firstOrNull { it.attemptNo == attemptNo && it.status == AttemptStatus.RUNNING }
                                    ?.let { att ->
                                        dao.updateAttempt(
                                            att.copy(
                                                status = AttemptStatus.FAILED,
                                                failureClass = FailureClass.UNKNOWN_OUTCOME,
                                                finishedAt = nowMs,
                                            ),
                                        )
                                    }
                            }
                            val (displayName, isMulti) = resolveNotificationPrefixArgs(
                                accountId = job.accountId,
                                knownAccount = null,
                            )
                            val formattedTitle = LocalNotifier.formatWithAccountPrefix(
                                text = "任务被中断，待核对发送结果",
                                accountDisplayName = displayName,
                                isMultiAccount = isMulti,
                            )
                            val formattedBody = LocalNotifier.formatWithAccountPrefix(
                                text = "执行服务被中止时已有消息进入确认期，已转待复核状态并禁止自动重发。",
                                accountDisplayName = displayName,
                                isMultiAccount = isMulti,
                            )
                            localNotifier.notifyUrgentAlert(
                                category = UrgentCategory.UNKNOWN_REQUIRES_REVIEW,
                                title = formattedTitle,
                                body = formattedBody,
                                accountId = job.accountId,
                            )
                        }
                    }
                    if (runningAccId != null) {
                        database.withTransaction {
                            ExecutionServiceStoreOps.finalizeBatchAccountIfRunning(
                                accountId = runningAccId,
                                accountDao = database.accountDao(),
                                outcomes = outcomesSnapshot,
                                nowMs = nowMs,
                            )
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun armHardTimeout() {
        hardTimeoutJob?.cancel()
        hardTimeoutJob = serviceScope.launch {
            delay(HARD_TIMEOUT_MS)
            Log.w(TAG, "ExecutionForegroundService hit 10m hard timeout")
            convergeInterruptState(includeRunningAccount = true)
            workerJob?.cancel()
            releaseWakeLock()
            withContext(Dispatchers.Main) {
                stopForegroundSafely()
                stopSelf()
            }
        }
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

    private fun acquireWakeLock(): Boolean = acquireManagedWakeLock(
        currentLock = wakeLock,
        isHeld = { it.isHeld },
        createAndAcquire = {
            val pm = getSystemService(PowerManager::class.java) ?: return@acquireManagedWakeLock null
            val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
            lock.setReferenceCounted(false)
            lock.acquire(HARD_TIMEOUT_MS)
            lock
        },
        onLockUpdated = { wakeLock = it },
    )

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
        private const val SCHEDULED_LOCK_WAIT_MS = 30_000L
        private const val MANUAL_LOCK_WAIT_MS = 10_000L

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
        ): Boolean {
            val intent = ExecutionDispatchContract.createExecutionServiceIntent(
                context = context,
                action = ExecutionDispatchContract.ACTION_RUN_SCHEDULED,
                accountId = accountId,
                triggerReason = reason,
            )
            return startServiceSafe(context, intent)
        }

        fun enqueueManualBatch(
            context: Context,
            accountId: String = DEFAULT_ACCOUNT_ID,
        ): Boolean = startAction(
            context = context,
            action = ACTION_RUN_MANUAL_BATCH,
            accountId = accountId,
            reason = "ui_manual_batch",
        )

        fun enqueueManualBatchForceAll(
            context: Context,
            accountId: String = DEFAULT_ACCOUNT_ID,
        ): Boolean = startAction(
            context = context,
            action = ACTION_MANUAL_BATCH_FORCE_ALL,
            accountId = accountId,
            reason = "ui_manual_batch_force_all",
        )

        fun enqueueSingleSend(
            context: Context,
            targetId: String,
            overrideText: String? = null,
            accountId: String = DEFAULT_ACCOUNT_ID,
        ): Boolean = startAction(
            context = context,
            action = ACTION_RUN_SINGLE_SEND,
            accountId = accountId,
            reason = "ui_single_send",
        ) {
            putExtra(EXTRA_TARGET_ID, targetId)
            if (overrideText != null) {
                putExtra(EXTRA_OVERRIDE_TEXT, overrideText)
            }
        }

        fun enqueueManualScan(
            context: Context,
            accountId: String = DEFAULT_ACCOUNT_ID,
        ): Boolean = startAction(
            context = context,
            action = ACTION_RUN_MANUAL_SCAN,
            accountId = accountId,
            reason = "ui_manual_scan",
        )

        fun enqueueSingleIdentityRepair(
            context: Context,
            targetId: String,
            accountId: String = DEFAULT_ACCOUNT_ID,
        ): Boolean = startAction(
            context = context,
            action = ACTION_REPAIR_IDENTITY,
            accountId = accountId,
            reason = "ui_repair_identity",
        ) {
            putExtra(EXTRA_TARGET_ID, targetId)
        }

        fun enqueueStructureProbe(
            context: Context,
            accountId: String = DEFAULT_ACCOUNT_ID,
        ): Boolean = startAction(
            context = context,
            action = ACTION_PROBE_STRUCTURE,
            accountId = accountId,
            reason = "ui_structure_probe",
        )

        private fun startAction(
            context: Context,
            action: String,
            accountId: String,
            reason: String,
            extras: Intent.() -> Unit = {},
        ): Boolean {
            val appContext = context.applicationContext ?: context
            val intent = Intent(appContext, ExecutionForegroundService::class.java).apply {
                this.action = action
                putExtra(ExecutionDispatchContract.EXTRA_ACCOUNT_ID, accountId)
                putExtra(ExecutionDispatchContract.EXTRA_TRIGGER_REASON, reason)
                extras()
            }
            return startServiceSafe(appContext, intent)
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
)

/**
 * 与服务持久化相关的纯接口逻辑抽离，便于在纯 JVM 单元测试下用内存 DAO 验证唯一约束与状态收敛。
 */
internal object ExecutionServiceStoreOps {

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
        val job = if (slotId == SendGuard.DAILY_SLOT_ID) {
            val existing = sendJobDao.getJobBySlot(accountId, target.id, businessDate, slotId)
            if (existing != null) {
                if (!SendGuard.canDispatchDaily(listOf(existing))) {
                    return null
                }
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
