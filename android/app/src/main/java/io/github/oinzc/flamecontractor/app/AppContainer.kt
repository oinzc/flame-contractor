package io.github.oinzc.flamecontractor.app

import android.content.Context
import io.github.oinzc.flamecontractor.BuildConfig
import io.github.oinzc.flamecontractor.core.account.AccountManager
import io.github.oinzc.flamecontractor.core.account.ActiveAccountStore
import io.github.oinzc.flamecontractor.core.account.PendingProfileCleanupStore
import io.github.oinzc.flamecontractor.core.account.WebViewProfileRegistry
import io.github.oinzc.flamecontractor.core.backup.BackupManager
import io.github.oinzc.flamecontractor.core.backup.RoomBackupStore
import io.github.oinzc.flamecontractor.core.diagnostics.DiagnosticLogStore
import io.github.oinzc.flamecontractor.core.notify.BarkNotifier
import io.github.oinzc.flamecontractor.core.notify.EncryptedSecretStore
import io.github.oinzc.flamecontractor.core.notify.LocalNotifier
import io.github.oinzc.flamecontractor.core.selectors.SelectorBundleStore
import io.github.oinzc.flamecontractor.core.setup.SetupOnboardingStore
import io.github.oinzc.flamecontractor.core.storage.AndroidTemplateImageStore
import io.github.oinzc.flamecontractor.core.storage.DiagnosticScreenshotStore
import io.github.oinzc.flamecontractor.core.storage.OfficialSparkLitStore
import io.github.oinzc.flamecontractor.core.storage.SchedulePreferencesStore
import io.github.oinzc.flamecontractor.core.support.FeedbackReplySyncScheduler
import io.github.oinzc.flamecontractor.core.support.FeedbackSubmitter
import io.github.oinzc.flamecontractor.core.support.FeedbackThreadManager
import io.github.oinzc.flamecontractor.core.support.FeedbackThreadStore
import io.github.oinzc.flamecontractor.core.theme.ThemePreferencesStore
import io.github.oinzc.flamecontractor.core.update.AppUpdateManager
import io.github.oinzc.flamecontractor.core.update.AppUpdateNotificationDispatcher
import io.github.oinzc.flamecontractor.core.update.AppUpdatePreferencesStore
import io.github.oinzc.flamecontractor.core.update.AppUpdateScheduler
import io.github.oinzc.flamecontractor.core.update.AppUpdateUiState
import io.github.oinzc.flamecontractor.data.db.FlameDatabase
import io.github.oinzc.flamecontractor.domain.AccountHealthReducer
import io.github.oinzc.flamecontractor.domain.LocalStreakCounter
import io.github.oinzc.flamecontractor.domain.SendGuard
import io.github.oinzc.flamecontractor.domain.TemplatePoolPicker
import io.github.oinzc.flamecontractor.execution.DouyinWebExecutor
import io.github.oinzc.flamecontractor.execution.ExecutionForegroundService
import io.github.oinzc.flamecontractor.execution.ExecutionMutex
import io.github.oinzc.flamecontractor.execution.ExecutionRuntimeBus
import io.github.oinzc.flamecontractor.scheduler.ScheduleCoordinator
import io.github.oinzc.flamecontractor.scheduler.SchedulerDatabaseHolder
import io.github.oinzc.flamecontractor.scheduler.WakeSelfTestManager
import io.github.oinzc.flamecontractor.core.diagnostics.SafetyNetHeartbeatStore
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 轻量手动依赖注入容器，持有全应用单实例核心存储、通知、调度与执行器依赖。
 */
class AppContainer(context: Context) {

