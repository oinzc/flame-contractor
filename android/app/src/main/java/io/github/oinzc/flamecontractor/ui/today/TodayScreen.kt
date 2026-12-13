package io.github.oinzc.flamecontractor.ui.today

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Feedback
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.oinzc.flamecontractor.app.AppContainer
import io.github.oinzc.flamecontractor.core.notify.UrgentCategory
import io.github.oinzc.flamecontractor.core.support.FeedbackKind
import io.github.oinzc.flamecontractor.core.support.FeedbackPreFillDraft
import io.github.oinzc.flamecontractor.core.theme.HomeHeatmapStyle
import io.github.oinzc.flamecontractor.core.theme.UiDisplayMode
import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.data.db.AttemptStatus
import io.github.oinzc.flamecontractor.data.db.DEFAULT_ACCOUNT_ID
import io.github.oinzc.flamecontractor.data.db.FailureClass
import io.github.oinzc.flamecontractor.data.db.JobStatus
import io.github.oinzc.flamecontractor.data.db.SendAttemptEntity
import io.github.oinzc.flamecontractor.domain.AccountHeatmapSnapshot
import io.github.oinzc.flamecontractor.domain.SendGuard
import io.github.oinzc.flamecontractor.execution.ExecutionLiveState
import io.github.oinzc.flamecontractor.execution.ExecutionSnapshot
import io.github.oinzc.flamecontractor.execution.LoginWebViewActivity
import io.github.oinzc.flamecontractor.scheduler.DailySchedulePlanner
import io.github.oinzc.flamecontractor.ui.components.DiagnosticScreenshotCard
import io.github.oinzc.flamecontractor.ui.components.FLAME_TWO_PANE_CONTENT_MIN_WIDTH
import io.github.oinzc.flamecontractor.ui.components.FlameAlertStrip
import io.github.oinzc.flamecontractor.ui.components.FlameBentoCard
import io.github.oinzc.flamecontractor.ui.components.FlameCard
import io.github.oinzc.flamecontractor.ui.components.FlameDisplayModeToggle
import io.github.oinzc.flamecontractor.ui.components.FlameEmptyStateCard
import io.github.oinzc.flamecontractor.ui.components.FlameFeedbackTopButton
import io.github.oinzc.flamecontractor.ui.components.FlameFormFactor
import io.github.oinzc.flamecontractor.ui.components.FlameGroupedSection
import io.github.oinzc.flamecontractor.ui.components.FlameIconButton
import io.github.oinzc.flamecontractor.ui.components.FlameListRow
import io.github.oinzc.flamecontractor.ui.components.FlameMiniTag
import io.github.oinzc.flamecontractor.ui.components.FlameModalSheet
import io.github.oinzc.flamecontractor.ui.components.FlameMotionSpec
import io.github.oinzc.flamecontractor.ui.components.FlameNavChromeKind
import io.github.oinzc.flamecontractor.ui.components.FlameRowAvatar
import io.github.oinzc.flamecontractor.ui.components.FlameSheetActionRow
import io.github.oinzc.flamecontractor.ui.components.FlameStatusPill
import io.github.oinzc.flamecontractor.ui.components.FlameTone
import io.github.oinzc.flamecontractor.ui.components.FlameTopBar
import io.github.oinzc.flamecontractor.ui.components.LocalFlameChromeHandlesGlobalNav
import io.github.oinzc.flamecontractor.ui.components.LocalFlameWindowLayout
import io.github.oinzc.flamecontractor.ui.components.TopMultiAccountMatrixPill
import io.github.oinzc.flamecontractor.ui.components.flameContentBottomPadding
import io.github.oinzc.flamecontractor.ui.components.flameDockBottomPadding
import io.github.oinzc.flamecontractor.ui.components.flamePressScale
import io.github.oinzc.flamecontractor.ui.components.performFlameLightTick
import io.github.oinzc.flamecontractor.ui.components.rememberReducedMotion
import io.github.oinzc.flamecontractor.ui.components.resolveFlameToneColors
import io.github.oinzc.flamecontractor.ui.setup.SetupReadinessSnapshot
import io.github.oinzc.flamecontractor.ui.shell.MainTab
import io.github.oinzc.flamecontractor.ui.shell.SettingsSection
import io.github.oinzc.flamecontractor.ui.shell.accountStatusStyle
import io.github.oinzc.flamecontractor.ui.shell.accountStatusTone
import io.github.oinzc.flamecontractor.ui.theme.FlameThemeTokens
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.LiquidGlassButtonGroup
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.LiquidGlassGroupDivider
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.liquidCrystalSurface
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.liquidFocusRing
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.LiquidGlassSlideToConfirm
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun TodayRoute(
    container: AppContainer,
    onOpenTab: (MainTab) -> Unit,
    onOpenSettings: (SettingsSection?) -> Unit = {},
    onOpenFeedback: () -> Unit = { onOpenSettings(SettingsSection.ABOUT) },
    onOpenFeedbackWithDraft: (FeedbackPreFillDraft) -> Unit = { onOpenFeedback() },
    onBuildDiagnosticsReportText: (suspend () -> String)? = null,
    onOpenAccountSwitcher: () -> Unit = {},
    otherAccountAlertBadge: Boolean = false,
    setupReadiness: SetupReadinessSnapshot? = null,
    onStartOnboardingWizard: () -> Unit = {},
    initialUrgentCategory: String? = null,
    modifier: Modifier = Modifier,
    urgentSignalNonce: Long = 0L,
    accountId: String = DEFAULT_ACCOUNT_ID,
    @Suppress("UNUSED_PARAMETER") displayMode: UiDisplayMode = UiDisplayMode.SIMPLE,
    unreadFeedbackCount: Int = 0,
    onSwitchToStandardMode: () -> Unit = {},
    @Suppress("UNUSED_PARAMETER") onSwitchToSimpleMode: () -> Unit = {},
    homeHeatmapStyle: HomeHeatmapStyle = HomeHeatmapStyle.CURRENT_ACCOUNT_GRID,
    heatmapSnapshots: List<AccountHeatmapSnapshot> = emptyList(),
    executionSnapshot: ExecutionSnapshot = ExecutionSnapshot(),
    onSelectAccount: (String) -> Unit = {},
    onOpenHistoryForDate: (java.time.LocalDate) -> Unit = { onOpenTab(MainTab.HISTORY) },
    initialReviewJobId: String? = null,
    reviewSignalNonce: Long = 0L,
    onConsumeReviewSignal: () -> Unit = {},
) {
    androidx.compose.runtime.key(accountId) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()
    val viewModel: TodayViewModel = viewModel(
        key = "today_$accountId",
        factory = TodayViewModel.factory(container = container, accountId = accountId),
    )
    val uiState by viewModel.uiState.collectAsState()
    val isRenderedAccountMatched = uiState.account?.id == accountId
    val snackbarHostState = remember { SnackbarHostState() }

    val loginLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        viewModel.refreshBusinessDate()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshBusinessDate()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(initialUrgentCategory, urgentSignalNonce) {
        if (!initialUrgentCategory.isNullOrBlank()) {
            viewModel.handleUrgentCategory(initialUrgentCategory, urgentSignalNonce)
        }
    }

    LaunchedEffect(reviewSignalNonce, initialReviewJobId) {
        if (reviewSignalNonce > 0L) {
            viewModel.openUnknownReview(initialReviewJobId)
            onConsumeReviewSignal()
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is TodayUiEffect.OpenLogin -> {
                    val intent = LoginWebViewActivity.createIntent(
                        context = context,
                        mode = effect.mode,
                        accountId = effect.accountId,
                    )
                    loginLauncher.launch(intent)
                }

                is TodayUiEffect.ShowSnackbar -> {
                    snackbarHostState.showSnackbar(effect.message)
                }
            }
        }
    }

    val handleCopyDiagnosticsLog: (() -> Unit)? = onBuildDiagnosticsReportText?.let { builder ->
        {
            coroutineScope.launch {
                try {
                    val reportText = builder()
                    val copied = copyTodayDiagnosticsToClipboard(context, reportText)
                    snackbarHostState.showSnackbar(
                        if (copied) {
                            "已复制脱敏诊断日志，可直接发给维护者或在反馈中粘贴"
                        } else {
                            "复制剪贴板失败，请稍后重试"
                        },
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    snackbarHostState.showSnackbar("生成诊断日志失败，请稍后重试")
                }
            }
        }
    }

    val handleFeedbackIssue: (String, String) -> Unit = { title, content ->
        onOpenFeedbackWithDraft(
            FeedbackPreFillDraft(
                kind = FeedbackKind.BUG,
                title = title,
                content = content,
                attachDiagnosticLog = true,
                nonce = System.currentTimeMillis(),
            ),
        )
    }

    val palette = FlameThemeTokens.palette

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .background(palette.canvas),
        containerColor = palette.canvas,
        contentColor = palette.ink,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TodayPersistentTopBar(
                account = uiState.account,
                activeAccountId = accountId,
                businessDate = uiState.businessDate,
                homeHeatmapStyle = homeHeatmapStyle,
                heatmapSnapshots = heatmapSnapshots,
                executionSnapshot = executionSnapshot,
                otherAccountAlertBadge = otherAccountAlertBadge,
                setupReadiness = setupReadiness,
                summaryPillText = uiState.multiAccountSummaryPillText,
                hasRunningSummary = uiState.executionSummary.runningAccountCount > 0,
                onOpenAccountSwitcher = onOpenAccountSwitcher,
                onOpenFeedback = onOpenFeedback,
                unreadFeedbackCount = unreadFeedbackCount,
                onOpenSettings = { onOpenSettings(null) },
            )
        },
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = 12.dp),
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            SimpleTodayScreen(
                state = uiState,
                snackbarHostState = snackbarHostState,
                onReloginClick = viewModel::onReloginClick,
                onDismissReloginChoice = viewModel::dismissReloginChoiceDialog,
                onChoosePreserveSessionLogin = viewModel::chooseReloginPreserveSession,
                onChooseClearAndRelogin = viewModel::chooseReloginClearAndRelogin,
                onOpenUnknownReview = { jobId -> viewModel.openUnknownReview(jobId) },
                onDismissUnknownReview = viewModel::dismissUnknownReview,
                onResolveUnknownAsSucceeded = viewModel::resolveUnknownAsSucceeded,
                onResolveUnknownAsCancelled = viewModel::resolveUnknownAsCancelled,
                onOpenCooldownDetail = viewModel::openCooldownDetail,
                onDismissCooldownDetail = viewModel::dismissCooldownDetail,
                onClearCooldown = viewModel::clearCooldown,
                onDismissDomBrokenDialog = viewModel::dismissDomBrokenDialog,
                onDismissUrgentAuthPrompt = viewModel::dismissUrgentAuthPrompt,
                onConfirmUrgentAuthPrompt = viewModel::confirmUrgentAuthPrompt,
                onTriggerForceAllBatch = {
                    if (isRenderedAccountMatched) viewModel.onTriggerForceAllBatchClick()
                },
                onConfirmForceAllBatch = {
                    if (isRenderedAccountMatched) viewModel.confirmForceAllBatch()
                },
                onDismissForceAllConfirm = viewModel::dismissForceAllConfirmDialog,
                onTriggerManualBatch = {
                    if (isRenderedAccountMatched) viewModel.onTriggerManualBatchClick()
                },
                onCancelQueuedRequest = { reqId ->
                    if (isRenderedAccountMatched) viewModel.onCancelQueuedRequest(reqId)
                },
                onDismissManualBatchFeedback = viewModel::dismissManualBatchFeedback,
                onOpenTab = onOpenTab,
                onOpenSettings = onOpenSettings,
                onOpenFeedback = onOpenFeedback,
                unreadFeedbackCount = unreadFeedbackCount,
                onBindDefaultTemplateToUnbound = viewModel::bindDefaultTemplateToUnboundTargets,
                onCopyDiagnosticsLog = handleCopyDiagnosticsLog,
                onFeedbackIssue = handleFeedbackIssue,
                onOpenAccountSwitcher = onOpenAccountSwitcher,
                onSwitchToStandardMode = onSwitchToStandardMode,
                otherAccountAlertBadge = otherAccountAlertBadge,
                setupReadiness = setupReadiness,
                resolveJobScreenshotFile = { jobId ->
                    container.diagnosticScreenshotStore.resolveJobLatestFile(jobId)
                },
                showTopBar = false,
                showSnackbarHost = false,
                homeHeatmapStyle = homeHeatmapStyle,
                heatmapSnapshots = heatmapSnapshots,
                executionSnapshot = executionSnapshot,
                onSelectAccount = onSelectAccount,
                onOpenHistoryForDate = onOpenHistoryForDate,
            )
        }
    }
    }
}

