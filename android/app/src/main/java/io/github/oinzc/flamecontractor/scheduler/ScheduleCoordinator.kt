package io.github.oinzc.flamecontractor.scheduler

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import io.github.oinzc.flamecontractor.core.diagnostics.DiagnosticLogStore
import io.github.oinzc.flamecontractor.core.storage.OfficialSparkLitStore
import io.github.oinzc.flamecontractor.core.storage.SchedulePreferencesStore
import io.github.oinzc.flamecontractor.data.db.AccountDao
import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.data.db.DEFAULT_ACCOUNT_ID
import io.github.oinzc.flamecontractor.data.db.FlameDatabase
import io.github.oinzc.flamecontractor.data.db.JobStatus
import io.github.oinzc.flamecontractor.data.db.ScanRunDao
import io.github.oinzc.flamecontractor.data.db.SendJobDao
import io.github.oinzc.flamecontractor.data.db.SendJobEntity
import io.github.oinzc.flamecontractor.data.db.TargetDao
import io.github.oinzc.flamecontractor.data.db.TemplateDao
import io.github.oinzc.flamecontractor.domain.SendGuard
import io.github.oinzc.flamecontractor.widget.FlameStatusWidgetUpdater
import io.github.oinzc.flamecontractor.execution.ExecutionMutex
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object SchedulerDatabaseHolder {

    @Volatile
    private var instance: FlameDatabase? = null

    fun attach(database: FlameDatabase) = synchronized(this) {
        if (instance == null) instance = database
        // The first live instance owns Room resources. Never replace or close it here.
    }

    fun getInstance(context: Context): FlameDatabase {
        val existing = instance
        if (existing != null) return existing
        return synchronized(this) {
            instance ?: FlameDatabase.create(context.applicationContext ?: context).also {
                instance = it
            }
        }
    }
}

internal data class ScheduleReadSnapshot(
    val accountId: String,
    val accountEnabled: Boolean,
    val accountStatus: AccountStatus,
    val crashInProgressCount: Int,
    val evaluation: ScheduleEvaluation,
    val autoScanEvaluation: AutoScanEvaluation? = null,
    val timezone: String? = null,
    val alarmEvaluation: ScheduleEvaluation = evaluation,
)

internal data class AccountDispatchPlan(
    val snapshot: ScheduleReadSnapshot,
    val action: String,
)

internal data class MultiAccountScheduleAggregation(
    val snapshots: List<ScheduleReadSnapshot>,
    val schedulableSnapshots: List<ScheduleReadSnapshot>,
    val hasAnySchedulableAccount: Boolean,
    val earliestNextWakeAt: Instant?,
    val earliestNextAutoScanAt: Instant?,
    val dispatchPlans: List<AccountDispatchPlan>,
    val primarySnapshot: ScheduleReadSnapshot?,
    val earliestWindowRecoveryAt: Instant? = null,
    val hasRunningAccount: Boolean = false,
)

/**
 * 纯 JVM 多账号调度评估与聚合器（零 android.* 依赖），供 [ScheduleCoordinator] 与 JVM 单元测试共享。
 */
internal object MultiAccountSchedulePlanner {
    private val autoScanClaimMutex = Mutex()

    suspend fun dispatchWithAutoScanCooldown(
        plan: AccountDispatchPlan,
        accountDao: AccountDao,
        now: Instant,
        dispatch: suspend () -> Unit,
    ) {
        if (plan.action == ExecutionDispatchContract.ACTION_RUN_AUTO_SCAN) {
            claimAndDispatchAutoScan(plan, accountDao, now, dispatch)
        } else dispatch()
    }

    suspend fun claimAndDispatchAutoScan(
        plan: AccountDispatchPlan, accountDao: AccountDao, now: Instant, dispatch: suspend () -> Unit,
    ): Boolean {
        val claimed = autoScanClaimMutex.withLock {
            val account = accountDao.getAccount(plan.snapshot.accountId) ?: return@withLock false
            if (!account.enabled || !account.autoScanEnabled || account.status != AccountStatus.HEALTHY || account.authFailCount != 0 || account.pageRecheckAt != null) return@withLock false
            val last = account.lastAutoScanAttemptAt
            if (last != null && now.toEpochMilli() - last < AutoScanPlanner.AUTO_SCAN_COOLDOWN_MINUTES * 60_000L) return@withLock false
            // Complete the durable claim before any cancellable dispatch, denial or exception.
            withContext(NonCancellable) {
                accountDao.updateLastAutoScanAttemptAt(account.id, now.toEpochMilli(), now.toEpochMilli())
            }
            true
        }
        if (claimed) dispatch()
        return claimed
    }