    val appContext: Context = context.applicationContext ?: context
    private val maintenanceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database: FlameDatabase = SchedulerDatabaseHolder.getInstance(appContext)
    init {
        SchedulerDatabaseHolder.attach(database)
        ExecutionForegroundService.attachDatabase(database)
    }
    val wakeSelfTestManager: WakeSelfTestManager by lazy { WakeSelfTestManager.resolve(appContext) }
    val safetyNetHeartbeatStore: SafetyNetHeartbeatStore by lazy { SafetyNetHeartbeatStore.resolve(appContext) }
    val selectorBundleStore: SelectorBundleStore by lazy { SelectorBundleStore(appContext) }
    val secretStore: EncryptedSecretStore by lazy { EncryptedSecretStore(appContext) }
    val barkNotifier: BarkNotifier by lazy { BarkNotifier(baseUrlProvider = { secretStore.readBarkUrl() }) }
    val localNotifier: LocalNotifier by lazy { LocalNotifier(appContext) }
    val scheduleCoordinator: ScheduleCoordinator by lazy {
        officialSparkLitStore
        ScheduleCoordinator(appContext, database)
    }
    val templateImageStore: AndroidTemplateImageStore by lazy { AndroidTemplateImageStore(appContext) }
    val diagnosticScreenshotStore: DiagnosticScreenshotStore by lazy { DiagnosticScreenshotStore(appContext) }
    val officialSparkLitStore: OfficialSparkLitStore by lazy {
        OfficialSparkLitStore(appContext).also(OfficialSparkLitStore::attachGlobal)
    }
    val schedulePreferencesStore: SchedulePreferencesStore = SchedulePreferencesStore.resolve(appContext)
    val diagnosticLogStore: DiagnosticLogStore = DiagnosticLogStore(appContext)
    val pendingProfileCleanupStore: PendingProfileCleanupStore by lazy { PendingProfileCleanupStore(appContext) }
    private val pendingProfileCleanup = maintenanceScope.async(start = CoroutineStart.LAZY) {
        pendingProfileCleanupStore.cleanupPendingProfiles()
    }

    internal suspend fun awaitPendingWebViewProfileCleanup(accountId: String) {
        pendingProfileCleanup.await()
        val profile = WebViewProfileRegistry.profileNameForAccount(accountId)
        withContext(Dispatchers.IO) {
            check(profile !in pendingProfileCleanupStore.listPending()) {
                "The WebView profile is pending deletion"
            }
        }
    }

    val activeAccountStore: ActiveAccountStore by lazy { ActiveAccountStore.fromContext(appContext) }
    val themePreferencesStore: ThemePreferencesStore by lazy { ThemePreferencesStore.fromContext(appContext) }
    val setupOnboardingStore: SetupOnboardingStore by lazy { SetupOnboardingStore.fromContext(appContext) }
    private val isInstallSessionAlive: (Int) -> Boolean = { sessionId ->
        runCatching { appContext.packageManager.packageInstaller.getSessionInfo(sessionId) != null }
            .getOrDefault(false)
    }
    private val abandonInstallSession: (Int) -> Unit = { sessionId ->
        runCatching { appContext.packageManager.packageInstaller.abandonSession(sessionId) }
    }
    val appUpdatePreferencesStore: AppUpdatePreferencesStore =
        AppUpdatePreferencesStore.fromContext(appContext).also { store ->
            ExecutionMutex.attachInstallHandoffStore(
                store = store,
                isSessionAlive = isInstallSessionAlive,
                abandonSession = abandonInstallSession,
            )
        }
    private val appUpdateNotifications by lazy { AppUpdateNotificationDispatcher(
        appUpdatePreferencesStore,
        localNotifier::notifyAppUpdate,
        localNotifier::notifyAppUpdateReadyToInstall,
    ) }
    val appUpdateManager: AppUpdateManager by lazy { AppUpdateManager(
        preferencesStore = appUpdatePreferencesStore,
        manifestUrlProvider = { BuildConfig.UPDATE_MANIFEST_URL },
        currentVersionName = BuildConfig.VERSION_NAME,
        currentVersionCode = BuildConfig.VERSION_CODE.toLong(),
        isDebugVariant = BuildConfig.DEBUG,
        cacheDir = appContext.cacheDir,
        onReleaseDiscovered = appUpdateNotifications::onReleaseDiscovered,
        onPreDownloadReady = appUpdateNotifications::onPreDownloadReady,
        onPreDownloadStateChanged = { state -> maintenanceScope.launch { syncAppUpdatePreDownloadWork(state) } },
        cancelAppUpdateNotifications = localNotifier::cancelAppUpdateNotifications,
        nextScheduledWakeAtEpochMs = scheduleCoordinator::nextScheduledWakeAtEpochMs,
        onInstallHandoffCancelled = {
            maintenanceScope.launch {
                scheduleCoordinator.rescheduleAll(source = ScheduleCoordinator.INSTALL_HANDOFF_CANCELLED_SOURCE)
            }
        },
        onInstallConfirmationPendingInBackground = { versionName ->
            localNotifier.notifyAppUpdateInstallConfirmationPending(versionName)
        },
        isInstallSessionAlive = isInstallSessionAlive,
        abandonInstallSession = abandonInstallSession,
        hasPreviousInstall = {
            runCatching {
                val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
                info.firstInstallTime > 0L && info.lastUpdateTime > info.firstInstallTime
            }.getOrDefault(false)
        },
        usePackageInstallerSession = AppUpdateManager.shouldPreferPackageInstallerSession(
            hasMiuiPackageInstaller = AppUpdateManager.hasMiuiPackageInstaller(appContext),
        ),
    ) }

