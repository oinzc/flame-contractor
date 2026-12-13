package io.github.oinzc.flamecontractor.ui.settings

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.VerticalDivider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.oinzc.flamecontractor.ui.components.flamePressScale
import io.github.oinzc.flamecontractor.ui.components.performFlameLightTick
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.liquidCrystalSurface
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.liquidFocusRing
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.oinzc.flamecontractor.core.backup.BackupArchiveCodec
import io.github.oinzc.flamecontractor.core.backup.BackupCodec
import io.github.oinzc.flamecontractor.core.backup.BackupManager
import io.github.oinzc.flamecontractor.core.backup.RoomBackupStore
import io.github.oinzc.flamecontractor.core.diagnostics.DiagnosticLogStore
import io.github.oinzc.flamecontractor.core.notify.BarkNotifier
import io.github.oinzc.flamecontractor.core.notify.EncryptedSecretStore
import io.github.oinzc.flamecontractor.core.selectors.SelectorBundleStore
import io.github.oinzc.flamecontractor.core.support.FeedbackKind
import io.github.oinzc.flamecontractor.core.support.FeedbackPreFillDraft
import io.github.oinzc.flamecontractor.core.support.FeedbackThreadManager
import io.github.oinzc.flamecontractor.core.theme.ThemeMode
import io.github.oinzc.flamecontractor.core.theme.ThemePreferencesStore
import io.github.oinzc.flamecontractor.core.theme.UiDisplayMode
import io.github.oinzc.flamecontractor.core.update.AppUpdateManager
import io.github.oinzc.flamecontractor.core.update.AppUpdateUiState
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.data.db.DEFAULT_ACCOUNT_ID
import io.github.oinzc.flamecontractor.data.db.FlameDatabase
import io.github.oinzc.flamecontractor.data.db.ScanRunEntity
import io.github.oinzc.flamecontractor.data.db.ScanRunStatus
import io.github.oinzc.flamecontractor.scheduler.DailySchedulePlanner
import io.github.oinzc.flamecontractor.scheduler.ScheduleCoordinator
import io.github.oinzc.flamecontractor.ui.components.FLAME_SETTINGS_SPLIT_MIN_WIDTH
import io.github.oinzc.flamecontractor.ui.components.FlameModalSheet
import io.github.oinzc.flamecontractor.ui.components.FlameMotionSpec
import io.github.oinzc.flamecontractor.ui.components.FlameSheetActionRow
import io.github.oinzc.flamecontractor.ui.components.FlameStatusPill
import io.github.oinzc.flamecontractor.ui.components.FlameTone
import io.github.oinzc.flamecontractor.ui.components.LocalFlameChromeHandlesGlobalNav
import io.github.oinzc.flamecontractor.ui.components.LocalFlameWindowLayout
import io.github.oinzc.flamecontractor.ui.components.rememberReducedMotion
import io.github.oinzc.flamecontractor.ui.components.resolveFlameToneColors
import io.github.oinzc.flamecontractor.ui.setup.SetupReadinessBuilder
import io.github.oinzc.flamecontractor.ui.shell.SettingsSection
import io.github.oinzc.flamecontractor.ui.shell.resolveDefaultSplitSettingsSection
import io.github.oinzc.flamecontractor.ui.theme.FlameThemeTokens
import java.io.IOException
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsRoute(
    database: FlameDatabase,
    selectorBundleStore: SelectorBundleStore,
    secretStore: EncryptedSecretStore,
    barkNotifier: BarkNotifier,
    scheduleCoordinator: ScheduleCoordinator,
    themePreferencesStore: ThemePreferencesStore? = null,
    activeSection: SettingsSection? = null,
    onSelectSection: (SettingsSection?) -> Unit = {},
    onStartOnboardingWizard: () -> Unit = {},
    onOpenLoginForActiveAccount: () -> Unit = {},
    onOpenInspectWebViewForActiveAccount: () -> Unit = onOpenLoginForActiveAccount,
    onOpenTargetsTab: () -> Unit = {},
    survivalRefreshNonce: Long = 0L,
    onBack: () -> Unit = {},
    modifier: Modifier = Modifier,
    backupManager: BackupManager = BackupManager(
        store = RoomBackupStore(database),
        onScheduleChanged = { scheduleCoordinator.rescheduleAll() },
    ),
    accountId: String = DEFAULT_ACCOUNT_ID,
    diagnosticLogStore: DiagnosticLogStore? = null,
    pendingFeedbackDraft: FeedbackPreFillDraft? = null,
    onConsumeFeedbackDraft: (Long) -> Unit = {},
    onOpenFeedbackWithDraft: (FeedbackPreFillDraft) -> Unit = { onSelectSection(SettingsSection.ABOUT) },
    appUpdateManager: AppUpdateManager? = null,
    feedbackThreadManager: FeedbackThreadManager? = null,
    unreadFeedbackCount: Int = 0,
    initialFeedbackIssueNumber: Int? = null,
    onConsumeInitialFeedbackIssue: () -> Unit = {},
    externalLeaveGuardNonce: Long = 0L,
    onUnsavedScheduleGuardActiveChanged: (Boolean) -> Unit = {},
    onExternalLeaveApproved: () -> Unit = {},
    onExternalLeaveCancelled: () -> Unit = {},
    onReplayIntroCurtain: () -> Unit = {},
    onPreviewGlassToast: () -> Unit = {},
) {
    val context = LocalContext.current
    val resolvedAccountId = accountId.trim().ifEmpty { DEFAULT_ACCOUNT_ID }
    val resolvedThemeStore = remember(context, themePreferencesStore) {
        themePreferencesStore ?: ThemePreferencesStore.fromContext(context)
    }
    val themePreference by resolvedThemeStore.preference.collectAsState()
    val updateStateFlow: StateFlow<AppUpdateUiState?> = remember(appUpdateManager) {
        appUpdateManager?.state ?: MutableStateFlow(null)
    }
    val updateUiState by updateStateFlow.collectAsState()

    val factory = remember(
        context,
        database,
        selectorBundleStore,
        secretStore,
        barkNotifier,
        scheduleCoordinator,
        backupManager,
        resolvedAccountId,
        diagnosticLogStore,
    ) {
        SettingsViewModel.factory(
            context = context,
            database = database,
            selectorBundleStore = selectorBundleStore,
            secretStore = secretStore,
            barkNotifier = barkNotifier,
            scheduleCoordinator = scheduleCoordinator,
            backupManager = backupManager,
            accountId = resolvedAccountId,
            diagnosticLogStore = diagnosticLogStore,
        )
    }
    val viewModel: SettingsViewModel = viewModel(
        key = "settings_$resolvedAccountId",
        factory = factory,
    )
    val uiState by viewModel.uiState.collectAsState()
    val coroutineScope = rememberCoroutineScope()
    var isSafIoBusy by remember(resolvedAccountId) { mutableStateOf(false) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshSurvivalChecks()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(survivalRefreshNonce) {
        if (survivalRefreshNonce > 0L) {
            viewModel.refreshSurvivalChecks()
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.refreshSurvivalChecks()
        if (!granted) {
            RomSurvivalChecker.openNotificationSettings(context)
        }
    }

    val requestOrOpenNotifications: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            val opened = RomSurvivalChecker.openNotificationSettings(context)
            if (!opened) {
                Toast.makeText(context, "未能直接打开系统通知设置页，请前往系统设置手动开启", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val handleSurvivalAction: (SurvivalCheckId) -> Unit = { checkId ->
        when (checkId) {
            SurvivalCheckId.NOTIFICATIONS -> requestOrOpenNotifications()
            SurvivalCheckId.OVERLAY_AUTO_RETURN -> {
                if (!RomSurvivalChecker.openOverlayPermissionSettings(context)) {
                    Toast.makeText(
                        context,
                        "未能打开悬浮窗权限设置，请在系统设置中允许「显示在其他应用上层」",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }

            SurvivalCheckId.BATTERY_OPTIMIZATION -> {
                if (!RomSurvivalChecker.openBatteryOptimizationSettings(context)) {
                    Toast.makeText(context, "未能打开系统省电设置，请在系统设置中放行本应用", Toast.LENGTH_SHORT).show()
                }
            }

            SurvivalCheckId.EXACT_ALARM -> {
                if (!RomSurvivalChecker.openExactAlarmSettings(context)) {
                    Toast.makeText(context, "未能打开精确闹钟权限设置页", Toast.LENGTH_SHORT).show()
                }
            }

            SurvivalCheckId.OEM_BACKGROUND_AUTOSTART -> {
                if (!RomSurvivalChecker.openOemBackgroundSettings(context)) {
                    Toast.makeText(context, "未能打开厂商后台设置页，请在系统设置中允许自启动与后台运行", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val exportZipBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            isSafIoBusy = true
            try {
                val result = withContext(Dispatchers.IO) {
                    val outputStream = try {
                        context.contentResolver.openOutputStream(uri, "wt")
                    } catch (_: Throwable) {
                        null
                    } ?: context.contentResolver.openOutputStream(uri)
                        ?: throw IOException("无法打开目标文件输出流")
                    outputStream.use { stream ->
                        viewModel.exportBackupZipToStream(stream)
                    }
                }
                viewModel.onBackupZipExportCompleted(result)
            } catch (ce: CancellationException) {
                throw ce
            } catch (exc: Throwable) {
                viewModel.onBackupExportFailed(
                    exc.message?.takeIf { it.isNotBlank() }
                        ?: "导出完整备份失败（${exc.javaClass.simpleName}）",
                )
            } finally {
                isSafIoBusy = false
            }
        }
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            isSafIoBusy = true
            try {
                val json = viewModel.prepareExportBackupJson()
                withContext(Dispatchers.IO) {
                    val outputStream = try {
                        context.contentResolver.openOutputStream(uri, "wt")
                    } catch (_: Throwable) {
                        null
                    } ?: context.contentResolver.openOutputStream(uri)
                        ?: throw IOException("无法打开目标文件输出流")
                    outputStream.use { stream ->
                        stream.write(json.toByteArray(Charsets.UTF_8))
                        stream.flush()
                    }
                }
                viewModel.onBackupExportCompleted()
            } catch (ce: CancellationException) {
                throw ce
            } catch (exc: Throwable) {
                viewModel.onBackupExportFailed(
                    exc.message?.takeIf { it.isNotBlank() }
                        ?: "导出备份失败（${exc.javaClass.simpleName}）",
                )
            } finally {
                isSafIoBusy = false
            }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            isSafIoBusy = true
            try {
                val payload = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        BackupArchiveCodec.readArchiveOrJson(stream)
                    } ?: throw IOException("无法读取所选备份文件")
                }
                viewModel.inspectBackupPayload(payload)
            } catch (ce: CancellationException) {
                throw ce
            } catch (exc: Throwable) {
                viewModel.onBackupReadFailed(
                    exc.message?.takeIf { it.isNotBlank() }
                        ?: "读取备份文件失败（${exc.javaClass.simpleName}）",
                )
            } finally {
                isSafIoBusy = false
            }
        }
    }

    val launchZipBackupExport: () -> Unit = {
        val zoneId = DailySchedulePlanner.resolveZoneId(uiState.accountTimezone)
        val suggestedName = BackupArchiveCodec.defaultZipBackupFileName(LocalDate.now(zoneId))
        try {
            exportZipBackupLauncher.launch(suggestedName)
        } catch (_: ActivityNotFoundException) {
            viewModel.onBackupExportFailed("未找到系统文件保存选择器")
        }
    }

    val launchJsonBackupExport: () -> Unit = {
        val zoneId = DailySchedulePlanner.resolveZoneId(uiState.accountTimezone)
        val suggestedName = BackupCodec.defaultBackupFileName(LocalDate.now(zoneId))
        try {
            exportBackupLauncher.launch(suggestedName)
        } catch (_: ActivityNotFoundException) {
            viewModel.onBackupExportFailed("未找到系统文件保存选择器")
        }
    }

    val launchBackupImport: () -> Unit = {
        try {
            importBackupLauncher.launch(
                arrayOf(
                    "application/zip",
                    "application/x-zip-compressed",
                    "application/json",
                    "text/plain",
                    "*/*",
                ),
            )
        } catch (_: ActivityNotFoundException) {
            viewModel.onBackupReadFailed("未找到系统文件选择器")
        }
    }

    val openChannelSettings: (String) -> Unit = { channelId ->
        if (!RomSurvivalChecker.openNotificationChannelSettings(context, channelId)) {
            Toast.makeText(context, "未能打开通知通道设置页", Toast.LENGTH_SHORT).show()
        }
    }

    val openBackgroundPopupSettings: () -> Unit = {
        if (!RomSurvivalChecker.openBackgroundPopupSettings(context)) {
            Toast.makeText(context, "未能打开「后台弹出界面」权限设置页", Toast.LENGTH_SHORT).show()
        }
    }

    val openOemPowerSettings: () -> Unit = {
        if (!RomSurvivalChecker.openOemPowerSettings(context)) {
            Toast.makeText(context, "未能打开省电 / 后台策略设置页", Toast.LENGTH_SHORT).show()
        }
    }

    val reducedMotion = rememberReducedMotion()
    val layout = LocalFlameWindowLayout.current
    val chromeHandlesGlobalNav = LocalFlameChromeHandlesGlobalNav.current
    val readiness = remember(
        uiState.survivalSnapshot,
        uiState.accountStatus,
        uiState.enabledTargetCount,
    ) {
        SetupReadinessBuilder.build(
            survivalSnapshot = uiState.survivalSnapshot,
            accountStatus = uiState.accountStatus,
            enabledTargetCount = uiState.enabledTargetCount,
        )
    }

    var pendingLeaveAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pendingLeaveIsExternal by remember { mutableStateOf(false) }
    var lastHandledExternalGuardNonce by remember { mutableStateOf(0L) }
    var scheduleGuardActive by remember { mutableStateOf(false) }

    LaunchedEffect(scheduleGuardActive) {
        onUnsavedScheduleGuardActiveChanged(scheduleGuardActive)
    }
    DisposableEffect(Unit) {
        onDispose {
            onUnsavedScheduleGuardActiveChanged(false)
        }
    }

    LaunchedEffect(externalLeaveGuardNonce) {
        if (externalLeaveGuardNonce > 0L && externalLeaveGuardNonce != lastHandledExternalGuardNonce) {
            lastHandledExternalGuardNonce = externalLeaveGuardNonce
            if (uiState.hasAnyUnsavedSchedulePageChanges) {
                pendingLeaveIsExternal = true
                pendingLeaveAction = onExternalLeaveApproved
            } else {
                onExternalLeaveApproved()
            }
        }
    }

    val guardScheduleLeave: (() -> Unit) -> Unit = { proceed ->
        if (uiState.hasAnyUnsavedSchedulePageChanges) {
            pendingLeaveIsExternal = false
            pendingLeaveAction = proceed
        } else {
            proceed()
        }
    }

    @Composable
    fun renderSectionPage(
        section: SettingsSection,
        embeddedInSplitPane: Boolean,
    ) {
        when (section) {
            SettingsSection.APPEARANCE -> SettingsAppearancePage(
                themePreference = themePreference,
                onSelectThemeMode = resolvedThemeStore::setThemeMode,
                onSelectHeatmapPalette = resolvedThemeStore::setHeatmapPalette,
                onSelectHomeHeatmapStyle = resolvedThemeStore::setHomeHeatmapStyle,
                onOpenWidgets = { onSelectSection(SettingsSection.WIDGETS) },
                onReplayIntroCurtain = onReplayIntroCurtain,
                onPreviewGlassToast = onPreviewGlassToast,
                onBack = onBack,
                embeddedInSplitPane = embeddedInSplitPane,
            )

            SettingsSection.WIDGETS -> SettingsWidgetsPage(
                onBack = onBack,
                embeddedInSplitPane = embeddedInSplitPane,
            )

            SettingsSection.SCHEDULE -> SettingsSchedulePage(
                uiState = uiState,
                onAccountEnabledChanged = viewModel::onAccountEnabledChanged,
                onSkipScheduledOfficialLitChanged = viewModel::onSkipScheduledOfficialLitChanged,
                onScheduleTriggerModeChanged = viewModel::onScheduleTriggerModeChanged,
                onWindowStartTimePicked = viewModel::onWindowStartTimePicked,
                onWindowEndTimePicked = viewModel::onWindowEndTimePicked,
                onFixedTimePicked = viewModel::onFixedTimePicked,
                onJitterMinutesSelected = viewModel::onJitterMinutesSelected,
                onCooldownRangeSelected = viewModel::onCooldownRangeSelected,
                onRestoreDefaultRhythm = viewModel::onRestoreDefaultRhythm,
                onSaveScheduleConfig = viewModel::saveScheduleConfig,
                onResetScheduleDraft = viewModel::resetScheduleDraftFromSaved,
                onAutoScanEnabledChanged = viewModel::onAutoScanEnabledChanged,
                onAutoScanIntervalHoursChanged = viewModel::onAutoScanIntervalHoursChanged,
                onSelectAutoScanPresetHours = viewModel::selectAutoScanPresetHours,
                onStepAutoScanIntervalHours = viewModel::stepAutoScanIntervalHours,
                onSaveAutoScanConfig = viewModel::saveAutoScanConfig,
                onResetAutoScanDraft = viewModel::resetAutoScanDraftFromSaved,
                onBack = { guardScheduleLeave(onBack) },
                embeddedInSplitPane = embeddedInSplitPane,
                onSaveAllPendingChanges = { viewModel.saveAllPendingSchedulePageChanges() },
                onDiscardAllPendingChanges = viewModel::discardUnsavedSchedulePageChanges,
            )

            SettingsSection.NOTIFICATIONS -> SettingsNotificationsPage(
                uiState = uiState,
                onBarkInputChanged = viewModel::onBarkInputChanged,
                onSaveBarkConfig = viewModel::saveBarkConfig,
                onClearBarkConfig = viewModel::clearBarkConfig,
                onSendBarkTestProbe = viewModel::sendBarkTestProbe,
                onRequestOrOpenNotifications = requestOrOpenNotifications,
                onOpenChannelSettings = openChannelSettings,
                onBack = onBack,
                embeddedInSplitPane = embeddedInSplitPane,
            )

            SettingsSection.SURVIVAL -> SettingsSurvivalPage(
                uiState = uiState,
                onOpenSurvivalAction = handleSurvivalAction,
                onOpenBackgroundPopupSettings = openBackgroundPopupSettings,
                onOpenOemPowerSettings = openOemPowerSettings,
                onAutostartConfirmedChanged = viewModel::setAutostartGuidanceConfirmed,
                onRefreshSurvivalChecks = viewModel::refreshSurvivalChecks,
                onStartWakeSelfTest = viewModel::startWakeSelfTest,
                onCancelWakeSelfTest = viewModel::cancelWakeSelfTest,
                onReconcileWakeSelfTest = viewModel::reconcileWakeSelfTest,
                onOpenLogin = onOpenLoginForActiveAccount,
                onOpenTargets = onOpenTargetsTab,
                onStartOnboardingWizard = onStartOnboardingWizard,
                onBack = onBack,
                embeddedInSplitPane = embeddedInSplitPane,
            )

            SettingsSection.BACKUP -> SettingsBackupPage(
                uiState = uiState,
                isBackupSafBusy = isSafIoBusy,
                onLaunchZipBackupExport = launchZipBackupExport,
                onLaunchJsonBackupExport = launchJsonBackupExport,
                onLaunchBackupImport = launchBackupImport,
                onSelectBackupAccount = viewModel::onSelectBackupAccount,
                onIncludeBackupHistoryChanged = viewModel::onIncludeBackupHistoryChanged,
                onConfirmImportBackup = viewModel::confirmImportBackup,
                onDismissBackupPreview = viewModel::dismissBackupPreviewDialog,
                onBack = onBack,
                embeddedInSplitPane = embeddedInSplitPane,
            )

            SettingsSection.DIAGNOSTICS -> SettingsDiagnosticsPage(
                uiState = uiState,
                onTriggerStructureProbe = viewModel::triggerStructureProbe,
                onOpenProbeReportDialog = viewModel::openProbeReportDialog,
                onDismissProbeDialog = viewModel::dismissProbeDialog,
                onConfirmRecoverDomBroken = viewModel::confirmRecoverDomBrokenFromProbe,
                onOpenOverrideEditor = viewModel::openOverrideEditor,
                onDismissOverrideDialog = viewModel::dismissOverrideDialog,
                onOverrideJsonInputChanged = viewModel::onOverrideJsonInputChanged,
                onSaveSelectorOverrides = viewModel::saveSelectorOverrides,
                onClearSelectorOverrides = viewModel::clearSelectorOverrides,
                onGenerateDiagnosticsReport = viewModel::generateDiagnosticsReport,
                onDismissDiagnosticsDialog = viewModel::dismissDiagnosticsDialog,
                onCopyDiagnostics = { text -> copyDiagnosticsToClipboard(context, text) },
                onShareDiagnostics = { text -> shareDiagnosticsText(context, text) },
                onOpenInspectWebView = onOpenInspectWebViewForActiveAccount,
                onOpenFeedbackWithDiagnostics = { report ->
                    val statusHint = settingsAccountStatusLabel(uiState.accountStatus)
                    val title = if (report?.latestProbe?.coreSkeletonOk == false) {
                        "网页结构体检核心骨架异常"
                    } else {
                        "附带诊断日志的问题反馈"
                    }
                    val content = buildString {
                        append("当前账号状态：$statusHint。")
                        report?.latestProbe?.let { probe ->
                            append("最近结构体检：登录=${probe.loggedIn}，核心骨架=${probe.coreSkeletonOk}，命中=${probe.passedItemCount}/${probe.totalItemCount}。")
                        }
                        append("已自动附带脱敏诊断日志，请协助排查原因。")
                    }
                    onOpenFeedbackWithDraft(
                        FeedbackPreFillDraft(
                            kind = FeedbackKind.BUG,
                            title = title,
                            content = content,
                            attachDiagnosticLog = true,
                            nonce = System.currentTimeMillis(),
                        ),
                    )
                },
                onBack = onBack,
                embeddedInSplitPane = embeddedInSplitPane,
            )

            SettingsSection.UPDATES -> SettingsUpdatesPage(
                appUpdateManager = appUpdateManager,
                updateUiState = updateUiState,
                onBack = onBack,
                embeddedInSplitPane = embeddedInSplitPane,
            )

            SettingsSection.ABOUT -> SettingsAboutPage(
                uiState = uiState,
                preFillDraft = pendingFeedbackDraft,
                onConsumePreFillDraft = onConsumeFeedbackDraft,
                onBuildDiagnosticsReportText = viewModel::buildDiagnosticsReportText,
                feedbackThreadManager = feedbackThreadManager,
                initialFeedbackIssueNumber = initialFeedbackIssueNumber,
                onConsumeInitialFeedbackIssue = onConsumeInitialFeedbackIssue,
                onBack = onBack,
                embeddedInSplitPane = embeddedInSplitPane,
            )
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val useSplitPane = layout.supportsEmbeddedSettingsPane && maxWidth >= FLAME_SETTINGS_SPLIT_MIN_WIDTH
        val resolvedSplitSection = if (useSplitPane) {
            activeSection ?: resolveDefaultSplitSettingsSection(
                accountStatus = uiState.accountStatus,
                coreSurvivalReady = readiness.allRequiredCompleted,
            )
        } else {
            null
        }
        val visibleSection = if (useSplitPane) resolvedSplitSection else activeSection
        val nextGuardActive = visibleSection == SettingsSection.SCHEDULE && uiState.hasAnyUnsavedSchedulePageChanges
        if (scheduleGuardActive != nextGuardActive) {
            scheduleGuardActive = nextGuardActive
        }
        if (useSplitPane) {
            val palette = FlameThemeTokens.palette
            val resolvedSection = resolvedSplitSection!!
            val directoryWidth = if (layout.isShortLandscape) 224.dp else 256.dp

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(palette.canvas),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.surface)
                        .statusBarsPadding()
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(
                                if (chromeHandlesGlobalNav) {
                                    WindowInsetsSides.End
                                } else {
                                    WindowInsetsSides.Horizontal
                                },
                            ),
                        )
                        .padding(
                            start = if (chromeHandlesGlobalNav) 20.dp else 8.dp,
                            end = 20.dp,
                            top = if (layout.isShortLandscape) 6.dp else 10.dp,
                            bottom = if (layout.isShortLandscape) 6.dp else 10.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (!chromeHandlesGlobalNav) {
                        IconButton(
                            onClick = {
                                if (resolvedSection == SettingsSection.SCHEDULE) {
                                    guardScheduleLeave(onBack)
                                } else {
                                    onBack()
                                }
                            },
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = "返回",
                                tint = palette.ink,
                            )
                        }
                    }
                    Text(
                        text = "设置与维护",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (uiState.accountDisplayName.isNotBlank()) {
                        Text(
                            text = uiState.accountDisplayName,
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 128.dp),
                        )
                    }
                    FlameStatusPill(
                        text = settingsAccountStatusLabel(uiState.accountStatus),
                        tone = settingsAccountStatusTone(uiState.accountStatus),
                    )
                }
                HorizontalDivider(thickness = 1.dp, color = palette.hairline)

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(
                                if (chromeHandlesGlobalNav) {
                                    WindowInsetsSides.End
                                } else {
                                    WindowInsetsSides.Horizontal
                                },
                            ),
                        ),
                ) {
                    SettingsMasterDirectoryPane(
                        uiState = uiState,
                        themePreference = themePreference,
                        selectedSection = resolvedSection,
                        onSelectSection = { target ->
                            if (resolvedSection == SettingsSection.SCHEDULE && target != SettingsSection.SCHEDULE) {
                                guardScheduleLeave { onSelectSection(target) }
                            } else {
                                onSelectSection(target)
                            }
                        },
                        onStartOnboardingWizard = {
                            if (resolvedSection == SettingsSection.SCHEDULE) {
                                guardScheduleLeave(onStartOnboardingWizard)
                            } else {
                                onStartOnboardingWizard()
                            }
                        },
                        updateUiState = updateUiState,
                        onOpenUpdateDialog = { appUpdateManager?.reopenUpdateDialog() },
                        unreadFeedbackCount = unreadFeedbackCount,
                        modifier = Modifier
                            .width(directoryWidth)
                            .fillMaxHeight(),
                    )
                    VerticalDivider(thickness = 1.dp, color = palette.hairline)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    ) {
                        AnimatedContent(
                            targetState = resolvedSection,
                            modifier = Modifier.fillMaxSize(),
                            transitionSpec = {
                                if (reducedMotion) {
                                    EnterTransition.None togetherWith ExitTransition.None
                                } else {
                                    fadeIn(
                                        animationSpec = tween(
                                            durationMillis = 150,
                                            easing = FlameMotionSpec.easeOut,
                                        ),
                                    ) togetherWith fadeOut(
                                        animationSpec = tween(
                                            durationMillis = 110,
                                            easing = FlameMotionSpec.easeOut,
                                        ),
                                    )
                                }
                            },
                            label = "settings_split_detail",
                        ) { section ->
                            renderSectionPage(section = section, embeddedInSplitPane = true)
                        }
                    }
                }
            }
        } else {
            AnimatedContent(
                targetState = activeSection,
                modifier = Modifier.fillMaxSize(),
                transitionSpec = {
                    when {
                        reducedMotion -> EnterTransition.None togetherWith ExitTransition.None
                        targetState != null && initialState == null -> {
                            (fadeIn(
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
                            )) togetherWith (fadeOut(
                                animationSpec = tween(
                                    durationMillis = FlameMotionSpec.SUBPAGE_EXIT_MS,
                                    easing = FlameMotionSpec.easeOut,
                                ),
                            ) + slideOutHorizontally(
                                animationSpec = tween(
                                    durationMillis = FlameMotionSpec.SUBPAGE_EXIT_MS,
                                    easing = FlameMotionSpec.easeOut,
                                ),
                                targetOffsetX = { -it / (FlameMotionSpec.SUBPAGE_SLIDE_FRACTION * 2) },
                            ))
                        }

                        targetState == null && initialState != null -> {
                            (fadeIn(
                                animationSpec = tween(
                                    durationMillis = FlameMotionSpec.SUBPAGE_ENTER_MS,
                                    easing = FlameMotionSpec.easeOut,
                                ),
                            ) + slideInHorizontally(
                                animationSpec = tween(
                                    durationMillis = FlameMotionSpec.SUBPAGE_ENTER_MS,
                                    easing = FlameMotionSpec.easeOut,
                                ),
                                initialOffsetX = { -it / (FlameMotionSpec.SUBPAGE_SLIDE_FRACTION * 2) },
                            )) togetherWith (fadeOut(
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
                            ))
                        }

                        else -> {
                            fadeIn(
                                animationSpec = tween(
                                    durationMillis = 160,
                                    easing = FlameMotionSpec.easeOut,
                                ),
                            ) togetherWith fadeOut(
                                animationSpec = tween(
                                    durationMillis = 130,
                                    easing = FlameMotionSpec.easeOut,
                                ),
                            )
                        }
                    }
                },
                label = "settings_section_transition",
            ) { section ->
                if (section == null) {
                    SettingsHubScreen(
                        uiState = uiState,
                        themePreference = themePreference,
                        onSelectSection = { target -> onSelectSection(target) },
                        onStartOnboardingWizard = onStartOnboardingWizard,
                        onBack = onBack,
                        updateUiState = updateUiState,
                        onOpenUpdateDialog = { appUpdateManager?.reopenUpdateDialog() },
                        unreadFeedbackCount = unreadFeedbackCount,
                    )
                } else {
                    renderSectionPage(section = section, embeddedInSplitPane = false)
                }
            }
        }
    }

    val activeLeaveAction = pendingLeaveAction
    if (activeLeaveAction != null) {
        val pendingSummary = when {
            uiState.hasUnsavedScheduleChanges && uiState.hasUnsavedAutoScanChanges ->
                "每日自动续火与官方火花定时扫描都有尚未保存的修改。"
            uiState.hasUnsavedScheduleChanges ->
                "每日自动续火的时间或开关配置尚未保存，直接离开不会生效。"
            else ->
                "官方火花自动同步配置尚未保存，直接离开不会生效。"
        }
        val dismissGuard: () -> Unit = {
            val wasExternal = pendingLeaveIsExternal
            pendingLeaveAction = null
            pendingLeaveIsExternal = false
            if (wasExternal) {
                onExternalLeaveCancelled()
            }
        }
        FlameModalSheet(
            onDismissRequest = {
                if (!uiState.isSavingSchedulePage) dismissGuard()
            },
            title = "调度设置尚未保存",
            subtitle = pendingSummary,
            maxDialogWidth = 420.dp,
            dismissOnClickOutside = !uiState.isSavingSchedulePage,
            dismissOnBackPress = !uiState.isSavingSchedulePage,
            showCloseButton = !uiState.isSavingSchedulePage,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FlameSheetActionRow(
                    text = if (uiState.isSavingSchedulePage) "正在保存…" else "保存并离开",
                    primary = true,
                    enabled = !uiState.isSavingSchedulePage,
                    onClick = {
                        viewModel.saveAllPendingSchedulePageChanges { saved ->
                            if (saved) {
                                val nextAction = pendingLeaveAction
                                pendingLeaveAction = null
                                pendingLeaveIsExternal = false
                                nextAction?.invoke()
                            } else {
                                // 校验或落库失败时留在页面查看红色错误提示
                                dismissGuard()
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                FlameSheetActionRow(
                    text = "放弃修改并离开",
                    primary = false,
                    enabled = !uiState.isSavingSchedulePage,
                    onClick = {
                        viewModel.discardUnsavedSchedulePageChanges()
                        val nextAction = pendingLeaveAction
                        pendingLeaveAction = null
                        pendingLeaveIsExternal = false
                        nextAction?.invoke()
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(
                    onClick = dismissGuard,
                    enabled = !uiState.isSavingSchedulePage,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) {
                    Text("继续编辑")
                }
            }
        }
    }
}

@Composable
internal fun SettingsPageScrollColumn(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    verticalSpacing: Dp? = null,
    fullWidthInPane: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val layout = LocalFlameWindowLayout.current
    val scrollState = rememberScrollState()
    val resolvedSpacing = verticalSpacing ?: if (layout.isShortLandscape) 10.dp else 14.dp
    val verticalPad = if (layout.isShortLandscape) 10.dp else 14.dp
    val horizontalPad = if (fullWidthInPane) 16.dp else layout.horizontalGutter
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(contentPadding)
            .imePadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = if (fullWidthInPane) 820.dp else 760.dp)
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = horizontalPad, vertical = verticalPad),
            verticalArrangement = Arrangement.spacedBy(resolvedSpacing),
        ) {
            content()
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
internal fun SettingsFeedbackBanner(
    message: String,
    tone: FlameTone,
    modifier: Modifier = Modifier,
) {
    val toneColors = resolveFlameToneColors(tone)
    val icon = when (tone) {
        FlameTone.HEALTHY -> Icons.Outlined.CheckCircle
        FlameTone.WARNING -> Icons.Outlined.WarningAmber
        FlameTone.DANGER -> Icons.Outlined.ErrorOutline
        FlameTone.EMBER,
        FlameTone.NEUTRAL,
        -> Icons.Outlined.Info
    }
    Surface(
        color = toneColors.container,
        contentColor = toneColors.onContainer,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, toneColors.border),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = toneColors.fg,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = toneColors.onContainer,
            )
        }
    }
}

@Composable
internal fun SettingsPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    leadingIcon: ImageVector? = null,
) {
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(999.dp)
    val baseColor = when {
        !enabled -> palette.surfaceSubtle
        isDark -> Color(0xFF283041)
        else -> Color(0xFF131722)
    }
    val contentColor = if (enabled) Color.White else palette.inkTertiary
    val accentBorder = if (enabled) {
        if (isDark) Color.White.copy(alpha = 0.44f) else Color(0xFF0F172A).copy(alpha = 0.34f)
    } else {
        null
    }

    Row(
        modifier = modifier
            .flamePressScale(interactionSource = interaction, enabled = enabled)
            .heightIn(min = 42.dp)
            .liquidCrystalSurface(
                shape = shape,
                isDark = if (enabled) true else isDark,
                baseColor = baseColor,
                elevated = enabled,
                accentBorder = accentBorder,
                shadowElevation = if (enabled && !isDark) 5.dp else 0.dp,
            )
            .liquidFocusRing(interactionSource = interaction, shape = shape, isDark = isDark)
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = {
                    haptics.performFlameLightTick()
                    onClick()
                },
            )
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(15.dp),
                strokeWidth = 2.dp,
                color = contentColor,
            )
            Spacer(modifier = Modifier.width(6.dp))
        } else if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun SettingsSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    leadingIcon: ImageVector? = null,
) {
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(999.dp)
    val baseColor = when {
        !enabled -> palette.surfaceSubtle
        isDark -> Color(0xFF151923)
        else -> Color(0xFFFFFFFF)
    }
    val contentColor = if (enabled) palette.ink else palette.inkTertiary

    Row(
        modifier = modifier
            .flamePressScale(interactionSource = interaction, enabled = enabled)
            .heightIn(min = 42.dp)
            .liquidCrystalSurface(
                shape = shape,
                isDark = isDark,
                baseColor = baseColor,
                elevated = enabled,
                shadowElevation = if (enabled && !isDark) 3.dp else 0.dp,
            )
            .liquidFocusRing(interactionSource = interaction, shape = shape, isDark = isDark)
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = {
                    haptics.performFlameLightTick()
                    onClick()
                },
            )
            .padding(horizontal = 15.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(15.dp),
                strokeWidth = 2.dp,
                color = contentColor,
            )
            Spacer(modifier = Modifier.width(6.dp))
        } else if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun SettingsDangerTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val semantics = FlameThemeTokens.semanticColors
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 42.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.textButtonColors(
            contentColor = semantics.danger,
            disabledContentColor = semantics.danger.copy(alpha = 0.4f),
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun settingsTextFieldColors(): TextFieldColors {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    return OutlinedTextFieldDefaults.colors(
        focusedBorderColor = palette.monoCtaContainer,
        unfocusedBorderColor = palette.hairlineStrong,
        errorBorderColor = semantics.danger,
        focusedLabelColor = palette.ink,
        unfocusedLabelColor = palette.inkSecondary,
        errorLabelColor = semantics.danger,
        cursorColor = palette.monoCtaContainer,
        errorCursorColor = semantics.danger,
        focusedTextColor = palette.ink,
        unfocusedTextColor = palette.ink,
        errorTextColor = palette.ink,
        focusedPlaceholderColor = palette.inkTertiary,
        unfocusedPlaceholderColor = palette.inkTertiary,
        errorSupportingTextColor = semantics.danger,
        focusedContainerColor = palette.surface,
        unfocusedContainerColor = palette.surfaceSubtle.copy(alpha = 0.45f),
        errorContainerColor = palette.surface,
    )
}

internal fun settingsAccountStatusLabel(status: AccountStatus): String = when (status) {
    AccountStatus.PENDING_LOGIN -> "待扫码登录"
    AccountStatus.HEALTHY -> "健康"
    AccountStatus.RUNNING -> "执行中"
    AccountStatus.PAUSED -> "已暂停"
    AccountStatus.AUTH_EXPIRED -> "登录已失效"
    AccountStatus.VERIFICATION_REQUIRED -> "需安全验证"
    AccountStatus.DOM_BROKEN -> "页面结构异常"
    AccountStatus.COOLDOWN -> "连续失败熔断"
}

internal fun settingsAccountStatusTone(status: AccountStatus): FlameTone = when (status) {
    AccountStatus.HEALTHY -> FlameTone.HEALTHY
    AccountStatus.RUNNING -> FlameTone.EMBER
    AccountStatus.PENDING_LOGIN,
    AccountStatus.VERIFICATION_REQUIRED,
    AccountStatus.COOLDOWN,
    -> FlameTone.WARNING

    AccountStatus.PAUSED -> FlameTone.NEUTRAL

    AccountStatus.AUTH_EXPIRED,
    AccountStatus.DOM_BROKEN,
    -> FlameTone.DANGER
}

internal fun themeModeLabel(mode: ThemeMode): String = when (mode) {
    ThemeMode.SYSTEM -> "跟随系统"
    ThemeMode.LIGHT -> "浅色模式"
    ThemeMode.DARK -> "深色碳黑"
}

internal fun displayModeLabel(mode: UiDisplayMode): String = when (mode) {
    UiDisplayMode.STANDARD -> "标准模式"
    UiDisplayMode.SIMPLE -> "极简模式"
}

internal fun scanRunStatusLabel(status: ScanRunStatus): String = when (status) {
    ScanRunStatus.RUNNING -> "同步中"
    ScanRunStatus.COMPLETED -> "已完成"
    ScanRunStatus.FAILED -> "失败"
    ScanRunStatus.INTERRUPTED -> "已中断"
    ScanRunStatus.CANCELLED -> "已取消"
}

internal fun formatScanDuration(scanRun: ScanRunEntity): String? {
    val finished = scanRun.finishedAt ?: return null
    val elapsedMs = (finished - scanRun.startedAt).coerceAtLeast(0L)
    return if (elapsedMs < 1000L) {
        "<1s"
    } else {
        "${elapsedMs / 1000L}s"
    }
}

internal fun formatSettingsEpochMs(epochMs: Long): String =
    SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(epochMs))

private fun copyDiagnosticsToClipboard(context: Context, text: String) {
    try {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("flame_sanitized_diagnostics", text))
            Toast.makeText(context, "已复制脱敏诊断报告到剪贴板", Toast.LENGTH_SHORT).show()
        }
    } catch (_: Throwable) {
        Toast.makeText(context, "复制剪贴板失败", Toast.LENGTH_SHORT).show()
    }
}

private fun shareDiagnosticsText(context: Context, text: String) {
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "焰之契约者脱敏诊断报告")
        putExtra(Intent.EXTRA_TEXT, text)
    }
    val chooser = Intent.createChooser(sendIntent, "分享脱敏诊断报告")
    if (context !is Activity) {
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(chooser)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "未找到可用的文本分享应用", Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(context, "系统阻止打开分享选择器", Toast.LENGTH_SHORT).show()
    }
}
