package io.github.oinzc.flamecontractor.ui.shell

import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.os.Looper
import android.webkit.WebSettings
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import io.github.oinzc.flamecontractor.BuildConfig
import io.github.oinzc.flamecontractor.app.FlameApplication
import io.github.oinzc.flamecontractor.core.account.WebViewProfileRegistry
import io.github.oinzc.flamecontractor.core.notify.LocalNotifier
import io.github.oinzc.flamecontractor.core.notify.UrgentCategory
import io.github.oinzc.flamecontractor.core.setup.SetupOnboardingStore
import io.github.oinzc.flamecontractor.core.support.FeedbackPreFillDraft
import io.github.oinzc.flamecontractor.core.theme.ThemePreferencesStore
import io.github.oinzc.flamecontractor.core.theme.UiDisplayMode
import io.github.oinzc.flamecontractor.core.update.ApkInstallLauncherHost
import io.github.oinzc.flamecontractor.core.update.AppUpdateCheckResult
import io.github.oinzc.flamecontractor.core.update.AppUpdateTrigger
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.domain.FlameHeatmapCalculator
import io.github.oinzc.flamecontractor.execution.LoginMode
import io.github.oinzc.flamecontractor.execution.LoginWebViewActivity
import io.github.oinzc.flamecontractor.execution.login.LoginReturnHelper
import io.github.oinzc.flamecontractor.ui.components.FlameMotionSpec
import io.github.oinzc.flamecontractor.ui.components.LocalFlameReducedMotion
import io.github.oinzc.flamecontractor.ui.components.LocalFlameWindowLayout
import io.github.oinzc.flamecontractor.ui.components.ProvideFlameWindowLayout
import io.github.oinzc.flamecontractor.ui.components.rememberReducedMotion
import io.github.oinzc.flamecontractor.ui.history.HistoryRoute
import io.github.oinzc.flamecontractor.ui.settings.RomSurvivalChecker
import io.github.oinzc.flamecontractor.ui.settings.SettingsRoute
import io.github.oinzc.flamecontractor.ui.settings.SettingsViewModel
import io.github.oinzc.flamecontractor.ui.setup.OnboardingEntryMode
import io.github.oinzc.flamecontractor.ui.setup.OnboardingGatePolicy
import io.github.oinzc.flamecontractor.ui.setup.OnboardingWizardScreen
import io.github.oinzc.flamecontractor.ui.setup.SetupReadinessBuilder
import io.github.oinzc.flamecontractor.ui.targets.TargetsRoute
import io.github.oinzc.flamecontractor.ui.templates.TemplatesRoute
import io.github.oinzc.flamecontractor.ui.theme.FlameTheme
import io.github.oinzc.flamecontractor.ui.theme.FlameThemeTokens
import io.github.oinzc.flamecontractor.ui.today.TodayRoute
import io.github.oinzc.flamecontractor.ui.update.AppUpdateSheet
import io.github.oinzc.flamecontractor.widget.FlameStatusWidgetUpdater
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private data class LaunchIntentSignal(
    val accountId: String?,
    val category: String?,
    val feedbackIssueNumber: Int? = null,
    val nonce: Long,
)

class MainActivity : AppCompatActivity(), ApkInstallLauncherHost {

    private var pendingLaunchSignal by mutableStateOf<LaunchIntentSignal?>(null)
    private var signalCounter: Long = 0L

