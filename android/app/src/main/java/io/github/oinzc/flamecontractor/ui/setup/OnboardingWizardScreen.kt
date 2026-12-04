package io.github.oinzc.flamecontractor.ui.setup

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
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
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.oinzc.flamecontractor.core.theme.UiDisplayMode
import io.github.oinzc.flamecontractor.ui.components.FlameFormFactor
import io.github.oinzc.flamecontractor.ui.components.LocalFlameWindowLayout
import io.github.oinzc.flamecontractor.ui.components.FlameCard
import io.github.oinzc.flamecontractor.ui.components.FlameMiniTag
import io.github.oinzc.flamecontractor.ui.components.FlameModalSheet
import io.github.oinzc.flamecontractor.ui.components.FlameMotionSpec
import io.github.oinzc.flamecontractor.ui.components.FlameSheetActionRow
import io.github.oinzc.flamecontractor.ui.components.FlameStatusPill
import io.github.oinzc.flamecontractor.ui.components.FlameTone
import io.github.oinzc.flamecontractor.ui.components.flamePressScale
import io.github.oinzc.flamecontractor.ui.components.performFlameLightTick
import io.github.oinzc.flamecontractor.ui.components.rememberReducedMotion
import io.github.oinzc.flamecontractor.ui.components.resolveFlameToneColors
import io.github.oinzc.flamecontractor.ui.settings.RomSurvivalChecker
import io.github.oinzc.flamecontractor.ui.theme.FlameThemeTokens

enum class OnboardingEntryMode {
    FIRST_RUN,
    RESUME_INCOMPLETE,
}

internal enum class OnboardingStep(
    val shortTitle: String,
    val headline: String,
    val icon: ImageVector,
    val isCorePermissionGate: Boolean,
) {
    NOTIFICATIONS(
        shortTitle = "通知",
        headline = "开启系统通知提醒",
        icon = Icons.Outlined.NotificationsActive,
        isCorePermissionGate = true,
    ),
    AUTO_RETURN(
        shortTitle = "自动跳回",
        headline = "抖音点确认后自动跳回",
        icon = Icons.AutoMirrored.Outlined.OpenInNew,
        isCorePermissionGate = false,
    ),
    BATTERY_AND_ALARM(
        shortTitle = "省电与闹钟",
        headline = "放行省电与精确闹钟",
        icon = Icons.Outlined.BatteryChargingFull,
        isCorePermissionGate = true,
    ),
    OEM_BACKGROUND(
        shortTitle = "后台策略",
        headline = "放行本机后台与自启动",
        icon = Icons.Outlined.PhoneAndroid,
        isCorePermissionGate = true,
    ),
    DOUYIN_LOGIN(
        shortTitle = "登录抖音",
        headline = "绑定你的抖音账号",
        icon = Icons.Outlined.QrCodeScanner,
        isCorePermissionGate = false,
    ),
    SELECT_TARGETS(
        shortTitle = "选择好友",
        headline = "扫描并选择续火好友",
        icon = Icons.Outlined.GroupAdd,
        isCorePermissionGate = false,
    ),
    CHOOSE_MODE(
        shortTitle = "界面模式",
        headline = "选择适合你的界面模式",
        icon = Icons.Outlined.Palette,
        isCorePermissionGate = false,
    ),
}

internal object OnboardingGatePolicy {

    fun itemIdsForStep(step: OnboardingStep): List<SetupItemId> = when (step) {
        OnboardingStep.NOTIFICATIONS -> listOf(SetupItemId.NOTIFICATIONS)
        OnboardingStep.AUTO_RETURN -> listOf(SetupItemId.AUTO_RETURN_OVERLAY)
        OnboardingStep.BATTERY_AND_ALARM -> listOf(SetupItemId.BATTERY_OPTIMIZATION, SetupItemId.EXACT_ALARM)
        OnboardingStep.OEM_BACKGROUND -> listOf(SetupItemId.OEM_BACKGROUND_AUTOSTART)
        OnboardingStep.DOUYIN_LOGIN -> listOf(SetupItemId.DOUYIN_LOGIN)
        OnboardingStep.SELECT_TARGETS -> listOf(SetupItemId.SELECT_TARGETS)
        OnboardingStep.CHOOSE_MODE -> emptyList()
    }

    /**
     * 以 SetupReadinessSnapshot 各项 importance 为单一事实源判定是否为必选系统权限门禁。
     * - AUTO_RETURN（悬浮窗/后台弹出）为 RECOMMENDED，不再卡死后续步骤；
     * - OEM_BACKGROUND 在无需手动确认的原生 Android 机型上为 RECOMMENDED 且自动满足。
     */
    fun isRequiredPermissionGate(step: OnboardingStep, readiness: SetupReadinessSnapshot): Boolean {
        val ids = itemIdsForStep(step)
        if (ids.isEmpty()) return false
        return ids.any { id ->
            val item = readiness.itemById(id)
            item.category == SetupItemCategory.SYSTEM_PERMISSION &&
                item.importance == SetupItemImportance.REQUIRED
        }
    }

    fun isRequiredStep(step: OnboardingStep, readiness: SetupReadinessSnapshot): Boolean {
        val ids = itemIdsForStep(step)
        if (ids.isEmpty()) return false
        return ids.any { readiness.itemById(it).importance == SetupItemImportance.REQUIRED }
    }

    fun isStepCompleted(step: OnboardingStep, readiness: SetupReadinessSnapshot): Boolean {
        val ids = itemIdsForStep(step)
        if (ids.isEmpty()) return true
        return ids.all { readiness.itemById(it).completed }
    }

    /**
     * 核心权限分步门禁：返回第一个尚未完成的必选系统权限步骤索引；
     * 若全部必选系统权限均已就绪，返回全步骤末索引。
     */
    fun maxUnlockedStepIndex(readiness: SetupReadinessSnapshot): Int {
        val steps = OnboardingStep.entries
        val firstIncompleteCore = steps.indexOfFirst { step ->
            isRequiredPermissionGate(step, readiness) && !isStepCompleted(step, readiness)
        }
        return if (firstIncompleteCore >= 0) firstIncompleteCore else steps.lastIndex
    }

    /**
     * 已解锁步骤或已完成步骤（未越过前面未完成的必选门禁）允许点击切换回看；禁止直接跳到未解锁的后续步骤。
     */
    fun canSelectStep(targetIndex: Int, readiness: SetupReadinessSnapshot): Boolean {
        val steps = OnboardingStep.entries
        if (targetIndex !in steps.indices) return false
        return targetIndex <= maxUnlockedStepIndex(readiness)
    }

    fun clampInitialStepIndex(requestedIndex: Int, readiness: SetupReadinessSnapshot): Int {
        val maxUnlocked = maxUnlockedStepIndex(readiness)
        return requestedIndex.coerceIn(0, maxUnlocked)
    }