    /**
     * When an alarm/FGS handoff fails before reaching [ExecutionForegroundService], record per-account
     * auto-scan cooldown for any account whose auto-scan is currently due so rescheduling backs off
     * by [AutoScanPlanner.AUTO_SCAN_COOLDOWN_MINUTES] instead of looping every 60 seconds.
     * Send-window recovery budgets are intentionally untouched.
     */
    suspend fun recordAutoScanHandoffFailureCooldown(
        accountDao: AccountDao,
        targetDao: TargetDao,
        sendJobDao: SendJobDao,
        scanRunDao: ScanRunDao,
        now: Instant = Instant.now(),
        officialSparkLitStore: OfficialSparkLitStore? = null,
        schedulePreferencesStore: SchedulePreferencesStore? = null,
        templateDao: TemplateDao? = null,
    ): List<String> {
        val aggregation = evaluateAllAccounts(
            accountDao = accountDao,
            targetDao = targetDao,
            sendJobDao = sendJobDao,
            scanRunDao = scanRunDao,
            now = now,
            staleCrashRecoveryMillis = null,
            officialSparkLitStore = officialSparkLitStore,
            schedulePreferencesStore = schedulePreferencesStore,
            templateDao = templateDao,
        )
        val cooledAccountIds = mutableListOf<String>()
        for (snapshot in aggregation.schedulableSnapshots) {
            if (snapshot.autoScanEvaluation?.shouldTriggerNow == true) {
                val claimed = claimAndDispatchAutoScan(
                    plan = AccountDispatchPlan(snapshot, ExecutionDispatchContract.ACTION_RUN_AUTO_SCAN),
                    accountDao = accountDao,
                    now = now,
                ) {}
                if (claimed) cooledAccountIds += snapshot.accountId
            }
        }
        return cooledAccountIds
    }

    suspend fun evaluateAccount(
        account: AccountEntity,
        targetDao: TargetDao,
        sendJobDao: SendJobDao,
        scanRunDao: ScanRunDao,
        now: Instant = Instant.now(),
        staleCrashRecoveryMillis: Long? = null,
        officialSparkLitStore: OfficialSparkLitStore? = null,
        schedulePreferencesStore: SchedulePreferencesStore? = null,
        templateDao: TemplateDao? = null,
        accountNetworkDeferStore: AccountNetworkDeferStore? = null,
        networkRestored: Boolean = false,
    ): ScheduleReadSnapshot {
        val zoneId = DailySchedulePlanner.resolveZoneId(account.timezone)
        val todayStr = ZonedDateTime.ofInstant(now, zoneId).toLocalDate().toString()
        val targets = targetDao.listEnabledTargets(account.id)
        val todayJobs = sendJobDao.listJobsForDate(account.id, todayStr)

        val networkDeferCountToday = sendJobDao.countNetworkDefersForDate(account.id, todayStr)

        val crashInProgressCount = todayJobs.count { it.status in SendGuard.CRASH_IN_PROGRESS_STATUSES }
        val effectiveJobs = if (staleCrashRecoveryMillis != null) {
            projectStaleInProgressJobs(
                jobs = todayJobs,
                nowEpochMs = now.toEpochMilli(),
                staleThresholdMillis = staleCrashRecoveryMillis,
            )
        } else {
            todayJobs
        }

        val skipOfficialLitIds = if (schedulePreferencesStore?.isSkipOfficialLitToday(account.id) == true) {
            officialSparkLitStore?.todayLitTargetIds(account.id, todayStr).orEmpty()
        } else {
            emptySet()
        }

        val validTemplateIds = templateDao?.listTemplates(account.id)
            ?.asSequence()
            ?.filter { it.enabled }
            ?.map { it.id }
            ?.toHashSet()
        val accountNetworkDefer = accountNetworkDeferStore?.stateForScheduling(todayStr, account.id, networkRestored)

        fun evaluate(jobs: List<SendJobEntity>) = DailySchedulePlanner.evaluateNow(
            now = now,
            account = account,
            targets = targets,
            todayJobs = jobs,
            zoneId = zoneId,
            networkDeferCountToday = networkDeferCountToday,
            skipOfficialLitTargetIds = skipOfficialLitIds,
            validTemplateIds = validTemplateIds,
            accountNetworkDefer = accountNetworkDefer,
        )
        val evaluation = evaluate(effectiveJobs)
        val alarmEvaluation = if (todayJobs == effectiveJobs) evaluation else evaluate(todayJobs)

        val latestCompletedScan = scanRunDao.getLatestCompletedScanRun(account.id)
        val latestAnyScan = scanRunDao.getLatestScanRun(account.id)
        val autoScanEvaluation = AutoScanPlanner.evaluate(
            now = now,
            account = account,
            enabledTargets = targets,
            latestCompletedScan = latestCompletedScan,
            latestAnyScan = latestAnyScan,
            zoneId = zoneId,
        )

        return ScheduleReadSnapshot(
            accountId = account.id,
            accountEnabled = account.enabled,
            accountStatus = account.status,
            crashInProgressCount = crashInProgressCount,
            evaluation = evaluation,
            autoScanEvaluation = autoScanEvaluation,
            timezone = account.timezone,
            alarmEvaluation = alarmEvaluation,
        )
    }