@Composable
private fun TodayPersistentTopBar(
    account: AccountEntity?,
    activeAccountId: String,
    businessDate: String,
    homeHeatmapStyle: HomeHeatmapStyle,
    heatmapSnapshots: List<AccountHeatmapSnapshot>,
    executionSnapshot: ExecutionSnapshot,
    otherAccountAlertBadge: Boolean,
    setupReadiness: SetupReadinessSnapshot? = null,
    summaryPillText: String? = null,
    hasRunningSummary: Boolean = false,
    onOpenAccountSwitcher: () -> Unit,
    onOpenFeedback: () -> Unit,
    onOpenSettings: () -> Unit,
    unreadFeedbackCount: Int = 0,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val heatmap = FlameThemeTokens.heatmapColors
    val haptics = LocalHapticFeedback.current
    val layout = LocalFlameWindowLayout.current
    val formFactor = layout.formFactor
    val isShortLandscape = formFactor == FlameFormFactor.COMPACT_HEIGHT_LANDSCAPE
    val useDeduplicatedMultiRowHeader =
        homeHeatmapStyle == HomeHeatmapStyle.MULTI_ACCOUNT_ROWS && heatmapSnapshots.size >= 2
    val horizontalPadding = when (formFactor) {
        FlameFormFactor.COMPACT_PORTRAIT -> 20.dp
        FlameFormFactor.COMPACT_HEIGHT_LANDSCAPE -> 28.dp
        FlameFormFactor.TABLET_PORTRAIT,
        FlameFormFactor.TABLET_LANDSCAPE,
        -> 28.dp
    }
    val verticalPadding = when (formFactor) {
        FlameFormFactor.COMPACT_PORTRAIT -> 8.dp
        FlameFormFactor.COMPACT_HEIGHT_LANDSCAPE -> 4.dp
        FlameFormFactor.TABLET_PORTRAIT,
        FlameFormFactor.TABLET_LANDSCAPE,
        -> 12.dp
    }

    val runCount = executionSnapshot.summary.runningAccountCount
    val queuedCount = executionSnapshot.summary.queuedTaskCount
    val activeRunning = executionSnapshot.account(activeAccountId).isRunning
    val anyAccountAlert = otherAccountAlertBadge || heatmapSnapshots.any { it.hasAttention }
    val shortDateText = businessDate.takeIf { it.length >= 10 }?.substring(5, 10) ?: businessDate
    val setupPendingCount = setupReadiness
        ?.takeIf { !it.allCompleted }
        ?.let { (it.totalCount - it.completedCount).coerceAtLeast(1) }
        ?: 0
    val setupRequiredPending = setupReadiness?.let { !it.allCompleted && !it.allRequiredCompleted } == true
    val iconTint = palette.inkSecondary.copy(alpha = 0.78f)
    val iconButtonSize = if (isShortLandscape) 34.dp else 36.dp

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.canvas)
            .statusBarsPadding()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = horizontalPadding, vertical = verticalPadding)
            .heightIn(min = if (isShortLandscape) 38.dp else 42.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (useDeduplicatedMultiRowHeader) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Text(
                    text = "今日",
                    style = if (isShortLandscape) {
                        MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                    } else {
                        MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold)
                    },
                    color = palette.ink,
                    maxLines = 1,
                    softWrap = false,
                )
                if (runCount > 0 || queuedCount > 0) {
                    val busyLabel = buildString {
                        if (runCount > 0) append("$runCount 执行")
                        if (runCount > 0 && queuedCount > 0) append(" · ")
                        if (queuedCount > 0) append("$queuedCount 排队")
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(5.5.dp)
                                .clip(CircleShape)
                                .background(if (runCount > 0) heatmap.accent else palette.inkTertiary),
                        )
                        Text(
                            text = busyLabel,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.Medium,
                                fontFeatureSettings = "tnum",
                            ),
                            color = if (runCount > 0) heatmap.accent else palette.inkSecondary,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                } else if (shortDateText.isNotBlank()) {
                    Text(
                        text = shortDateText,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFeatureSettings = "tnum",
                        ),
                        color = palette.inkTertiary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            val manageInteraction = remember { MutableInteractionSource() }
            Box {
                Box(
                    modifier = Modifier
                        .flamePressScale(interactionSource = manageInteraction)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(
                            interactionSource = manageInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = {
                                haptics.performFlameLightTick()
                                onOpenAccountSwitcher()
                            },
                        )
                        .heightIn(min = iconButtonSize)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .semantics {
                            role = Role.Button
                            contentDescription = if (anyAccountAlert) "管理多账号，有账号待处理" else "管理多账号"
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "管理",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = palette.inkSecondary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                if (anyAccountAlert) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = (-4).dp, y = 6.dp)
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(semantics.danger),
                    )
                }
            }
        } else {
            val switcherInteraction = remember { MutableInteractionSource() }
            val statusStyle = accountStatusStyle(account?.status ?: AccountStatus.PENDING_LOGIN)
            val displayName = account?.displayName?.takeIf { it.isNotBlank() } ?: "默认抖音号"
            val dotColor = if (activeRunning) heatmap.accent else statusStyle.dotColor

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                val isDark = FlameThemeTokens.isDark
                val accountPillShape = RoundedCornerShape(999.dp)
                Row(
                    modifier = Modifier
                        .flamePressScale(interactionSource = switcherInteraction)
                        .liquidCrystalSurface(
                            shape = accountPillShape,
                            isDark = isDark,
                            baseColor = if (isDark) Color(0xFF151923) else Color(0xFFFFFFFF),
                            elevated = true,
                            shadowElevation = if (isDark) 0.dp else 4.dp,
                        )
                        .liquidFocusRing(interactionSource = switcherInteraction, shape = accountPillShape, isDark = isDark)
                        .clickable(
                            interactionSource = switcherInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = {
                                haptics.performFlameLightTick()
                                onOpenAccountSwitcher()
                            },
                        )
                        .heightIn(min = if (isShortLandscape) 34.dp else 40.dp)
                        .padding(start = 13.dp, end = 10.dp, top = 6.dp, bottom = 6.dp)
                        .semantics {
                            role = Role.Button
                            contentDescription = "当前账号 $displayName，点击切换或管理"
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = palette.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 180.dp),
                    )
                    Icon(
                        imageVector = Icons.Outlined.KeyboardArrowDown,
                        contentDescription = null,
                        tint = palette.inkSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            if (heatmapSnapshots.size >= 2) {
                TopMultiAccountMatrixPill(
                    snapshots = heatmapSnapshots,
                    activeAccountId = activeAccountId,
                    executionSnapshot = executionSnapshot,
                    onClick = onOpenAccountSwitcher,
                    compact = isShortLandscape,
                )
            } else if (!summaryPillText.isNullOrBlank()) {
                val pillInteraction = remember { MutableInteractionSource() }
                val isDark = FlameThemeTokens.isDark
                val summaryShape = RoundedCornerShape(999.dp)
                Row(
                    modifier = Modifier
                        .flamePressScale(interactionSource = pillInteraction)
                        .liquidCrystalSurface(
                            shape = summaryShape,
                            isDark = isDark,
                            baseColor = if (isDark) Color(0xFF151923) else Color(0xFFFFFFFF),
                            elevated = true,
                            accentBorder = if (hasRunningSummary) heatmap.accent.copy(alpha = 0.48f) else null,
                            shadowElevation = if (isDark) 0.dp else 3.dp,
                        )
                        .liquidFocusRing(interactionSource = pillInteraction, shape = summaryShape, isDark = isDark)
                        .clickable(
                            interactionSource = pillInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = {
                                haptics.performFlameLightTick()
                                onOpenAccountSwitcher()
                            },
                        )
                        .heightIn(min = if (isShortLandscape) 34.dp else 40.dp)
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .semantics {
                            role = Role.Button
                            contentDescription = "多账号执行状态：$summaryPillText，点击查看详情"
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(if (hasRunningSummary) heatmap.accent else palette.inkTertiary),
                    )
                    Text(
                        text = summaryPillText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (hasRunningSummary) heatmap.accent else palette.inkSecondary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        // 统一悬浮液态玻璃胶囊组（对标 liquidglass.onemorethink.dev GlassButtonGroup：反馈 | 设置）
        val feedbackInteraction = remember { MutableInteractionSource() }
        val settingsInteraction = remember { MutableInteractionSource() }
        val normalizedUnread = unreadFeedbackCount.coerceAtLeast(0)
        val groupButtonSize = if (isShortLandscape) 34.dp else 38.dp
        LiquidGlassButtonGroup(
            height = if (isShortLandscape) 36.dp else 42.dp,
            horizontalPadding = 3.dp,
        ) {
            Box {
                Box(
                    modifier = Modifier
                        .flamePressScale(interactionSource = feedbackInteraction)
                        .size(groupButtonSize)
                        .clip(CircleShape)
                        .liquidFocusRing(interactionSource = feedbackInteraction, shape = CircleShape)
                        .clickable(
                            interactionSource = feedbackInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = {
                                haptics.performFlameLightTick()
                                onOpenFeedback()
                            },
                        )
                        .semantics {
                            role = Role.Button
                            contentDescription = if (normalizedUnread > 0) {
                                "问题反馈，有 $normalizedUnread 条新回复"
                            } else {
                                "问题反馈"
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Feedback,
                        contentDescription = null,
                        tint = if (normalizedUnread > 0) heatmap.accent else palette.ink,
                        modifier = Modifier.size(18.dp),
                    )
                }
                if (normalizedUnread > 0) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = (-6).dp, y = 6.dp)
                            .size(6.5.dp)
                            .clip(CircleShape)
                            .background(heatmap.accent)
                            .border(1.dp, palette.canvas, CircleShape),
                    )
                }
            }

            LiquidGlassGroupDivider(height = 18.dp)

            Box {
                Box(
                    modifier = Modifier
                        .flamePressScale(interactionSource = settingsInteraction)
                        .size(groupButtonSize)
                        .clip(CircleShape)
                        .liquidFocusRing(interactionSource = settingsInteraction, shape = CircleShape)
                        .clickable(
                            interactionSource = settingsInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = {
                                haptics.performFlameLightTick()
                                onOpenSettings()
                            },
                        )
                        .semantics {
                            role = Role.Button
                            contentDescription = if (setupPendingCount > 0) {
                                "设置与主题，还有 $setupPendingCount 项初始化待补齐"
                            } else {
                                "设置与主题"
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = null,
                        tint = palette.ink,
                        modifier = Modifier.size(19.dp),
                    )
                }
                if (setupPendingCount > 0) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = (-6).dp, y = 6.dp)
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(if (setupRequiredPending) semantics.warning else palette.inkTertiary)
                            .border(1.dp, palette.canvas, CircleShape),
                    )
                }
            }
        }
    }
}