    /**
     * 解析进入引导时的起始步骤索引：
     * - RESUME_INCOMPLETE：全部配置完成时返回 null（禁止再进入引导）；否则优先定位到第一个未完成的必选步骤，
     *   再定位到第一个未完成的推荐步骤（绝不落到 CHOOSE_MODE）。
     * - FIRST_RUN：若存在未完成的已保存步骤进度则恢复到该步（受门禁限制），否则定位到首个未完成配置步骤；
     *   若全部配置步骤已完成则落到 CHOOSE_MODE。
     */
    fun resolveInitialStepIndex(
        readiness: SetupReadinessSnapshot,
        entryMode: OnboardingEntryMode,
        savedStepIndex: Int? = null,
    ): Int? {
        val steps = OnboardingStep.entries
        val setupSteps = steps.filter { it != OnboardingStep.CHOOSE_MODE }
        val maxUnlocked = maxUnlockedStepIndex(readiness)

        if (entryMode == OnboardingEntryMode.RESUME_INCOMPLETE) {
            if (readiness.allCompleted) return null
            val firstRequired = setupSteps.indexOfFirst { step ->
                isRequiredStep(step, readiness) && !isStepCompleted(step, readiness)
            }
            if (firstRequired >= 0) return firstRequired.coerceAtMost(maxUnlocked)
            val firstRecommended = setupSteps.indexOfFirst { step ->
                !isStepCompleted(step, readiness)
            }
            return if (firstRecommended >= 0) firstRecommended.coerceAtMost(maxUnlocked) else null
        }

        if (savedStepIndex != null && savedStepIndex > 0 && savedStepIndex in steps.indices) {
            val clamped = clampInitialStepIndex(savedStepIndex, readiness)
            if (clamped == OnboardingStep.CHOOSE_MODE.ordinal || !isStepCompleted(steps[clamped], readiness)) {
                return clamped
            }
        }
        val firstIncompleteLinear = setupSteps.indexOfFirst { step ->
            !isStepCompleted(step, readiness)
        }
        return if (firstIncompleteLinear >= 0) {
            firstIncompleteLinear.coerceAtMost(maxUnlocked)
        } else {
            OnboardingStep.CHOOSE_MODE.ordinal
        }
    }

    /**
     * 解析点击「下一步 / 暂不配置继续」后应前往的步骤索引：
     * - FIRST_RUN：单调向前跳过已完成或已跳过步骤，全部配置走完后落到 CHOOSE_MODE；
     * - RESUME_INCOMPLETE：按必选优先、推荐其次跳过已完成与已跳过步骤，无剩余未完成项时返回 null 直接结束返回。
     */
    fun resolveNextStepIndex(
        readiness: SetupReadinessSnapshot,
        currentIndex: Int,
        entryMode: OnboardingEntryMode,
        skippedIndices: Set<Int> = emptySet(),
    ): Int? {
        val steps = OnboardingStep.entries
        val setupIndices = steps.indices.filter { steps[it] != OnboardingStep.CHOOSE_MODE }
        val maxUnlocked = maxUnlockedStepIndex(readiness)

        if (entryMode == OnboardingEntryMode.FIRST_RUN) {
            if (currentIndex >= OnboardingStep.CHOOSE_MODE.ordinal) return null
            val nextLinear = setupIndices.firstOrNull { idx ->
                idx > currentIndex &&
                    idx <= maxUnlocked &&
                    idx !in skippedIndices &&
                    !isStepCompleted(steps[idx], readiness)
            }
            if (nextLinear != null) return nextLinear
            if (maxUnlocked < OnboardingStep.CHOOSE_MODE.ordinal && maxUnlocked != currentIndex) {
                return maxUnlocked
            }
            return OnboardingStep.CHOOSE_MODE.ordinal
        }

        val candidates = setupIndices.filter { idx ->
            idx != currentIndex &&
                idx <= maxUnlocked &&
                idx !in skippedIndices &&
                !isStepCompleted(steps[idx], readiness)
        }
        return candidates.firstOrNull { it > currentIndex && isRequiredStep(steps[it], readiness) }
            ?: candidates.firstOrNull { it < currentIndex && isRequiredStep(steps[it], readiness) }
            ?: candidates.firstOrNull { it > currentIndex }
            ?: candidates.firstOrNull { it < currentIndex }
    }

    fun completedCoreStepCount(readiness: SetupReadinessSnapshot): Int =
        OnboardingStep.entries.count { isRequiredPermissionGate(it, readiness) && isStepCompleted(it, readiness) }

    fun totalCoreStepCount(readiness: SetupReadinessSnapshot): Int =
        OnboardingStep.entries.count { isRequiredPermissionGate(it, readiness) }