    suspend fun evaluateAllAccounts(
        accountDao: AccountDao,
        targetDao: TargetDao,
        sendJobDao: SendJobDao,
        scanRunDao: ScanRunDao,
        now: Instant = Instant.now(),
        staleCrashRecoveryMillis: Long? = null,
        officialSparkLitStore: OfficialSparkLitStore? = null,
        schedulePreferencesStore: SchedulePreferencesStore? = null,
        templateDao: TemplateDao? = null,
        accountNetworkDeferStore: AccountNetworkDeferStore? = null,
        networkRestored: Boolean = false,
    ): MultiAccountScheduleAggregation {
        val accounts = accountDao.listAll()
        if (accounts.isEmpty()) {
            return aggregate(emptyList())
        }
        val snapshots = accounts.map { account ->
            evaluateAccount(
                account = account,
                targetDao = targetDao,
                sendJobDao = sendJobDao,
                scanRunDao = scanRunDao,
                now = now,
                staleCrashRecoveryMillis = staleCrashRecoveryMillis,
                officialSparkLitStore = officialSparkLitStore,
                schedulePreferencesStore = schedulePreferencesStore,
                templateDao = templateDao,
                accountNetworkDeferStore = accountNetworkDeferStore,
                networkRestored = networkRestored,
            )
        }
        return aggregate(snapshots)
    }

    suspend fun inspectNextScheduledWakeAt(
        accountDao: AccountDao,
        targetDao: TargetDao,
        sendJobDao: SendJobDao,
        scanRunDao: ScanRunDao,
        accountId: String = DEFAULT_ACCOUNT_ID,
        now: Instant = Instant.now(),
        officialSparkLitStore: OfficialSparkLitStore? = null,
        schedulePreferencesStore: SchedulePreferencesStore? = null,
        templateDao: TemplateDao? = null,
        accountNetworkDeferStore: AccountNetworkDeferStore? = null,
    ): Instant? {
        val account = accountDao.getAccount(accountId) ?: return null
        if (!account.enabled || account.status != AccountStatus.HEALTHY) return null
        return evaluateAccount(account, targetDao, sendJobDao, scanRunDao, now,
            officialSparkLitStore = officialSparkLitStore,
            schedulePreferencesStore = schedulePreferencesStore, templateDao = templateDao,
            accountNetworkDeferStore = accountNetworkDeferStore).evaluation.nextWakeAt
    }

    suspend fun inspectNextAutoScanAt(
        accountDao: AccountDao,
        targetDao: TargetDao,
        sendJobDao: SendJobDao,
        scanRunDao: ScanRunDao,
        now: Instant = Instant.now(),
        accountId: String = DEFAULT_ACCOUNT_ID,
        templateDao: TemplateDao? = null,
    ): Instant? {
        val account = accountDao.getAccount(accountId) ?: return null
        val snapshot = evaluateAccount(
            account = account,
            targetDao = targetDao,
            sendJobDao = sendJobDao,
            scanRunDao = scanRunDao,
            now = now,
            staleCrashRecoveryMillis = null,
            templateDao = templateDao,
        )
        val autoScanEval = snapshot.autoScanEvaluation ?: return null
        return if (autoScanEval.eligible) autoScanEval.nextAutoScanAt else null
    }

    fun aggregate(snapshots: List<ScheduleReadSnapshot>): MultiAccountScheduleAggregation {
        val schedulableSnapshots = snapshots.filter {
            it.accountEnabled && it.accountStatus == AccountStatus.HEALTHY
        }
        val earliestNextWakeAt = schedulableSnapshots
            .mapNotNull { it.evaluation.nextWakeAt }
            .minOrNull()
        val earliestNextAutoScanAt = schedulableSnapshots
            .mapNotNull { snapshot ->
                snapshot.autoScanEvaluation?.takeIf { it.eligible }?.nextAutoScanAt
            }
            .minOrNull()
        val dispatchPlans = schedulableSnapshots.mapNotNull { snapshot ->
            val action = ExecutionDispatchContract.decideAction(
                evaluation = snapshot.evaluation,
                autoScanEvaluation = snapshot.autoScanEvaluation,
            )
            if (action != null) {
                AccountDispatchPlan(snapshot = snapshot, action = action)
            } else {
                null
            }
        }
        val primarySnapshot = dispatchPlans.firstOrNull()?.snapshot
            ?: schedulableSnapshots.firstOrNull { it.crashInProgressCount > 0 }
            ?: snapshots.firstOrNull { it.accountId == DEFAULT_ACCOUNT_ID }
            ?: snapshots.firstOrNull()

        return MultiAccountScheduleAggregation(
            snapshots = snapshots,
            schedulableSnapshots = schedulableSnapshots,
            hasAnySchedulableAccount = schedulableSnapshots.isNotEmpty(),
            earliestNextWakeAt = earliestNextWakeAt,
            earliestNextAutoScanAt = earliestNextAutoScanAt,
            dispatchPlans = dispatchPlans,
            primarySnapshot = primarySnapshot,
            hasRunningAccount = snapshots.any { it.accountStatus == AccountStatus.RUNNING },
            earliestWindowRecoveryAt = schedulableSnapshots.mapNotNull { snapshot ->
                val e = snapshot.evaluation
                listOfNotNull(
                    if (e.dueTargets.isNotEmpty()) WindowRecoveryPolicy.nextRecoveryAt(e.evaluatedAt, e.earliestDueCutoffAt) else null,
                    WindowRecoveryPolicy.prearmedRecoveryAt(e.nextWakeAt, e.nextWakeCutoffAt),
                ).minOrNull()
            }.minOrNull(),
        )
    }