@Composable
fun TodayScreen(
    state: TodayUiState,
    snackbarHostState: SnackbarHostState,
    onReloginClick: () -> Unit,
    onDismissReloginChoice: () -> Unit,
    onChoosePreserveSessionLogin: () -> Unit,
    onChooseClearAndRelogin: () -> Unit,
    onOpenUnknownReview: (String?) -> Unit,
    onDismissUnknownReview: () -> Unit,
    onResolveUnknownAsSucceeded: (String) -> Unit,
    onResolveUnknownAsCancelled: (String) -> Unit,
    onOpenCooldownDetail: () -> Unit,
    onDismissCooldownDetail: () -> Unit,
    onClearCooldown: () -> Unit,
    onDismissDomBrokenDialog: () -> Unit,
    onDismissUrgentAuthPrompt: () -> Unit,
    onConfirmUrgentAuthPrompt: () -> Unit,
    onTriggerForceAllBatch: () -> Unit = {},
    onConfirmForceAllBatch: () -> Unit = {},
    onDismissForceAllConfirm: () -> Unit = {},
    onTriggerManualBatch: () -> Unit,
    onCancelQueuedRequest: (String) -> Unit = {},
    onDismissManualBatchFeedback: () -> Unit,
    onToggleJobExpanded: (String) -> Unit,
    onOpenTab: (MainTab) -> Unit,
    onOpenSettings: (SettingsSection?) -> Unit = {},
    onOpenFeedback: () -> Unit = { onOpenSettings(SettingsSection.ABOUT) },
    unreadFeedbackCount: Int = 0,
    onBindDefaultTemplateToUnbound: () -> Unit = {},
    onCopyDiagnosticsLog: (() -> Unit)? = null,
    onFeedbackIssue: ((title: String, content: String) -> Unit)? = null,
    onOpenAccountSwitcher: () -> Unit = {},
    onSwitchToSimpleMode: () -> Unit = {},
    otherAccountAlertBadge: Boolean = false,
    setupReadiness: SetupReadinessSnapshot? = null,
    onStartOnboardingWizard: () -> Unit = {},
    resolveJobScreenshotFile: (String) -> File? = { null },
    resolveAttemptScreenshotFile: (String) -> File? = { null },
    showTopBar: Boolean = true,
    showSnackbarHost: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val palette = FlameThemeTokens.palette
    val layout = LocalFlameWindowLayout.current
    val chromeHandlesGlobalNav = LocalFlameChromeHandlesGlobalNav.current
    val dockBottomClearance = flameDockBottomPadding()
    val contentBottomPadding = flameContentBottomPadding(layout.hasBottomFloatingDock)
    var timelineJobId by remember { mutableStateOf<String?>(null) }
    var recentFilter by remember { mutableStateOf(TodayRecentFilter.ALL) }

    val openJobTimeline: (RecentJobItem) -> Unit = { item ->
        timelineJobId = item.job.id
        if (!item.expanded) {
            onToggleJobExpanded(item.job.id)
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(palette.canvas),
    ) {
        val useTwoPane = maxWidth >= FLAME_TWO_PANE_CONTENT_MIN_WIDTH
        val isTabletPortrait = !useTwoPane && layout.formFactor == FlameFormFactor.TABLET_PORTRAIT
        val fixTabletPortraitPane = isTabletPortrait && maxHeight >= 780.dp
        val compactFeedbackButton = maxWidth < 370.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = palette.canvas,
            contentColor = palette.ink,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                if (showTopBar) {
                    if (!chromeHandlesGlobalNav) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier.weight(1f),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                TodayAccountSwitcherPill(
                                    account = state.account,
                                    otherAccountAlertBadge = otherAccountAlertBadge,
                                    onClick = onOpenAccountSwitcher,
                                )
                            }
                            FlameDisplayModeToggle(
                                mode = UiDisplayMode.STANDARD,
                                compact = true,
                                onSelectMode = { next ->
                                    if (next == UiDisplayMode.SIMPLE) {
                                        onSwitchToSimpleMode()
                                    }
                                },
                            )
                            FlameFeedbackTopButton(
                                onClick = onOpenFeedback,
                                compact = true,
                                unreadCount = unreadFeedbackCount,
                            )
                            FlameIconButton(
                                icon = Icons.Outlined.Settings,
                                contentDescription = "设置与维护",
                                onClick = { onOpenSettings(null) },
                            )
                        }
                    } else {
                        FlameTopBar(
                            title = "今日",
                            subtitle = state.businessDate.takeIf { it.isNotBlank() },
                        ) {
                            FlameDisplayModeToggle(
                                mode = UiDisplayMode.STANDARD,
                                compact = layout.isShortLandscape,
                                onSelectMode = { next ->
                                    if (next == UiDisplayMode.SIMPLE) {
                                        onSwitchToSimpleMode()
                                    }
                                },
                            )
                        }
                    }
                }
            },
            snackbarHost = {
                if (showSnackbarHost) {
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier.padding(
                            bottom = if (layout.hasBottomFloatingDock) dockBottomClearance - 12.dp else 16.dp,
                        ),
                    )
                }
            },
        ) { innerPadding ->
            when {
                useTwoPane -> {
                    val leftWeight = if (layout.isShortLandscape) 0.45f else 0.44f
                    val rightWeight = if (layout.isShortLandscape) 0.55f else 0.56f
                    val paneGap = if (layout.isShortLandscape) 14.dp else 20.dp
                    val hasUrgentAlert = state.unknownReviewJobs.isNotEmpty() ||
                        state.account?.status in setOf(
                            AccountStatus.COOLDOWN,
                            AccountStatus.DOM_BROKEN,
                            AccountStatus.VERIFICATION_REQUIRED,
                            AccountStatus.AUTH_EXPIRED,
                        )

                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .padding(horizontal = layout.horizontalGutter)
                            .navigationBarsPadding(),
                        horizontalArrangement = Arrangement.spacedBy(paneGap),
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(leftWeight)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState())
                                .padding(top = 4.dp, bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            TodayOverviewColumn(
                                state = state,
                                setupReadiness = setupReadiness,
                                showBentoRow = true,
                                alertStripsFirst = hasUrgentAlert,
                                showScheduleReadinessCard = true,
                                onStartOnboardingWizard = onStartOnboardingWizard,
                                onReloginClick = onReloginClick,
                                onOpenAccountSwitcher = onOpenAccountSwitcher,
                                onOpenUnknownReview = onOpenUnknownReview,
                                onOpenCooldownDetail = onOpenCooldownDetail,
                                onTriggerForceAllBatch = onTriggerForceAllBatch,
                                onTriggerManualBatch = onTriggerManualBatch,
                                onCancelQueuedRequest = onCancelQueuedRequest,
                                onCopyDiagnosticsLog = onCopyDiagnosticsLog,
                                onFeedbackIssue = onFeedbackIssue,
                                onOpenTab = onOpenTab,
                                onOpenSettings = onOpenSettings,
                                onBindDefaultTemplateToUnbound = onBindDefaultTemplateToUnbound,
                            )
                        }

                        TodayRecentJobsPane(
                            sectionTitle = state.recentJobsSectionTitle,
                            businessDate = state.businessDate,
                            recentJobs = state.recentJobs,
                            selectedFilter = recentFilter,
                            onSelectFilter = { recentFilter = it },
                            onOpenJobTimeline = openJobTimeline,
                            onOpenUnknownReview = onOpenUnknownReview,
                            onScanTargets = { onOpenTab(MainTab.TARGETS) },
                            modifier = Modifier
                                .weight(rightWeight)
                                .fillMaxHeight()
                                .padding(top = 4.dp, bottom = 16.dp),
                        )
                    }
                }

                fixTabletPortraitPane -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .padding(horizontal = layout.horizontalGutter)
                            .navigationBarsPadding(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        TodayOverviewColumn(
                            state = state,
                            setupReadiness = setupReadiness,
                            showBentoRow = false,
                            alertStripsFirst = false,
                            showScheduleReadinessCard = false,
                            onStartOnboardingWizard = onStartOnboardingWizard,
                            onReloginClick = onReloginClick,
                            onOpenAccountSwitcher = onOpenAccountSwitcher,
                            onOpenUnknownReview = onOpenUnknownReview,
                            onOpenCooldownDetail = onOpenCooldownDetail,
                            onTriggerForceAllBatch = onTriggerForceAllBatch,
                            onTriggerManualBatch = onTriggerManualBatch,
                            onCancelQueuedRequest = onCancelQueuedRequest,
                            onCopyDiagnosticsLog = onCopyDiagnosticsLog,
                            onFeedbackIssue = onFeedbackIssue,
                            onOpenTab = onOpenTab,
                            onOpenSettings = onOpenSettings,
                            onBindDefaultTemplateToUnbound = onBindDefaultTemplateToUnbound,
                        )

                        TodayTabletPortraitBentoRow(
                            state = state,
                            setupReadiness = setupReadiness,
                            onOpenTargets = { onOpenTab(MainTab.TARGETS) },
                            onOpenScheduleOrSurvival = {
                                if (setupReadiness != null && !setupReadiness.allCompleted) {
                                    onOpenSettings(SettingsSection.SURVIVAL)
                                } else {
                                    onOpenSettings(SettingsSection.SCHEDULE)
                                }
                            },
                        )

                        TodayRecentJobsPane(
                            sectionTitle = state.recentJobsSectionTitle,
                            businessDate = state.businessDate,
                            recentJobs = state.recentJobs,
                            selectedFilter = recentFilter,
                            onSelectFilter = { recentFilter = it },
                            onOpenJobTimeline = openJobTimeline,
                            onOpenUnknownReview = onOpenUnknownReview,
                            onScanTargets = { onOpenTab(MainTab.TARGETS) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .padding(bottom = 16.dp),
                        )
                    }
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                        contentPadding = PaddingValues(
                            start = layout.horizontalGutter,
                            end = layout.horizontalGutter,
                            top = 4.dp,
                            bottom = contentBottomPadding,
                        ),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        item(key = "overview_section") {
                            TodayOverviewColumn(
                                state = state,
                                setupReadiness = setupReadiness,
                                showBentoRow = !isTabletPortrait,
                                alertStripsFirst = false,
                                showScheduleReadinessCard = false,
                                onStartOnboardingWizard = onStartOnboardingWizard,
                                onReloginClick = onReloginClick,
                                onOpenAccountSwitcher = onOpenAccountSwitcher,
                                onOpenUnknownReview = onOpenUnknownReview,
                                onOpenCooldownDetail = onOpenCooldownDetail,
                                onTriggerForceAllBatch = onTriggerForceAllBatch,
                                onTriggerManualBatch = onTriggerManualBatch,
                                onCancelQueuedRequest = onCancelQueuedRequest,
                                onCopyDiagnosticsLog = onCopyDiagnosticsLog,
                                onFeedbackIssue = onFeedbackIssue,
                                onOpenTab = onOpenTab,
                                onOpenSettings = onOpenSettings,
                                onBindDefaultTemplateToUnbound = onBindDefaultTemplateToUnbound,
                            )
                        }

                        if (isTabletPortrait) {
                            item(key = "tablet_portrait_bento") {
                                TodayTabletPortraitBentoRow(
                                    state = state,
                                    setupReadiness = setupReadiness,
                                    onOpenTargets = { onOpenTab(MainTab.TARGETS) },
                                    onOpenScheduleOrSurvival = {
                                        if (setupReadiness != null && !setupReadiness.allCompleted) {
                                            onOpenSettings(SettingsSection.SURVIVAL)
                                        } else {
                                            onOpenSettings(SettingsSection.SCHEDULE)
                                        }
                                    },
                                )
                            }
                        }

                        item(key = "recent_jobs_section") {
                            TodayRecentJobsSection(
                                sectionTitle = state.recentJobsSectionTitle,
                                businessDate = state.businessDate,
                                recentJobs = state.recentJobs,
                                onOpenJobTimeline = openJobTimeline,
                                onOpenUnknownReview = onOpenUnknownReview,
                                onScanTargets = { onOpenTab(MainTab.TARGETS) },
                            )
                        }
                    }
                }
            }
        }
    }

    val activeTimelineItem = timelineJobId?.let { id ->
        state.recentJobs.firstOrNull { it.job.id == id }
    }
    if (activeTimelineItem != null) {
        TaskTimelineSheet(
            item = activeTimelineItem,
            resolveJobScreenshotFile = resolveJobScreenshotFile,
            resolveAttemptScreenshotFile = resolveAttemptScreenshotFile,
            onDismiss = {
                if (activeTimelineItem.expanded) {
                    onToggleJobExpanded(activeTimelineItem.job.id)
                }
                timelineJobId = null
            },
            onOpenUnknownReview = {
                if (activeTimelineItem.expanded) {
                    onToggleJobExpanded(activeTimelineItem.job.id)
                }
                timelineJobId = null
                onOpenUnknownReview(activeTimelineItem.job.id)
            },
            onCopyDiagnosticsLog = onCopyDiagnosticsLog,
            onFeedbackIssue = onFeedbackIssue?.let { handler ->
                {
                    if (activeTimelineItem.expanded) {
                        onToggleJobExpanded(activeTimelineItem.job.id)
                    }
                    timelineJobId = null
                    val (title, content) = buildSanitizedTodayJobIssueDraft(activeTimelineItem)
                    handler(title, content)
                }
            },
        )
    }

    if (state.showForceAllConfirmDialog) {
        ForceAllConfirmSheet(
            succeededTodayCount = state.succeededTodayCount,
            localSucceededTodayCount = state.localSucceededTodayCount,
            officialLitOnlyTodayCount = state.officialLitOnlyTodayCount,
            enabledTargetCount = state.enabledTargetCount,
            unboundEnabledTargetCount = state.unboundEnabledTargetCount,
            onConfirm = onConfirmForceAllBatch,
            onDismiss = onDismissForceAllConfirm,
        )
    }

    if (state.showReloginChoiceDialog) {
        ReloginChoiceSheet(
            onDismiss = onDismissReloginChoice,
            onPreserveSession = onChoosePreserveSessionLogin,
            onClearAndRelogin = onChooseClearAndRelogin,
        )
    }

    state.activeUnknownReviewJob?.let { reviewItem ->
        UnknownReviewSheet(
            item = reviewItem,
            screenshotFile = remember(reviewItem.job.id, reviewItem.job.updatedAt) {
                resolveJobScreenshotFile(reviewItem.job.id)
            },
            isResolving = state.isResolvingAction,
            onConfirmSucceeded = { onResolveUnknownAsSucceeded(reviewItem.job.id) },
            onConfirmCancelled = { onResolveUnknownAsCancelled(reviewItem.job.id) },
            onCopyDiagnosticsLog = onCopyDiagnosticsLog,
            onFeedbackIssue = onFeedbackIssue?.let { handler ->
                {
                    onDismissUnknownReview()
                    val title = "发送结果未明需人工核对"
                    val content = "在 ${reviewItem.job.businessDate} 执行续火任务时出现「发送结果未明」（尝试 ${reviewItem.job.attemptCount} 次）。已自动附带脱敏诊断日志，请协助排查原因。"
                    handler(title, content)
                }
            },
            onDismiss = onDismissUnknownReview,
        )
    }

    if (state.showCooldownDetailDialog && state.account?.status == AccountStatus.COOLDOWN) {
        CooldownDetailSheet(
            account = state.account,
            stats = state.cooldownFailureStats,
            isResolving = state.isResolvingAction,
            onRecover = onClearCooldown,
            onDismiss = onDismissCooldownDetail,
        )
    }

    if (state.showDomBrokenDialog) {
        DomBrokenSheet(
            onOpenDiagnostics = {
                onDismissDomBrokenDialog()
                onOpenSettings(SettingsSection.DIAGNOSTICS)
            },
            onDismiss = onDismissDomBrokenDialog,
        )
    }

    state.urgentAuthPromptCategory?.let { category ->
        UrgentAuthPromptSheet(
            category = category,
            onConfirm = onConfirmUrgentAuthPrompt,
            onDismiss = onDismissUrgentAuthPrompt,
        )
    }

    state.manualBatchFeedback?.let { feedback ->
        val settingsTargetSection = when {
            state.account?.status == AccountStatus.DOM_BROKEN -> SettingsSection.DIAGNOSTICS
            feedback.reason == ManualBatchBlockReason.SERVICE_START_FAILED -> SettingsSection.SURVIVAL
            else -> SettingsSection.SCHEDULE
        }
        ManualBatchFeedbackSheet(
            feedback = feedback,
            onDismiss = onDismissManualBatchFeedback,
            onOpenUnknownReview = {
                onDismissManualBatchFeedback()
                onOpenUnknownReview(null)
            },
            onOpenLogin = {
                onDismissManualBatchFeedback()
                onReloginClick()
            },
            onRecoverCooldown = {
                onDismissManualBatchFeedback()
                onClearCooldown()
            },
            onOpenSettings = {
                onDismissManualBatchFeedback()
                onOpenSettings(settingsTargetSection)
            },
            onOpenTargets = {
                onDismissManualBatchFeedback()
                onOpenTab(MainTab.TARGETS)
            },
        )
    }
}

@Composable
private fun TodayAccountSwitcherPill(
    account: AccountEntity?,
    otherAccountAlertBadge: Boolean,
    onClick: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val statusStyle = accountStatusStyle(account?.status ?: AccountStatus.PENDING_LOGIN)
    val displayName = account?.displayName?.takeIf { it.isNotBlank() } ?: "默认抖音号"

    Box {
        Surface(
            onClick = {
                haptics.performFlameLightTick()
                onClick()
            },
            interactionSource = interactionSource,
            modifier = Modifier
                .flamePressScale(interactionSource = interactionSource)
                .heightIn(min = 38.dp),
            shape = RoundedCornerShape(999.dp),
            color = palette.surface,
            contentColor = palette.ink,
            border = BorderStroke(
                width = 1.dp,
                color = if (otherAccountAlertBadge) semantics.dangerBorder else palette.hairline,
            ),
        ) {
            Row(
                modifier = Modifier.padding(start = 11.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(statusStyle.dotColor),
                )
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 116.dp),
                )
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowDown,
                    contentDescription = "切换抖音账号",
                    tint = palette.inkTertiary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        if (otherAccountAlertBadge) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = (-1).dp, y = 1.dp)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(semantics.danger)
                    .border(1.5.dp, palette.surface, CircleShape),
            )
        }
    }
}

@Composable
private fun TodayOverviewColumn(
    state: TodayUiState,
    setupReadiness: SetupReadinessSnapshot?,
    showBentoRow: Boolean = true,
    alertStripsFirst: Boolean = false,
    showScheduleReadinessCard: Boolean = false,
    onStartOnboardingWizard: () -> Unit,
    onReloginClick: () -> Unit,
    onOpenAccountSwitcher: () -> Unit,
    onOpenUnknownReview: (String?) -> Unit,
    onOpenCooldownDetail: () -> Unit,
    onTriggerForceAllBatch: () -> Unit,
    onTriggerManualBatch: () -> Unit,
    onCancelQueuedRequest: (String) -> Unit = {},
    onCopyDiagnosticsLog: (() -> Unit)?,
    onFeedbackIssue: ((title: String, content: String) -> Unit)?,
    onOpenTab: (MainTab) -> Unit,
    onOpenSettings: (SettingsSection?) -> Unit,
    onBindDefaultTemplateToUnbound: () -> Unit = {},
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (alertStripsFirst) {
            TodayConditionalAlertStrips(
                state = state,
                onOpenAccountSwitcher = onOpenAccountSwitcher,
                onOpenUnknownReview = onOpenUnknownReview,
                onOpenCooldownDetail = onOpenCooldownDetail,
                onReloginClick = onReloginClick,
                onOpenTab = onOpenTab,
                onOpenSettings = onOpenSettings,
                onBindDefaultTemplateToUnbound = onBindDefaultTemplateToUnbound,
            )
        }

        TodayHeroStatusCard(
            state = state,
            onTriggerForceAllBatch = onTriggerForceAllBatch,
            onTriggerManualBatch = onTriggerManualBatch,
            onCancelQueuedRequest = onCancelQueuedRequest,
            onCopyDiagnosticsLog = onCopyDiagnosticsLog,
            onFeedbackIssue = onFeedbackIssue,
            onReloginClick = onReloginClick,
        )

        if (setupReadiness != null && !setupReadiness.allCompleted) {
            TodaySetupReadinessCard(
                readiness = setupReadiness,
                onOpenChecklist = { onOpenSettings(SettingsSection.SURVIVAL) },
                onStartWizard = onStartOnboardingWizard,
            )
        }

        if (!alertStripsFirst) {
            TodayConditionalAlertStrips(
                state = state,
                onOpenAccountSwitcher = onOpenAccountSwitcher,
                onOpenUnknownReview = onOpenUnknownReview,
                onOpenCooldownDetail = onOpenCooldownDetail,
                onReloginClick = onReloginClick,
                onOpenTab = onOpenTab,
                onOpenSettings = onOpenSettings,
                onBindDefaultTemplateToUnbound = onBindDefaultTemplateToUnbound,
            )
        }

        if (showBentoRow) {
            TodayBentoMetricsRow(
                state = state,
                onOpenTargets = { onOpenTab(MainTab.TARGETS) },
            )
        }

        if (showScheduleReadinessCard) {
            TodayScheduleReadinessSummaryCard(
                state = state,
                setupReadiness = setupReadiness,
                onManageSettings = {
                    if (setupReadiness != null && !setupReadiness.allCompleted) {
                        onOpenSettings(SettingsSection.SURVIVAL)
                    } else {
                        onOpenSettings(SettingsSection.SCHEDULE)
                    }
                },
            )
        }
    }
}