    fun missingCorePermissionTitles(readiness: SetupReadinessSnapshot): List<String> =
        readiness.systemItems
            .filter { it.importance == SetupItemImportance.REQUIRED && !it.completed }
            .map { item ->
                when (item.id) {
                    SetupItemId.NOTIFICATIONS -> "系统通知权限"
                    SetupItemId.BATTERY_OPTIMIZATION -> "忽略电池优化"
                    SetupItemId.EXACT_ALARM -> "精确闹钟调度"
                    SetupItemId.OEM_BACKGROUND_AUTOSTART -> "厂商自启动与后台"
                    else -> item.title
                }
            }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnboardingWizardScreen(
    readiness: SetupReadinessSnapshot,
    activeAccountDisplayName: String,
    initialStepIndex: Int = 0,
    entryMode: OnboardingEntryMode = OnboardingEntryMode.FIRST_RUN,
    launchNonce: Long = 0L,
    onStepChanged: (Int) -> Unit = {},
    onRefreshSurvival: () -> Unit,
    onSetAutostartConfirmed: (Boolean) -> Unit,
    onOpenLogin: () -> Unit,
    onFinishAndOpenTargets: () -> Unit,
    onFinishToToday: () -> Unit,
    onSkip: () -> Unit,
    onClose: () -> Unit = onSkip,
    onCloseAndOpenTargets: () -> Unit = onFinishAndOpenTargets,
    modifier: Modifier = Modifier,
    selectedDisplayMode: UiDisplayMode = UiDisplayMode.SIMPLE,
    onSelectDisplayMode: (UiDisplayMode) -> Unit = {},
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val reducedMotion = rememberReducedMotion()

    val isResumeMode = entryMode == OnboardingEntryMode.RESUME_INCOMPLETE
    val visibleSteps = remember(entryMode) {
        if (isResumeMode) {
            OnboardingStep.entries.filter { it != OnboardingStep.CHOOSE_MODE }
        } else {
            OnboardingStep.entries
        }
    }
    val maxUnlockedIndex = OnboardingGatePolicy.maxUnlockedStepIndex(readiness)
    var currentIndex by rememberSaveable(launchNonce, initialStepIndex, entryMode) {
        mutableIntStateOf(
            OnboardingGatePolicy.clampInitialStepIndex(initialStepIndex, readiness)
                .coerceAtMost(visibleSteps.lastIndex),
        )
    }
    var stepHistoryArray by rememberSaveable(launchNonce, entryMode) {
        mutableStateOf(IntArray(0))
    }
    var skippedIndicesArray by rememberSaveable(launchNonce, entryMode) {
        mutableStateOf(IntArray(0))
    }
    var hasOpenedOemSettings by rememberSaveable(launchNonce) {
        mutableStateOf(readiness.itemById(SetupItemId.OEM_BACKGROUND_AUTOSTART).completed)
    }
    var showSkipConfirmSheet by rememberSaveable(launchNonce) { mutableStateOf(false) }

    val skippedSet = remember(skippedIndicesArray) { skippedIndicesArray.toSet() }

    // 若用户切到后台撤销了前置必选核心权限，确保不会停留在尚未解锁的后续步骤
    LaunchedEffect(maxUnlockedIndex, visibleSteps.size) {
        val upperBound = minOf(maxUnlockedIndex, visibleSteps.lastIndex)
        if (currentIndex > upperBound) {
            currentIndex = upperBound
        }
    }

    val currentStep = visibleSteps[currentIndex.coerceIn(0, visibleSteps.lastIndex)]

    LaunchedEffect(currentIndex, entryMode) {
        if (!isResumeMode) {
            onStepChanged(currentIndex)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onRefreshSurvival()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val navigateBackStep: () -> Unit = {
        when {
            stepHistoryArray.isNotEmpty() -> {
                haptics.performFlameLightTick()
                val prev = stepHistoryArray.last()
                stepHistoryArray = stepHistoryArray.copyOf(stepHistoryArray.size - 1)
                currentIndex = prev.coerceIn(0, minOf(maxUnlockedIndex, visibleSteps.lastIndex))
            }

            isResumeMode -> {
                haptics.performFlameLightTick()
                onClose()
            }

            currentIndex > 0 -> {
                haptics.performFlameLightTick()
                currentIndex -= 1
            }

            else -> {
                Toast.makeText(
                    context,
                    "请先完成核心权限配置；如遇特殊机型可点击底部「先仅浏览」",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    val navigateForward: (Boolean) -> Unit = { markSkipped ->
        haptics.performFlameLightTick()
        val nextSkipped = if (markSkipped) skippedSet + currentIndex else skippedSet
        if (markSkipped) {
            skippedIndicesArray = nextSkipped.toIntArray()
        }
        val nextIdx = OnboardingGatePolicy.resolveNextStepIndex(
            readiness = readiness,
            currentIndex = currentIndex,
            entryMode = entryMode,
            skippedIndices = nextSkipped,
        )
        if (nextIdx != null && nextIdx in visibleSteps.indices) {
            stepHistoryArray = (stepHistoryArray.toList() + currentIndex).toIntArray()
            currentIndex = nextIdx
        } else if (isResumeMode) {
            onClose()
        } else {
            onFinishToToday()
        }
    }

    BackHandler {
        if (showSkipConfirmSheet) {
            showSkipConfirmSheet = false
        } else {
            navigateBackStep()
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        onRefreshSurvival()
        if (!granted) {
            if (!RomSurvivalChecker.openNotificationSettings(context)) {
                Toast.makeText(context, "未能打开系统通知设置，请在系统设置中开启通知", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val systemSettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        onRefreshSurvival()
    }

    val requestNotifications: () -> Unit = {
        haptics.performFlameLightTick()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else if (!RomSurvivalChecker.openNotificationSettings(context)) {
            Toast.makeText(context, "未能打开系统通知设置，请在系统设置中开启通知", Toast.LENGTH_SHORT).show()
        }
    }

    val requestOverlayPermission: () -> Unit = {
        haptics.performFlameLightTick()
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        )
        val launched = runCatching {
            systemSettingsLauncher.launch(intent)
            true
        }.getOrDefault(false)
        if (!launched && !RomSurvivalChecker.openOverlayPermissionSettings(context)) {
            Toast.makeText(
                context,
                "未能打开悬浮窗设置页，请在系统应用权限中开启「显示在其他应用上层」",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    val requestBatteryOptimization: () -> Unit = {
        haptics.performFlameLightTick()
        val directIntent = buildDirectBatteryOptimizationIntent(context.packageName)
        val launchedDirect = runCatching {
            systemSettingsLauncher.launch(directIntent)
            true
        }.getOrDefault(false)
        if (!launchedDirect && !RomSurvivalChecker.openBatteryOptimizationSettings(context)) {
            Toast.makeText(context, "未能打开系统省电设置", Toast.LENGTH_SHORT).show()
        }
    }

    val requestExactAlarm: () -> Unit = {
        haptics.performFlameLightTick()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val intent = Intent(
                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                Uri.parse("package:${context.packageName}"),
            )
            val launched = runCatching {
                systemSettingsLauncher.launch(intent)
                true
            }.getOrDefault(false)
            if (!launched && !RomSurvivalChecker.openExactAlarmSettings(context)) {
                Toast.makeText(context, "未能打开精确闹钟权限设置", Toast.LENGTH_SHORT).show()
            }
        } else if (!RomSurvivalChecker.openExactAlarmSettings(context)) {
            Toast.makeText(context, "未能打开精确闹钟权限设置", Toast.LENGTH_SHORT).show()
        }
    }

    val openBackgroundPopupPermission: () -> Unit = {
        haptics.performFlameLightTick()
        if (!RomSurvivalChecker.openBackgroundPopupSettings(context)) {
            Toast.makeText(
                context,
                "未能打开「后台弹出界面」权限页，请在应用权限管理中开启",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    val openOemAutostartSettings: () -> Unit = {
        haptics.performFlameLightTick()
        hasOpenedOemSettings = true
        if (!RomSurvivalChecker.openOemBackgroundSettings(context)) {
            Toast.makeText(context, "未能打开厂商后台设置页，已为您尝试应用详情页", Toast.LENGTH_SHORT).show()
        }
    }

    val stepCompleted = OnboardingGatePolicy.isStepCompleted(currentStep, readiness)
    val isCurrentRequiredGate = OnboardingGatePolicy.isRequiredPermissionGate(currentStep, readiness)
    val completedCoreCount = OnboardingGatePolicy.completedCoreStepCount(readiness)
    val totalCoreCount = OnboardingGatePolicy.totalCoreStepCount(readiness)
    val targetProgress = if (isResumeMode) {
        readiness.completedCount.toFloat() / readiness.totalCount.coerceAtLeast(1).toFloat()
    } else {
        (currentIndex + 1).toFloat() / visibleSteps.size.toFloat()
    }
    val animatedProgress by animateFloatAsState(
        targetValue = targetProgress.coerceIn(0f, 1f),
        animationSpec = tween(
            durationMillis = if (reducedMotion) 0 else 220,
            easing = FlameMotionSpec.easeOut,
        ),
        label = "onboarding_step_progress",
    )

    val layout = LocalFlameWindowLayout.current
    Surface(
        modifier = modifier.fillMaxSize(),
        color = palette.canvas,
        contentColor = palette.ink,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 顶部步骤进度条（首次引导防止误跳过核心权限；手动续做模式提供右上角「关闭」随时返回）
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.surface),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 680.dp)
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                        .padding(
                            horizontal = layout.horizontalGutter,
                            vertical = if (layout.isShortLandscape) 8.dp else 12.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(if (layout.isShortLandscape) 6.dp else 10.dp),
                ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FlameMiniTag(
                        text = if (isResumeMode) {
                            "补齐引导 · ${readiness.completedCount}/${readiness.totalCount}"
                        } else {
                            "第 ${currentIndex + 1} / ${visibleSteps.size} 步"
                        },
                        tone = if (isResumeMode && readiness.allCompleted) FlameTone.HEALTHY else FlameTone.EMBER,
                    )
                    FlameMiniTag(
                        text = readiness.vendorFamily.displayName,
                        tone = FlameTone.NEUTRAL,
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    if (isResumeMode) {
                        Surface(
                            onClick = {
                                haptics.performFlameLightTick()
                                onClose()
                            },
                            shape = RoundedCornerShape(999.dp),
                            color = palette.surfaceSubtle,
                            contentColor = palette.inkSecondary,
                            border = BorderStroke(1.dp, palette.hairline),
                        ) {
                            Text(
                                text = "关闭",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    } else {
                        FlameMiniTag(
                            text = "核心权限 $completedCoreCount/$totalCoreCount",
                            tone = if (completedCoreCount >= totalCoreCount) FlameTone.HEALTHY else FlameTone.WARNING,
                        )
                    }
                }

                LinearProgressIndicator(
                    progress = { animatedProgress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = palette.monoCtaContainer,
                    trackColor = palette.surfaceSubtle,
                    strokeCap = StrokeCap.Round,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    visibleSteps.forEachIndexed { idx, step ->
                        val isCurrent = idx == currentIndex
                        val done = if (step == OnboardingStep.CHOOSE_MODE) {
                            false
                        } else {
                            OnboardingGatePolicy.isStepCompleted(step, readiness)
                        }
                        val unlocked = OnboardingGatePolicy.canSelectStep(idx, readiness)
                        val dotColor = when {
                            isCurrent -> palette.monoCtaContainer
                            done -> semantics.healthy
                            unlocked -> palette.hairlineStrong
                            else -> palette.hairline
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .alpha(if (unlocked || isCurrent) 1f else 0.48f)
                                .clickable {
                                    if (unlocked) {
                                        if (idx != currentIndex) {
                                            haptics.performFlameLightTick()
                                            stepHistoryArray = (stepHistoryArray.toList() + currentIndex).toIntArray()
                                            currentIndex = idx
                                        }
                                    } else {
                                        Toast.makeText(
                                            context,
                                            "请先完成当前必选核心权限步骤后再继续",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                }
                                .padding(vertical = 4.dp, horizontal = 2.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                if (!unlocked && !isCurrent) {
                                    Icon(
                                        imageVector = Icons.Outlined.Lock,
                                        contentDescription = "未解锁步骤",
                                        tint = palette.inkTertiary,
                                        modifier = Modifier.size(10.dp),
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(dotColor),
                                    )
                                }
                                Text(
                                    text = step.shortTitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isCurrent) palette.ink else palette.inkTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
            }
            HorizontalDivider(thickness = 1.dp, color = palette.hairline)

            // 中部可滚动内容区
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                contentAlignment = Alignment.TopCenter,
            ) {
                AnimatedContent(
                    targetState = currentIndex,
                    modifier = Modifier
                        .widthIn(max = 680.dp)
                        .fillMaxWidth()
                        .fillMaxHeight(),
                    transitionSpec = {
                        when {
                            reducedMotion -> EnterTransition.None togetherWith ExitTransition.None
                            targetState > initialState -> {
                                (fadeIn(tween(190, easing = FlameMotionSpec.easeOut)) +
                                    slideInHorizontally(tween(190, easing = FlameMotionSpec.easeOut)) { it / 14 }) togetherWith
                                    (fadeOut(tween(140, easing = FlameMotionSpec.easeOut)) +
                                        slideOutHorizontally(tween(140, easing = FlameMotionSpec.easeOut)) { -it / 20 })
                            }

                            else -> {
                                (fadeIn(tween(190, easing = FlameMotionSpec.easeOut)) +
                                    slideInHorizontally(tween(190, easing = FlameMotionSpec.easeOut)) { -it / 14 }) togetherWith
                                    (fadeOut(tween(140, easing = FlameMotionSpec.easeOut)) +
                                        slideOutHorizontally(tween(140, easing = FlameMotionSpec.easeOut)) { it / 20 })
                            }
                        }
                    },
                    label = "onboarding_step_body",
                ) { stepIdx ->
                    val step = visibleSteps[stepIdx.coerceIn(0, visibleSteps.lastIndex)]
                    val scrollState = rememberScrollState()
                    LaunchedEffect(step, hasOpenedOemSettings) {
                        if (step == OnboardingStep.OEM_BACKGROUND && hasOpenedOemSettings) {
                            scrollState.animateScrollTo(scrollState.maxValue)
                        }
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(scrollState)
                            .padding(horizontal = 18.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        OnboardingStepHeroHeader(
                            step = step,
                            completed = OnboardingGatePolicy.isStepCompleted(step, readiness),
                            statusText = stepStatusLabel(step, readiness, selectedDisplayMode),
                        )

                        when (step) {
                            OnboardingStep.NOTIFICATIONS -> {
                                val item = readiness.itemById(SetupItemId.NOTIFICATIONS)
                                SingleItemStepBody(
                                    item = item,
                                    onPrimaryAction = requestNotifications,
                                    nativePopupHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !item.completed) {
                                        "点击「立即授权」将直接弹出系统通知授权窗口，允许后自动亮绿勾并解锁下一步。"
                                    } else {
                                        null
                                    },
                                )
                            }

                            OnboardingStep.AUTO_RETURN -> {
                                val item = readiness.itemById(SetupItemId.AUTO_RETURN_OVERLAY)
                                val needsBgPopupOnly = readiness.overlayAutoReturnAllowed && !readiness.backgroundPopupAllowed
                                SingleItemStepBody(
                                    item = item,
                                    onPrimaryAction = if (needsBgPopupOnly) {
                                        openBackgroundPopupPermission
                                    } else {
                                        requestOverlayPermission
                                    },
                                    onSecondaryAction = item.secondaryActionLabel?.let {
                                        if (needsBgPopupOnly) {
                                            requestOverlayPermission
                                        } else {
                                            openBackgroundPopupPermission
                                        }
                                    },
                                    nativePopupHint = if (needsBgPopupOnly) {
                                        "悬浮窗已开启！${readiness.vendorFamily.displayName}还需在「其他权限」里打开「后台弹出界面」，开启返回后本步自动亮绿勾。"
                                    } else {
                                        null
                                    },
                                )
                            }

                            OnboardingStep.BATTERY_AND_ALARM -> {
                                val batteryItem = readiness.itemById(SetupItemId.BATTERY_OPTIMIZATION)
                                val alarmItem = readiness.itemById(SetupItemId.EXACT_ALARM)
                                OnboardingWhyBox(
                                    whyText = "每天定时自动续火依赖系统在锁屏状态下准点唤醒应用。同时放行「忽略电池优化」和「精确闹钟」，可大幅减少息屏冻结与延迟发送。",
                                )
                                CompactSetupActionCard(
                                    icon = Icons.Outlined.BatteryChargingFull,
                                    item = batteryItem,
                                    onPrimaryAction = requestBatteryOptimization,
                                )
                                CompactSetupActionCard(
                                    icon = Icons.Outlined.Alarm,
                                    item = alarmItem,
                                    onPrimaryAction = requestExactAlarm,
                                )
                            }

                            OnboardingStep.OEM_BACKGROUND -> {
                                val item = readiness.itemById(SetupItemId.OEM_BACKGROUND_AUTOSTART)
                                val confirmCheckboxUnlocked = !item.needsManualConfirmation ||
                                    hasOpenedOemSettings ||
                                    item.completed
                                SingleItemStepBody(
                                    item = item,
                                    onPrimaryAction = openOemAutostartSettings,
                                    onSecondaryAction = item.secondaryActionLabel?.let {
                                        {
                                            haptics.performFlameLightTick()
                                            hasOpenedOemSettings = true
                                            if (!RomSurvivalChecker.openOemPowerSettings(context)) {
                                                Toast.makeText(context, "未能打开省电/神隐设置页", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    },
                                    nativePopupHint = if (!item.needsManualConfirmation &&
                                        item.importance == SetupItemImportance.REQUIRED &&
                                        !item.completed
                                    ) {
                                        "点击「${item.primaryActionLabel}」打开「焰之契约者」的自启动开关，返回本页后会自动实时检测并亮绿勾解锁下一步。"
                                    } else {
                                        null
                                    },
                                    onConfirmCheckedChange = if (item.needsManualConfirmation) {
                                        onSetAutostartConfirmed
                                    } else {
                                        null
                                    },
                                    confirmCheckboxEnabled = confirmCheckboxUnlocked,
                                    confirmUnlockHint = if (item.needsManualConfirmation && !confirmCheckboxUnlocked) {
                                        "请先点击「${item.primaryActionLabel}」前往系统页开启，返回本页后即可勾选确认并进入下一步。"
                                    } else if (item.needsManualConfirmation && !item.completed) {
                                        "已跳转系统设置，完成开启后请勾选下方确认框即可解锁下一步。"
                                    } else {
                                        null
                                    },
                                )
                            }

                            OnboardingStep.DOUYIN_LOGIN -> {
                                val item = readiness.itemById(SetupItemId.DOUYIN_LOGIN)
                                SingleItemStepBody(
                                    item = item,
                                    extraHighlight = if (activeAccountDisplayName.isNotBlank()) {
                                        "当前配置账号：$activeAccountDisplayName（登录成功后若为默认占位名将自动同步为绑定抖音昵称）"
                                    } else {
                                        null
                                    },
                                    onPrimaryAction = {
                                        haptics.performFlameLightTick()
                                        onOpenLogin()
                                    },
                                )
                            }

                            OnboardingStep.SELECT_TARGETS -> {
                                val item = readiness.itemById(SetupItemId.SELECT_TARGETS)
                                OnboardingWhyBox(whyText = item.whyNeeded)
                                FlameCard(contentPadding = PaddingValues(15.dp)) {
                                    Text(
                                        text = "当前整体就绪度：${readiness.completedCount} / ${readiness.totalCount} 项",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.ink,
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = item.howToHint,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.inkSecondary,
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        readiness.items.forEach { entry ->
                                            val rowTone = if (entry.completed) {
                                                FlameTone.HEALTHY
                                            } else if (entry.importance == SetupItemImportance.REQUIRED) {
                                                FlameTone.WARNING
                                            } else {
                                                FlameTone.NEUTRAL
                                            }
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Icon(
                                                    imageVector = if (entry.completed) {
                                                        Icons.Outlined.CheckCircle
                                                    } else {
                                                        Icons.Outlined.Security
                                                    },
                                                    contentDescription = null,
                                                    tint = resolveFlameToneColors(rowTone).fg,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                                Text(
                                                    text = entry.title,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = palette.ink,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                FlameMiniTag(
                                                    text = entry.statusLabel,
                                                    tone = rowTone,
                                                )
                                            }
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(12.dp))
                                    if (!item.completed) {
                                        Button(
                                            onClick = {
                                                haptics.performFlameLightTick()
                                                if (isResumeMode) {
                                                    onCloseAndOpenTargets()
                                                } else {
                                                    onFinishAndOpenTargets()
                                                }
                                            },
                                            modifier = Modifier.heightIn(min = 42.dp),
                                            shape = RoundedCornerShape(12.dp),
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = palette.monoCtaContainer,
                                                contentColor = palette.monoCtaContent,
                                            ),
                                        ) {
                                            Text(
                                                text = item.primaryActionLabel,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(10.dp))
                                    }
                                    Text(
                                        text = "未完成的设置随时可在「设置 → 初始化与权限清单」继续查看和一键补齐。",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = palette.inkTertiary,
                                    )
                                }
                            }

                            OnboardingStep.CHOOSE_MODE -> {
                                OnboardingChooseModeStepBody(
                                    selectedDisplayMode = selectedDisplayMode,
                                    onSelectDisplayMode = { mode ->
                                        haptics.performFlameLightTick()
                                        onSelectDisplayMode(mode)
                                    },
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                    }
                }
            }

            // 底部固定操作栏（核心权限未就绪时聚焦于授权/开启，绝不允许直接点「下一步」敷衍跳过）
            HorizontalDivider(thickness = 1.dp, color = palette.hairline)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = palette.surface,
                contentColor = palette.ink,
            ) {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 680.dp)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                            .padding(
                                horizontal = layout.horizontalGutter,
                                vertical = if (layout.isShortLandscape) 8.dp else 12.dp,
                            ),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val canGoPrevious = stepHistoryArray.isNotEmpty() || (!isResumeMode && currentIndex > 0)
                        if (canGoPrevious) {
                            OutlinedButton(
                                onClick = navigateBackStep,
                                modifier = Modifier.heightIn(min = 46.dp),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, palette.hairlineStrong),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = palette.surface,
                                    contentColor = palette.ink,
                                ),
                            ) {
                                Text(
                                    text = "上一步",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }

                        val nextStepIfSkipped = OnboardingGatePolicy.resolveNextStepIndex(
                            readiness = readiness,
                            currentIndex = currentIndex,
                            entryMode = entryMode,
                            skippedIndices = skippedSet + currentIndex,
                        )
                        val nextStepIfCompleted = OnboardingGatePolicy.resolveNextStepIndex(
                            readiness = readiness,
                            currentIndex = currentIndex,
                            entryMode = entryMode,
                            skippedIndices = skippedSet,
                        )

                        when {
                            isCurrentRequiredGate && !stepCompleted -> {
                                // 必选核心权限尚未完成：主按钮直接聚焦「立即授权 / 前往开启」，不提供「下一步」
                                val (ctaText, ctaEnabled, onCtaClick) = when (currentStep) {
                                    OnboardingStep.NOTIFICATIONS -> Triple(
                                        "立即授权通知权限",
                                        true,
                                        requestNotifications,
                                    )

                                    OnboardingStep.BATTERY_AND_ALARM -> {
                                        val batteryDone = readiness.itemById(SetupItemId.BATTERY_OPTIMIZATION).completed
                                        if (!batteryDone) {
                                            Triple("立即忽略电池优化", true, requestBatteryOptimization)
                                        } else {
                                            Triple("前往开启精确闹钟", true, requestExactAlarm)
                                        }
                                    }

                                    OnboardingStep.OEM_BACKGROUND -> {
                                        val oemItem = readiness.itemById(SetupItemId.OEM_BACKGROUND_AUTOSTART)
                                        if (!oemItem.needsManualConfirmation || !hasOpenedOemSettings) {
                                            Triple("前往开启自启动", true, openOemAutostartSettings)
                                        } else {
                                            Triple(
                                                "请先勾选上方已开启确认",
                                                false,
                                                openOemAutostartSettings,
                                            )
                                        }
                                    }

                                    else -> Triple("立即设置", true, onRefreshSurvival)
                                }

                                Button(
                                    onClick = onCtaClick,
                                    enabled = ctaEnabled,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 46.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = palette.monoCtaContainer,
                                        contentColor = palette.monoCtaContent,
                                        disabledContainerColor = palette.surfaceSubtle,
                                        disabledContentColor = palette.inkTertiary,
                                    ),
                                ) {
                                    Text(
                                        text = ctaText,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            currentStep == OnboardingStep.AUTO_RETURN && !stepCompleted -> {
                                // 推荐项（悬浮窗/后台弹出）：优先引导开启，但允许「暂不配置，继续」不卡死后续步骤
                                OutlinedButton(
                                    onClick = { navigateForward(true) },
                                    modifier = Modifier.heightIn(min = 46.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, palette.hairlineStrong),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = palette.surface,
                                        contentColor = palette.ink,
                                    ),
                                ) {
                                    Text(
                                        text = if (isResumeMode && nextStepIfSkipped == null) {
                                            "暂不配置，返回"
                                        } else {
                                            "暂不配置，继续"
                                        },
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                                val (ctaText, onCtaClick) = if (!readiness.overlayAutoReturnAllowed) {
                                    "前往开启悬浮窗" to requestOverlayPermission
                                } else {
                                    "开启后台弹出" to openBackgroundPopupPermission
                                }
                                Button(
                                    onClick = onCtaClick,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 46.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = palette.monoCtaContainer,
                                        contentColor = palette.monoCtaContent,
                                    ),
                                ) {
                                    Text(
                                        text = ctaText,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            currentStep == OnboardingStep.DOUYIN_LOGIN && !stepCompleted -> {
                                OutlinedButton(
                                    onClick = { navigateForward(true) },
                                    modifier = Modifier.heightIn(min = 46.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, palette.hairlineStrong),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = palette.surface,
                                        contentColor = palette.ink,
                                    ),
                                ) {
                                    Text(
                                        text = if (isResumeMode && nextStepIfSkipped == null) "稍后登录" else "下一步",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                                Button(
                                    onClick = {
                                        haptics.performFlameLightTick()
                                        onOpenLogin()
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 46.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = palette.monoCtaContainer,
                                        contentColor = palette.monoCtaContent,
                                    ),
                                ) {
                                    Text(
                                        text = "立即登录抖音",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            currentStep == OnboardingStep.SELECT_TARGETS && !stepCompleted -> {
                                if (isResumeMode) {
                                    OutlinedButton(
                                        onClick = { navigateForward(true) },
                                        modifier = Modifier.heightIn(min = 46.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(1.dp, palette.hairlineStrong),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            containerColor = palette.surface,
                                            contentColor = palette.ink,
                                        ),
                                    ) {
                                        Text(
                                            text = if (nextStepIfSkipped != null) "下一步" else "稍后再选",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                    Button(
                                        onClick = {
                                            haptics.performFlameLightTick()
                                            onCloseAndOpenTargets()
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 46.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = palette.monoCtaContainer,
                                            contentColor = palette.monoCtaContent,
                                        ),
                                    ) {
                                        Text(
                                            text = "去扫描选择好友",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = {
                                            haptics.performFlameLightTick()
                                            onFinishAndOpenTargets()
                                        },
                                        modifier = Modifier.heightIn(min = 46.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(1.dp, palette.hairlineStrong),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            containerColor = palette.surface,
                                            contentColor = palette.ink,
                                        ),
                                    ) {
                                        Text(
                                            text = "去选好友",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                    Button(
                                        onClick = { navigateForward(true) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 46.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = palette.monoCtaContainer,
                                            contentColor = palette.monoCtaContent,
                                        ),
                                    ) {
                                        Text(
                                            text = "下一步：选择界面模式",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }

                            currentStep == OnboardingStep.CHOOSE_MODE -> {
                                Button(
                                    onClick = {
                                        haptics.performFlameLightTick()
                                        onFinishToToday()
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 46.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = palette.monoCtaContainer,
                                        contentColor = palette.monoCtaContent,
                                    ),
                                ) {
                                    Text(
                                        text = "完成设置，进入应用",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            isResumeMode && nextStepIfCompleted == null -> {
                                Button(
                                    onClick = {
                                        haptics.performFlameLightTick()
                                        onClose()
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 46.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = palette.monoCtaContainer,
                                        contentColor = palette.monoCtaContent,
                                    ),
                                ) {
                                    Text(
                                        text = if (readiness.allCompleted) "全部已就绪，返回" else "已处理完毕，返回",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            else -> {
                                Button(
                                    onClick = { navigateForward(false) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 46.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = palette.monoCtaContainer,
                                        contentColor = palette.monoCtaContent,
                                    ),
                                ) {
                                    Text(
                                        text = if (!isResumeMode &&
                                            nextStepIfCompleted == OnboardingStep.CHOOSE_MODE.ordinal
                                        ) {
                                            "下一步：选择界面模式"
                                        } else {
                                            "已就绪，下一步"
                                        },
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }

                    // 极低权重防卡死安全阀：仅在首次引导期间保留，防止少数魔改系统无法识别权限状态导致永久进不去 App
                    if (!isResumeMode && currentStep != OnboardingStep.CHOOSE_MODE) {
                        Text(
                            text = "特殊机型无法开启？先仅浏览",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.inkTertiary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable {
                                    haptics.performFlameLightTick()
                                    if (OnboardingGatePolicy.missingCorePermissionTitles(readiness).isEmpty()) {
                                        onSkip()
                                    } else {
                                        showSkipConfirmSheet = true
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    } else if (!isResumeMode && !readiness.itemById(SetupItemId.SELECT_TARGETS).completed) {
                        Text(
                            text = "完成并直接前往选择续火好友 ›",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            color = palette.inkSecondary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable {
                                    haptics.performFlameLightTick()
                                    onFinishAndOpenTargets()
                                }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                }
            }
        }
    }

    if (showSkipConfirmSheet) {
        OnboardingSkipRiskConfirmSheet(
            missingCorePermissions = OnboardingGatePolicy.missingCorePermissionTitles(readiness),
            onContinueSetup = { showSkipConfirmSheet = false },
            onConfirmSkip = {
                showSkipConfirmSheet = false
                onSkip()
            },
        )
    }
}

@Composable
private fun OnboardingSkipRiskConfirmSheet(
    missingCorePermissions: List<String>,
    onContinueSetup: () -> Unit,
    onConfirmSkip: () -> Unit,
) {
    val semantics = FlameThemeTokens.semanticColors

    FlameModalSheet(
        onDismissRequest = onContinueSetup,
        title = "确定先跳过权限引导？",
        subtitle = "仅建议在特殊魔改系统无法识别状态时临时使用",
        trailingHeader = {
            FlameStatusPill(
                text = "存在失效风险",
                tone = FlameTone.WARNING,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = semantics.warningContainer,
                border = BorderStroke(1.dp, semantics.warningBorder),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.WarningAmber,
                        contentDescription = null,
                        tint = semantics.warning,
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .size(18.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "未开启核心权限会导致后台定时续火失效、确认登录后无法自动跳回，确定先跳过引导进入主界面？",
                            style = MaterialTheme.typography.bodySmall,
                            color = semantics.onWarningContainer,
                        )
                        if (missingCorePermissions.isNotEmpty()) {
                            Text(
                                text = "当前尚未就绪：${missingCorePermissions.joinToString("、")}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = semantics.onWarningContainer,
                            )
                        }
                    }
                }
            }

            FlameSheetActionRow(
                text = "继续完成权限设置（推荐）",
                primary = true,
                onClick = onContinueSetup,
            )

            FlameSheetActionRow(
                text = "已知晓风险，先仅浏览",
                danger = true,
                onClick = onConfirmSkip,
            )
        }
    }
}

@Composable
private fun OnboardingStepHeroHeader(
    step: OnboardingStep,
    completed: Boolean,
    statusText: String,
) {
    val palette = FlameThemeTokens.palette
    val tone = if (completed) FlameTone.HEALTHY else FlameTone.WARNING
    val toneColors = resolveFlameToneColors(tone)

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(toneColors.container),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (completed) Icons.Outlined.CheckCircle else step.icon,
                contentDescription = null,
                tint = toneColors.fg,
                modifier = Modifier.size(24.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = step.headline,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = palette.ink,
            )
            FlameStatusPill(
                text = statusText,
                tone = tone,
            )
        }
    }
}

@Composable
private fun OnboardingWhyBox(whyText: String) {
    val palette = FlameThemeTokens.palette
    FlameCard(
        containerColor = palette.surfaceSubtle,
        borderColor = palette.hairline,
        contentPadding = PaddingValues(14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = null,
                tint = palette.inkSecondary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = "为什么要设置这一项？",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = palette.ink,
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = whyText,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.inkSecondary,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SingleItemStepBody(
    item: SetupChecklistItem,
    onPrimaryAction: () -> Unit,
    extraHighlight: String? = null,
    nativePopupHint: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
    onConfirmCheckedChange: ((Boolean) -> Unit)? = null,
    confirmCheckboxEnabled: Boolean = true,
    confirmUnlockHint: String? = null,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors

    OnboardingWhyBox(whyText = item.whyNeeded)

    FlameCard(contentPadding = PaddingValues(15.dp)) {
        Text(
            text = "怎么操作",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = palette.ink,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = item.howToHint,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.inkSecondary,
        )

        if (!nativePopupHint.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = nativePopupHint,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = palette.ink,
            )
        }

        if (!extraHighlight.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = extraHighlight,
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkTertiary,
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!item.completed) {
                Button(
                    onClick = onPrimaryAction,
                    modifier = Modifier.heightIn(min = 42.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.monoCtaContainer,
                        contentColor = palette.monoCtaContent,
                    ),
                ) {
                    Text(
                        text = item.primaryActionLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            } else {
                OutlinedButton(
                    onClick = onPrimaryAction,
                    modifier = Modifier.heightIn(min = 42.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, palette.hairlineStrong),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = palette.surface,
                        contentColor = palette.ink,
                    ),
                ) {
                    Text(
                        text = item.primaryActionLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            if (item.secondaryActionLabel != null && onSecondaryAction != null) {
                OutlinedButton(
                    onClick = onSecondaryAction,
                    modifier = Modifier.heightIn(min = 42.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, palette.hairlineStrong),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = palette.surface,
                        contentColor = palette.ink,
                    ),
                ) {
                    Text(
                        text = item.secondaryActionLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        if (item.needsManualConfirmation && onConfirmCheckedChange != null && !item.confirmCheckboxLabel.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(thickness = 1.dp, color = palette.hairline)
            Spacer(modifier = Modifier.height(8.dp))
            if (!confirmUnlockHint.isNullOrBlank()) {
                Text(
                    text = confirmUnlockHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (confirmCheckboxEnabled) semantics.warning else palette.inkTertiary,
                    fontWeight = if (confirmCheckboxEnabled) FontWeight.Medium else FontWeight.Normal,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .alpha(if (confirmCheckboxEnabled) 1f else 0.55f)
                    .clickable(enabled = confirmCheckboxEnabled) {
                        onConfirmCheckedChange(!item.completed)
                    }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Checkbox(
                    checked = item.completed,
                    enabled = confirmCheckboxEnabled,
                    onCheckedChange = onConfirmCheckedChange,
                    colors = CheckboxDefaults.colors(
                        checkedColor = palette.monoCtaContainer,
                        checkmarkColor = palette.monoCtaContent,
                        uncheckedColor = palette.hairlineStrong,
                        disabledUncheckedColor = palette.hairline,
                    ),
                )
                Text(
                    text = item.confirmCheckboxLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (confirmCheckboxEnabled) palette.ink else palette.inkTertiary,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "授权完成后返回本应用，上方状态会自动亮绿勾并解锁下一步。",
            style = MaterialTheme.typography.labelSmall,
            color = palette.inkTertiary,
        )
    }
}

@Composable
private fun CompactSetupActionCard(
    icon: ImageVector,
    item: SetupChecklistItem,
    onPrimaryAction: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val tone = if (item.completed) FlameTone.HEALTHY else FlameTone.WARNING
    val toneColors = resolveFlameToneColors(tone)

    FlameCard(contentPadding = PaddingValues(14.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(toneColors.container),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (item.completed) Icons.Outlined.CheckCircle else icon,
                    contentDescription = null,
                    tint = toneColors.fg,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = palette.ink,
                modifier = Modifier.weight(1f),
            )
            FlameStatusPill(
                text = item.statusLabel,
                tone = tone,
                showDot = false,
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = item.whyNeeded,
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkSecondary,
        )
        Spacer(modifier = Modifier.height(10.dp))
        if (!item.completed) {
            Button(
                onClick = onPrimaryAction,
                modifier = Modifier.heightIn(min = 40.dp),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.monoCtaContainer,
                    contentColor = palette.monoCtaContent,
                ),
            ) {
                Text(
                    text = item.primaryActionLabel,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        } else {
            OutlinedButton(
                onClick = onPrimaryAction,
                modifier = Modifier.heightIn(min = 40.dp),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, palette.hairlineStrong),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = palette.surface,
                    contentColor = palette.ink,
                ),
            ) {
                Text(
                    text = item.primaryActionLabel,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
private fun OnboardingChooseModeStepBody(
    selectedDisplayMode: UiDisplayMode,
    onSelectDisplayMode: (UiDisplayMode) -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val layout = LocalFlameWindowLayout.current
    val reducedMotion = rememberReducedMotion()
    val animMs = if (reducedMotion) 0 else 180

    OnboardingWhyBox(
        whyText = "默认推荐「极简模式」，打开就能看今日续火进度并直达好友、模板与定时设置；如果你想看 30 日发送记录和完整控制台，也可以选「标准模式」。两种模式在首页顶栏随时点一下就能切换。",
    )

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val sideBySide = maxWidth >= 560.dp ||
            layout.formFactor == FlameFormFactor.TABLET_LANDSCAPE ||
            layout.isShortLandscape
        if (sideBySide) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OnboardingDisplayModeCard(
                    mode = UiDisplayMode.SIMPLE,
                    title = "极简模式",
                    badgeText = "默认推荐",
                    summary = "无底栏单页排版数字流，配齐续火、好友、模板与闹钟定时四大核心能力。",
                    highlights = listOf(
                        "醒目数字进度与单手主按钮，自动区分待发与已续完",
                        "首页直达续火好友、续火模板与闹钟式定时设置",
                    ),
                    selected = selectedDisplayMode == UiDisplayMode.SIMPLE,
                    accentColor = palette.ember,
                    selectedContainerColor = palette.emberContainer.copy(alpha = if (isDark) 0.55f else 0.72f),
                    animMs = animMs,
                    onClick = { onSelectDisplayMode(UiDisplayMode.SIMPLE) },
                    previewContent = { SimpleModeWireframePreview() },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )

                OnboardingDisplayModeCard(
                    mode = UiDisplayMode.STANDARD,
                    title = "标准模式",
                    badgeText = "完整工作台",
                    summary = "完整 4 栏工作台，包含好友管理、消息模板库与 30 日发送记录。",
                    highlights = listOf(
                        "底部 / 侧边快速切换：今日 / 好友 / 模板 / 记录",
                        "展示完整执行动态时间线、模板维护与火花统计",
                    ),
                    selected = selectedDisplayMode == UiDisplayMode.STANDARD,
                    accentColor = palette.monoCtaContainer,
                    selectedContainerColor = palette.surfaceSubtle,
                    animMs = animMs,
                    onClick = { onSelectDisplayMode(UiDisplayMode.STANDARD) },
                    previewContent = { StandardModeWireframePreview() },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OnboardingDisplayModeCard(
                    mode = UiDisplayMode.SIMPLE,
                    title = "极简模式",
                    badgeText = "默认推荐",
                    summary = "无底栏单页排版数字流，配齐续火、好友、模板与闹钟定时四大核心能力。",
                    highlights = listOf(
                        "醒目数字进度与单手主按钮，自动区分待发与已续完",
                        "首页直达续火好友、续火模板与闹钟式定时设置",
                    ),
                    selected = selectedDisplayMode == UiDisplayMode.SIMPLE,
                    accentColor = palette.ember,
                    selectedContainerColor = palette.emberContainer.copy(alpha = if (isDark) 0.55f else 0.72f),
                    animMs = animMs,
                    onClick = { onSelectDisplayMode(UiDisplayMode.SIMPLE) },
                    previewContent = { SimpleModeWireframePreview() },
                )

                OnboardingDisplayModeCard(
                    mode = UiDisplayMode.STANDARD,
                    title = "标准模式",
                    badgeText = "完整工作台",
                    summary = "完整 4 栏工作台，包含好友管理、消息模板库与 30 日发送记录。",
                    highlights = listOf(
                        "底部 4 栏快速切换：今日 / 好友 / 模板 / 记录",
                        "展示完整执行动态时间线、模板维护与火花统计",
                    ),
                    selected = selectedDisplayMode == UiDisplayMode.STANDARD,
                    accentColor = palette.monoCtaContainer,
                    selectedContainerColor = palette.surfaceSubtle,
                    animMs = animMs,
                    onClick = { onSelectDisplayMode(UiDisplayMode.STANDARD) },
                    previewContent = { StandardModeWireframePreview() },
                )
            }
        }
    }

    Text(
        text = "提示：两种模式共用同一套账号、好友与定时任务，后续随时可在首页顶栏或「设置 → 外观与主题」中一键切换。",
        style = MaterialTheme.typography.bodySmall,
        color = palette.inkTertiary,
    )
}

@Composable
private fun OnboardingDisplayModeCard(
    mode: UiDisplayMode,
    title: String,
    badgeText: String,
    summary: String,
    highlights: List<String>,
    selected: Boolean,
    accentColor: Color,
    selectedContainerColor: Color,
    animMs: Int,
    onClick: () -> Unit,
    previewContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = FlameThemeTokens.palette
    val interactionSource = remember(mode) { MutableInteractionSource() }
    val borderColor by animateColorAsState(
        targetValue = if (selected) accentColor else palette.hairline,
        animationSpec = tween(animMs, easing = FlameMotionSpec.easeOut),
        label = "onboarding_mode_border_${mode.name}",
    )
    val bgColor by animateColorAsState(
        targetValue = if (selected) selectedContainerColor else palette.surface,
        animationSpec = tween(animMs, easing = FlameMotionSpec.easeOut),
        label = "onboarding_mode_bg_${mode.name}",
    )

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .flamePressScale(interactionSource = interactionSource)
            .clip(RoundedCornerShape(20.dp))
            .selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                role = Role.RadioButton,
                onClick = onClick,
            ),
        shape = RoundedCornerShape(20.dp),
        color = bgColor,
        contentColor = palette.ink,
        border = BorderStroke(width = if (selected) 2.dp else 1.dp, color = borderColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            previewContent()

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = palette.ink,
                    )
                    FlameMiniTag(
                        text = if (selected) "已选择" else badgeText,
                        tone = if (selected) {
                            if (mode == UiDisplayMode.SIMPLE) FlameTone.EMBER else FlameTone.HEALTHY
                        } else {
                            FlameTone.NEUTRAL
                        },
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    RadioButton(
                        selected = selected,
                        onClick = null,
                        colors = RadioButtonDefaults.colors(
                            selectedColor = accentColor,
                            unselectedColor = palette.hairlineStrong,
                        ),
                    )
                }
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    highlights.forEach { bullet ->
                        Text(
                            text = "· $bullet",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.inkTertiary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StandardModeWireframePreview() {
    val palette = FlameThemeTokens.palette
    Surface(
        modifier = Modifier.size(width = 66.dp, height = 98.dp),
        shape = RoundedCornerShape(14.dp),
        color = palette.canvas,
        border = BorderStroke(1.dp, palette.hairlineStrong),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(6.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // 模拟卡片区
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(24.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(palette.surface)
                        .border(0.8.dp, palette.hairline, RoundedCornerShape(6.dp))
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(palette.ember),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(16.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(palette.surface)
                            .border(0.8.dp, palette.hairline, RoundedCornerShape(5.dp)),
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(16.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(palette.surface)
                            .border(0.8.dp, palette.hairline, RoundedCornerShape(5.dp)),
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(18.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(palette.surface)
                        .border(0.8.dp, palette.hairline, RoundedCornerShape(5.dp)),
                )
            }
            // 模拟底部 4 栏胶囊
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(14.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(palette.surface)
                    .border(0.8.dp, palette.hairlineStrong, RoundedCornerShape(999.dp))
                    .padding(horizontal = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                repeat(4) { idx ->
                    Box(
                        modifier = Modifier
                            .size(if (idx == 0) 6.dp else 4.dp)
                            .clip(CircleShape)
                            .background(if (idx == 0) palette.ink else palette.inkTertiary.copy(alpha = 0.5f)),
                    )
                }
            }
        }
    }
}

@Composable
private fun SimpleModeWireframePreview() {
    val palette = FlameThemeTokens.palette
    Surface(
        modifier = Modifier.size(width = 66.dp, height = 98.dp),
        shape = RoundedCornerShape(14.dp),
        color = palette.canvas,
        border = BorderStroke(1.dp, palette.emberBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 22.dp, height = 7.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(palette.surface)
                        .border(0.7.dp, palette.hairlineStrong, RoundedCornerShape(999.dp)),
                )
                Box(
                    modifier = Modifier
                        .size(width = 16.dp, height = 7.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(palette.surface)
                        .border(0.7.dp, palette.hairlineStrong, RoundedCornerShape(999.dp)),
                )
            }
            // 模拟中央超大圆钮
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(palette.ember.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(palette.ember),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.LocalFireDepartment,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            // 模拟底部 2 个大快捷按钮
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(14.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(palette.surface)
                        .border(0.8.dp, palette.hairlineStrong, RoundedCornerShape(5.dp)),
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(14.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(palette.surface)
                        .border(0.8.dp, palette.hairlineStrong, RoundedCornerShape(5.dp)),
                )
            }
        }
    }
}

private fun stepStatusLabel(
    step: OnboardingStep,
    readiness: SetupReadinessSnapshot,
    selectedDisplayMode: UiDisplayMode = UiDisplayMode.SIMPLE,
): String = when (step) {
    OnboardingStep.NOTIFICATIONS -> readiness.itemById(SetupItemId.NOTIFICATIONS).statusLabel
    OnboardingStep.AUTO_RETURN -> readiness.itemById(SetupItemId.AUTO_RETURN_OVERLAY).statusLabel
    OnboardingStep.BATTERY_AND_ALARM -> {
        val b = readiness.itemById(SetupItemId.BATTERY_OPTIMIZATION).completed
        val a = readiness.itemById(SetupItemId.EXACT_ALARM).completed
        when {
            b && a -> "两项均已就绪"
            b || a -> "已完成 1/2 项"
            else -> "待设置 2 项"
        }
    }

    OnboardingStep.OEM_BACKGROUND -> readiness.itemById(SetupItemId.OEM_BACKGROUND_AUTOSTART).statusLabel
    OnboardingStep.DOUYIN_LOGIN -> readiness.itemById(SetupItemId.DOUYIN_LOGIN).statusLabel
    OnboardingStep.SELECT_TARGETS -> readiness.itemById(SetupItemId.SELECT_TARGETS).statusLabel
    OnboardingStep.CHOOSE_MODE ->
        "当前选择：${if (selectedDisplayMode == UiDisplayMode.SIMPLE) "极简模式" else "标准模式"}"
}

@SuppressLint("BatteryLife")
private fun buildDirectBatteryOptimizationIntent(packageName: String): Intent =
    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
        data = Uri.parse("package:$packageName")
    }