    fun projectStaleInProgressJobs(
        jobs: List<SendJobEntity>,
        nowEpochMs: Long,
        staleThresholdMillis: Long,
    ): List<SendJobEntity> = jobs.map { job ->
        if (job.status !in SendGuard.CRASH_IN_PROGRESS_STATUSES) {
            job
        } else if (nowEpochMs - job.updatedAt < staleThresholdMillis) {
            job
        } else {
            val recoveredStatus = SendGuard.classifyCrashedJob(job)
            if (recoveredStatus == job.status) {
                job
            } else {
                job.copy(status = recoveredStatus)
            }
        }
    }
}

/**
 * 调度协调器：
 * - 遍历所有账号，基于 DailySchedulePlanner 与 AutoScanPlanner 评估同日防过窗下次唤醒时刻；
 * - 汇总最早 `nextWakeAt`（`4101`）与最早 `nextAutoScanAt`（`4104`）注册 AlarmManager 主闹钟；
 * - 到期触发时逐个为各到期账号分别派发执行或自动扫描指令；
 * - 注册 WorkManager 每 30 分钟纯 SQLite 兜底任务 SafetyNetWorker。
 */
class ScheduleCoordinator private constructor(
    private val appContext: Context,
    private val databaseProvider: () -> FlameDatabase,
) {

    constructor(context: Context) : this(
        appContext = context.applicationContext ?: context,
        databaseProvider = { SchedulerDatabaseHolder.getInstance(context.applicationContext ?: context) },
    )

    constructor(context: Context, database: FlameDatabase) : this(
        appContext = context.applicationContext ?: context,
        databaseProvider = { database },
    )

    private val alarmManager: AlarmManager?
        get() = appContext.getSystemService(AlarmManager::class.java)

    private fun resolveOfficialSparkLitStore(): OfficialSparkLitStore =
        OfficialSparkLitStore.globalOrNull() ?: OfficialSparkLitStore(appContext)

    private fun resolveSchedulePreferencesStore(): SchedulePreferencesStore =
        SchedulePreferencesStore.resolve(appContext)

    internal suspend fun evaluateCurrentSchedule(
        now: Instant = Instant.now(),
        staleCrashRecoveryMillis: Long? = null,
        accountId: String = DEFAULT_ACCOUNT_ID,
    ): ScheduleReadSnapshot? {
        val db = databaseProvider()
        val account = db.accountDao().getAccount(accountId) ?: return null
        return MultiAccountSchedulePlanner.evaluateAccount(
            account = account,
            targetDao = db.targetDao(),
            sendJobDao = db.sendJobDao(),
            scanRunDao = db.scanRunDao(),
            now = now,
            staleCrashRecoveryMillis = staleCrashRecoveryMillis,
            officialSparkLitStore = resolveOfficialSparkLitStore(),
            schedulePreferencesStore = resolveSchedulePreferencesStore(),
            templateDao = db.templateDao(),
            accountNetworkDeferStore = AccountNetworkDeferStore.resolve(appContext),
        )
    }

    internal suspend fun evaluateAndDispatchIfNeeded(
        triggerSource: String,
        now: Instant = Instant.now(),
        staleCrashRecoveryMillis: Long? = null,
    ): ScheduleReadSnapshot? {
        if (!ExecutionMutex.tryEnterExecutionDispatch()) {
            rescheduleAll(now, source = "install_handoff")
            return null
        }
        try {
            val db = databaseProvider()
            val deferStore = AccountNetworkDeferStore.resolve(appContext)
            val networkRestored = triggerSource == NETWORK_RESTORED_SOURCE
            val aggregation = MultiAccountSchedulePlanner.evaluateAllAccounts(
                accountDao = db.accountDao(),
                targetDao = db.targetDao(),
                sendJobDao = db.sendJobDao(),
                scanRunDao = db.scanRunDao(),
                now = now,
                staleCrashRecoveryMillis = staleCrashRecoveryMillis,
                officialSparkLitStore = resolveOfficialSparkLitStore(),
                schedulePreferencesStore = resolveSchedulePreferencesStore(),
                templateDao = db.templateDao(),
                accountNetworkDeferStore = deferStore,
                networkRestored = networkRestored,
            )
            val autoScans = aggregation.dispatchPlans.filter { it.action == ExecutionDispatchContract.ACTION_RUN_AUTO_SCAN }
            for (plan in aggregation.dispatchPlans) {
                if (plan.action == ExecutionDispatchContract.ACTION_RUN_AUTO_SCAN) continue
                val dispatched = ExecutionDispatchContract.dispatchEvaluationIfNeeded(
                    context = appContext,
                    accountId = plan.snapshot.accountId,
                    evaluation = plan.snapshot.evaluation,
                    triggerSource = triggerSource,
                )
                if (!dispatched && plan.action == ExecutionDispatchContract.ACTION_RUN_SCHEDULED &&
                    (networkRestored || plan.snapshot.evaluation.dueTargets.any { it.isNetworkRetry || it.isOfflineCatchup })
                ) {
                    val cutoffEpochMs = plan.snapshot.evaluation.earliestDueCutoffAt?.toEpochMilli()
                        ?: (now.toEpochMilli() + 60_000L)
                    deferStore.scheduleShortHandoffRetry(
                        businessDate = plan.snapshot.evaluation.businessDate.toString(),
                        accountId = plan.snapshot.accountId,
                        nowEpochMs = now.toEpochMilli(),
                        cutoffAtEpochMs = cutoffEpochMs,
                    )
                }
            }
            if (autoScans.isNotEmpty()) {
                // The service claims scan attempts after it is admitted by the install gate.
                val result = ExecutionDispatchContract.startExecutionForegroundServiceResult(
                    context = appContext,
                    action = ExecutionDispatchContract.ACTION_EVALUATE_SCHEDULE,
                    triggerReason = "${triggerSource}_auto_scan",
                    alarmKind = KIND_AUTO_SCAN,
                )
                if (result == DispatchStartResult.DENIED) {
                    for (plan in autoScans) {
                        MultiAccountSchedulePlanner.claimAndDispatchAutoScan(plan, db.accountDao(), now) {}
                    }
                }
            }
            rescheduleAll(now, source = triggerSource)
            return aggregation.primarySnapshot
        } finally {
            ExecutionMutex.leaveExecutionDispatch()
        }
    }

    suspend fun inspectNextScheduledWakeAt(
        accountId: String = DEFAULT_ACCOUNT_ID,
        now: Instant = Instant.now(),
    ): Instant? {
        val db = databaseProvider()
        return MultiAccountSchedulePlanner.inspectNextScheduledWakeAt(
            accountDao = db.accountDao(), targetDao = db.targetDao(), sendJobDao = db.sendJobDao(),
            scanRunDao = db.scanRunDao(), accountId = accountId, now = now,
            officialSparkLitStore = resolveOfficialSparkLitStore(),
            schedulePreferencesStore = SchedulePreferencesStore.resolve(appContext), templateDao = db.templateDao(),
            accountNetworkDeferStore = AccountNetworkDeferStore.resolve(appContext))
    }

    suspend fun inspectNextAutoScanAt(
        now: Instant = Instant.now(),
        accountId: String = DEFAULT_ACCOUNT_ID,
    ): Instant? {
        val db = databaseProvider()
        return MultiAccountSchedulePlanner.inspectNextAutoScanAt(
            accountDao = db.accountDao(),
            targetDao = db.targetDao(),
            sendJobDao = db.sendJobDao(),
            scanRunDao = db.scanRunDao(),
            now = now,
            accountId = accountId,
            templateDao = db.templateDao(),
        )
    }

    suspend fun rescheduleAll(now: Instant = Instant.now(), source: String = "unspecified"): Instant? {
        val nextWakeAt = rescheduleAllAlarms(now, WindowRecoveryPolicy.safeSource(source))
        FlameStatusWidgetUpdater.requestUpdate(appContext)
        return nextWakeAt
    }

    suspend fun rescheduleAfterHandoffFailure(
        now: Instant = Instant.now(),
        source: String = "handoff_retry",
    ): Instant? {
        if (ExecutionMutex.tryEnterExecutionDispatch()) {
            try {
                val db = databaseProvider()
                MultiAccountSchedulePlanner.recordAutoScanHandoffFailureCooldown(
                    accountDao = db.accountDao(),
                    targetDao = db.targetDao(),
                    sendJobDao = db.sendJobDao(),
                    scanRunDao = db.scanRunDao(),
                    now = now,
                    officialSparkLitStore = resolveOfficialSparkLitStore(),
                    schedulePreferencesStore = resolveSchedulePreferencesStore(),
                    templateDao = db.templateDao(),
                )
            } finally {
                ExecutionMutex.leaveExecutionDispatch()
            }
        }
        return rescheduleAll(now = now, source = source)
    }

    private suspend fun rescheduleAllAlarms(now: Instant, source: String): Instant? {
        return alarmRescheduleMutex.withLock { rescheduleAllAlarmsLocked(now, source) }
    }

    fun nextScheduledWakeAtEpochMs(): Long? {
        val now = System.currentTimeMillis()
        val ownAlarmClock = alarmManager?.nextAlarmClock?.takeIf {
            it.showIntent == createAlarmShowPendingIntent() && it.triggerTime >= now
        }?.triggerTime
        return listOfNotNull(alarmRegistrationGuard.nextExactTriggerAt(now), ownAlarmClock).minOrNull()
    }

    suspend fun deferForInstallHandoff(): Boolean = alarmRescheduleMutex.withLock {
        scheduleInstallHandoffRetry() != null
    }

    private fun scheduleInstallHandoffRetry(): Instant? {
        val now = System.currentTimeMillis()
        val remaining = ExecutionMutex.installHandoffRemainingMs(now)
        if (remaining <= 0L) return null
        val retryAt = installHandoffRetryAtMillis(now, remaining)
        val existing = alarmRegistrationGuard.nextTriggerAt(KIND_SCHEDULED_WAKE)
        if (existing != null && existing in (now + 1)..retryAt) return Instant.ofEpochMilli(existing)

        createAlarmPendingIntent(REQUEST_CODE_MAIN_WAKE, KIND_SCHEDULED_WAKE)?.let { intent ->
            scheduleAlarmAt(retryAt, intent, KIND_SCHEDULED_WAKE, useAlarmClock = true, source = "install_handoff")
        }
        return Instant.ofEpochMilli(retryAt)
    }

    private suspend fun rescheduleAllAlarmsLocked(now: Instant, source: String): Instant? {
        scheduleInstallHandoffRetry()?.let { return it }
        val db = databaseProvider()
        val deferStore = AccountNetworkDeferStore.resolve(appContext)
        suspend fun evaluateAll() = MultiAccountSchedulePlanner.evaluateAllAccounts(
            accountDao = db.accountDao(),
            targetDao = db.targetDao(),
            sendJobDao = db.sendJobDao(),
            scanRunDao = db.scanRunDao(),
            now = now,
            staleCrashRecoveryMillis = null,
            officialSparkLitStore = resolveOfficialSparkLitStore(),
            schedulePreferencesStore = resolveSchedulePreferencesStore(),
            templateDao = db.templateDao(),
            accountNetworkDeferStore = deferStore,
        )
        var aggregation = evaluateAll()
        if (source in SHORT_NETWORK_RETRY_SOURCES) {
            var bumpedAny = false
            for (snapshot in aggregation.schedulableSnapshots) {
                val eval = snapshot.evaluation
                if (eval.dueTargets.any { it.isNetworkRetry || it.isOfflineCatchup }) {
                    val cutoffEpochMs = eval.earliestDueCutoffAt?.toEpochMilli() ?: continue
                    val scheduled = deferStore.scheduleShortHandoffRetry(
                        businessDate = eval.businessDate.toString(),
                        accountId = snapshot.accountId,
                        nowEpochMs = now.toEpochMilli(),
                        cutoffAtEpochMs = cutoffEpochMs,
                    )
                    if (scheduled != null) bumpedAny = true
                }
            }
            if (bumpedAny) {
                aggregation = evaluateAll()
            }
        }
        if (!aggregation.hasAnySchedulableAccount) {
            if (!aggregation.hasRunningAccount) cancelAllAlarms()
            return null
        }

        ensureSafetyNetPeriodicWork()
        scheduleWindowRecovery(aggregation, now, source)
        if (!aggregation.hasRunningAccount) {
            cancelAlarm(REQUEST_CODE_AUTH_RECHECK, KIND_AUTH_RECHECK)
            cancelAlarm(REQUEST_CODE_RETRY_BACKOFF, KIND_RETRY_BACKOFF)
        }

        val nextAutoScanAt = aggregation.earliestNextAutoScanAt
        if (nextAutoScanAt != null) {
            val autoScanIntent = createAlarmPendingIntent(
                requestCode = REQUEST_CODE_AUTO_SCAN,
                kind = KIND_AUTO_SCAN,
            )
            if (autoScanIntent != null) {
                scheduleAlarmAt(
                    triggerAtMillis = AutoScanAlarmPolicy.safeTriggerAt(
                        nextAutoScanAt.toEpochMilli(),
                        maxOf(now.toEpochMilli(), System.currentTimeMillis()),
                    ),
                    pendingIntent = autoScanIntent,
                    kind = KIND_AUTO_SCAN,
                    useAlarmClock = false,
                    source = source,
                )
            }
        } else {
            if (!aggregation.hasRunningAccount) cancelAlarm(REQUEST_CODE_AUTO_SCAN, KIND_AUTO_SCAN)
        }

        val nextWakeAt = aggregation.earliestNextWakeAt
        if (nextWakeAt == null) {
            if (!aggregation.hasRunningAccount) cancelAlarm(REQUEST_CODE_MAIN_WAKE, KIND_SCHEDULED_WAKE)
            return null
        }

        val pendingIntent = createAlarmPendingIntent(
            requestCode = REQUEST_CODE_MAIN_WAKE,
            kind = KIND_SCHEDULED_WAKE,
        ) ?: return null

        scheduleAlarmAt(
            triggerAtMillis = nextWakeAt.toEpochMilli(),
            pendingIntent = pendingIntent,
            kind = KIND_SCHEDULED_WAKE,
            useAlarmClock = true,
            source = source,
        )
        return nextWakeAt
    }

    private fun scheduleWindowRecovery(aggregation: MultiAccountScheduleAggregation, now: Instant, source: String) {
        val store = WindowRecoveryBudgetStore.resolve(appContext)
        val planned = WindowRecoveryPolicy.planNextRecovery(aggregation, now, store)
        if (planned == null) {
            // 仅在无账号 RUNNING 时撤除旧保险闹钟；存在 RUNNING 账号且其无未来记录时留待 service_done 重评。
            if (!aggregation.hasRunningAccount) {
                cancelAlarm(REQUEST_CODE_WINDOW_RECOVERY, KIND_WINDOW_RECOVERY)
                store.arm(emptySet())
            }
            return
        }
        val generation = store.arm(
            keys = planned.armedKeys,
            recoveryAtEpochMs = planned.triggerAt.toEpochMilli(),
            preserveKeys = planned.preservedRunningKeys,
        )
        val pending = createAlarmPendingIntent(
            requestCode = REQUEST_CODE_WINDOW_RECOVERY,
            kind = KIND_WINDOW_RECOVERY,
            recoveryGeneration = generation,
        )
        if (pending == null) {
            if (!aggregation.hasRunningAccount) {
                store.arm(emptySet())
            }
            return
        }
        scheduleAlarmAt(planned.triggerAt.toEpochMilli(), pending, KIND_WINDOW_RECOVERY, source = source)
    }

    fun scheduleAuthRecheckIn10Minutes(now: Instant = Instant.now()): Instant {
        val recheckAt = now.plus(Duration.ofMinutes(DailySchedulePlanner.AUTH_RECHECK_DELAY_MINUTES))
        val pendingIntent = createAlarmPendingIntent(
            requestCode = REQUEST_CODE_AUTH_RECHECK,
            kind = KIND_AUTH_RECHECK,
        )
        if (pendingIntent != null) {
            scheduleAlarmAt(
                triggerAtMillis = recheckAt.toEpochMilli(),
                pendingIntent = pendingIntent,
                kind = KIND_AUTH_RECHECK,
                useAlarmClock = false,
            )
        }
        return recheckAt
    }

    fun scheduleRetryBackoff(
        attemptNo: Int,
        now: Instant = Instant.now(),
        cutoffAt: Instant? = null,
    ): Instant? {
        if (attemptNo !in 1..SendGuard.RETRY_MAX_COUNT) {
            cancelAlarm(REQUEST_CODE_RETRY_BACKOFF, KIND_RETRY_BACKOFF)
            return null
        }
        val backoffMinutes = DailySchedulePlanner.RETRY_BACKOFF_MINUTES[attemptNo - 1]
        val retryAt = now.plus(Duration.ofMinutes(backoffMinutes))
        if (cutoffAt != null && !retryAt.isBefore(cutoffAt)) {
            cancelAlarm(REQUEST_CODE_RETRY_BACKOFF, KIND_RETRY_BACKOFF)
            return null
        }
        val pendingIntent = createAlarmPendingIntent(
            requestCode = REQUEST_CODE_RETRY_BACKOFF,
            kind = KIND_RETRY_BACKOFF,
        ) ?: return null
        scheduleAlarmAt(
            triggerAtMillis = retryAt.toEpochMilli(),
            pendingIntent = pendingIntent,
            kind = KIND_RETRY_BACKOFF,
            useAlarmClock = false,
        )
        return retryAt
    }

    fun cancelAllAlarms() {
        cancelAlarm(REQUEST_CODE_MAIN_WAKE, KIND_SCHEDULED_WAKE)
        cancelAlarm(REQUEST_CODE_AUTH_RECHECK, KIND_AUTH_RECHECK)
        cancelAlarm(REQUEST_CODE_RETRY_BACKOFF, KIND_RETRY_BACKOFF)
        cancelAlarm(REQUEST_CODE_AUTO_SCAN, KIND_AUTO_SCAN)
        cancelAlarm(REQUEST_CODE_WINDOW_RECOVERY, KIND_WINDOW_RECOVERY)
        WindowRecoveryBudgetStore.resolve(appContext).arm(emptySet())
    }

    fun ensureSafetyNetPeriodicWork() {
        val request = PeriodicWorkRequestBuilder<SafetyNetWorker>(
            SAFETY_NET_INTERVAL_MINUTES,
            TimeUnit.MINUTES,
        )
            .addTag(WORK_NAME_SAFETY_NET)
            .build()
        WorkManager.getInstance(appContext).enqueueUniquePeriodicWork(
            WORK_NAME_SAFETY_NET,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    fun cancelSafetyNetPeriodicWork() {
        WorkManager.getInstance(appContext).cancelUniqueWork(WORK_NAME_SAFETY_NET)
    }

    fun enqueueNetworkRestoredCatchupWork() {
        val request = OneTimeWorkRequestBuilder<SafetyNetWorker>()
            .addTag(WORK_NAME_NETWORK_RESTORED_CATCHUP)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(appContext).enqueueUniqueWork(
            WORK_NAME_NETWORK_RESTORED_CATCHUP, ExistingWorkPolicy.REPLACE, request,
        )
    }

    private fun createAlarmShowPendingIntent(): PendingIntent? {
        val launchIntent = appContext.packageManager
            ?.getLaunchIntentForPackage(appContext.packageName)
            ?.apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                )
            }
            ?: return null
        return PendingIntent.getActivity(
            appContext,
            REQUEST_CODE_ALARM_SHOW,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun scheduleAlarmAt(
        triggerAtMillis: Long,
        pendingIntent: PendingIntent,
        kind: String,
        useAlarmClock: Boolean = false,
        source: String = "unspecified",
    ) {
        val manager = alarmManager ?: return
        val remainingMs = (triggerAtMillis - System.currentTimeMillis()).coerceAtLeast(0L)
        val inMin = if (kind == KIND_AUTO_SCAN) (remainingMs + 59_999L) / 60_000L else remainingMs / 60_000L
        val previousTriggerAt = alarmRegistrationGuard.nextTriggerAt(kind)
        val quietRegistration = source == "safety_net" && previousTriggerAt != null &&
            abs(triggerAtMillis - previousTriggerAt) < 60_000L
        fun recordRegistration(mode: String) {
            if (quietRegistration) return
            DiagnosticLogStore.recordGlobal(
                category = "SCHED",
                event = "alarm_set",
                level = "INFO",
                detail = "kind=$kind mode=$mode inMin=$inMin src=${WindowRecoveryPolicy.safeSource(source)}",
            )
        }
        val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            manager.canScheduleExactAlarms()
        } else {
            true
        }
        if (useAlarmClock && canExact) {
            try {
                val showIntent = createAlarmShowPendingIntent()
                if (!alarmRegistrationGuard.register(kind, triggerAtMillis, "alarm_clock", SystemClock.elapsedRealtime()) {
                        manager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAtMillis, showIntent), pendingIntent)
                    }
                ) return
                recordRegistration("alarm_clock")
                return
            } catch (ex: SecurityException) {
                Log.w(TAG, "AlarmClock denied, falling back to exact allowWhileIdle: ${ex.javaClass.simpleName}")
            }
        }
        if (canExact) {
            try {
                if (!alarmRegistrationGuard.register(kind, triggerAtMillis, "exact", SystemClock.elapsedRealtime()) {
                        manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
                    }
                ) return
                recordRegistration("exact")
                return
            } catch (ex: SecurityException) {
                Log.w(TAG, "Exact alarm denied, falling back to inexact allowWhileIdle: ${ex.javaClass.simpleName}")
            }
        }
        try {
            if (!alarmRegistrationGuard.register(kind, triggerAtMillis, "inexact", SystemClock.elapsedRealtime()) {
                    manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
                }
            ) return
            recordRegistration("inexact")
        } catch (ex: SecurityException) {
            DiagnosticLogStore.recordGlobal(
                category = "SCHED",
                event = "alarm_set",
                level = "WARN",
                detail = "kind=$kind mode=denied ex=${ex.javaClass.simpleName} src=${WindowRecoveryPolicy.safeSource(source)}",
            )
            Log.w(TAG, "Inexact alarm denied: ${ex.javaClass.simpleName}")
        }
    }

    private fun cancelAlarm(requestCode: Int, kind: String) {
        alarmRegistrationGuard.clear(kind)
        val manager = alarmManager ?: return
        val existing = createAlarmPendingIntent(
            requestCode = requestCode,
            kind = kind,
            flags = PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        ) ?: return
        manager.cancel(existing)
        existing.cancel()
    }

    private fun createAlarmPendingIntent(
        requestCode: Int,
        kind: String,
        flags: Int = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        recoveryGeneration: Long? = null,
    ): PendingIntent? {
        val intent = Intent(appContext, AlarmWakeReceiver::class.java).apply {
            action = ACTION_ALARM_WAKE
            putExtra(EXTRA_ALARM_KIND, kind)
            if (recoveryGeneration != null && recoveryGeneration > 0L) {
                putExtra(ExecutionDispatchContract.EXTRA_RECOVERY_GENERATION, recoveryGeneration)
            }
        }
        return PendingIntent.getBroadcast(appContext, requestCode, intent, flags)
    }

    companion object {
        private val alarmRescheduleMutex = Mutex()
        private val alarmRegistrationGuard = AlarmRegistrationGuard()
        private const val TAG = "ScheduleCoordinator"
        const val WORK_NAME_SAFETY_NET = "flame_safety_net_periodic"
        internal const val WORK_NAME_NETWORK_RESTORED_CATCHUP = "flame_network_restored_catchup"
        internal const val NETWORK_RESTORED_SOURCE = "network_restored"
        internal const val ALARM_HANDOFF_RETRY_SOURCE = "alarm_handoff_retry"
        internal const val INSTALL_HANDOFF_CANCELLED_SOURCE = "install_handoff_cancelled"
        private val SHORT_NETWORK_RETRY_SOURCES = setOf(
            "fgs_denied",
            "handoff_retry",
            ALARM_HANDOFF_RETRY_SOURCE,
            INSTALL_HANDOFF_CANCELLED_SOURCE,
        )
        const val SAFETY_NET_INTERVAL_MINUTES = 30L
        const val ACTION_ALARM_WAKE = "io.github.oinzc.flamecontractor.action.ALARM_WAKE"
        const val EXTRA_ALARM_KIND = "alarm_kind"
        const val KIND_SCHEDULED_WAKE = "scheduled_wake"
        const val KIND_AUTH_RECHECK = "auth_recheck"
        const val KIND_RETRY_BACKOFF = "retry_backoff"
        const val KIND_AUTO_SCAN = "auto_scan"
        const val KIND_WINDOW_RECOVERY = "window_recovery"
        const val KIND_WAKE_SELF_TEST = "wake_self_test"

        private const val REQUEST_CODE_ALARM_SHOW = 4100
        const val REQUEST_CODE_MAIN_WAKE = 4101
        private const val REQUEST_CODE_AUTH_RECHECK = 4102
        private const val REQUEST_CODE_RETRY_BACKOFF = 4103
        const val REQUEST_CODE_AUTO_SCAN = 4104
        const val REQUEST_CODE_WINDOW_RECOVERY = 4105
        const val REQUEST_CODE_WAKE_SELF_TEST = 4106
    }
}