@Composable
private fun TodayScheduleReadinessSummaryCard(
    state: TodayUiState,
    setupReadiness: SetupReadinessSnapshot?,
    onManageSettings: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val account = state.account
    val autoEnabled = account?.enabled == true && account.status != AccountStatus.PAUSED
    val readyCount = setupReadiness?.completedCount ?: 0
    val totalCount = setupReadiness?.totalCount ?: 7
    val allReady = setupReadiness?.allCompleted == true
    val tone = when {
        account == null -> FlameTone.NEUTRAL
        !autoEnabled -> FlameTone.WARNING
        setupReadiness != null && !setupReadiness.allRequiredCompleted -> FlameTone.WARNING
        allReady -> FlameTone.HEALTHY
        else -> FlameTone.NEUTRAL
    }
    val nextTriggerText = when {
        account == null -> "尚未绑定抖音号"
        !autoEnabled -> "自动调度已暂停"
        state.nextAutoTriggerAtEpochMs != null -> formatWakeTime(state.nextAutoTriggerAtEpochMs, account.timezone)
        else -> "窗口 ${account.sendWindowStart}–${account.sendWindowEnd}"
    }
    val autoScanText = when {
        account == null -> "待初始化"
        account.autoScanEnabled -> "每 ${account.autoScanIntervalHours}h 自动同步"
        else -> "自动扫描已关闭"
    }

    FlameCard(
        cornerRadius = 20.dp,
        contentPadding = PaddingValues(15.dp),
        onClick = onManageSettings,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FlameRowAvatar(tone = tone) {
                Icon(
                    imageVector = Icons.Outlined.Schedule,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "今日排程与运行就绪",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (setupReadiness != null) {
                        "权限与配置 $readyCount/$totalCount · ${if (allReady) "全部就绪" else "可按需补齐"}"
                    } else {
                        "调度窗口与权限状态"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = palette.surfaceSubtle,
                contentColor = palette.inkSecondary,
                border = BorderStroke(1.dp, palette.hairline),
            ) {
                Text(
                    text = "管理设置",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        HorizontalDivider(thickness = 1.dp, color = palette.hairline)
        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "下次自动续火",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.inkTertiary,
                )
                Text(
                    text = nextTriggerText,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (autoEnabled) palette.ink else semantics.warning,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "自动扫描周期",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.inkTertiary,
                )
                Text(
                    text = autoScanText,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun TodaySetupReadinessCard(
    readiness: SetupReadinessSnapshot,
    onOpenChecklist: () -> Unit,
    onStartWizard: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val reducedMotion = rememberReducedMotion()
    val tone = if (readiness.allRequiredCompleted) FlameTone.NEUTRAL else FlameTone.WARNING
    val toneColors = resolveFlameToneColors(tone)
    val ratio = if (readiness.totalCount > 0) {
        (readiness.completedCount.toFloat() / readiness.totalCount.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val animatedRatio by animateFloatAsState(
        targetValue = ratio,
        animationSpec = tween(
            durationMillis = if (reducedMotion) 0 else 200,
            easing = FlameMotionSpec.easeOut,
        ),
        label = "today_setup_readiness_progress",
    )

    FlameCard(
        cornerRadius = 18.dp,
        contentPadding = PaddingValues(13.dp),
        onClick = onOpenChecklist,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "初始化与权限清单",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            FlameStatusPill(
                text = "${readiness.completedCount}/${readiness.totalCount}",
                tone = tone,
                showDot = false,
            )
            Surface(
                onClick = onStartWizard,
                shape = RoundedCornerShape(999.dp),
                color = palette.surfaceSubtle,
                contentColor = palette.ink,
                border = BorderStroke(1.dp, palette.hairline),
            ) {
                Text(
                    text = if (readiness.allRequiredCompleted) "完善推荐" else "继续引导",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        LinearProgressIndicator(
            progress = { animatedRatio },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(999.dp)),
            color = toneColors.fg,
            trackColor = palette.surfaceSubtle,
            strokeCap = StrokeCap.Round,
        )

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = readiness.nextPendingItem?.let { "待完成：${it.title}" }
                    ?: "点击查看全部权限与配置完成度",
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "查看清单",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = palette.inkSecondary,
                maxLines = 1,
                softWrap = false,
            )
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = palette.inkTertiary,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun TodayHeroStatusCard(
    state: TodayUiState,
    onTriggerForceAllBatch: () -> Unit,
    onTriggerManualBatch: () -> Unit,
    onCancelQueuedRequest: (String) -> Unit = {},
    onCopyDiagnosticsLog: (() -> Unit)?,
    onFeedbackIssue: ((title: String, content: String) -> Unit)?,
    onReloginClick: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val reducedMotion = rememberReducedMotion()
    val account = state.account
    val status = account?.status ?: AccountStatus.PENDING_LOGIN
    val statusStyle = accountStatusStyle(status)
    val statusTone = accountStatusTone(status)
    val acctExec = state.accountExecution
    val isRunning = acctExec.isRunning || state.executionState.running || status == AccountStatus.RUNNING
    val isSubmitting = acctExec.isSubmitting
    val disableSubmit = isRunning || isSubmitting
    val emberGlowColor = palette.emberBright

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = palette.surface,
        contentColor = palette.ink,
        border = BorderStroke(1.dp, palette.hairline),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    if (isDark) {
                        val glowRadius = size.maxDimension * 0.72f
                        drawRect(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    emberGlowColor.copy(alpha = 0.14f),
                                    emberGlowColor.copy(alpha = 0.04f),
                                    Color.Transparent,
                                ),
                                center = Offset(size.width * 0.88f, size.height * 0.22f),
                                radius = glowRadius,
                            ),
                        )
                    }
                },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 16.dp, top = 18.dp, bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FlameStatusPill(
                            text = statusStyle.label,
                            tone = statusTone,
                        )
                        if (state.businessDate.isNotBlank()) {
                            Text(
                                text = state.businessDate,
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.inkTertiary,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }

                    Text(
                        text = account?.displayName?.takeIf { it.isNotBlank() } ?: "默认抖音号",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = palette.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    val boundNick = account?.douyinNickname?.takeIf { it.isNotBlank() }
                    Text(
                        text = if (boundNick != null) {
                            "已绑抖音：$boundNick"
                        } else {
                            "单机本地运行 · 登录态仅存应用沙盒"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Schedule,
                            contentDescription = null,
                            tint = palette.inkTertiary,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = formatScheduleSummary(state),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkTertiary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    val verificationText = when {
                        account?.lastVerifiedAt != null ->
                            "登录态校验于 ${formatEpochTimestamp(account.lastVerifiedAt)}"

                        account?.lastSuccessAt != null ->
                            "最近确认发火 ${formatEpochTimestamp(account.lastSuccessAt)}"

                        else -> "本地会话待扫码或校验"
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.VerifiedUser,
                            contentDescription = null,
                            tint = palette.inkTertiary.copy(alpha = 0.85f),
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = verificationText,
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.inkTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // 恢复标志性右上角暖橙圆角方形「🔥 续火」主行动块（按绑定模板对全部启用好友发一次）
                HeroFlameCtaButton(
                    isRunning = disableSubmit,
                    onClick = onTriggerForceAllBatch,
                )
            }

            AnimatedVisibility(
                visible = state.executionState.running ||
                    acctExec.isSubmitting ||
                    acctExec.isRunning ||
                    acctExec.isQueued ||
                    !state.executionState.lastMessage.isNullOrBlank() ||
                    !state.executionState.lastSkipSummary.isNullOrBlank() ||
                    !state.executionState.lastErrorSummary.isNullOrBlank(),
                enter = if (reducedMotion) {
                    EnterTransition.None
                } else {
                    fadeIn(tween(180, easing = FlameMotionSpec.easeOut)) +
                        expandVertically(tween(200, easing = FlameMotionSpec.easeOut))
                },
                exit = if (reducedMotion) {
                    ExitTransition.None
                } else {
                    fadeOut(tween(150, easing = FlameMotionSpec.easeOut)) +
                        shrinkVertically(tween(180, easing = FlameMotionSpec.easeOut))
                },
            ) {
                HeroLiveProgressStrip(
                    executionState = state.executionState,
                    accountExecution = acctExec,
                    onCancelQueuedRequest = onCancelQueuedRequest,
                    onCopyDiagnosticsLog = onCopyDiagnosticsLog,
                    onFeedbackIssue = onFeedbackIssue,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                )
            }

            HorizontalDivider(thickness = 1.dp, color = palette.hairline)

            HeroFooterActionBar(
                isRunning = disableSubmit,
                pendingTargetCount = state.pendingTargetCount,
                onTriggerManualBatch = onTriggerManualBatch,
                onReloginClick = onReloginClick,
            )
        }
    }
}

@Composable
private fun HeroFlameCtaButton(
    isRunning: Boolean,
    onClick: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val haptics = LocalHapticFeedback.current
    val reducedMotion = rememberReducedMotion()
    val shape = RoundedCornerShape(18.dp)

    AnimatedContent(
        targetState = isRunning,
        transitionSpec = {
            if (reducedMotion) {
                EnterTransition.None togetherWith ExitTransition.None
            } else {
                (fadeIn(tween(180, easing = FlameMotionSpec.easeOut)) +
                    scaleIn(
                        initialScale = 0.94f,
                        animationSpec = tween(180, easing = FlameMotionSpec.easeOut),
                    )) togetherWith fadeOut(tween(130, easing = FlameMotionSpec.easeOut))
            }
        },
        label = "hero_flame_cta_state",
    ) { running ->
        if (running) {
            Surface(
                modifier = Modifier.size(70.dp),
                shape = shape,
                color = palette.emberContainer,
                contentColor = palette.ember,
                border = BorderStroke(1.2.dp, palette.emberBorder),
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.2.dp,
                        color = palette.ember,
                    )
                    Spacer(modifier = Modifier.height(5.dp))
                    Text(
                        text = "执行中",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.ember,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        } else {
            val interactionSource = remember { MutableInteractionSource() }
            val emberBrush = if (isDark) {
                Brush.linearGradient(colors = listOf(palette.ember, palette.emberBright))
            } else {
                Brush.linearGradient(colors = listOf(palette.emberBright, palette.ember))
            }
            val rimHighlightBrush = Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = if (isDark) 0.28f else 0.34f),
                    Color.White.copy(alpha = 0.04f),
                ),
            )
            Box(
                modifier = Modifier
                    .flamePressScale(
                        interactionSource = interactionSource,
                        pressedScale = FlameMotionSpec.PRESS_SCALE_HERO,
                    )
                    .size(70.dp)
                    .clip(shape)
                    .background(emberBrush)
                    .border(width = 1.dp, brush = rimHighlightBrush, shape = shape)
                    .clickable(
                        interactionSource = interactionSource,
                        indication = LocalIndication.current,
                        onClick = {
                            haptics.performFlameLightTick()
                            onClick()
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.LocalFireDepartment,
                        contentDescription = "全部启用好友续火",
                        tint = Color.White,
                        modifier = Modifier.size(25.dp),
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = "续火",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

@Composable
private fun HeroFooterActionBar(
    isRunning: Boolean,
    pendingTargetCount: Int,
    onTriggerManualBatch: () -> Unit,
    onReloginClick: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val haptics = LocalHapticFeedback.current
    val backfillInteraction = remember { MutableInteractionSource() }
    val reloginInteraction = remember { MutableInteractionSource() }
    val hasPending = pendingTargetCount > 0
    val backfillLabel = if (hasPending) "补发未发 · $pendingTargetCount" else "补发"

    val backfillBg = when {
        isRunning -> palette.surfaceSubtle.copy(alpha = 0.6f)
        hasPending -> palette.surfaceSubtle
        else -> palette.surfaceSubtle.copy(alpha = if (isDark) 0.55f else 0.72f)
    }
    val backfillBorder = if (!isRunning && hasPending) palette.hairlineStrong else palette.hairline
    val backfillIconTint = if (!isRunning && hasPending) palette.inkSecondary else palette.inkTertiary
    val backfillTextColor = if (!isRunning && hasPending) palette.ink else palette.inkTertiary

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            onClick = {
                haptics.performFlameLightTick()
                onTriggerManualBatch()
            },
            enabled = !isRunning,
            interactionSource = backfillInteraction,
            modifier = Modifier
                .flamePressScale(interactionSource = backfillInteraction, enabled = !isRunning)
                .height(32.dp),
            shape = RoundedCornerShape(10.dp),
            color = backfillBg,
            contentColor = backfillTextColor,
            border = BorderStroke(1.dp, backfillBorder),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Replay,
                    contentDescription = "补发今日未发好友",
                    tint = backfillIconTint,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = backfillLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (!isRunning && hasPending) FontWeight.SemiBold else FontWeight.Medium,
                    color = backfillTextColor,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }

        Spacer(modifier = Modifier.weight(1f))

        Surface(
            onClick = {
                haptics.performFlameLightTick()
                onReloginClick()
            },
            interactionSource = reloginInteraction,
            modifier = Modifier
                .flamePressScale(interactionSource = reloginInteraction)
                .height(32.dp),
            shape = RoundedCornerShape(10.dp),
            color = Color.Transparent,
            contentColor = palette.inkSecondary,
        ) {
            Row(
                modifier = Modifier.padding(start = 8.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "重登 / 换号",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.inkSecondary,
                    maxLines = 1,
                    softWrap = false,
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    contentDescription = null,
                    tint = palette.inkTertiary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

internal fun resolveHeroLiveStripTone(
    executionState: ExecutionLiveState,
    accountExecution: io.github.oinzc.flamecontractor.execution.AccountExecutionSnapshot? = null,
): FlameTone {
    if (executionState.running || accountExecution?.isRunning == true) return FlameTone.EMBER
    if (accountExecution?.isQueued == true || accountExecution?.isSubmitting == true) return FlameTone.NEUTRAL
    val receipt = accountExecution?.lastReceipt
    if (receipt != null) {
        when (receipt.phase) {
            io.github.oinzc.flamecontractor.execution.ExecutionRequestPhase.FAILED,
            io.github.oinzc.flamecontractor.execution.ExecutionRequestPhase.REJECTED,
            -> return FlameTone.DANGER
            io.github.oinzc.flamecontractor.execution.ExecutionRequestPhase.EXPIRED,
            -> return FlameTone.WARNING
            io.github.oinzc.flamecontractor.execution.ExecutionRequestPhase.CANCELLED,
            -> return FlameTone.NEUTRAL
            io.github.oinzc.flamecontractor.execution.ExecutionRequestPhase.COMPLETED -> {
                if (receipt.failedCount > 0 || receipt.unknownReviewCount > 0) return FlameTone.DANGER
                if (receipt.skippedCount > 0) return FlameTone.WARNING
            }
            else -> Unit
        }
    }
    val lastMsg = executionState.lastMessage?.trim().orEmpty()
    val skipSummary = executionState.lastSkipSummary?.trim().orEmpty()
    val errorSummary = executionState.lastErrorSummary?.trim().orEmpty()

    val hasNonZeroFail = Regex("""失败\s*[:：=]?\s*[1-9]\d*""").containsMatchIn(lastMsg)
    val hasZeroFailOnly = Regex("""失败\s*[:：=]?\s*0(?!\d)""").containsMatchIn(lastMsg)
    val hasErrorKeyword = (lastMsg.contains("失败") && !hasZeroFailOnly) ||
        lastMsg.contains("异常") ||
        lastMsg.contains("未明") ||
        lastMsg.contains("超时") ||
        lastMsg.contains("中断") ||
        lastMsg.contains("拦截")
    if (errorSummary.isNotEmpty() || hasNonZeroFail || hasErrorKeyword) {
        return FlameTone.DANGER
    }

    val hasNonZeroSkip = Regex("""跳过\s*[:：=]?\s*[1-9]\d*""").containsMatchIn(lastMsg)
    val hasZeroSkipOnly = Regex("""跳过\s*[:：=]?\s*0(?!\d)""").containsMatchIn(lastMsg)
    val hasSkipKeyword = (lastMsg.contains("跳过") && !hasZeroSkipOnly) ||
        lastMsg.contains("未绑定") ||
        lastMsg.contains("重新扫码登录") ||
        lastMsg.contains("重新登录") ||
        lastMsg.contains("登录已失效") ||
        lastMsg.contains("身份验证")
    if (skipSummary.isNotEmpty() || hasNonZeroSkip || hasSkipKeyword) {
        return FlameTone.WARNING
    }

    if (lastMsg.contains("已取消")) {
        return FlameTone.NEUTRAL
    }

    return FlameTone.HEALTHY
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeroLiveProgressStrip(
    executionState: ExecutionLiveState,
    accountExecution: io.github.oinzc.flamecontractor.execution.AccountExecutionSnapshot =
        io.github.oinzc.flamecontractor.execution.AccountExecutionSnapshot(
            io.github.oinzc.flamecontractor.data.db.DEFAULT_ACCOUNT_ID,
        ),
    onCancelQueuedRequest: (String) -> Unit = {},
    onCopyDiagnosticsLog: (() -> Unit)?,
    onFeedbackIssue: ((title: String, content: String) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val palette = FlameThemeTokens.palette
    val reducedMotion = rememberReducedMotion()
    val lastMsg = executionState.lastMessage?.trim().orEmpty()
    val skipSummary = executionState.lastSkipSummary?.trim().orEmpty()
    val errorSummary = executionState.lastErrorSummary?.trim().orEmpty()
    val tone = resolveHeroLiveStripTone(executionState, accountExecution)
    val toneColors = resolveFlameToneColors(tone)
    val hasErrorHint = !executionState.running && tone == FlameTone.DANGER
    val hasSkipHint = !executionState.running && tone == FlameTone.WARNING
    val hasSkipOrErrorHint = hasErrorHint || hasSkipHint

    val containerColor = when (tone) {
        FlameTone.EMBER -> palette.surfaceSubtle
        FlameTone.NEUTRAL -> palette.surfaceSubtle
        FlameTone.HEALTHY,
        FlameTone.WARNING,
        FlameTone.DANGER,
        -> toneColors.container
    }
    val borderColor = when (tone) {
        FlameTone.EMBER,
        FlameTone.NEUTRAL,
        -> null
        FlameTone.HEALTHY,
        FlameTone.WARNING,
        FlameTone.DANGER,
        -> toneColors.border
    }
    val messageColor = when (tone) {
        FlameTone.EMBER,
        FlameTone.NEUTRAL,
        -> palette.inkSecondary
        FlameTone.HEALTHY,
        FlameTone.WARNING,
        FlameTone.DANGER,
        -> toneColors.onContainer
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        border = borderColor?.let { BorderStroke(1.dp, it) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (executionState.running || accountExecution.isRunning) {
                val activeRun = accountExecution.active
                val titleText = buildString {
                    activeRun?.stage?.userMessage?.let { stage ->
                        append(stage)
                        val detail = activeRun.currentTask?.takeIf { it.isNotBlank() && it != stage }
                            ?: executionState.currentTask?.takeIf { it.isNotBlank() && it != stage }
                        if (detail != null) {
                            append(" · ")
                            append(detail)
                        }
                    } ?: append(executionState.currentTask ?: "正在执行后台任务…")
                }
                val cur = activeRun?.progressCurrent ?: executionState.progressCurrent
                val total = activeRun?.progressTotal ?: executionState.progressTotal
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = titleText,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.ember,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (total > 0) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "$cur/$total",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.inkSecondary,
                        )
                    }
                }
                if (total > 0) {
                    val targetProgress = (cur.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                    val animatedProgress by animateFloatAsState(
                        targetValue = targetProgress,
                        animationSpec = tween(
                            durationMillis = if (reducedMotion) 0 else 200,
                            easing = FlameMotionSpec.easeOut,
                        ),
                        label = "hero_live_progress",
                    )
                    LinearProgressIndicator(
                        progress = { animatedProgress },
                        color = palette.ember,
                        trackColor = palette.hairline,
                        strokeCap = StrokeCap.Round,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp),
                    )
                } else {
                    LinearProgressIndicator(
                        color = palette.ember,
                        trackColor = palette.hairline,
                        strokeCap = StrokeCap.Round,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp),
                    )
                }
            }
            accountExecution.submitting?.let { submitting ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "正在提交：${submitting.label}…",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = palette.inkSecondary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            if (accountExecution.queued.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    accountExecution.queued.forEach { queued ->
                        val reason = queued.queueReason?.userMessage ?: "等待空位自动开始"
                        val aheadSuffix = if (queued.aheadCount > 0) " · 前方 ${queued.aheadCount} 项" else ""
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "排队中 · ${queued.label}$aheadSuffix",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = reason,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.inkSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Surface(
                                onClick = { onCancelQueuedRequest(queued.requestId) },
                                shape = RoundedCornerShape(999.dp),
                                color = palette.surface,
                                contentColor = palette.ink,
                                border = BorderStroke(1.dp, palette.hairlineStrong),
                            ) {
                                Text(
                                    text = "取消排队",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }
                }
            }
            val receipt = accountExecution.lastReceipt
            val hasCategorizedCounts = !executionState.running &&
                !accountExecution.isRunning &&
                receipt != null &&
                (receipt.successCount + receipt.skippedCount + receipt.failedCount + receipt.unknownReviewCount) > 0
            if (hasCategorizedCounts) {
                val parts = buildList {
                    if (receipt.successCount > 0) add("成功 ${receipt.successCount}")
                    if (receipt.skippedCount > 0) add("跳过 ${receipt.skippedCount}")
                    if (receipt.failedCount > 0) add("失败 ${receipt.failedCount}")
                    if (receipt.unknownReviewCount > 0) add("待复核 ${receipt.unknownReviewCount}")
                }
                if (parts.isNotEmpty()) {
                    Text(
                        text = parts.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = messageColor,
                    )
                }
            }
            if (lastMsg.isNotEmpty()) {
                Text(
                    text = lastMsg,
                    style = MaterialTheme.typography.bodySmall,
                    color = messageColor,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!executionState.running && skipSummary.isNotEmpty() && !lastMsg.contains(skipSummary)) {
                Text(
                    text = "跳过原因：$skipSummary",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = messageColor,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!executionState.running && errorSummary.isNotEmpty() && !lastMsg.contains(errorSummary)) {
                Text(
                    text = "异常摘要：$errorSummary",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = messageColor,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (hasSkipOrErrorHint && (onCopyDiagnosticsLog != null || onFeedbackIssue != null)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (onCopyDiagnosticsLog != null) {
                        HeroQuickDiagChip(
                            text = "复制诊断日志",
                            icon = Icons.Outlined.ContentCopy,
                            onClick = onCopyDiagnosticsLog,
                        )
                    }
                    if (onFeedbackIssue != null) {
                        HeroQuickDiagChip(
                            text = "一键带日志反馈",
                            icon = Icons.Outlined.Feedback,
                            onClick = {
                                val issueTitle = if (hasErrorHint) {
                                    "续火执行出现失败或异常"
                                } else {
                                    "续火执行出现好友被跳过"
                                }
                                onFeedbackIssue(
                                    issueTitle,
                                    "在首页执行续火时出现跳过或失败提示，已自动附带脱敏诊断日志，请协助排查原因。",
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroQuickDiagChip(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val haptics = LocalHapticFeedback.current
    Surface(
        onClick = {
            haptics.performFlameLightTick()
            onClick()
        },
        shape = RoundedCornerShape(999.dp),
        color = palette.surface,
        contentColor = palette.ink,
        border = BorderStroke(1.dp, palette.hairlineStrong),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.inkSecondary,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun TodayConditionalAlertStrips(
    state: TodayUiState,
    onOpenAccountSwitcher: () -> Unit,
    onOpenUnknownReview: (String?) -> Unit,
    onOpenCooldownDetail: () -> Unit,
    onReloginClick: () -> Unit,
    onOpenTab: (MainTab) -> Unit,
    onOpenSettings: (SettingsSection?) -> Unit,
    onBindDefaultTemplateToUnbound: () -> Unit = {},
) {
    val account = state.account
    val duplicateUidWarning = state.accountExecution.duplicateSelfUidWarning
    val otherRunningNames = state.otherRunningAccountNames.ifEmpty {
        listOfNotNull(state.otherRunningAccountName)
    }
    val hasAnyAlert = !duplicateUidWarning.isNullOrBlank() ||
        otherRunningNames.isNotEmpty() ||
        state.unknownReviewJobs.isNotEmpty() ||
        account?.status in setOf(
            AccountStatus.COOLDOWN,
            AccountStatus.DOM_BROKEN,
            AccountStatus.VERIFICATION_REQUIRED,
            AccountStatus.AUTH_EXPIRED,
            AccountStatus.PENDING_LOGIN,
        ) ||
        state.unboundEnabledTargetCount > 0 ||
        state.missingImageEnabledTargetCount > 0 ||
        state.missingImageTemplateCount > 0

    if (!hasAnyAlert) return

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!duplicateUidWarning.isNullOrBlank()) {
            FlameAlertStrip(
                title = "疑似重复绑定同一抖音号",
                subtitle = duplicateUidWarning,
                tone = FlameTone.WARNING,
                actionLabel = "核对",
                icon = Icons.Outlined.WarningAmber,
                onClick = onOpenAccountSwitcher,
            )
        }

        if (otherRunningNames.isNotEmpty()) {
            val summary = state.executionSummary
            val freeParallelSlots = (summary.effectiveCapacity - summary.runningAccountCount - summary.activeLoginCount)
                .coerceAtLeast(0)
            val capacityHint = when {
                summary.capacityDegradedReason != null -> summary.capacityDegradedReason.userMessage
                freeParallelSlots > 0 -> "当前仍有 $freeParallelSlots 个并行空位，本账号可直接同时执行"
                else -> "当前 ${summary.effectiveCapacity} 个并行槽已满，新任务将排队并自动补位"
            }
            val namesLabel = otherRunningNames.joinToString("、")
            val taskHint = state.otherRunningTaskLabel?.takeIf { it.isNotBlank() && otherRunningNames.size == 1 }?.let {
                "$it · $capacityHint"
            } ?: capacityHint
            FlameAlertStrip(
                title = "其他账号正在执行：$namesLabel",
                subtitle = taskHint,
                tone = FlameTone.NEUTRAL,
                actionLabel = "查看",
                icon = Icons.Outlined.Sync,
                onClick = onOpenAccountSwitcher,
            )
        }

        if (state.unknownReviewJobs.isNotEmpty()) {
            FlameAlertStrip(
                title = "有 ${state.unknownReviewJobs.size} 条发送结果未明，必须人工核对",
                subtitle = "系统已硬禁止自动与手动补发，点击核对确认后方可恢复。",
                tone = FlameTone.DANGER,
                actionLabel = "去核对",
                icon = Icons.AutoMirrored.Outlined.HelpOutline,
                onClick = { onOpenUnknownReview(state.unknownReviewJobs.first().job.id) },
            )
        }

        if (account != null) {
            when (account.status) {
                AccountStatus.COOLDOWN -> {
                    val cooldownSummary = if (state.cooldownFailureStats.isEmpty()) {
                        "已连续 ${account.failureStreak} 轮全员失败并熔断停发，点击查看详情或恢复。"
                    } else {
                        val breakdown = state.cooldownFailureStats.take(2)
                            .joinToString(" · ") { "${failureClassLabel(it.failureClass)} ×${it.count}" }
                        "连续 ${account.failureStreak} 轮失败（$breakdown），排查后可解除熔断。"
                    }
                    FlameAlertStrip(
                        title = "连续失败熔断（${account.failureStreak} 轮）",
                        subtitle = cooldownSummary,
                        tone = FlameTone.WARNING,
                        actionLabel = "详情/恢复",
                        icon = Icons.Outlined.WarningAmber,
                        onClick = onOpenCooldownDetail,
                    )
                }

                AccountStatus.DOM_BROKEN -> {
                    FlameAlertStrip(
                        title = "抖音网页核心结构异常",
                        subtitle = "页面核心骨架定位失败，已暂停自动续火，请前往诊断页体检或覆写。",
                        tone = FlameTone.DANGER,
                        actionLabel = "去诊断",
                        icon = Icons.Outlined.Build,
                        onClick = { onOpenSettings(SettingsSection.DIAGNOSTICS) },
                    )
                }

                AccountStatus.VERIFICATION_REQUIRED -> {
                    FlameAlertStrip(
                        title = "触发安全验证，需要本人处理",
                        subtitle = "已保留登录态并停发本轮任务，请打开网页亲自完成验证。",
                        tone = FlameTone.WARNING,
                        actionLabel = "去验证",
                        icon = Icons.Outlined.Security,
                        onClick = onReloginClick,
                    )
                }

                AccountStatus.AUTH_EXPIRED -> {
                    FlameAlertStrip(
                        title = "抖音登录态已失效",
                        subtitle = "连续两次登录校验未通过，自动续火已暂停，请重新授权登录。",
                        tone = FlameTone.DANGER,
                        actionLabel = "去重登",
                        icon = Icons.Outlined.ErrorOutline,
                        onClick = onReloginClick,
                    )
                }

                AccountStatus.PENDING_LOGIN -> {
                    FlameAlertStrip(
                        title = "尚未登录抖音账号",
                        subtitle = "支持一键拉起本机抖音授权或扫码登录，登录态仅存本机沙盒。",
                        tone = FlameTone.WARNING,
                        actionLabel = "立即登录",
                        icon = Icons.Outlined.QrCodeScanner,
                        onClick = onReloginClick,
                    )
                }

                AccountStatus.HEALTHY,
                AccountStatus.RUNNING,
                AccountStatus.PAUSED,
                -> Unit
            }
        }

        if (state.unboundEnabledTargetCount > 0) {
            FlameAlertStrip(
                title = "有 ${state.unboundEnabledTargetCount} 位启用好友未绑定有效模板",
                subtitle = "定时自动续火与手动发送都会跳过未绑模板或模板已停用的好友，点击可一键绑定默认模板。",
                tone = FlameTone.WARNING,
                actionLabel = "一键绑定",
                icon = Icons.Outlined.WarningAmber,
                onClick = onBindDefaultTemplateToUnbound,
            )
        }

        if (state.missingImageEnabledTargetCount > 0 || state.missingImageTemplateCount > 0) {
            val missingTitle = if (state.missingImageEnabledTargetCount > 0) {
                "有 ${state.missingImageEnabledTargetCount} 位启用好友缺少模板图片"
            } else {
                "有 ${state.missingImageTemplateCount} 个图片模板待补图"
            }
            FlameAlertStrip(
                title = missingTitle,
                subtitle = "请前往「模板」页重新选择本地图片，避免发送时因缺少图片而失败。",
                tone = FlameTone.WARNING,
                actionLabel = "去补图",
                icon = Icons.Outlined.Image,
                onClick = { onOpenTab(MainTab.TEMPLATES) },
            )
        }
    }
}

@Composable
private fun TodayBentoMetricsRow(
    state: TodayUiState,
    onOpenTargets: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val reducedMotion = rememberReducedMotion()
    val completionRatio = if (state.enabledTargetCount > 0) {
        (state.succeededTodayCount.toFloat() / state.enabledTargetCount.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val animatedCompletion by animateFloatAsState(
        targetValue = completionRatio,
        animationSpec = tween(
            durationMillis = if (reducedMotion) 0 else 220,
            easing = FlameMotionSpec.easeOut,
        ),
        label = "today_bento_completion",
    )
    val allCompleted = state.enabledTargetCount > 0 && state.succeededTodayCount >= state.enabledTargetCount

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Max),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FlameBentoCard(
            label = "今日已完成",
            value = state.succeededTodayCount.toString(),
            valueSuffix = "/ ${state.enabledTargetCount}",
            valueColor = if (allCompleted) semantics.healthy else palette.ink,
            onClick = onOpenTargets,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            footer = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(palette.surfaceSubtle),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(animatedCompletion)
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (allCompleted) semantics.healthy else palette.monoCtaContainer),
                        )
                    }
                    val detailText = when {
                        state.issueTodayCount > 0 -> {
                            val parts = mutableListOf<String>()
                            if (state.localSucceededTodayCount > 0) {
                                parts += "本机 ${state.localSucceededTodayCount}"
                            }
                            if (state.officialLitOnlyTodayCount > 0) {
                                parts += "抖音已亮 ${state.officialLitOnlyTodayCount}"
                            }
                            if (parts.isEmpty()) {
                                parts += "本机今日已确认"
                            }
                            parts += "待发 ${state.pendingTargetCount}"
                            parts += "异常 ${state.issueTodayCount}"
                            parts.joinToString(" · ")
                        }

                        state.enabledTargetCount == 0 ->
                            "尚未启用续火好友"

                        state.localSucceededTodayCount > 0 && state.officialLitOnlyTodayCount > 0 ->
                            buildString {
                                append("本机 ${state.localSucceededTodayCount} · 抖音已亮 ${state.officialLitOnlyTodayCount}")
                                if (state.pendingTargetCount > 0) {
                                    append(" · 待发 ${state.pendingTargetCount}")
                                }
                            }

                        state.officialLitOnlyTodayCount > 0 ->
                            if (allCompleted && state.pendingTargetCount == 0) {
                                "抖音今日已全部点亮"
                            } else {
                                buildString {
                                    append("抖音今日已点亮 ${state.officialLitOnlyTodayCount} 位")
                                    if (state.pendingTargetCount > 0) {
                                        append(" · 待发 ${state.pendingTargetCount}")
                                    }
                                }
                            }

                        state.pendingTargetCount == 0 && allCompleted ->
                            "本机今日已全部确认"

                        state.pendingTargetCount == 0 ->
                            "本机今日已全部处理"

                        else ->
                            "本机今日已确认 · 待发 ${state.pendingTargetCount} 位"
                    }
                    Text(
                        text = detailText,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (state.issueTodayCount > 0) semantics.danger else palette.inkTertiary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
        )

        val maxOfficialSpark = state.maxOfficialSparkDays
        FlameBentoCard(
            label = if (maxOfficialSpark != null) "最高官方火花" else "本机续火记录",
            value = (maxOfficialSpark ?: state.maxLocalStreakDays).toString(),
            valueSuffix = "天",
            valueColor = if (maxOfficialSpark != null || state.maxLocalStreakDays > 0) {
                semantics.sparkGold
            } else {
                palette.ink
            },
            onClick = onOpenTargets,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            footer = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Spacer(modifier = Modifier.height(5.dp))
                    Text(
                        text = if (maxOfficialSpark != null) {
                            "启用 ${state.enabledTargetCount} 位 · 本机最高已续 ${state.maxLocalStreakDays} 天"
                        } else {
                            "启用 ${state.enabledTargetCount} 位 · 暂停 ${state.pausedTargetCount} 位"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.inkTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
        )
    }
}

@Composable
private fun TodayTabletPortraitBentoRow(
    state: TodayUiState,
    setupReadiness: SetupReadinessSnapshot?,
    onOpenTargets: () -> Unit,
    onOpenScheduleOrSurvival: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val reducedMotion = rememberReducedMotion()
    val completionRatio = if (state.enabledTargetCount > 0) {
        (state.succeededTodayCount.toFloat() / state.enabledTargetCount.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val animatedCompletion by animateFloatAsState(
        targetValue = completionRatio,
        animationSpec = tween(
            durationMillis = if (reducedMotion) 0 else 220,
            easing = FlameMotionSpec.easeOut,
        ),
        label = "today_tablet_bento_completion",
    )
    val allCompleted = state.enabledTargetCount > 0 && state.succeededTodayCount >= state.enabledTargetCount
    val maxOfficialSpark = state.maxOfficialSparkDays
    val account = state.account
    val autoEnabled = account?.enabled == true && account.status != AccountStatus.PAUSED
    val readyCount = setupReadiness?.completedCount ?: 0
    val totalCount = setupReadiness?.totalCount ?: 7
    val allReady = setupReadiness?.allCompleted == true

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Max),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FlameBentoCard(
            label = "今日已完成",
            value = state.succeededTodayCount.toString(),
            valueSuffix = "/ ${state.enabledTargetCount}",
            valueColor = if (allCompleted) semantics.healthy else palette.ink,
            onClick = onOpenTargets,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            footer = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(palette.surfaceSubtle),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(animatedCompletion)
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (allCompleted) semantics.healthy else palette.monoCtaContainer),
                        )
                    }
                    Text(
                        text = when {
                            state.issueTodayCount > 0 -> "异常 ${state.issueTodayCount} · 待发 ${state.pendingTargetCount}"
                            state.enabledTargetCount == 0 -> "尚未启用续火好友"
                            state.pendingTargetCount == 0 -> "今日已全部处理"
                            else -> "待发 ${state.pendingTargetCount} 位"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (state.issueTodayCount > 0) semantics.danger else palette.inkTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
        )

        FlameBentoCard(
            label = if (maxOfficialSpark != null) "最高官方火花" else "本机续火记录",
            value = (maxOfficialSpark ?: state.maxLocalStreakDays).toString(),
            valueSuffix = "天",
            valueColor = if (maxOfficialSpark != null || state.maxLocalStreakDays > 0) {
                semantics.sparkGold
            } else {
                palette.ink
            },
            onClick = onOpenTargets,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            footer = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Spacer(modifier = Modifier.height(5.dp))
                    Text(
                        text = if (maxOfficialSpark != null) {
                            "启用 ${state.enabledTargetCount} 位 · 本机最高 ${state.maxLocalStreakDays} 天"
                        } else {
                            "启用 ${state.enabledTargetCount} 位 · 暂停 ${state.pausedTargetCount} 位"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.inkTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
        )

        FlameBentoCard(
            label = "排程与保活就绪",
            value = if (setupReadiness != null) "$readyCount/$totalCount" else if (autoEnabled) "已开" else "暂停",
            valueSuffix = if (setupReadiness != null) "项" else null,
            valueColor = when {
                !autoEnabled -> semantics.warning
                allReady -> semantics.healthy
                else -> palette.ink
            },
            onClick = onOpenScheduleOrSurvival,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            footer = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Spacer(modifier = Modifier.height(5.dp))
                    val nextLabel = when {
                        !autoEnabled -> "自动续火已暂停"
                        state.nextAutoTriggerAtEpochMs != null ->
                            "下次 ${formatWakeTime(state.nextAutoTriggerAtEpochMs, account.timezone)}"
                        else -> "窗口 ${account.sendWindowStart}–${account.sendWindowEnd}"
                    }
                    Text(
                        text = nextLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.inkTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
        )
    }
}

private enum class TodayRecentFilter(val label: String) {
    ALL("全部"),
    ATTENTION("待处理"),
    CONFIRMED("已确认"),
}

@Composable
private fun TodayRecentJobsPane(
    sectionTitle: String,
    businessDate: String,
    recentJobs: List<RecentJobItem>,
    selectedFilter: TodayRecentFilter,
    onSelectFilter: (TodayRecentFilter) -> Unit,
    onOpenJobTimeline: (RecentJobItem) -> Unit,
    onOpenUnknownReview: (String?) -> Unit,
    onScanTargets: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = FlameThemeTokens.palette
    val filteredJobs = remember(recentJobs, selectedFilter) {
        when (selectedFilter) {
            TodayRecentFilter.ALL -> recentJobs
            TodayRecentFilter.ATTENTION -> recentJobs.filter {
                it.job.status == JobStatus.UNKNOWN_REQUIRES_REVIEW ||
                    it.job.status == JobStatus.FAILED_RETRYABLE ||
                    it.job.status == JobStatus.FAILED_TERMINAL
            }

            TodayRecentFilter.CONFIRMED -> recentJobs.filter {
                it.job.status == JobStatus.SUCCEEDED ||
                    it.job.status == JobStatus.CANCELLED
            }
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = palette.surface,
        contentColor = palette.ink,
        border = BorderStroke(1.dp, palette.hairline),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = sectionTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "共 ${filteredJobs.size} 条 · 点击看时间线",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.inkTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TodayRecentFilter.entries.forEach { filter ->
                        val selected = filter == selectedFilter
                        Surface(
                            onClick = { onSelectFilter(filter) },
                            shape = RoundedCornerShape(999.dp),
                            color = if (selected) palette.monoCtaContainer else palette.surfaceSubtle,
                            contentColor = if (selected) palette.monoCtaContent else palette.inkSecondary,
                            border = BorderStroke(
                                1.dp,
                                if (selected) palette.monoCtaContainer else palette.hairline,
                            ),
                        ) {
                            Text(
                                text = filter.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = palette.hairline)

            if (recentJobs.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    FlameEmptyStateCard(
                        icon = Icons.Outlined.LocalFireDepartment,
                        title = "暂无发送记录",
                        subtitle = "先前往「好友」页扫描导入有火花的好友，即可在每日定时或首页手动执行续火。",
                        actionLabel = "前往扫描好友",
                        onAction = onScanTargets,
                    )
                }
            } else if (filteredJobs.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    FlameEmptyStateCard(
                        icon = Icons.Outlined.CheckCircle,
                        title = "当前筛选下暂无记录",
                        subtitle = "可切回「全部」查看近期全部发送动态。",
                        actionLabel = "查看全部",
                        onAction = { onSelectFilter(TodayRecentFilter.ALL) },
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(bottom = 8.dp),
                ) {
                    itemsIndexed(
                        items = filteredJobs,
                        key = { _, item -> item.job.id },
                    ) { index, item ->
                        TodayRecentJobRow(
                            item = item,
                            businessDate = businessDate,
                            showDivider = index < filteredJobs.lastIndex,
                            onOpenJobTimeline = onOpenJobTimeline,
                            onOpenUnknownReview = onOpenUnknownReview,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TodayRecentJobsSection(
    sectionTitle: String,
    businessDate: String,
    recentJobs: List<RecentJobItem>,
    onOpenJobTimeline: (RecentJobItem) -> Unit,
    onOpenUnknownReview: (String?) -> Unit,
    onScanTargets: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    if (recentJobs.isEmpty()) {
        FlameEmptyStateCard(
            icon = Icons.Outlined.LocalFireDepartment,
            title = "暂无发送记录",
            subtitle = "先前往「好友」页扫描导入有火花的好友，即可在每日定时或首页手动执行续火。",
            actionLabel = "前往扫描好友",
            onAction = onScanTargets,
        )
        return
    }

    FlameGroupedSection(
        title = sectionTitle,
        trailingHeader = {
            Text(
                text = "共 ${recentJobs.size} 条 · 点击看时间线",
                style = MaterialTheme.typography.labelSmall,
                color = palette.inkTertiary,
            )
        },
    ) {
        recentJobs.forEachIndexed { index, item ->
            TodayRecentJobRow(
                item = item,
                businessDate = businessDate,
                showDivider = index < recentJobs.lastIndex,
                onOpenJobTimeline = onOpenJobTimeline,
                onOpenUnknownReview = onOpenUnknownReview,
            )
        }
    }
}

@Composable
private fun TodayRecentJobRow(
    item: RecentJobItem,
    businessDate: String,
    showDivider: Boolean,
    onOpenJobTimeline: (RecentJobItem) -> Unit,
    onOpenUnknownReview: (String?) -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val job = item.job
    val meta = resolveJobVisualMeta(job.status)
    val isTodayJob = businessDate.isNotBlank() && job.businessDate == businessDate
    val nonTodayBadge = if (!isTodayJob) {
        formatNonTodayDateBadge(job.businessDate, businessDate)
    } else {
        null
    }
    val slotBadge = resolveSlotShortBadge(job.messageSlotId, item.isDailySlot)
    val subtitleText = buildString {
        if (!isTodayJob && job.businessDate.isNotBlank()) {
            append(job.businessDate)
            append(" · ")
        }
        append(item.templateLabel)
        append(" · ")
        append(formatEpochTimestamp(job.confirmedAt ?: job.updatedAt))
        val detail = job.summaryDetail?.trim().orEmpty()
        if (detail.isNotEmpty()) {
            append("\n")
            append(detail)
        }
    }

    FlameListRow(
        title = item.targetName,
        subtitle = subtitleText,
        titleTag = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (nonTodayBadge != null) {
                    FlameMiniTag(text = nonTodayBadge, tone = FlameTone.NEUTRAL)
                }
                FlameMiniTag(
                    text = slotBadge,
                    tone = FlameTone.NEUTRAL,
                )
                if (item.isImageMissing) {
                    FlameMiniTag(text = "待补图", tone = FlameTone.WARNING)
                }
            }
        },
        leading = {
            FlameRowAvatar(tone = meta.tone) {
                Icon(
                    imageVector = meta.icon,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp),
                )
            }
        },
        trailing = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (job.status == JobStatus.UNKNOWN_REQUIRES_REVIEW) {
                    val dangerTone = resolveFlameToneColors(FlameTone.DANGER)
                    Surface(
                        onClick = { onOpenUnknownReview(job.id) },
                        shape = RoundedCornerShape(999.dp),
                        color = dangerTone.container,
                        contentColor = dangerTone.fg,
                        border = BorderStroke(1.dp, dangerTone.border),
                    ) {
                        Text(
                            text = "去核对",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                } else {
                    FlameStatusPill(
                        text = meta.label,
                        tone = meta.tone,
                        showDot = false,
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    contentDescription = "查看任务时间线",
                    tint = palette.inkTertiary,
                    modifier = Modifier.size(16.dp),
                )
            }
        },
        showDivider = showDivider,
        dividerIndent = 60.dp,
        onClick = { onOpenJobTimeline(item) },
    )
}

@Composable
private fun TaskTimelineSheet(
    item: RecentJobItem,
    resolveJobScreenshotFile: (String) -> File?,
    resolveAttemptScreenshotFile: (String) -> File?,
    onDismiss: () -> Unit,
    onOpenUnknownReview: () -> Unit,
    onCopyDiagnosticsLog: (() -> Unit)? = null,
    onFeedbackIssue: (() -> Unit)? = null,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val job = item.job
    val meta = resolveJobVisualMeta(job.status)
    val attemptScreenshots = remember(item.attempts, job.status) {
        item.attempts.associate { attempt ->
            val file = if (attempt.status != AttemptStatus.SUCCEEDED || job.status == JobStatus.UNKNOWN_REQUIRES_REVIEW) {
                resolveAttemptScreenshotFile(attempt.id)
            } else {
                null
            }
            attempt.id to file
        }
    }
    val hasAnyAttemptScreenshot = remember(attemptScreenshots) {
        attemptScreenshots.values.any { it != null }
    }
    val fallbackJobScreenshot = remember(job.id, job.status, job.updatedAt, item.attemptsLoaded, hasAnyAttemptScreenshot) {
        if (item.attemptsLoaded && job.status != JobStatus.SUCCEEDED && !hasAnyAttemptScreenshot) {
            resolveJobScreenshotFile(job.id)
        } else {
            null
        }
    }

    FlameModalSheet(
        onDismissRequest = onDismiss,
        title = item.targetName,
        subtitle = "${job.businessDate} · ${if (item.isDailySlot) "今日自动/批量续火" else "单发测试"} · ${item.templateLabel}",
        trailingHeader = {
            FlameStatusPill(
                text = meta.label,
                tone = meta.tone,
            )
        },
    ) {
        if (!job.summaryDetail.isNullOrBlank() || job.failureClass != null || item.isImageMissing) {
            FlameCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                cornerRadius = 16.dp,
                containerColor = palette.surfaceSubtle,
                contentPadding = PaddingValues(12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "执行摘要 · ${formatEpochTimestamp(job.confirmedAt ?: job.updatedAt)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.inkTertiary,
                    )
                    job.summaryDetail?.takeIf { it.isNotBlank() }?.let { detail ->
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.ink,
                        )
                    }
                    job.failureClass?.let { fc ->
                        Text(
                            text = "失败分类：${failureClassLabel(fc)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = semantics.danger,
                        )
                    }
                    if (item.isImageMissing) {
                        Text(
                            text = "关联图片模板缺少本地图片（待补图）",
                            style = MaterialTheme.typography.labelSmall,
                            color = semantics.warning,
                        )
                    }
                }
            }
        }

        Text(
            text = "执行尝试时间线",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = palette.inkTertiary,
            modifier = Modifier.padding(bottom = 8.dp),
        )

        if (!item.attemptsLoaded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LinearProgressIndicator(
                    color = palette.monoCtaContainer,
                    trackColor = palette.surfaceSubtle,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "正在读取发送尝试明细…",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                )
            }
        } else if (item.attempts.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = palette.surfaceSubtle,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "暂无发送尝试明细记录",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                        modifier = Modifier.padding(14.dp),
                    )
                }
                if (fallbackJobScreenshot != null) {
                    DiagnosticScreenshotCard(
                        file = fallbackJobScreenshot,
                        title = "现场诊断截图",
                        refreshKey = job.updatedAt,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 8.dp),
            ) {
                items(items = item.attempts, key = { it.id }) { attempt ->
                    AttemptTimelineRow(
                        attempt = attempt,
                        screenshotFile = attemptScreenshots[attempt.id],
                    )
                }
                if (fallbackJobScreenshot != null) {
                    item(key = "job_fallback_screenshot") {
                        DiagnosticScreenshotCard(
                            file = fallbackJobScreenshot,
                            title = "现场诊断截图",
                            refreshKey = job.updatedAt,
                        )
                    }
                }
            }
        }

        val isIssueJob = job.status == JobStatus.FAILED_RETRYABLE ||
            job.status == JobStatus.FAILED_TERMINAL ||
            job.status == JobStatus.UNKNOWN_REQUIRES_REVIEW

        Spacer(modifier = Modifier.height(12.dp))

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (job.status == JobStatus.UNKNOWN_REQUIRES_REVIEW) {
                FlameSheetActionRow(
                    text = "立即人工核对发送结果",
                    primary = true,
                    danger = true,
                    onClick = onOpenUnknownReview,
                )
            }
            if (isIssueJob && onFeedbackIssue != null) {
                FlameSheetActionRow(
                    text = "一键反馈此异常（自动带日志）",
                    trailingText = "脱敏直达",
                    primary = job.status != JobStatus.UNKNOWN_REQUIRES_REVIEW,
                    onClick = onFeedbackIssue,
                )
            }
            if (isIssueJob && onCopyDiagnosticsLog != null) {
                FlameSheetActionRow(
                    text = "复制脱敏诊断日志",
                    trailingText = "可发给维护者",
                    onClick = onCopyDiagnosticsLog,
                )
            }
            FlameSheetActionRow(
                text = "关闭",
                onClick = onDismiss,
            )
        }
    }
}

@Composable
internal fun ForceAllConfirmSheet(
    succeededTodayCount: Int,
    localSucceededTodayCount: Int,
    officialLitOnlyTodayCount: Int,
    enabledTargetCount: Int,
    unboundEnabledTargetCount: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val semantics = FlameThemeTokens.semanticColors
    val doneBreakdownText = when {
        localSucceededTodayCount > 0 && officialLitOnlyTodayCount > 0 ->
            "当前已有 $localSucceededTodayCount 位本机已发、$officialLitOnlyTodayCount 位抖音今日已点亮"

        officialLitOnlyTodayCount > 0 ->
            "当前已有 $officialLitOnlyTodayCount 位抖音今日已点亮"

        else ->
            "当前已有 $succeededTodayCount 位本机已发"
    }

    FlameModalSheet(
        onDismissRequest = onDismiss,
        title = "确认对全部启用好友再发一次？",
        subtitle = "按每位好友绑定的模板执行本次批量续火",
        trailingHeader = {
            FlameStatusPill(text = "二次确认", tone = FlameTone.WARNING)
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = semantics.warningContainer,
                border = BorderStroke(1.dp, semantics.warningBorder),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "$doneBreakdownText，确认按各自绑定模板对全部 $enabledTargetCount 位启用好友再发一次吗？（同日本地天数不会重复叠加）",
                        style = MaterialTheme.typography.bodySmall,
                        color = semantics.onWarningContainer,
                    )
                    if (unboundEnabledTargetCount > 0) {
                        Text(
                            text = "提示：其中 $unboundEnabledTargetCount 位启用好友尚未绑定模板，执行时将自动跳过。",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = semantics.onWarningContainer,
                        )
                    }
                }
            }

            LiquidGlassSlideToConfirm(
                label = "右滑确认全量重发",
                confirmedLabel = "已确认，正在加入续火队列…",
                accentColor = FlameThemeTokens.heatmapColors.accent,
                leadingIcon = Icons.Filled.LocalFireDepartment,
                onConfirmed = onConfirm,
            )
            FlameSheetActionRow(
                text = "取消",
                onClick = onDismiss,
            )
        }
    }
}

@Composable
private fun AttemptTimelineRow(
    attempt: SendAttemptEntity,
    screenshotFile: File? = null,
) {
    val palette = FlameThemeTokens.palette
    val (statusText, tone) = when (attempt.status) {
        AttemptStatus.SUCCEEDED -> "成功" to FlameTone.HEALTHY
        AttemptStatus.FAILED -> "失败" to FlameTone.DANGER
        AttemptStatus.RUNNING -> "进行中" to FlameTone.EMBER
    }
    val stageText = when (attempt.stage) {
        "opening_chat" -> "打开会话"
        "sending" -> "写入发送"
        "confirming" -> "等待确认"
        "auth_probe" -> "登录探测"
        else -> attempt.stage
    }
    val methodText = when (attempt.inputMethodUsed) {
        "js_execCommand" -> "JS 写入"
        "android_ime" -> "IME 输入"
        "sticker_click" -> "表情点击"
        "image_chooser" -> "图片选择上传"
        "image_datatransfer" -> "图片注入上传"
        "image_upload" -> "图片上传"
        null -> "--"
        else -> attempt.inputMethodUsed
    }

    val durationLabel = attempt.finishedAt?.let { end ->
        val elapsedMs = (end - attempt.startedAt).coerceAtLeast(0L)
        if (elapsedMs < 1000L) {
            "${elapsedMs}ms"
        } else {
            String.format(Locale.US, "%.1fs", elapsedMs / 1000.0)
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = palette.surfaceSubtle,
        border = BorderStroke(1.dp, palette.hairline),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = "第 ${attempt.attemptNo} 次 · $stageText · $methodText",
                        style = MaterialTheme.typography.labelLarge,
                        color = palette.ink,
                    )
                    val failHint = attempt.failureClass?.let(::failureClassLabel)
                    val metaLine = buildString {
                        append(formatEpochTimeOnly(attempt.startedAt))
                        attempt.finishedAt?.let {
                            append(" – ")
                            append(formatEpochTimeOnly(it))
                        }
                        if (durationLabel != null) {
                            append(" (")
                            append(durationLabel)
                            append(")")
                        }
                        if (failHint != null) {
                            append(" · ")
                            append(failHint)
                        }
                    }
                    Text(
                        text = metaLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                    )
                }
                FlameStatusPill(
                    text = statusText,
                    tone = tone,
                    showDot = false,
                )
            }

            if (screenshotFile != null) {
                DiagnosticScreenshotCard(
                    file = screenshotFile,
                    title = "第 ${attempt.attemptNo} 次尝试现场截图",
                    refreshKey = attempt.finishedAt ?: attempt.startedAt,
                )
            }
        }
    }
}

@Composable
internal fun ReloginChoiceSheet(
    onDismiss: () -> Unit,
    onPreserveSession: () -> Unit,
    onClearAndRelogin: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors

    FlameModalSheet(
        onDismissRequest = onDismiss,
        title = "选择扫码 / 重登方式",
        subtitle = "当前已有登录配置，请明确选择保留当前会话或清理后换号",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FlameCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 16.dp,
                containerColor = palette.surfaceSubtle,
                contentPadding = PaddingValues(14.dp),
                onClick = onPreserveSession,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    FlameRowAvatar(tone = FlameTone.HEALTHY) {
                        Icon(
                            imageVector = Icons.Outlined.QrCodeScanner,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            text = "打开当前抖音网页（保留登录态排查）",
                            style = MaterialTheme.typography.titleSmall,
                            color = palette.ink,
                        )
                        Text(
                            text = "不清理 Cookie 与本地缓存，直接打开网页核对聊天列表或页面状态。",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary,
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                        contentDescription = null,
                        tint = palette.inkTertiary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            FlameCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 16.dp,
                containerColor = semantics.warningContainer,
                borderColor = semantics.warningBorder,
                contentPadding = PaddingValues(14.dp),
                onClick = onClearAndRelogin,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    FlameRowAvatar(tone = FlameTone.WARNING) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            text = "退出并清理 Cookie 重新扫码",
                            style = MaterialTheme.typography.titleSmall,
                            color = semantics.onWarningContainer,
                        )
                        Text(
                            text = "彻底清除当前 Cookie 与 WebStorage 后展示全新二维码，用于重登或更换抖音号。",
                            style = MaterialTheme.typography.bodySmall,
                            color = semantics.onWarningContainer.copy(alpha = 0.85f),
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                        contentDescription = null,
                        tint = semantics.warning,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(2.dp))

            FlameSheetActionRow(
                text = "取消",
                onClick = onDismiss,
            )
        }
    }
}

@Composable
internal fun UnknownReviewSheet(
    item: UnknownJobReviewItem,
    screenshotFile: File?,
    isResolving: Boolean,
    onConfirmSucceeded: () -> Unit,
    onConfirmCancelled: () -> Unit,
    onCopyDiagnosticsLog: (() -> Unit)? = null,
    onFeedbackIssue: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val isDark = FlameThemeTokens.isDark

    FlameModalSheet(
        onDismissRequest = { if (!isResolving) onDismiss() },
        title = "人工核对未知发送结果",
        subtitle = "严禁自动重发 · 请先在手机抖音核对聊天记录",
        trailingHeader = {
            FlameStatusPill(text = "待人工核对", tone = FlameTone.DANGER)
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FlameCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 16.dp,
                containerColor = palette.surfaceSubtle,
                contentPadding = PaddingValues(13.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "好友：${item.targetName}",
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.ink,
                    )
                    Text(
                        text = "日期：${item.job.businessDate} · ${if (item.isDailySlot) "今日自动/批量续火" else "单发测试"} · ${item.templateLabel}",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                    )
                    item.job.summaryDetail?.takeIf { it.isNotBlank() }?.let { detail ->
                        Text(
                            text = "原因：$detail",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary,
                        )
                    }
                }
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = semantics.dangerContainer,
                border = BorderStroke(1.dp, semantics.dangerBorder),
            ) {
                Text(
                    text = "系统已触发过发送动作但未能从页面确认回执，为防重复发消息，严禁自动重发。请先打开手机抖音查看聊天记录，再从以下两项中终裁：",
                    style = MaterialTheme.typography.bodySmall,
                    color = semantics.onDangerContainer,
                    modifier = Modifier.padding(12.dp),
                )
            }

            DiagnosticScreenshotCard(
                file = screenshotFile,
                title = "现场诊断截图",
                refreshKey = item.job.updatedAt,
                showMissingHint = true,
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Surface(
                onClick = onConfirmSucceeded,
                enabled = !isResolving,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                shape = RoundedCornerShape(14.dp),
                color = if (isResolving) palette.surfaceSubtle else semantics.healthy,
                contentColor = when {
                    isResolving -> palette.inkTertiary
                    isDark -> Color(0xFF06281E)
                    else -> Color.White
                },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CheckCircle,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "我在抖音里看到发出了（标为已成功）",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            FlameSheetActionRow(
                text = "确认没发出（标为今日取消，不再自动发）",
                enabled = !isResolving,
                onClick = onConfirmCancelled,
            )

            if (onFeedbackIssue != null) {
                FlameSheetActionRow(
                    text = "一键反馈此异常（自动带日志）",
                    trailingText = "脱敏直达",
                    enabled = !isResolving,
                    onClick = onFeedbackIssue,
                )
            }

            if (onCopyDiagnosticsLog != null) {
                FlameSheetActionRow(
                    text = "复制脱敏诊断日志",
                    trailingText = "可发给维护者",
                    enabled = !isResolving,
                    onClick = onCopyDiagnosticsLog,
                )
            }

            FlameSheetActionRow(
                text = "暂不处理",
                enabled = !isResolving,
                onClick = onDismiss,
            )
        }
    }
}

@Composable
internal fun CooldownDetailSheet(
    account: AccountEntity,
    stats: List<SanitizedFailureStat>,
    isResolving: Boolean,
    onRecover: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors

    FlameModalSheet(
        onDismissRequest = { if (!isResolving) onDismiss() },
        title = "连续失败熔断详情",
        subtitle = "已连续 ${account.failureStreak} 轮自动发送全员终态失败",
        trailingHeader = {
            FlameStatusPill(text = "已熔断", tone = FlameTone.WARNING)
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = semantics.warningContainer,
                border = BorderStroke(1.dp, semantics.warningBorder),
            ) {
                Text(
                    text = "系统为避免持续异常发信已暂停自动调度。请核查好友是否同名冲突、绑定模板是否可用或网页是否正常，确认后解除熔断。",
                    style = MaterialTheme.typography.bodySmall,
                    color = semantics.onWarningContainer,
                    modifier = Modifier.padding(12.dp),
                )
            }

            if (stats.isNotEmpty()) {
                FlameGroupedSection(title = "近期脱敏失败分类统计") {
                    stats.forEachIndexed { index, stat ->
                        FlameListRow(
                            title = failureClassLabel(stat.failureClass),
                            trailing = {
                                Text(
                                    text = "${stat.count} 次",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = palette.inkSecondary,
                                )
                            },
                            showDivider = index < stats.lastIndex,
                        )
                    }
                }
            }

            FlameSheetActionRow(
                text = "解除熔断并恢复运行",
                primary = true,
                enabled = !isResolving,
                onClick = onRecover,
            )

            FlameSheetActionRow(
                text = "稍后处理",
                enabled = !isResolving,
                onClick = onDismiss,
            )
        }
    }
}

@Composable
internal fun DomBrokenSheet(
    onOpenDiagnostics: () -> Unit,
    onDismiss: () -> Unit,
) {
    val semantics = FlameThemeTokens.semanticColors

    FlameModalSheet(
        onDismissRequest = onDismiss,
        title = "网页核心结构异常",
        subtitle = "已暂停自动续火以避免误发",
        trailingHeader = {
            FlameStatusPill(text = "结构异常", tone = FlameTone.DANGER)
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = semantics.dangerContainer,
                border = BorderStroke(1.dp, semantics.dangerBorder),
            ) {
                Text(
                    text = "抖音网页聊天页骨架选择器未命中，系统已暂停自动续火以避免误发。请前往「网页诊断与定位器维护」运行只读网页结构体检或更新定位器覆写。",
                    style = MaterialTheme.typography.bodySmall,
                    color = semantics.onDangerContainer,
                    modifier = Modifier.padding(12.dp),
                )
            }

            FlameSheetActionRow(
                text = "前往诊断页体检 / 覆写",
                primary = true,
                onClick = onOpenDiagnostics,
            )

            FlameSheetActionRow(
                text = "稍后处理",
                onClick = onDismiss,
            )
        }
    }
}

@Composable
internal fun UrgentAuthPromptSheet(
    category: UrgentCategory,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isVerify = category == UrgentCategory.VERIFICATION_REQUIRED
    val tone = if (isVerify) FlameTone.WARNING else FlameTone.DANGER
    val toneColors = resolveFlameToneColors(tone)

    FlameModalSheet(
        onDismissRequest = onDismiss,
        title = if (isVerify) "需要本人完成身份验证" else "抖音登录态已失效",
        subtitle = if (isVerify) "已保留当前登录态并暂停后续发信" else "连续两次登录校验未通过，自动续火已暂停",
        trailingHeader = {
            FlameStatusPill(
                text = if (isVerify) "需验证" else "登录失效",
                tone = tone,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = toneColors.container,
                border = BorderStroke(1.dp, toneColors.border),
            ) {
                Text(
                    text = if (isVerify) {
                        "抖音网页触发了安全验证弹窗，系统已保留当前登录态并暂停后续发信，请打开网页亲自完成验证。"
                    } else {
                        "连续两次登录状态检测未通过，自动续火已暂停，请打开网页重新扫码登录。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = toneColors.onContainer,
                    modifier = Modifier.padding(12.dp),
                )
            }

            FlameSheetActionRow(
                text = if (isVerify) "前往保留态验证" else "前往扫码登录",
                primary = true,
                danger = !isVerify,
                onClick = onConfirm,
            )

            FlameSheetActionRow(
                text = "暂不处理",
                onClick = onDismiss,
            )
        }
    }
}

@Composable
internal fun ManualBatchFeedbackSheet(
    feedback: ManualBatchFeedback,
    onDismiss: () -> Unit,
    onOpenUnknownReview: () -> Unit,
    onOpenLogin: () -> Unit,
    onRecoverCooldown: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTargets: () -> Unit,
) {
    val isHardBlock = feedback.reason == ManualBatchBlockReason.UNKNOWN_OR_INFLIGHT
    val tone = if (isHardBlock) FlameTone.DANGER else FlameTone.WARNING
    val toneColors = resolveFlameToneColors(tone)

    FlameModalSheet(
        onDismissRequest = onDismiss,
        title = feedback.title,
        trailingHeader = {
            FlameStatusPill(
                text = if (isHardBlock) "安全拦截" else "提示",
                tone = tone,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = toneColors.container,
                border = BorderStroke(1.dp, toneColors.border),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = if (isHardBlock) {
                            Icons.Outlined.VerifiedUser
                        } else {
                            Icons.Outlined.WarningAmber
                        },
                        contentDescription = null,
                        tint = toneColors.fg,
                        modifier = Modifier.size(19.dp),
                    )
                    Text(
                        text = feedback.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = toneColors.onContainer,
                    )
                }
            }

            when {
                feedback.canJumpToUnknownReview -> FlameSheetActionRow(
                    text = "立即去核对",
                    primary = true,
                    danger = true,
                    onClick = onOpenUnknownReview,
                )

                feedback.canJumpToLogin -> FlameSheetActionRow(
                    text = "前往登录 / 验证",
                    primary = true,
                    onClick = onOpenLogin,
                )

                feedback.canRecoverCooldown -> FlameSheetActionRow(
                    text = "解除熔断并恢复",
                    primary = true,
                    onClick = onRecoverCooldown,
                )

                feedback.canJumpToSettings -> FlameSheetActionRow(
                    text = "前往设置处理",
                    primary = true,
                    onClick = onOpenSettings,
                )

                feedback.canJumpToTargets -> FlameSheetActionRow(
                    text = if (feedback.reason == ManualBatchBlockReason.NO_BOUND_TEMPLATES) {
                        "前往好友页绑定"
                    } else {
                        "前往好友页"
                    },
                    primary = true,
                    onClick = onOpenTargets,
                )
            }

            FlameSheetActionRow(
                text = "关闭",
                onClick = onDismiss,
            )
        }
    }
}

private data class JobVisualMeta(
    val label: String,
    val tone: FlameTone,
    val icon: ImageVector,
)

private fun resolveJobVisualMeta(status: JobStatus): JobVisualMeta = when (status) {
    JobStatus.SUCCEEDED -> JobVisualMeta("已确认", FlameTone.HEALTHY, Icons.Outlined.CheckCircle)
    JobStatus.UNKNOWN_REQUIRES_REVIEW -> JobVisualMeta("待核对", FlameTone.DANGER, Icons.AutoMirrored.Outlined.HelpOutline)
    JobStatus.CANCELLED -> JobVisualMeta("已取消", FlameTone.NEUTRAL, Icons.Outlined.Cancel)
    JobStatus.FAILED_RETRYABLE -> JobVisualMeta("待重试", FlameTone.WARNING, Icons.Outlined.Refresh)
    JobStatus.FAILED_TERMINAL -> JobVisualMeta("终态失败", FlameTone.DANGER, Icons.Outlined.ErrorOutline)
    JobStatus.LEASED,
    JobStatus.OPENING_CHAT,
    JobStatus.SENDING,
    JobStatus.CONFIRMING,
    -> JobVisualMeta("执行中", FlameTone.EMBER, Icons.Outlined.Sync)
    JobStatus.SCHEDULED -> JobVisualMeta("已计划", FlameTone.NEUTRAL, Icons.Outlined.Schedule)
}

private fun formatScheduleSummary(state: TodayUiState): String {
    val account = state.account ?: return "尚未初始化账号配置"
    if (!account.enabled || account.status == AccountStatus.PAUSED) {
        return "每日自动定时已暂停（可在设置页开启）"
    }
    if (state.authRecheckAtEpochMs != null && account.authFailCount == 1) {
        return "登录态待复判 · 预计 ${formatWakeTime(state.authRecheckAtEpochMs, account.timezone)} 复检"
    }
    if (account.status != AccountStatus.HEALTHY) {
        return "自动调度已暂挂（当前：${accountStatusLabel(account.status)}）"
    }
    val nextMs = state.nextAutoTriggerAtEpochMs
        ?: return "今日暂无后续排班 · 窗口 ${account.sendWindowStart}–${account.sendWindowEnd}"
    return "下次自动：${formatWakeTime(nextMs, account.timezone)} · 窗口 ${account.sendWindowStart}–${account.sendWindowEnd}"
}

private fun formatWakeTime(epochMs: Long, timezone: String): String {
    val zoneId = DailySchedulePlanner.resolveZoneId(timezone)
    val target = ZonedDateTime.ofInstant(Instant.ofEpochMilli(epochMs), zoneId)
    val today = LocalDate.now(zoneId)
    val timeStr = TIME_FORMATTER.format(target)
    return when (target.toLocalDate()) {
        today -> "今天 $timeStr"
        today.plusDays(1) -> "明天 $timeStr"
        else -> DATE_TIME_FORMATTER.format(target)
    }
}

private fun formatEpochTimestamp(epochMs: Long): String {
    val zdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(epochMs), ZoneId.systemDefault())
    return DATE_TIME_FORMATTER.format(zdt)
}

private fun formatEpochTimeOnly(epochMs: Long): String {
    val zdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(epochMs), ZoneId.systemDefault())
    return TIME_SEC_FORMATTER.format(zdt)
}

private fun failureClassLabel(failureClass: FailureClass): String = when (failureClass) {
    FailureClass.NETWORK -> "网络异常"
    FailureClass.AUTH -> "登录失效"
    FailureClass.VERIFICATION -> "风控验证"
    FailureClass.TARGET_UNCERTAIN -> "目标/身份不确定"
    FailureClass.DOM_CHANGED -> "页面结构变化"
    FailureClass.UNKNOWN_OUTCOME -> "发送结果未明"
    FailureClass.OTHER -> "其他错误"
}

private fun resolveSlotShortBadge(messageSlotId: String, isDailySlot: Boolean): String = when {
    isDailySlot -> "每日"
    messageSlotId.startsWith(SendGuard.MANUAL_BATCH_SLOT_PREFIX) -> "批量"
    else -> "单发"
}

private fun formatNonTodayDateBadge(jobBusinessDate: String, todayBusinessDate: String): String {
    if (jobBusinessDate.isBlank()) return "往日"
    val parsedJob = runCatching { LocalDate.parse(jobBusinessDate) }.getOrNull()
    val parsedToday = runCatching { LocalDate.parse(todayBusinessDate) }.getOrNull()
    if (parsedJob != null && parsedToday != null) {
        return when (parsedJob) {
            parsedToday.minusDays(1) -> "昨日"
            parsedToday.minusDays(2) -> "前日"
            else -> String.format(Locale.US, "%02d-%02d", parsedJob.monthValue, parsedJob.dayOfMonth)
        }
    }
    return jobBusinessDate.takeLast(5)
}

private fun buildSanitizedTodayJobIssueDraft(item: RecentJobItem): Pair<String, String> {
    val job = item.job
    val statusLabel = resolveJobVisualMeta(job.status).label
    val fcLabel = job.failureClass?.let(::failureClassLabel) ?: "未知分类"
    val errorCode = item.attempts.lastOrNull()?.errorCode?.trim()?.takeIf { it.isNotEmpty() }
    val title = "续火任务$statusLabel：$fcLabel"
    val content = buildString {
        append("在 ${job.businessDate} 执行续火任务时出现异常（状态：$statusLabel，分类：$fcLabel，尝试 ${job.attemptCount} 次")
        if (errorCode != null) {
            append("，错误码：$errorCode")
        }
        append("）。已自动附带脱敏诊断日志，请协助排查原因。")
    }
    return title to content
}

private fun copyTodayDiagnosticsToClipboard(context: Context, text: String): Boolean = try {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    if (clipboard != null) {
        clipboard.setPrimaryClip(ClipData.newPlainText("flame_sanitized_diagnostics", text))
        true
    } else {
        false
    }
} catch (_: Throwable) {
    false
}

private val TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm")
private val TIME_SEC_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss")
private val DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("MM-dd HH:mm")