    internal fun syncAppUpdatePreDownloadWork(state: AppUpdateUiState) {
        AppUpdateScheduler.syncPreDownloadWork(
            appContext, state.wifiPreDownloadEnabled, state.isConfigured, state.hasEligiblePreDownload,
        )
    }

    val feedbackSubmitter: FeedbackSubmitter by lazy { FeedbackSubmitter(
        endpointProvider = { BuildConfig.FEEDBACK_ENDPOINT },
    ) }
    val feedbackThreadStore: FeedbackThreadStore by lazy { FeedbackThreadStore.fromContext(appContext) }
    val feedbackThreadManager: FeedbackThreadManager by lazy { FeedbackThreadManager(
        submitter = feedbackSubmitter,
        store = feedbackThreadStore,
        onNotifyReply = { issueNumber, title, preview ->
            localNotifier.notifyFeedbackReply(
                issueNumber = issueNumber,
                title = title,
                preview = preview,
            )
        },
        onBackgroundScheduleChanged = { shouldSchedule ->
            FeedbackReplySyncScheduler.syncPeriodicWork(appContext, shouldSchedule)
        },
    ) }

    internal fun syncFeedbackReplyPeriodicWork() {
        feedbackThreadManager.reconcileBackgroundSchedule(forceNotify = true)
    }
    val accountManager: AccountManager by lazy { AccountManager(
        database = database,
        activeAccountStore = activeAccountStore,
        imageStore = templateImageStore,
        pendingProfileCleanupStore = pendingProfileCleanupStore,
        onClearAccountCookies = { accountId ->
            withTimeoutOrNull(3_000L) {
                awaitPendingWebViewProfileCleanup(accountId)
                withContext(Dispatchers.Main.immediate) {
                    suspendCancellableCoroutine { cont ->
                        WebViewProfileRegistry.clearAccountCookies(accountId) {
                            if (cont.isActive) cont.resume(Unit)
                        }
                    }
                }
            }
        },
        onScheduleChanged = { scheduleCoordinator.rescheduleAll() },
        isAccountBusy = { accountId ->
            ExecutionRuntimeBus.currentAccount(accountId).isBusy
        },
    ) }
    val backupManager: BackupManager by lazy { BackupManager(
        store = RoomBackupStore(database),
        onScheduleChanged = { scheduleCoordinator.rescheduleAll() },
        imageExists = { path -> templateImageStore.isImageAvailable(path) },
        templateImageStore = templateImageStore,
    ) }
    val webExecutor: DouyinWebExecutor by lazy {
        DouyinWebExecutor(appContext, selectorBundleStore, beforeProfileOpen = ::awaitPendingWebViewProfileCleanup)
    }

    val sendGuard: SendGuard = SendGuard
    val accountHealthReducer: AccountHealthReducer = AccountHealthReducer
    val templatePoolPicker: TemplatePoolPicker = TemplatePoolPicker


    init {
        DiagnosticLogStore.attachGlobal(diagnosticLogStore)
        maintenanceScope.launch {
            FlameDatabase.migrateLegacyDefaultTextTemplateOnce(
                context = appContext,
                database = database,
            )
            LocalStreakCounter.runStartupSameDayStreakReconciliationOnce(
                context = appContext,
                database = database,
            )
            runCatching {
                diagnosticScreenshotStore.pruneExpiredAndExcess()
            }
        }
    }
}