    private val apkInstallLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        (application as FlameApplication).container.appUpdateManager
            .onInstallActivityResult(result.resultCode)
    }

    override fun launchApkInstallerForResult(intent: Intent) {
        apkInstallLauncher.launch(intent)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            captureLaunchIntent(intent)
        }

        val container = (application as FlameApplication).container

        // 首帧空闲后轻量预热 Chromium WebView 提供程序，减少首次进入扫码登录页的引擎冷启动耗时
        window.decorView.post {
            Looper.myQueue().addIdleHandler {
                runCatching { WebSettings.getDefaultUserAgent(applicationContext) }
                false
            }
        }

        setContent {
            val themePreference by container.themePreferencesStore.preference.collectAsState()
            val isDarkTheme = ThemePreferencesStore.resolveIsDark(
                mode = themePreference.mode,
                systemDark = isSystemInDarkTheme(),
            )

            DisposableEffect(isDarkTheme) {
                val barStyle = if (isDarkTheme) {
                    SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                } else {
                    SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
                onDispose {}
            }

            FlameTheme(preference = themePreference) {
                val rootReducedMotion = rememberReducedMotion()
                CompositionLocalProvider(LocalFlameReducedMotion provides rootReducedMotion) {
                    ProvideFlameWindowLayout {
                    val windowLayout = LocalFlameWindowLayout.current
                    val isSimpleMode = true
                    var navState by rememberSaveable(stateSaver = MainNavStateSaver) {
                        mutableStateOf(MainNavState())
                    }
                    var pendingHistorySelectedDateIso by rememberSaveable { mutableStateOf<String?>(null) }
                    var pendingReviewJobId by rememberSaveable { mutableStateOf<String?>(null) }
                    var pendingReviewSignalNonce by rememberSaveable { mutableStateOf(0L) }
                    var isFullscreenEditorOpen by rememberSaveable { mutableStateOf(false) }
                    var showAccountManagerSheet by rememberSaveable { mutableStateOf(false) }
                    var showOnboardingWizard by rememberSaveable { mutableStateOf(false) }
                    var hasEvaluatedAutoOnboarding by rememberSaveable { mutableStateOf(false) }
                    var onboardingInitialStep by rememberSaveable { mutableStateOf(0) }
                    var onboardingEntryMode by rememberSaveable { mutableStateOf(OnboardingEntryMode.FIRST_RUN) }
                    var onboardingLaunchNonce by rememberSaveable { mutableStateOf(0L) }
                    var lastHandledLaunchNonce by rememberSaveable { mutableStateOf(0L) }
                    var pendingFeedbackDraft by remember { mutableStateOf<FeedbackPreFillDraft?>(null) }
                    var pendingFeedbackIssueNumber by rememberSaveable { mutableStateOf<Int?>(null) }
                    var hasUnsavedScheduleInSettings by remember { mutableStateOf(false) }
                    var externalScheduleLeaveGuardNonce by remember { mutableStateOf(0L) }
                    var pendingGuardedLeaveAction by remember { mutableStateOf<(() -> Unit)?>(null) }
                    val launchSignal = pendingLaunchSignal
                    val unreadFeedbackCount by container.feedbackThreadManager.unreadCount.collectAsState()
                    val appCoroutineScope = rememberCoroutineScope()

                    val useEmbeddedSettings = !isSimpleMode &&
                        !showOnboardingWizard &&
                        !isFullscreenEditorOpen &&
                        windowLayout.supportsEmbeddedSettingsPane
                    val showEmbeddedSettings = navState.isSettingsOpen && useEmbeddedSettings
                    val showFullscreenSettingsOverlay = navState.isSettingsOpen && !useEmbeddedSettings
                    val isSplitSettingsPane = windowLayout.usesSplitSettingsPane(
                        hasOuterNavChrome = useEmbeddedSettings,
                    )

                    val onboardingState by container.setupOnboardingStore.state.collectAsState()
                    val updateUiState by container.appUpdateManager.state.collectAsState()
                    val activeAccountId by container.activeAccountStore.activeAccountId.collectAsState()
                    val accounts by remember(container) {
                        container.database.accountDao().observeAll()
                    }.collectAsState(initial = emptyList())

                    val activeEnabledTargetCount by remember(container, activeAccountId) {
                        container.database.targetDao().observeActiveTargets(activeAccountId)
                            .map { list -> list.count { it.enabled } }
                    }.collectAsState(initial = -1)

                    var survivalSnapshot by remember {
                        mutableStateOf(RomSurvivalChecker.inspect(applicationContext))
                    }
                    var survivalRefreshNonce by remember { mutableStateOf(0L) }
                    val refreshSurvivalSnapshot: () -> Unit = {
                        survivalSnapshot = RomSurvivalChecker.inspect(applicationContext)
                        survivalRefreshNonce += 1L
                    }
                    LaunchedEffect(container) {
                        runCatching { container.feedbackThreadManager.syncIfDue(force = false) }
                    }
                    val lifecycleOwner = LocalLifecycleOwner.current
                    var resumeCount by remember { mutableIntStateOf(0) }
                    DisposableEffect(lifecycleOwner) {
                        val observer = LifecycleEventObserver { _, event ->
                            if (event == Lifecycle.Event.ON_RESUME) {
                                resumeCount++
                                refreshSurvivalSnapshot()
                                appCoroutineScope.launch {
                                    runCatching { container.feedbackThreadManager.syncIfDue(force = false) }
                                }
                                appCoroutineScope.launch(Dispatchers.IO) {
                                    runCatching { container.wakeSelfTestManager.onForegroundObserved() }
                                }

                            }
                        }
                        lifecycleOwner.lifecycle.addObserver(observer)
                        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                    }

                    val executionSnapshot by io.github.oinzc.flamecontractor.execution.ExecutionRuntimeBus.snapshot
                        .collectAsState()

                    val unknownCountsByAccount by remember(container) {
                        container.database.sendJobDao()
                            .observeUnknownCountsByAccount()
                            .map { rows -> rows.associate { it.accountId to it.count } }
                    }.collectAsState(initial = emptyMap())

                    var heatmapNow by remember { mutableStateOf(Instant.now()) }
                    LaunchedEffect(resumeCount) {
                        heatmapNow = Instant.now()
                    }
                    LaunchedEffect(accounts, heatmapNow) {
                        val waitMs = FlameHeatmapCalculator.millisUntilNextMidnightRollover(
                            accounts = accounts,
                            now = heatmapNow,
                        )
                        kotlinx.coroutines.delay(waitMs)
                        heatmapNow = Instant.now()
                    }
                    val heatmapSinceDate = remember(accounts, heatmapNow) {
                        FlameHeatmapCalculator.earliestQueryDate(accounts, heatmapNow)
                    }
                    val todayDedupeSinceDate = remember(accounts, heatmapNow) {
                        FlameHeatmapCalculator.earliestTodayDedupeDate(accounts, heatmapNow)
                    }
                    val dailyHeatmapRows by remember(container, heatmapSinceDate) {
                        container.database.sendJobDao()
                            .observeDailyHeatmapAggregatesSince(heatmapSinceDate)
                    }.collectAsState(initial = emptyList())
                    val enabledTargetsByAccount by remember(container) {
                        container.database.targetDao().observeEnabledTargetsByAccount()
                    }.collectAsState(initial = emptyList())
                    val recentSucceededTargets by remember(container, todayDedupeSinceDate) {
                        container.database.sendJobDao()
                            .observeSucceededTargetsSince(todayDedupeSinceDate)
                    }.collectAsState(initial = emptyList())
                    val officialLitRecords by container.officialSparkLitStore.records.collectAsState()

                    val heatmapSnapshots = remember(
                        accounts,
                        dailyHeatmapRows,
                        enabledTargetsByAccount,
                        recentSucceededTargets,
                        officialLitRecords,
                        unknownCountsByAccount,
                        heatmapNow,
                    ) {
                        FlameHeatmapCalculator.buildSnapshots(
                            accounts = accounts,
                            dailyRows = dailyHeatmapRows,
                            enabledTargets = enabledTargetsByAccount,
                            recentSucceededTargets = recentSucceededTargets,
                            officialLitRecords = officialLitRecords,
                            unknownCountsByAccount = unknownCountsByAccount,
                            now = heatmapNow,
                        )
                    }
                    val heatmapSnapshotsByAccount = remember(heatmapSnapshots) {
                        heatmapSnapshots.associateBy { it.accountId }
                    }

                    val loginLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.StartActivityForResult(),
                    ) {
                        // LoginWebViewActivity updates Room directly; flows re-emit automatically.
                    }

                    LaunchedEffect(accounts) {
                        if (accounts.isNotEmpty()) {
                            container.activeAccountStore.reconcileWithAvailableAccounts(accounts.map { it.id })
                        }
                    }

                    LaunchedEffect(launchSignal, accounts) {
                        if (launchSignal != null && launchSignal.nonce != lastHandledLaunchNonce) {
                            val targetAccountId = launchSignal.accountId
                            if (targetAccountId != null &&
                                (accounts.isEmpty() || accounts.any { it.id == targetAccountId })
                            ) {
                                container.activeAccountStore.selectAccount(targetAccountId)
                            }
                            navState = navState.applyLaunchIntent(
                                category = launchSignal.category,
                                hasAccountTarget = targetAccountId != null,
                                displayMode = themePreference.displayMode,
                            )
                            if (launchSignal.category == LocalNotifier.CATEGORY_FEEDBACK_REPLY ||
                                launchSignal.feedbackIssueNumber != null
                            ) {
                                pendingFeedbackIssueNumber = launchSignal.feedbackIssueNumber
                            }
                            if (shouldDismissOnboardingForLaunchIntent(
                                    showOnboardingWizard = showOnboardingWizard,
                                    entryMode = onboardingEntryMode,
                                    category = launchSignal.category,
                                    hasAccountTarget = targetAccountId != null,
                                    feedbackIssueNumber = launchSignal.feedbackIssueNumber,
                                )
                            ) {
                                // 保留当前进度，不调用 markCompleted()，确保通知目标页不被引导层遮挡
                                showOnboardingWizard = false
                            }
                            isFullscreenEditorOpen = false
                            showAccountManagerSheet = false
                            lastHandledLaunchNonce = launchSignal.nonce
                            if (launchSignal.category == LocalNotifier.CATEGORY_APP_UPDATE) {
                                appCoroutineScope.launch {
                                    val notice = when (val result = container.appUpdateManager.openUpdateFromNotification()) {
                                        AppUpdateCheckResult.UpToDate -> "已是最新版本"
                                        is AppUpdateCheckResult.NotConfigured -> result.message
                                        is AppUpdateCheckResult.Error -> result.message
                                        else -> null
                                    }
                                    if (notice != null) Toast.makeText(this@MainActivity, notice, Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }

                    LaunchedEffect(navState.selectedTab, navState.isSettingsOpen) {
                        if (navState.selectedTab != MainTab.TEMPLATES || navState.isSettingsOpen) {
                            isFullscreenEditorOpen = false
                        }
                    }

                    val runOrGuardUnsavedSchedule: (() -> Unit) -> Unit = { proceed ->
                        if (navState.isSettingsOpen && hasUnsavedScheduleInSettings) {
                            pendingGuardedLeaveAction = proceed
                            externalScheduleLeaveGuardNonce += 1L
                        } else {
                            proceed()
                        }
                    }

                    BackHandler(
                        enabled = !showOnboardingWizard && (
                            navState.isSettingsOpen ||
                                (isSimpleMode && navState.selectedTab != MainTab.TODAY)
                            ),
                    ) {
                        val navigateBackAction: () -> Unit = {
                            val (next, _) = navState.navigateBack(
                                displayMode = themePreference.displayMode,
                                isSplitSettingsPane = isSplitSettingsPane,
                            )
                            navState = next
                        }
                        if (navState.isSettingsOpen && hasUnsavedScheduleInSettings) {
                            runOrGuardUnsavedSchedule(navigateBackAction)
                        } else {
                            navigateBackAction()
                        }
                    }

                    val currentAccount = accounts.firstOrNull { it.id == activeAccountId }
                    val setupReadiness = SetupReadinessBuilder.build(
                        survivalSnapshot = survivalSnapshot,
                        accountStatus = currentAccount?.status ?: AccountStatus.PENDING_LOGIN,
                        enabledTargetCount = activeEnabledTargetCount.coerceAtLeast(0),
                    )

                    LaunchedEffect(
                        accounts,
                        activeEnabledTargetCount,
                        onboardingState.onboardingCompleted,
                        launchSignal,
                    ) {
                        if (hasEvaluatedAutoOnboarding) return@LaunchedEffect
                        if (accounts.isEmpty() || activeEnabledTargetCount < 0) return@LaunchedEffect
                        if (launchSignal != null) {
                            hasEvaluatedAutoOnboarding = true
                            return@LaunchedEffect
                        }
                        hasEvaluatedAutoOnboarding = true
                        val shouldAutoLaunch = SetupOnboardingStore.shouldAutoLaunchOnboarding(
                            onboardingCompleted = onboardingState.onboardingCompleted,
                            readiness = setupReadiness,
                        )
                        if (shouldAutoLaunch) {
                            onboardingEntryMode = OnboardingEntryMode.FIRST_RUN
                            onboardingInitialStep = OnboardingGatePolicy.resolveInitialStepIndex(
                                readiness = setupReadiness,
                                entryMode = OnboardingEntryMode.FIRST_RUN,
                                savedStepIndex = onboardingState.lastStepIndex,
                            ) ?: 0
                            onboardingLaunchNonce += 1L
                            showOnboardingWizard = true
                        }
                    }

                    LaunchedEffect(resumeCount, hasEvaluatedAutoOnboarding, showOnboardingWizard) {
                        if (hasEvaluatedAutoOnboarding && !showOnboardingWizard &&
                            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                        ) {
                            container.appUpdateManager.checkForUpdates(AppUpdateTrigger.FOREGROUND_RESUME)
                        }
                    }

                    val openLoginForAccount: (String) -> Unit = { targetId ->
                        val targetStatus = accounts.firstOrNull { it.id == targetId }?.status
                        val mode = if (targetStatus == AccountStatus.VERIFICATION_REQUIRED) {
                            LoginMode.INSPECT_OR_VERIFY
                        } else {
                            LoginMode.PRESERVE_SESSION
                        }
                        loginLauncher.launch(
                            LoginWebViewActivity.createIntent(
                                context = this@MainActivity,
                                mode = mode,
                                accountId = targetId,
                            ),
                        )
                    }

                    val openInspectWebViewForAccount: (String) -> Unit = { targetId ->
                        loginLauncher.launch(
                            LoginWebViewActivity.createIntent(
                                context = this@MainActivity,
                                mode = LoginMode.INSPECT_OR_VERIFY,
                                accountId = targetId,
                            ),
                        )
                    }

                    val startOnboardingWizard: () -> Unit = {
                        if (activeEnabledTargetCount < 0) {
                            Toast.makeText(
                                this@MainActivity,
                                "正在读取账号与好友状态，请稍后再试",
                                Toast.LENGTH_SHORT,
                            ).show()
                        } else {
                            val freshSurvival = RomSurvivalChecker.inspect(applicationContext)
                            survivalSnapshot = freshSurvival
                            survivalRefreshNonce += 1L
                            val freshReadiness = SetupReadinessBuilder.build(
                                survivalSnapshot = freshSurvival,
                                accountStatus = currentAccount?.status ?: AccountStatus.PENDING_LOGIN,
                                enabledTargetCount = activeEnabledTargetCount,
                            )
                            val targetStep = OnboardingGatePolicy.resolveInitialStepIndex(
                                readiness = freshReadiness,
                                entryMode = OnboardingEntryMode.RESUME_INCOMPLETE,
                            )
                            if (targetStep == null) {
                                Toast.makeText(
                                    this@MainActivity,
                                    "全部初始化项已完成",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            } else {
                                onboardingEntryMode = OnboardingEntryMode.RESUME_INCOMPLETE
                                onboardingInitialStep = targetStep
                                onboardingLaunchNonce += 1L
                                showOnboardingWizard = true
                            }
                        }
                    }
                    val hasTodayAlert = currentAccount?.let {
                        hasAccountAttention(it, unknownCountsByAccount[it.id] ?: 0)
                    } ?: ((unknownCountsByAccount[activeAccountId] ?: 0) > 0)
                    val hasOtherAccountAlert = accounts.any { acc ->
                        acc.id != activeAccountId &&
                            hasAccountAttention(acc, unknownCountsByAccount[acc.id] ?: 0)
                    }

                    val urgentCategoryForActive = launchSignal
                        ?.takeIf { it.accountId == null || it.accountId == activeAccountId }
                        ?.category
                        ?.takeIf { cat -> UrgentCategory.entries.any { it.name == cat } }
                    val urgentNonceForActive = if (urgentCategoryForActive != null) {
                        launchSignal.nonce
                    } else {
                        0L
                    }

                    val openSettings: (SettingsSection?) -> Unit = { section ->
                        isFullscreenEditorOpen = false
                        navState = navState.openSettings(section)
                    }
                    val openFeedbackDirect: () -> Unit = {
                        runOrGuardUnsavedSchedule {
                            isFullscreenEditorOpen = false
                            navState = navState.openSettings(
                                section = SettingsSection.ABOUT,
                                returnToTabOnBack = true,
                            )
                        }
                    }
                    val openFeedbackWithDraft: (FeedbackPreFillDraft) -> Unit = { draft ->
                        runOrGuardUnsavedSchedule {
                            pendingFeedbackDraft = draft
                            isFullscreenEditorOpen = false
                            navState = navState.openSettings(
                                section = SettingsSection.ABOUT,
                                returnToTabOnBack = true,
                            )
                        }
                    }
                    val buildQuickDiagnosticsReportText: suspend () -> String = {
                        SettingsViewModel.buildQuickSanitizedDiagnosticsText(
                            context = applicationContext,
                            database = container.database,
                            selectorBundleStore = container.selectorBundleStore,
                            secretStore = container.secretStore,
                            diagnosticLogStore = container.diagnosticLogStore,
                            accountId = activeAccountId,
                        )
                    }

                    val reducedMotion = rememberReducedMotion()
                    var renderedSettingsSection by remember { mutableStateOf(navState.activeSettingsSection) }
                    if (navState.isSettingsOpen) {
                        renderedSettingsSection = navState.activeSettingsSection
                    }

                    val shortVersionLabel = remember {
                        formatSidebarVersionShortLabel(BuildConfig.VERSION_NAME)
                    }

                    val renderSettingsContent: @Composable () -> Unit = {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = FlameThemeTokens.palette.canvas,
                        ) {
                            SettingsRoute(
                                database = container.database,
                                selectorBundleStore = container.selectorBundleStore,
                                secretStore = container.secretStore,
                                barkNotifier = container.barkNotifier,
                                scheduleCoordinator = container.scheduleCoordinator,
                                themePreferencesStore = container.themePreferencesStore,
                                activeSection = renderedSettingsSection,
                                onSelectSection = { section ->
                                    navState = navState.openSettings(section)
                                },
                                onStartOnboardingWizard = startOnboardingWizard,
                                onOpenLoginForActiveAccount = { openLoginForAccount(activeAccountId) },
                                onOpenInspectWebViewForActiveAccount = { openInspectWebViewForAccount(activeAccountId) },
                                onOpenTargetsTab = {
                                    runOrGuardUnsavedSchedule {
                                        isFullscreenEditorOpen = false
                                        navState = navState.selectTab(MainTab.TARGETS, themePreference.displayMode)
                                    }
                                },
                                survivalRefreshNonce = survivalRefreshNonce,
                                onBack = {
                                    val (next, _) = navState.navigateBack(
                                        displayMode = themePreference.displayMode,
                                        isSplitSettingsPane = isSplitSettingsPane,
                                    )
                                    navState = next
                                },
                                backupManager = container.backupManager,
                                accountId = activeAccountId,
                                diagnosticLogStore = container.diagnosticLogStore,
                                pendingFeedbackDraft = pendingFeedbackDraft,
                                onConsumeFeedbackDraft = { nonce ->
                                    if (pendingFeedbackDraft?.nonce == nonce) {
                                        pendingFeedbackDraft = null
                                    }
                                },
                                onOpenFeedbackWithDraft = openFeedbackWithDraft,
                                appUpdateManager = container.appUpdateManager,
                                feedbackThreadManager = container.feedbackThreadManager,
                                unreadFeedbackCount = unreadFeedbackCount,
                                initialFeedbackIssueNumber = pendingFeedbackIssueNumber,
                                onConsumeInitialFeedbackIssue = { pendingFeedbackIssueNumber = null },
                                externalLeaveGuardNonce = externalScheduleLeaveGuardNonce,
                                onUnsavedScheduleGuardActiveChanged = { active ->
                                    hasUnsavedScheduleInSettings = active
                                },
                                onExternalLeaveApproved = {
                                    val nextAction = pendingGuardedLeaveAction
                                    pendingGuardedLeaveAction = null
                                    nextAction?.invoke()
                                },
                                onExternalLeaveCancelled = {
                                    pendingGuardedLeaveAction = null
                                },
                            )
                        }
                    }

                    Box(modifier = Modifier.fillMaxSize()) {
                        AdaptiveNavShell(
                            selectedTab = navState.selectedTab,
                            onSelectTab = { tab ->
                                runOrGuardUnsavedSchedule {
                                    isFullscreenEditorOpen = false
                                    navState = navState.selectTab(tab, themePreference.displayMode)
                                }
                            },
                            todayAlertBadge = hasTodayAlert,
                            hideNavigationChrome = isSimpleMode ||
                                showFullscreenSettingsOverlay ||
                                isFullscreenEditorOpen ||
                                showOnboardingWizard,
                            currentAccount = currentAccount,
                            totalAccountCount = accounts.size.coerceAtLeast(1),
                            otherAccountAlertBadge = hasOtherAccountAlert,
                            executionSummaryPillText = io.github.oinzc.flamecontractor.ui.today
                                .formatExecutionSummaryPill(executionSnapshot.summary),
                            enabledTargetCount = activeEnabledTargetCount.takeIf { it >= 0 },
                            isSettingsSelected = showEmbeddedSettings,
                            appVersionLabel = shortVersionLabel,
                            unreadFeedbackCount = unreadFeedbackCount,
                            onOpenAccountSwitcher = { showAccountManagerSheet = true },
                            onSwitchToSimpleMode = {
                                runOrGuardUnsavedSchedule {
                                    isFullscreenEditorOpen = false
                                    container.themePreferencesStore.setDisplayMode(UiDisplayMode.SIMPLE)
                                }
                            },
                            onOpenFeedback = openFeedbackDirect,
                            onOpenSettings = {
                                if (!navState.isSettingsOpen || navState.returnToTabOnBack) {
                                    openSettings(null)
                                }
                            },
                            settingsContent = if (useEmbeddedSettings) renderSettingsContent else null,
                            todayContent = {
                                val postUpgradeVersion = updateUiState.postUpgradeBannerVersion
                                Column(Modifier.fillMaxSize()) {
                                    postUpgradeVersion?.let { version ->
                                        PostUpgradeBanner(
                                            version = version,
                                            onDismiss = container.appUpdateManager::dismissPostUpgradeBanner,
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .then(
                                                if (postUpgradeVersion != null) {
                                                    Modifier.consumeWindowInsets(WindowInsets.statusBars)
                                                } else {
                                                    Modifier
                                                },
                                            ),
                                    ) {
                                        TodayRoute(
                                            container = container,
                                            onOpenTab = { targetTab ->
                                                isFullscreenEditorOpen = false
                                                navState = navState.selectTab(targetTab, themePreference.displayMode)
                                            },
                                            onOpenSettings = openSettings,
                                            onOpenFeedback = openFeedbackDirect,
                                            onOpenFeedbackWithDraft = openFeedbackWithDraft,
                                            onBuildDiagnosticsReportText = buildQuickDiagnosticsReportText,
                                            onOpenAccountSwitcher = { showAccountManagerSheet = true },
                                            otherAccountAlertBadge = hasOtherAccountAlert,
                                            setupReadiness = if (activeEnabledTargetCount >= 0) setupReadiness else null,
                                            onStartOnboardingWizard = startOnboardingWizard,
                                            initialUrgentCategory = urgentCategoryForActive,
                                            urgentSignalNonce = urgentNonceForActive,
                                            accountId = activeAccountId,
                                            displayMode = UiDisplayMode.SIMPLE,
                                            unreadFeedbackCount = unreadFeedbackCount,
                                            homeHeatmapStyle = themePreference.homeHeatmapStyle,
                                            heatmapSnapshots = heatmapSnapshots,
                                            executionSnapshot = executionSnapshot,
                                            onSelectAccount = { nextAccountId ->
                                                if (nextAccountId != activeAccountId) {
                                                    runOrGuardUnsavedSchedule {
                                                        container.activeAccountStore.selectAccount(nextAccountId)
                                                    }
                                                }
                                            },
                                            onOpenHistoryForDate = { pickedDate ->
                                                pendingHistorySelectedDateIso = pickedDate.toString()
                                                isFullscreenEditorOpen = false
                                                navState = navState.selectTab(MainTab.HISTORY, UiDisplayMode.SIMPLE)
                                            },
                                            initialReviewJobId = pendingReviewJobId,
                                            reviewSignalNonce = pendingReviewSignalNonce,
                                            onConsumeReviewSignal = {
                                                pendingReviewJobId = null
                                                pendingReviewSignalNonce = 0L
                                            },
                                        )
                                    }
                                }
                            },
                            targetsContent = {
                                TargetsRoute(
                                    database = container.database,
                                    scheduleCoordinator = container.scheduleCoordinator,
                                    onNavigateToTodayReview = {
                                        isFullscreenEditorOpen = false
                                        navState = navState.selectTab(MainTab.TODAY, themePreference.displayMode)
                                    },
                                    onOpenSettings = openSettings,
                                    onOpenFeedback = openFeedbackDirect,
                                    unreadFeedbackCount = unreadFeedbackCount,
                                    accountId = activeAccountId,
                                    imageStore = container.templateImageStore,
                                    onBack = if (isSimpleMode) {
                                        {
                                            isFullscreenEditorOpen = false
                                            navState = navState.selectTab(MainTab.TODAY, themePreference.displayMode)
                                        }
                                    } else {
                                        null
                                    },
                                )
                            },
                            templatesContent = {
                                TemplatesRoute(
                                    database = container.database,
                                    onOpenSettings = openSettings,
                                    onOpenFeedback = openFeedbackDirect,
                                    unreadFeedbackCount = unreadFeedbackCount,
                                    onEditorVisibleChanged = { visible -> isFullscreenEditorOpen = visible },
                                    accountId = activeAccountId,
                                    imageStore = container.templateImageStore,
                                    onBack = if (isSimpleMode) {
                                        {
                                            isFullscreenEditorOpen = false
                                            navState = navState.selectTab(MainTab.TODAY, themePreference.displayMode)
                                        }
                                    } else {
                                        null
                                    },
                                )
                            },
                            historyContent = {
                                val parsedPendingDate = remember(pendingHistorySelectedDateIso) {
                                    pendingHistorySelectedDateIso?.let { raw ->
                                        runCatching { LocalDate.parse(raw) }.getOrNull()
                                    }
                                }
                                HistoryRoute(
                                    database = container.database,
                                    onNavigateToTodayReview = {
                                        pendingReviewJobId = null
                                        pendingReviewSignalNonce += 1L
                                        isFullscreenEditorOpen = false
                                        navState = navState.selectTab(MainTab.TODAY, themePreference.displayMode)
                                    },
                                    onNavigateToTodayReviewJob = { jobId ->
                                        pendingReviewJobId = jobId
                                        pendingReviewSignalNonce += 1L
                                        isFullscreenEditorOpen = false
                                        navState = navState.selectTab(MainTab.TODAY, themePreference.displayMode)
                                    },
                                    onOpenSettings = openSettings,
                                    onOpenFeedback = openFeedbackDirect,
                                    unreadFeedbackCount = unreadFeedbackCount,
                                    onOpenFeedbackWithDraft = openFeedbackWithDraft,
                                    onBuildDiagnosticsReportText = buildQuickDiagnosticsReportText,
                                    accountId = activeAccountId,
                                    accountTimezone = currentAccount?.timezone,
                                    expectedBusinessDate = heatmapSnapshotsByAccount[activeAccountId]?.today,
                                    onBack = {
                                        isFullscreenEditorOpen = false
                                        navState = navState.selectTab(MainTab.TODAY, themePreference.displayMode)
                                    },
                                    initialSelectedDate = parsedPendingDate,
                                    onConsumeInitialSelectedDate = { pendingHistorySelectedDateIso = null },
                                    heatmapSnapshot = heatmapSnapshotsByAccount[activeAccountId],
                                    accountExecution = executionSnapshot.account(activeAccountId),
                                )
                            },
                        )

                        AnimatedVisibility(
                            visible = showFullscreenSettingsOverlay,
                            enter = if (reducedMotion) {
                                EnterTransition.None
                            } else {
                                fadeIn(
                                    animationSpec = tween(
                                        durationMillis = FlameMotionSpec.SUBPAGE_ENTER_MS,
                                        easing = FlameMotionSpec.easeOut,
                                    ),
                                ) + slideInHorizontally(
                                    animationSpec = tween(
                                        durationMillis = FlameMotionSpec.SUBPAGE_ENTER_MS,
                                        easing = FlameMotionSpec.easeOut,
                                    ),
                                    initialOffsetX = { it / FlameMotionSpec.SUBPAGE_SLIDE_FRACTION },
                                )
                            },
                            exit = if (reducedMotion) {
                                ExitTransition.None
                            } else {
                                fadeOut(
                                    animationSpec = tween(
                                        durationMillis = FlameMotionSpec.SUBPAGE_EXIT_MS,
                                        easing = FlameMotionSpec.easeOut,
                                    ),
                                ) + slideOutHorizontally(
                                    animationSpec = tween(
                                        durationMillis = FlameMotionSpec.SUBPAGE_EXIT_MS,
                                        easing = FlameMotionSpec.easeOut,
                                    ),
                                    targetOffsetX = { it / FlameMotionSpec.SUBPAGE_SLIDE_FRACTION },
                                )
                            },
                        ) {
                            renderSettingsContent()
                        }

                        AnimatedVisibility(
                            visible = showOnboardingWizard,
                            enter = if (reducedMotion) {
                                EnterTransition.None
                            } else {
                                fadeIn(
                                    animationSpec = tween(
                                        durationMillis = FlameMotionSpec.SUBPAGE_ENTER_MS,
                                        easing = FlameMotionSpec.easeOut,
                                    ),
                                )
                            },
                            exit = if (reducedMotion) {
                                ExitTransition.None
                            } else {
                                fadeOut(
                                    animationSpec = tween(
                                        durationMillis = FlameMotionSpec.SUBPAGE_EXIT_MS,
                                        easing = FlameMotionSpec.easeOut,
                                    ),
                                )
                            },
                        ) {
                            OnboardingWizardScreen(
                                readiness = setupReadiness,
                                activeAccountDisplayName = currentAccount?.displayName.orEmpty(),
                                initialStepIndex = onboardingInitialStep,
                                entryMode = onboardingEntryMode,
                                launchNonce = onboardingLaunchNonce,
                                onStepChanged = { stepIdx ->
                                    if (onboardingEntryMode == OnboardingEntryMode.FIRST_RUN) {
                                        container.setupOnboardingStore.setLastStepIndex(stepIdx)
                                    }
                                },
                                onRefreshSurvival = refreshSurvivalSnapshot,
                                onSetAutostartConfirmed = { confirmed ->
                                    RomSurvivalChecker.setAutostartGuidanceConfirmed(applicationContext, confirmed)
                                    refreshSurvivalSnapshot()
                                },
                                onOpenLogin = { openLoginForAccount(activeAccountId) },
                                onFinishAndOpenTargets = {
                                    container.setupOnboardingStore.markCompleted()
                                    showOnboardingWizard = false
                                    isFullscreenEditorOpen = false
                                    navState = navState.selectTab(MainTab.TARGETS, themePreference.displayMode)
                                },
                                onFinishToToday = {
                                    container.setupOnboardingStore.markCompleted()
                                    showOnboardingWizard = false
                                    isFullscreenEditorOpen = false
                                    navState = navState.selectTab(MainTab.TODAY, themePreference.displayMode)
                                },
                                onSkip = {
                                    container.setupOnboardingStore.markCompleted()
                                    showOnboardingWizard = false
                                },
                                onClose = {
                                    showOnboardingWizard = false
                                },
                                onCloseAndOpenTargets = {
                                    showOnboardingWizard = false
                                    isFullscreenEditorOpen = false
                                    navState = navState.selectTab(MainTab.TARGETS, themePreference.displayMode)
                                },
                                selectedDisplayMode = themePreference.displayMode,
                                onSelectDisplayMode = container.themePreferencesStore::setDisplayMode,
                            )
                        }
                    }

                    if (showAccountManagerSheet) {
                        val multiProfileSupported = WebViewProfileRegistry.isMultiProfileSupported()
                        AccountManagerSheet(
                            accounts = accounts,
                            activeAccountId = activeAccountId,
                            unknownCountByAccount = unknownCountsByAccount,
                            isMultiProfileSupported = multiProfileSupported,
                            accountManager = container.accountManager,
                            executionSnapshot = executionSnapshot,
                            heatmapSnapshotsByAccount = heatmapSnapshotsByAccount,
                            onCancelQueuedRequest = { targetAccountId, requestId ->
                                io.github.oinzc.flamecontractor.execution.ExecutionForegroundService
                                    .cancelQueuedRequest(applicationContext, targetAccountId, requestId)
                            },
                            onLoadAllAccountsResumePreview = {
                                AllAccountsResumeCoordinator.buildPreview(
                                    database = container.database,
                                    accounts = accounts,
                                    executionSnapshot = io.github.oinzc.flamecontractor.execution.ExecutionRuntimeBus.snapshot.value,
                                    isMultiProfileSupported = multiProfileSupported,
                                    officialSparkLitStore = container.officialSparkLitStore,
                                    schedulePreferencesStore = container.schedulePreferencesStore,
                                )
                            },
                            onDispatchAllAccountsResume = { selectedItems ->
                                val result = AllAccountsResumeCoordinator.dispatchSelected(
                                    context = applicationContext,
                                    selectedItems = selectedItems,
                                )
                                if (result.submittedRequests.isNotEmpty()) {
                                    lifecycleScope.launch {
                                        kotlinx.coroutines.delay(8_000L)
                                        val nowMs = System.currentTimeMillis()
                                        for ((acctId, reqId) in result.submittedRequests) {
                                            io.github.oinzc.flamecontractor.execution.ExecutionRuntimeBus
                                                .rejectSubmitting(acctId, reqId, "服务未响应，请重试", nowMs)
                                        }
                                    }
                                }
                                result
                            },
                            onSelectAccount = { id ->
                                if (id != activeAccountId) {
                                    showAccountManagerSheet = false
                                    runOrGuardUnsavedSchedule {
                                        container.activeAccountStore.selectAccount(id)
                                    }
                                }
                            },
                            onOpenLoginForAccount = { id -> openLoginForAccount(id) },
                            onDismiss = { showAccountManagerSheet = false },
                        )
                    }

                    if (updateUiState.showDialog && !showOnboardingWizard) {
                        AppUpdateSheet(
                            uiState = updateUiState,
                            appUpdateManager = container.appUpdateManager,
                        )
                    }
                }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        LoginReturnHelper.cancelReturnNotification(applicationContext)
        val manager = (application as FlameApplication).container.appUpdateManager
        manager.setHostForeground(true)
        lifecycleScope.launch {
            manager.onHostResumed(this@MainActivity)
        }
    }

    override fun onPause() {
        (application as FlameApplication).container.appUpdateManager.setHostForeground(false)
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        FlameStatusWidgetUpdater.requestUpdate(applicationContext)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureLaunchIntent(intent)
    }

    private fun captureLaunchIntent(intent: Intent?) {
        val accountIdExtra = intent?.getStringExtra(LocalNotifier.EXTRA_ACCOUNT_ID)
            ?.takeIf { it.isNotBlank() }
        val categoryExtra = intent?.getStringExtra(LocalNotifier.EXTRA_URGENT_CATEGORY)
            ?.takeIf { it.isNotBlank() }
        val issueNumberExtra = intent?.getIntExtra(LocalNotifier.EXTRA_FEEDBACK_ISSUE_NUMBER, -1)
            ?.takeIf { it > 0 }
        if (accountIdExtra == null && categoryExtra == null && issueNumberExtra == null) return

        signalCounter += 1L
        pendingLaunchSignal = LaunchIntentSignal(
            accountId = accountIdExtra,
            category = categoryExtra,
            feedbackIssueNumber = issueNumberExtra,
            nonce = signalCounter,
        )
    }

}

@Composable
private fun PostUpgradeBanner(version: String, onDismiss: () -> Unit) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val label = formatSidebarVersionShortLabel(version)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.canvas)
            .statusBarsPadding()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 2.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = semantics.healthyContainer,
            border = BorderStroke(1.dp, semantics.healthy.copy(alpha = 0.25f)),
            shape = RoundedCornerShape(14.dp),
        ) {
            Row(
                modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.CheckCircle,
                    contentDescription = null,
                    tint = semantics.healthy,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "已升级至 $label，全部定时续火闹钟已自动恢复",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = semantics.onHealthyContainer,
                )
                TextButton(onClick = onDismiss) {
                    Text(
                        text = "关闭",
                        color = semantics.healthy,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

private fun formatSidebarVersionShortLabel(rawVersionName: String): String {
    val core = rawVersionName.trim()
        .removePrefix("v")
        .removePrefix("V")
        .substringBefore('-')
        .trim()
    return if (core.isEmpty()) "" else "v$core"
}

internal fun shouldDismissOnboardingForLaunchIntent(
    showOnboardingWizard: Boolean,
    entryMode: OnboardingEntryMode,
    category: String?,
    hasAccountTarget: Boolean,
    feedbackIssueNumber: Int?,
): Boolean {
    if (!showOnboardingWizard) return false
    val cleanCategory = category?.trim()?.takeIf { it.isNotEmpty() }
    val hasExplicitTarget = cleanCategory != null || hasAccountTarget || feedbackIssueNumber != null
    return when (entryMode) {
        OnboardingEntryMode.RESUME_INCOMPLETE -> hasExplicitTarget
        OnboardingEntryMode.FIRST_RUN -> hasExplicitTarget
    }
}
