package io.github.oinzc.flamecontractor.ui.today

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.oinzc.flamecontractor.core.theme.HomeHeatmapStyle
import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.domain.AccountHeatmapSnapshot
import io.github.oinzc.flamecontractor.execution.ExecutionSnapshot
import io.github.oinzc.flamecontractor.scheduler.DailySchedulePlanner
import io.github.oinzc.flamecontractor.ui.components.FlameFeedbackTopButton
import io.github.oinzc.flamecontractor.ui.components.FlameFormFactor
import io.github.oinzc.flamecontractor.ui.components.FlameMotionSpec
import io.github.oinzc.flamecontractor.ui.components.FlameTone
import io.github.oinzc.flamecontractor.ui.components.GitHeatmap7x12Card
import io.github.oinzc.flamecontractor.ui.components.LocalFlameWindowLayout
import io.github.oinzc.flamecontractor.ui.components.MultiAccountHeatmapRowsBand
import io.github.oinzc.flamecontractor.ui.components.SingleAccount14DayRibbon
import io.github.oinzc.flamecontractor.ui.components.flamePressScale
import io.github.oinzc.flamecontractor.ui.components.performFlameLightTick
import io.github.oinzc.flamecontractor.ui.components.rememberReducedMotion
import io.github.oinzc.flamecontractor.ui.components.resolveFlameToneColors
import io.github.oinzc.flamecontractor.ui.setup.SetupReadinessSnapshot
import io.github.oinzc.flamecontractor.ui.shell.MainTab
import io.github.oinzc.flamecontractor.ui.shell.SettingsSection
import io.github.oinzc.flamecontractor.ui.shell.accountStatusStyle
import io.github.oinzc.flamecontractor.ui.theme.FlameThemeTokens
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.LiquidGlassDefaults
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.LocalLiquidGlassBackdrop
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.blur
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.drawLiquidBackdrop
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.lens
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.liquidBackdropSource
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.liquidGlassRimOverlay
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.rememberAmbientFlameBackdrop
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.rememberLayerLiquidBackdrop
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.rememberLiquidInteractiveHighlight
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.vibrancy
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

internal enum class SimpleGuidedAction {
    LOGIN,
    SELECT_TARGETS,
    RECOVER_COOLDOWN,
    OPEN_DIAGNOSTICS,
    OPEN_SCHEDULE,
}

internal sealed interface SimpleActionState {
    data class Submitting(
        val label: String = "续火",
    ) : SimpleActionState

    data class Queued(
        val requestId: String,
        val label: String,
        val reasonText: String,
        val aheadCount: Int = 0,
        val isDuplicateUidWarning: Boolean = false,
    ) : SimpleActionState

    data class Executing(
        val progressCurrent: Int,
        val progressTotal: Int,
        val progressText: String,
        val stageLabel: String? = null,
    ) : SimpleActionState

    data class NeedsUnknownReview(
        val unknownCount: Int,
        val firstJobId: String?,
    ) : SimpleActionState

    data class Guided(
        val action: SimpleGuidedAction,
        val title: String,
        val subtitle: String,
    ) : SimpleActionState

    data class ReadyToSend(
        val succeededCount: Int,
        val totalCount: Int,
        val pendingCount: Int,
    ) : SimpleActionState

    data class AllCompletedToday(
        val succeededCount: Int,
        val totalCount: Int,
        val allSucceeded: Boolean,
    ) : SimpleActionState {
        fun statusLabel(officialLitOnlyCount: Int): String = when {
            !allSucceeded -> "已处理"
            totalCount > 0 && officialLitOnlyCount == totalCount -> "抖音已点亮"
            officialLitOnlyCount > 0 -> "今日已完成"
            else -> "本机已确认"
        }
    }
}

internal enum class SimpleProgressDotKind {
    DONE_EMBER,
    DONE_OFFICIAL,
    DONE_HEALTHY,
    UNKNOWN_DANGER,
    PENDING,
}

internal data class SimpleProgressDotStripModel(
    val dots: List<SimpleProgressDotKind>,
    val overflowCount: Int,
)

internal const val SIMPLE_MAX_SINGLE_ROW_DOTS = 12
internal const val SIMPLE_MAX_VISIBLE_DOTS = 24

internal fun layoutSimpleProgressDotRows(
    dots: List<SimpleProgressDotKind>,
    maxPerRow: Int = SIMPLE_MAX_SINGLE_ROW_DOTS,
): List<List<SimpleProgressDotKind>> {
    if (dots.isEmpty() || maxPerRow <= 0) return emptyList()
    if (dots.size <= maxPerRow) return listOf(dots)
    val rowCount = (dots.size + maxPerRow - 1) / maxPerRow
    val baseSize = dots.size / rowCount
    val remainder = dots.size % rowCount
    val rows = ArrayList<List<SimpleProgressDotKind>>(rowCount)
    var cursor = 0
    for (rowIdx in 0 until rowCount) {
        val count = baseSize + if (rowIdx < remainder) 1 else 0
        rows.add(dots.subList(cursor, cursor + count))
        cursor += count
    }
    return rows
}

internal fun buildSimpleProgressDots(
    totalCount: Int,
    succeededCount: Int,
    unknownCount: Int,
    allCompleted: Boolean,
    maxVisibleDots: Int = SIMPLE_MAX_VISIBLE_DOTS,
    officialLitOnlyCount: Int = 0,
): SimpleProgressDotStripModel {
    val safeTotal = totalCount.coerceAtLeast(0)
    if (safeTotal == 0 || maxVisibleDots <= 0) {
        return SimpleProgressDotStripModel(dots = emptyList(), overflowCount = 0)
    }
    val safeUnknown = unknownCount.coerceIn(0, safeTotal)
    val rawSucceeded = succeededCount.coerceAtLeast(0)
    val rawOfficialOnly = officialLitOnlyCount.coerceIn(0, rawSucceeded)
    val rawLocalSucceeded = (rawSucceeded - rawOfficialOnly).coerceAtLeast(0)
    val safeSucceeded = rawSucceeded.coerceAtMost((safeTotal - safeUnknown).coerceAtLeast(0))
    // 发生状态重叠截断时优先保留本机确认成功，避免另一位好友的「官方已亮」挤掉本机成功圆点
    val effectiveLocal = rawLocalSucceeded.coerceAtMost(safeSucceeded)
    val effectiveOfficial = (safeSucceeded - effectiveLocal).coerceAtMost(rawOfficialOnly)
    val overflow = (safeTotal - maxVisibleDots).coerceAtLeast(0)
    val visibleCount = safeTotal.coerceAtMost(maxVisibleDots)

    val visibleUnknown = safeUnknown.coerceAtMost(visibleCount)
    val remainingSlots = (visibleCount - visibleUnknown).coerceAtLeast(0)
    val visibleSucceeded = if (overflow == 0) {
        safeSucceeded.coerceAtMost(remainingSlots)
    } else {
        ((safeSucceeded.toFloat() / safeTotal.toFloat()) * remainingSlots)
            .toInt()
            .coerceIn(if (safeSucceeded > 0 && remainingSlots > 0) 1 else 0, remainingSlots)
    }
    val visibleLocal = if (effectiveLocal == 0 || visibleSucceeded == 0) {
        0
    } else if (overflow == 0) {
        effectiveLocal.coerceAtMost(visibleSucceeded)
    } else {
        ((effectiveLocal.toFloat() / safeSucceeded.toFloat()) * visibleSucceeded)
            .toInt()
            .coerceIn(1, visibleSucceeded)
    }
    val visibleOfficial = if (effectiveOfficial == 0 || visibleSucceeded <= visibleLocal) {
        0
    } else if (overflow == 0) {
        effectiveOfficial.coerceAtMost(visibleSucceeded - visibleLocal)
    } else {
        (visibleSucceeded - visibleLocal).coerceAtMost(effectiveOfficial)
    }
    val visiblePending = (visibleCount - visibleUnknown - visibleSucceeded).coerceAtLeast(0)

    val doneKind = if (allCompleted && safeUnknown == 0) {
        SimpleProgressDotKind.DONE_HEALTHY
    } else {
        SimpleProgressDotKind.DONE_EMBER
    }

    val dots = buildList(visibleCount) {
        repeat(visibleLocal) { add(doneKind) }
        repeat(visibleOfficial) { add(SimpleProgressDotKind.DONE_OFFICIAL) }
        repeat(visiblePending) { add(SimpleProgressDotKind.PENDING) }
        repeat(visibleUnknown) { add(SimpleProgressDotKind.UNKNOWN_DANGER) }
    }
    return SimpleProgressDotStripModel(dots = dots, overflowCount = overflow)
}

internal fun resolveSimpleActionState(state: TodayUiState): SimpleActionState {
    val account = state.account
    val status = account?.status ?: AccountStatus.PENDING_LOGIN
    val acctExec = state.accountExecution
    val isExecuting = acctExec.isRunning || state.executionState.running || status == AccountStatus.RUNNING

    if (isExecuting) {
        val active = acctExec.active
        val cur = active?.progressCurrent ?: state.executionState.progressCurrent
        val total = active?.progressTotal ?: state.executionState.progressTotal
        val taskText = active?.currentTask?.takeIf { it.isNotBlank() }
            ?: state.executionState.currentTask?.takeIf { it.isNotBlank() }
        val stageLabel = active?.stage?.userMessage
        val progressText = when {
            total > 0 -> "$cur / $total"
            taskText != null -> taskText
            stageLabel != null -> stageLabel
            else -> "请稍候"
        }
        return SimpleActionState.Executing(
            progressCurrent = cur,
            progressTotal = total,
            progressText = progressText,
            stageLabel = stageLabel,
        )
    }

    acctExec.primaryQueued?.let { queued ->
        val reasonText = queued.queueReason?.userMessage ?: "等待空位自动开始"
        return SimpleActionState.Queued(
            requestId = queued.requestId,
            label = queued.label,
            reasonText = reasonText,
            aheadCount = queued.aheadCount,
            isDuplicateUidWarning = queued.queueReason == io.github.oinzc.flamecontractor.execution.QueueReason.DUPLICATE_SELF_UID ||
                !acctExec.duplicateSelfUidWarning.isNullOrBlank(),
        )
    }

    acctExec.submitting?.let { submitting ->
        return SimpleActionState.Submitting(
            label = submitting.label,
        )
    }

    val todayUnknownJobs = state.todayUnknownReviewJobs
    if (todayUnknownJobs.isNotEmpty()) {
        return SimpleActionState.NeedsUnknownReview(
            unknownCount = todayUnknownJobs.size,
            firstJobId = todayUnknownJobs.firstOrNull()?.job?.id,
        )
    }

    if (state.hasBlockingTodayJob) {
        return SimpleActionState.Executing(
            progressCurrent = state.succeededTodayCount,
            progressTotal = state.enabledTargetCount,
            progressText = "等待发送确认…",
        )
    }

    if (account == null || status == AccountStatus.PENDING_LOGIN) {
        return SimpleActionState.Guided(
            action = SimpleGuidedAction.LOGIN,
            title = "登录抖音",
            subtitle = "先绑定你的抖音号",
        )
    }

    when (status) {
        AccountStatus.AUTH_EXPIRED -> {
            return SimpleActionState.Guided(
                action = SimpleGuidedAction.LOGIN,
                title = "登录抖音",
                subtitle = "登录态已失效",
            )
        }

        AccountStatus.VERIFICATION_REQUIRED -> {
            return SimpleActionState.Guided(
                action = SimpleGuidedAction.LOGIN,
                title = "登录抖音",
                subtitle = "需本人安全验证",
            )
        }

        AccountStatus.COOLDOWN -> {
            return SimpleActionState.Guided(
                action = SimpleGuidedAction.RECOVER_COOLDOWN,
                title = "处理熔断",
                subtitle = "连续失败已暂停",
            )
        }

        AccountStatus.DOM_BROKEN -> {
            return SimpleActionState.Guided(
                action = SimpleGuidedAction.OPEN_DIAGNOSTICS,
                title = "页面诊断",
                subtitle = "网页结构有变动",
            )
        }

        AccountStatus.PAUSED -> {
            return SimpleActionState.Guided(
                action = SimpleGuidedAction.OPEN_SCHEDULE,
                title = "开启续火",
                subtitle = "自动续火已暂停",
            )
        }

        AccountStatus.HEALTHY,
        AccountStatus.RUNNING,
        AccountStatus.PENDING_LOGIN,
        -> Unit
    }

    if (!account.enabled) {
        return SimpleActionState.Guided(
            action = SimpleGuidedAction.OPEN_SCHEDULE,
            title = "开启续火",
            subtitle = "续火总开关已关",
        )
    }

    if (state.enabledTargetCount == 0) {
        return SimpleActionState.Guided(
            action = SimpleGuidedAction.SELECT_TARGETS,
            title = "去选好友",
            subtitle = "尚未选择续火好友",
        )
    }

    if (state.boundEnabledTargetCount == 0) {
        return SimpleActionState.Guided(
            action = SimpleGuidedAction.SELECT_TARGETS,
            title = "去选好友",
            subtitle = "请先给好友绑模板",
        )
    }

    if (state.pendingTargetCount > 0) {
        return SimpleActionState.ReadyToSend(
            succeededCount = state.succeededTodayCount,
            totalCount = state.enabledTargetCount,
            pendingCount = state.pendingTargetCount,
        )
    }

    return SimpleActionState.AllCompletedToday(
        succeededCount = state.succeededTodayCount,
        totalCount = state.enabledTargetCount,
        allSucceeded = state.succeededTodayCount >= state.enabledTargetCount,
    )
}

internal fun resolveSimplePrimaryCtaLabel(
    actionState: SimpleActionState,
    state: TodayUiState,
): String = when (actionState) {
    is SimpleActionState.Submitting -> "正在提交…"
    is SimpleActionState.Queued -> "取消排队"
    is SimpleActionState.Executing -> "正在续火（${actionState.progressText}）"
    is SimpleActionState.NeedsUnknownReview -> "去核对结果（${actionState.unknownCount} 位）"
    is SimpleActionState.ReadyToSend -> "立即续火（还差 ${actionState.pendingCount} 位）"
    is SimpleActionState.AllCompletedToday -> if (actionState.allSucceeded) {
        "今日已续完 · 点此重发"
    } else {
        "今日已处理 · 点此重发"
    }

    is SimpleActionState.Guided -> when (actionState.action) {
        SimpleGuidedAction.LOGIN -> when (state.account?.status) {
            AccountStatus.AUTH_EXPIRED -> "重新登录抖音"
            AccountStatus.VERIFICATION_REQUIRED -> "去完成安全验证"
            else -> "登录抖音账号"
        }

        SimpleGuidedAction.SELECT_TARGETS -> if (state.enabledTargetCount == 0) {
            "去扫描并挑选好友"
        } else {
            "去给好友绑定模板"
        }

        SimpleGuidedAction.RECOVER_COOLDOWN -> "查看原因并恢复"
        SimpleGuidedAction.OPEN_DIAGNOSTICS -> "前往页面诊断"
        SimpleGuidedAction.OPEN_SCHEDULE -> "开启自动续火"
    }
}

internal fun formatSimpleScheduleLine(
    state: TodayUiState,
    now: Instant = Instant.now(),
): String {
    val account = state.account ?: return "尚未绑定抖音账号 · 请先登录"
    if (!account.enabled || account.status == AccountStatus.PAUSED) {
        return "自动续火已暂停 · 点此开启"
    }
    if (state.authRecheckAtEpochMs != null) {
        val recheckTime = formatSimpleWakeTime(state.authRecheckAtEpochMs, account.timezone, now)
        val reason = if (account.pageRecheckAt != null) "聊天页还没加载好" else "登录态待复检"
        return "$reason · 预计 ${recheckTime}复检"
    }
    return when (account.status) {
        AccountStatus.PENDING_LOGIN,
        AccountStatus.AUTH_EXPIRED,
        AccountStatus.VERIFICATION_REQUIRED,
        -> "自动续火已暂停 · 请先登录抖音"

        AccountStatus.COOLDOWN -> "自动续火已暂停 · 连续失败熔断中"
        AccountStatus.DOM_BROKEN -> "自动续火已暂停 · 页面结构异常"
        AccountStatus.PAUSED -> "自动续火已暂停 · 点此开启"
        AccountStatus.HEALTHY,
        AccountStatus.RUNNING,
        -> {
            val nextMs = state.nextAutoTriggerAtEpochMs
            if (nextMs != null) {
                val wakeLabel = formatSimpleWakeTime(nextMs, account.timezone, now)
                "${wakeLabel}自动续火 · 已开启"
            } else {
                "每日 ${account.sendWindowStart}–${account.sendWindowEnd} 自动续火 · 已开启"
            }
        }
    }
}

private fun formatSimpleWakeTime(
    epochMs: Long,
    timezone: String,
    now: Instant,
): String {
    val zoneId = DailySchedulePlanner.resolveZoneId(timezone)
    val target = ZonedDateTime.ofInstant(Instant.ofEpochMilli(epochMs), zoneId)
    val today = ZonedDateTime.ofInstant(now, zoneId).toLocalDate()
    val timeStr = SIMPLE_TIME_FORMATTER.format(target)
    val isEvening = target.hour >= 18
    return when (target.toLocalDate()) {
        today -> if (isEvening) "今晚 $timeStr " else "今日 $timeStr "
        today.plusDays(1) -> if (isEvening) "明晚 $timeStr " else "明日 $timeStr "
        else -> "${SIMPLE_DATE_TIME_FORMATTER.format(target)} "
    }
}

private fun formatSimpleCompactNextLabel(
    state: TodayUiState,
    now: Instant = Instant.now(),
): String? {
    val account = state.account ?: return null
    if (!account.enabled || account.status == AccountStatus.PAUSED) {
        return "自动续火已暂停"
    }
    if (account.status !in setOf(AccountStatus.HEALTHY, AccountStatus.RUNNING)) {
        return null
    }
    val nextMs = state.nextAutoTriggerAtEpochMs
    return if (nextMs != null) {
        formatSimpleWakeTime(nextMs, account.timezone, now).trim()
    } else {
        "每日 ${account.sendWindowStart}–${account.sendWindowEnd}"
    }
}

private val SIMPLE_TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm")
private val SIMPLE_DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("MM-dd HH:mm")

internal const val SIMPLE_SETTINGS_UNREAD_DOT_TAG = "simple_settings_unread_dot"
internal const val SIMPLE_UNREAD_FEEDBACK_REMINDER_TAG = "simple_unread_feedback_reminder"

@Immutable
internal data class SimpleUnreadFeedbackIndicatorState(
    val unreadCount: Int,
    val showSettingsUnreadDot: Boolean,
    val showInlineReminder: Boolean,
    val settingsContentDescription: String,
    val reminderLabel: String?,
)

internal fun resolveSimpleUnreadFeedbackIndicator(
    unreadFeedbackCount: Int,
    formFactor: FlameFormFactor,
): SimpleUnreadFeedbackIndicatorState {
    val normalized = unreadFeedbackCount.coerceAtLeast(0)
    val hasUnread = normalized > 0
    val showSettingsDot = formFactor == FlameFormFactor.COMPACT_PORTRAIT && hasUnread
    val countText = if (normalized > 99) "99+" else normalized.toString()
    return SimpleUnreadFeedbackIndicatorState(
        unreadCount = normalized,
        showSettingsUnreadDot = showSettingsDot,
        showInlineReminder = hasUnread,
        settingsContentDescription = if (showSettingsDot) {
            "设置，有 $normalized 条反馈新回复"
        } else {
            "设置"
        },
        reminderLabel = if (hasUnread) {
            "反馈有 $countText 条新回复 · 查看"
        } else {
            null
        },
    )
}

@Immutable
internal data class SimpleLayoutMetrics(
    val isTwoColumn: Boolean,
    val containerMaxWidthDp: Int,
    val heroNumberSp: Int,
    val heroDenomSp: Int,
    val singleRowDotSizeDp: Int,
    val multiRowDotSizeDp: Int,
    val dotGapDp: Int,
    val primaryButtonMinHeightDp: Int,
    val primaryButtonMaxWidthDp: Int?,
)

internal fun resolveSimpleLayoutMetrics(
    formFactor: FlameFormFactor,
    fontScale: Float = 1f,
): SimpleLayoutMetrics {
    val largeFont = fontScale > 1.25f
    return when (formFactor) {
        FlameFormFactor.COMPACT_PORTRAIT -> SimpleLayoutMetrics(
            isTwoColumn = false,
            containerMaxWidthDp = 460,
            heroNumberSp = if (largeFont) 54 else 68,
            heroDenomSp = if (largeFont) 24 else 28,
            singleRowDotSizeDp = 9,
            multiRowDotSizeDp = 8,
            dotGapDp = 7,
            primaryButtonMinHeightDp = 56,
            primaryButtonMaxWidthDp = null,
        )

        FlameFormFactor.TABLET_PORTRAIT -> SimpleLayoutMetrics(
            isTwoColumn = false,
            containerMaxWidthDp = 560,
            heroNumberSp = if (largeFont) 64 else 84,
            heroDenomSp = if (largeFont) 28 else 34,
            singleRowDotSizeDp = 11,
            multiRowDotSizeDp = 10,
            dotGapDp = 9,
            primaryButtonMinHeightDp = 58,
            primaryButtonMaxWidthDp = 400,
        )

        FlameFormFactor.TABLET_LANDSCAPE -> SimpleLayoutMetrics(
            isTwoColumn = true,
            containerMaxWidthDp = 960,
            heroNumberSp = if (largeFont) 70 else 92,
            heroDenomSp = if (largeFont) 28 else 36,
            singleRowDotSizeDp = 12,
            multiRowDotSizeDp = 11,
            dotGapDp = 9,
            primaryButtonMinHeightDp = 58,
            primaryButtonMaxWidthDp = null,
        )

        FlameFormFactor.COMPACT_HEIGHT_LANDSCAPE -> SimpleLayoutMetrics(
            isTwoColumn = true,
            containerMaxWidthDp = 780,
            heroNumberSp = if (largeFont) 46 else 56,
            heroDenomSp = if (largeFont) 20 else 24,
            singleRowDotSizeDp = 8,
            multiRowDotSizeDp = 8,
            dotGapDp = 6,
            primaryButtonMinHeightDp = 50,
            primaryButtonMaxWidthDp = null,
        )
    }
}

@Composable
fun SimpleTodayScreen(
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
    onOpenTab: (MainTab) -> Unit,
    onOpenSettings: (SettingsSection?) -> Unit = {},
    onOpenFeedback: () -> Unit = { onOpenSettings(SettingsSection.ABOUT) },
    unreadFeedbackCount: Int = 0,
    onBindDefaultTemplateToUnbound: () -> Unit = {},
    onCopyDiagnosticsLog: (() -> Unit)? = null,
    onFeedbackIssue: ((title: String, content: String) -> Unit)? = null,
    onOpenAccountSwitcher: () -> Unit = {},
    onSwitchToStandardMode: () -> Unit = { onOpenSettings(SettingsSection.APPEARANCE) },
    otherAccountAlertBadge: Boolean = false,
    setupReadiness: SetupReadinessSnapshot? = null,
    resolveJobScreenshotFile: (String) -> File? = { null },
    showTopBar: Boolean = true,
    showSnackbarHost: Boolean = true,
    homeHeatmapStyle: HomeHeatmapStyle = HomeHeatmapStyle.CURRENT_ACCOUNT_GRID,
    heatmapSnapshots: List<AccountHeatmapSnapshot> = emptyList(),
    executionSnapshot: ExecutionSnapshot = ExecutionSnapshot(),
    onSelectAccount: (String) -> Unit = {},
    onOpenHistoryForDate: (LocalDate) -> Unit = { onOpenTab(MainTab.HISTORY) },
    modifier: Modifier = Modifier,
) {
    val palette = FlameThemeTokens.palette
    val windowLayout = LocalFlameWindowLayout.current
    val formFactor = windowLayout.formFactor
    val fontScale = LocalDensity.current.fontScale
    val metrics = remember(formFactor, fontScale) {
        resolveSimpleLayoutMetrics(formFactor = formFactor, fontScale = fontScale)
    }
    val actionState = remember(state) { resolveSimpleActionState(state) }
    val activeAccountId = state.account?.id
        ?: heatmapSnapshots.firstOrNull()?.accountId
        ?: ""
    val activeHeatmapSnapshot = remember(heatmapSnapshots, activeAccountId) {
        heatmapSnapshots.firstOrNull { it.accountId == activeAccountId }
            ?: heatmapSnapshots.firstOrNull()
    }
    var selectedCellPair by remember(activeAccountId, homeHeatmapStyle) {
        mutableStateOf<Pair<String, LocalDate>?>(null)
    }
    val hasTopOrRightHeatmapBand = !isInitialLoading(state) &&
        homeHeatmapStyle != HomeHeatmapStyle.MINIMAL_TOP_ONLY &&
        heatmapSnapshots.isNotEmpty()
    val inlineSingleRibbonSnapshot = if (
        !isInitialLoading(state) && homeHeatmapStyle == HomeHeatmapStyle.MINIMAL_TOP_ONLY
    ) {
        activeHeatmapSnapshot
    } else {
        null
    }
    val showForceResendLink = actionState is SimpleActionState.ReadyToSend &&
        state.succeededTodayCount > 0 &&
        state.boundEnabledTargetCount > 0
    val compactNextWake = remember(
        state.account,
        state.nextAutoTriggerAtEpochMs,
        state.authRecheckAtEpochMs,
        state.businessDate,
    ) {
        formatSimpleCompactNextLabel(state)
    }
    val isInitialLoading = state.isLoading && state.account == null
    val showReloginHint = state.account?.status in setOf(
        AccountStatus.AUTH_EXPIRED,
        AccountStatus.VERIFICATION_REQUIRED,
    )
    val onToggleCell: (String, io.github.oinzc.flamecontractor.domain.HeatmapDayCell) -> Unit = { acctId, cell ->
        val nextPair = acctId to cell.date
        selectedCellPair = if (selectedCellPair == nextPair) null else nextPair
    }

    val handlePrimaryClick: () -> Unit = {
        when (actionState) {
            is SimpleActionState.Submitting -> Unit
            is SimpleActionState.Queued -> onCancelQueuedRequest(actionState.requestId)
            is SimpleActionState.Executing -> Unit
            is SimpleActionState.NeedsUnknownReview -> onOpenUnknownReview(actionState.firstJobId)
            is SimpleActionState.Guided -> when (actionState.action) {
                SimpleGuidedAction.LOGIN -> onReloginClick()
                SimpleGuidedAction.SELECT_TARGETS -> onOpenTab(MainTab.TARGETS)
                SimpleGuidedAction.RECOVER_COOLDOWN -> onOpenCooldownDetail()
                SimpleGuidedAction.OPEN_DIAGNOSTICS -> onOpenSettings(SettingsSection.DIAGNOSTICS)
                SimpleGuidedAction.OPEN_SCHEDULE -> onOpenSettings(SettingsSection.SCHEDULE)
            }

            is SimpleActionState.ReadyToSend -> onTriggerManualBatch()
            is SimpleActionState.AllCompletedToday -> onTriggerForceAllBatch()
        }
    }

    val homeBackdrop = rememberLayerLiquidBackdrop()

    Box(modifier = modifier.fillMaxSize()) {
        // 保持纯净中性画布（与顶栏零断层，且确保深色模式 12 列空灰热力格均匀高对比）
        Box(
            modifier = Modifier
                .fillMaxSize()
                .liquidBackdropSource(homeBackdrop)
                .background(palette.canvas),
        )

        CompositionLocalProvider(LocalLiquidGlassBackdrop provides homeBackdrop) {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                containerColor = Color.Transparent,
                contentColor = palette.ink,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            if (showTopBar) {
                SimpleTodayTopBar(
                    account = state.account,
                    formFactor = formFactor,
                    otherAccountAlertBadge = otherAccountAlertBadge,
                    summaryPillText = state.multiAccountSummaryPillText,
                    hasRunningSummary = state.executionSummary.runningAccountCount > 0,
                    onOpenAccountSwitcher = onOpenAccountSwitcher,
                    onSwitchToStandardMode = onSwitchToStandardMode,
                    onOpenFeedback = onOpenFeedback,
                    unreadFeedbackCount = unreadFeedbackCount,
                    onOpenSettings = { onOpenSettings(null) },
                )
            }
        },
        snackbarHost = {
            if (showSnackbarHost) {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .navigationBarsPadding()
                        .padding(bottom = 12.dp),
                )
            }
        },
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            contentAlignment = Alignment.TopCenter,
        ) {
            val availableHeight = maxHeight
            val isShortLandscape = formFactor == FlameFormFactor.COMPACT_HEIGHT_LANDSCAPE
            val isTabletPortrait = formFactor == FlameFormFactor.TABLET_PORTRAIT

            if (metrics.isTwoColumn && !isInitialLoading) {
                val horizontalPadding = when {
                    hasTopOrRightHeatmapBand && isShortLandscape -> 28.dp
                    hasTopOrRightHeatmapBand -> 48.dp
                    isShortLandscape -> 40.dp
                    else -> 64.dp
                }
                val verticalPadding = if (isShortLandscape) 8.dp else 20.dp
                val paneSpacing = if (isShortLandscape) 24.dp else 40.dp
                val containerMaxWidth = when {
                    hasTopOrRightHeatmapBand && isShortLandscape -> 820.dp
                    hasTopOrRightHeatmapBand -> 980.dp
                    isShortLandscape -> 760.dp
                    else -> 900.dp
                }
                val ctaMinWidth = if (isShortLandscape) 196.dp else 220.dp
                val ctaMaxWidth = if (isShortLandscape) 256.dp else 284.dp
                val ctaHeightDp = if (isShortLandscape) 44 else 48

                // 横屏（手机 914×411dp & 平板）：Apple StandBy 无框居中单轴双栏（与竖屏视觉同源）
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .navigationBarsPadding(),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = availableHeight)
                            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (hasTopOrRightHeatmapBand) {
                            val isMultiRow = homeHeatmapStyle == HomeHeatmapStyle.MULTI_ACCOUNT_ROWS &&
                                heatmapSnapshots.size >= 2
                            Row(
                                modifier = Modifier
                                    .widthIn(max = containerMaxWidth)
                                    .fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(paneSpacing),
                            ) {
                                // 左栏：整栏统一居中单轴 + 明确两组疏密（数字/状态 vs 胶囊/底链）
                                Column(
                                    modifier = Modifier.weight(if (isShortLandscape) 0.94f else 0.92f),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(if (isShortLandscape) 26.dp else 34.dp),
                                ) {
                                    SimpleHeroEditorialSection(
                                        state = state,
                                        actionState = actionState,
                                        compactNextWake = compactNextWake,
                                        isInitialLoading = false,
                                        formFactor = formFactor,
                                        metrics = metrics,
                                        leftAligned = false,
                                        homeHeatmapStyle = homeHeatmapStyle,
                                        inlineRibbonSnapshot = null,
                                        executionSnapshot = executionSnapshot,
                                        selectedCellPair = selectedCellPair,
                                        onToggleCell = onToggleCell,
                                        onOpenHistoryForDate = onOpenHistoryForDate,
                                        onOpenTargets = { onOpenTab(MainTab.TARGETS) },
                                        onOpenUnknownReview = onOpenUnknownReview,
                                        onOpenCooldownDetail = onOpenCooldownDetail,
                                        onOpenDiagnostics = { onOpenSettings(SettingsSection.DIAGNOSTICS) },
                                        onOpenSchedule = { onOpenSettings(SettingsSection.SCHEDULE) },
                                    )

                                    SimpleSafetyCalloutsBlock(
                                        state = state,
                                        actionState = actionState,
                                        leftAligned = false,
                                        compact = isShortLandscape,
                                        unreadFeedbackCount = unreadFeedbackCount,
                                        onOpenHistory = { onOpenTab(MainTab.HISTORY) },
                                        onOpenUnknownReview = onOpenUnknownReview,
                                        onBindDefaultTemplateToUnbound = onBindDefaultTemplateToUnbound,
                                        onOpenFeedback = onOpenFeedback,
                                        modifier = Modifier.widthIn(max = 280.dp),
                                    )

                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        SimpleBottomPrimaryButton(
                                            actionState = actionState,
                                            state = state,
                                            minHeightDp = ctaHeightDp,
                                            fillWidth = false,
                                            onClick = handlePrimaryClick,
                                            modifier = Modifier.widthIn(min = ctaMinWidth, max = ctaMaxWidth),
                                        )
                                        if (showForceResendLink) {
                                            SimpleForceResendGlassPill(
                                                onClick = onTriggerForceAllBatch,
                                            )
                                        }
                                        SimpleQuietFooterLinks(
                                            enabledTargetCount = state.enabledTargetCount,
                                            showReloginHint = showReloginHint,
                                            leftAligned = false,
                                            largerTouchTargets = !isShortLandscape,
                                            onOpenTargets = { onOpenTab(MainTab.TARGETS) },
                                            onOpenTemplates = { onOpenTab(MainTab.TEMPLATES) },
                                            onOpenHistory = { onOpenTab(MainTab.HISTORY) },
                                            onReloginClick = onReloginClick,
                                        )
                                    }
                                }

                                // 右栏：纯净浮空 7×12 无框草坪 或 多号 14 天丝带
                                Box(
                                    modifier = Modifier.weight(if (isShortLandscape) 1.06f else 1.08f),
                                    contentAlignment = if (isMultiRow) Alignment.CenterEnd else Alignment.Center,
                                ) {
                                    SimpleHomeHeatmapBand(
                                        style = homeHeatmapStyle,
                                        snapshots = heatmapSnapshots,
                                        activeSnapshot = activeHeatmapSnapshot,
                                        activeAccountId = activeAccountId,
                                        executionSnapshot = executionSnapshot,
                                        selectedCellPair = selectedCellPair,
                                        onSwitchAccount = { nextId ->
                                            selectedCellPair = null
                                            onSelectAccount(nextId)
                                        },
                                        onToggleCell = onToggleCell,
                                        onOpenAccountManager = onOpenAccountSwitcher,
                                        onOpenHistory = onOpenHistoryForDate,
                                        compact = isShortLandscape,
                                        captionAbove = true,
                                        isTablet = !isShortLandscape,
                                    )
                                }
                            }
                        } else {
                            // 方案 C（单行焰迹）或暂无热力快照：左右双居中对称双联构图
                            Row(
                                modifier = Modifier
                                    .widthIn(max = containerMaxWidth)
                                    .fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(paneSpacing),
                            ) {
                                Column(
                                    modifier = Modifier.weight(1.1f),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    SimpleHeroEditorialSection(
                                        state = state,
                                        actionState = actionState,
                                        compactNextWake = compactNextWake,
                                        isInitialLoading = false,
                                        formFactor = formFactor,
                                        metrics = metrics,
                                        leftAligned = false,
                                        homeHeatmapStyle = homeHeatmapStyle,
                                        inlineRibbonSnapshot = inlineSingleRibbonSnapshot,
                                        executionSnapshot = executionSnapshot,
                                        selectedCellPair = selectedCellPair,
                                        onToggleCell = onToggleCell,
                                        onOpenHistoryForDate = onOpenHistoryForDate,
                                        onOpenTargets = { onOpenTab(MainTab.TARGETS) },
                                        onOpenUnknownReview = onOpenUnknownReview,
                                        onOpenCooldownDetail = onOpenCooldownDetail,
                                        onOpenDiagnostics = { onOpenSettings(SettingsSection.DIAGNOSTICS) },
                                        onOpenSchedule = { onOpenSettings(SettingsSection.SCHEDULE) },
                                    )
                                    SimpleSafetyCalloutsBlock(
                                        state = state,
                                        actionState = actionState,
                                        leftAligned = false,
                                        compact = isShortLandscape,
                                        unreadFeedbackCount = unreadFeedbackCount,
                                        onOpenHistory = { onOpenTab(MainTab.HISTORY) },
                                        onOpenUnknownReview = onOpenUnknownReview,
                                        onBindDefaultTemplateToUnbound = onBindDefaultTemplateToUnbound,
                                        onOpenFeedback = onOpenFeedback,
                                        modifier = Modifier.widthIn(max = 320.dp),
                                    )
                                }

                                Column(
                                    modifier = Modifier.weight(0.9f),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    SimpleBottomPrimaryButton(
                                        actionState = actionState,
                                        state = state,
                                        minHeightDp = ctaHeightDp,
                                        fillWidth = false,
                                        onClick = handlePrimaryClick,
                                        modifier = Modifier.widthIn(min = ctaMinWidth, max = ctaMaxWidth),
                                    )
                                    if (showForceResendLink) {
                                        SimpleForceResendGlassPill(
                                            onClick = onTriggerForceAllBatch,
                                        )
                                    }
                                    SimpleQuietFooterLinks(
                                        enabledTargetCount = state.enabledTargetCount,
                                        showReloginHint = showReloginHint,
                                        leftAligned = false,
                                        largerTouchTargets = !isShortLandscape,
                                        onOpenTargets = { onOpenTab(MainTab.TARGETS) },
                                        onOpenTemplates = { onOpenTab(MainTab.TEMPLATES) },
                                        onOpenHistory = { onOpenTab(MainTab.HISTORY) },
                                        onReloginClick = onReloginClick,
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                val isMultiRowPortrait = homeHeatmapStyle == HomeHeatmapStyle.MULTI_ACCOUNT_ROWS &&
                    heatmapSnapshots.size >= 2
                Column(
                    modifier = Modifier
                        .widthIn(max = metrics.containerMaxWidthDp.dp)
                        .fillMaxWidth()
                        .heightIn(min = availableHeight)
                        .verticalScroll(rememberScrollState())
                        .navigationBarsPadding()
                        .padding(
                            horizontal = when {
                                isTabletPortrait -> 32.dp
                                isMultiRowPortrait -> 18.dp
                                else -> 26.dp
                            },
                            vertical = if (isTabletPortrait) 22.dp else 16.dp,
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    // 顶部无框热力图带（方案 A 浮空 7×12 / 方案 B 多号 14 天丝带 / 方案 C 顶部留白）
                    if (hasTopOrRightHeatmapBand) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    top = if (isTabletPortrait) 10.dp else 8.dp,
                                    bottom = if (isTabletPortrait) 20.dp else 16.dp,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            SimpleHomeHeatmapBand(
                                style = homeHeatmapStyle,
                                snapshots = heatmapSnapshots,
                                activeSnapshot = activeHeatmapSnapshot,
                                activeAccountId = activeAccountId,
                                executionSnapshot = executionSnapshot,
                                selectedCellPair = selectedCellPair,
                                onSwitchAccount = { nextId ->
                                    selectedCellPair = null
                                    onSelectAccount(nextId)
                                },
                                onToggleCell = onToggleCell,
                                onOpenAccountManager = onOpenAccountSwitcher,
                                onOpenHistory = onOpenHistoryForDate,
                                compact = false,
                                captionAbove = false,
                                isTablet = isTabletPortrait,
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.height(if (isTabletPortrait) 24.dp else 16.dp))
                    }

                    // 视觉主角区：大字重等宽数字 + 单行状态排班 +（多好友时微格 / 方案 C 时 1×14 丝带）+ 必要安全提示
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        SimpleHeroEditorialSection(
                            state = state,
                            actionState = actionState,
                            compactNextWake = compactNextWake,
                            isInitialLoading = isInitialLoading,
                            formFactor = formFactor,
                            metrics = metrics,
                            leftAligned = false,
                            homeHeatmapStyle = homeHeatmapStyle,
                            inlineRibbonSnapshot = inlineSingleRibbonSnapshot,
                            executionSnapshot = executionSnapshot,
                            selectedCellPair = selectedCellPair,
                            onToggleCell = onToggleCell,
                            onOpenHistoryForDate = onOpenHistoryForDate,
                            onOpenTargets = { onOpenTab(MainTab.TARGETS) },
                            onOpenUnknownReview = onOpenUnknownReview,
                            onOpenCooldownDetail = onOpenCooldownDetail,
                            onOpenDiagnostics = { onOpenSettings(SettingsSection.DIAGNOSTICS) },
                            onOpenSchedule = { onOpenSettings(SettingsSection.SCHEDULE) },
                        )
                        if (!isInitialLoading) {
                            SimpleSafetyCalloutsBlock(
                                state = state,
                                actionState = actionState,
                                leftAligned = false,
                                compact = false,
                                unreadFeedbackCount = unreadFeedbackCount,
                                onOpenHistory = { onOpenTab(MainTab.HISTORY) },
                                onOpenUnknownReview = onOpenUnknownReview,
                                onBindDefaultTemplateToUnbound = onBindDefaultTemplateToUnbound,
                                onOpenFeedback = onOpenFeedback,
                                modifier = Modifier.padding(horizontal = if (isMultiRowPortrait) 8.dp else 0.dp),
                            )
                        }
                    }

                    // 底部拇指操作区：无框浮空主按钮 + 极轻纯文字底链
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = if (isMultiRowPortrait) 8.dp else 0.dp,
                                end = if (isMultiRowPortrait) 8.dp else 0.dp,
                                top = if (hasTopOrRightHeatmapBand) 20.dp else if (isTabletPortrait) 32.dp else 28.dp,
                                bottom = 4.dp,
                            ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(if (isTabletPortrait) 14.dp else 11.dp),
                    ) {
                        if (!isInitialLoading) {
                            val buttonModifier = if (metrics.primaryButtonMaxWidthDp != null) {
                                Modifier
                                    .widthIn(max = metrics.primaryButtonMaxWidthDp.dp)
                                    .fillMaxWidth()
                            } else {
                                Modifier.fillMaxWidth()
                            }
                            SimpleBottomPrimaryButton(
                                actionState = actionState,
                                state = state,
                                minHeightDp = if (isTabletPortrait) 54 else 50,
                                onClick = handlePrimaryClick,
                                modifier = buttonModifier,
                            )
                            if (showForceResendLink) {
                                SimpleForceResendGlassPill(
                                    onClick = onTriggerForceAllBatch,
                                )
                            }
                        }

                        SimpleQuietFooterLinks(
                            enabledTargetCount = state.enabledTargetCount,
                            showReloginHint = showReloginHint,
                            leftAligned = false,
                            largerTouchTargets = isTabletPortrait,
                            onOpenTargets = { onOpenTab(MainTab.TARGETS) },
                            onOpenTemplates = { onOpenTab(MainTab.TEMPLATES) },
                            onOpenHistory = { onOpenTab(MainTab.HISTORY) },
                            onReloginClick = onReloginClick,
                        )
                    }
                }
            }
        }
        }
        }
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
private fun SimpleTodayTopBar(
    account: AccountEntity?,
    formFactor: FlameFormFactor,
    otherAccountAlertBadge: Boolean,
    summaryPillText: String? = null,
    hasRunningSummary: Boolean = false,
    onOpenAccountSwitcher: () -> Unit,
    onSwitchToStandardMode: () -> Unit,
    onOpenFeedback: () -> Unit,
    onOpenSettings: () -> Unit,
    unreadFeedbackCount: Int = 0,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val isDark = FlameThemeTokens.isDark
    val reducedMotion = rememberReducedMotion()
    val haptics = LocalHapticFeedback.current
    val backdrop = LocalLiquidGlassBackdrop.current ?: rememberAmbientFlameBackdrop(
        isDark = isDark,
        baseColor = palette.canvas,
        accentColor = FlameThemeTokens.heatmapColors.accent,
    )
    val accountInteraction = remember { MutableInteractionSource() }
    val accountHighlight = rememberLiquidInteractiveHighlight(reducedMotion = reducedMotion)
    val settingsInteraction = remember { MutableInteractionSource() }
    val settingsHighlight = rememberLiquidInteractiveHighlight(reducedMotion = reducedMotion)
    val pillShape = RoundedCornerShape(999.dp)
    val status = account?.status ?: AccountStatus.PENDING_LOGIN
    val statusStyle = accountStatusStyle(status)
    val displayName = account?.displayName?.takeIf { it.isNotBlank() } ?: "默认抖音号"
    val isCompactPortrait = formFactor == FlameFormFactor.COMPACT_PORTRAIT
    val isShortLandscape = formFactor == FlameFormFactor.COMPACT_HEIGHT_LANDSCAPE
    val horizontalPadding = when (formFactor) {
        FlameFormFactor.COMPACT_PORTRAIT -> 20.dp
        FlameFormFactor.COMPACT_HEIGHT_LANDSCAPE -> 16.dp
        FlameFormFactor.TABLET_PORTRAIT,
        FlameFormFactor.TABLET_LANDSCAPE,
        -> 28.dp
    }
    val verticalPadding = when (formFactor) {
        FlameFormFactor.COMPACT_PORTRAIT -> 12.dp
        FlameFormFactor.COMPACT_HEIGHT_LANDSCAPE -> 6.dp
        FlameFormFactor.TABLET_PORTRAIT -> 16.dp
        FlameFormFactor.TABLET_LANDSCAPE -> 14.dp
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (isShortLandscape) 8.dp else 12.dp),
    ) {
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box {
                Row(
                    modifier = Modifier
                        .drawLiquidBackdrop(
                            backdrop = backdrop,
                            shape = { pillShape },
                            effects = {
                                vibrancy()
                                blur(10.dp.toPx())
                                lens(
                                    refractionHeight = 9.dp.toPx(),
                                    refractionAmount = 14.dp.toPx(),
                                    depthEffect = false,
                                    chromaticAberration = true,
                                    chromaticStrength = 0.6f,
                                )
                            },
                            highlight = { LiquidGlassDefaults.highlight(isDark, intensity = 0.85f) },
                            shadow = { LiquidGlassDefaults.shadow(isDark, elevationDp = 8.dp) },
                            layerBlock = accountHighlight.createJellyLayerBlock(maxBoostDp = 2.4f),
                            onDrawSurface = {
                                drawRect(LiquidGlassDefaults.surfaceTint(isDark, strong = false))
                            },
                            onDrawFallbackSurface = {
                                drawRect(LiquidGlassDefaults.fallbackSurfaceTint(isDark, strong = false))
                            },
                        )
                        .liquidGlassRimOverlay(shape = pillShape, isDark = isDark)
                        .then(accountHighlight.drawModifier)
                        .then(accountHighlight.gestureModifier)
                        .clickable(
                            interactionSource = accountInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = {
                                haptics.performFlameLightTick()
                                onOpenAccountSwitcher()
                            },
                        )
                        .heightIn(min = if (isShortLandscape) 34.dp else 38.dp)
                        .padding(horizontal = 12.dp, vertical = if (isShortLandscape) 5.dp else 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(statusStyle.dotColor),
                    )
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.5.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = palette.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (!isCompactPortrait) {
                        Text(
                            text = "· ${statusStyle.label}",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.inkTertiary,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    Icon(
                        imageVector = Icons.Outlined.KeyboardArrowDown,
                        contentDescription = "切换或管理账号",
                        tint = palette.inkTertiary,
                        modifier = Modifier.size(16.dp),
                    )
                }
                if (otherAccountAlertBadge) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 2.dp, y = (-2).dp)
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(semantics.danger)
                            .border(1.5.dp, palette.canvas, CircleShape),
                    )
                }
            }
        }

        if (!summaryPillText.isNullOrBlank()) {
            val pillInteraction = remember { MutableInteractionSource() }
            val pillHighlight = rememberLiquidInteractiveHighlight(reducedMotion = reducedMotion)
            Row(
                modifier = Modifier
                    .drawLiquidBackdrop(
                        backdrop = backdrop,
                        shape = { pillShape },
                        effects = {
                            vibrancy()
                            blur(10.dp.toPx())
                            lens(
                                refractionHeight = 8.dp.toPx(),
                                refractionAmount = 12.dp.toPx(),
                                chromaticAberration = true,
                                chromaticStrength = 0.55f,
                            )
                        },
                        highlight = { LiquidGlassDefaults.highlight(isDark, intensity = 0.85f) },
                        shadow = { LiquidGlassDefaults.shadow(isDark, elevationDp = 8.dp) },
                        layerBlock = pillHighlight.createJellyLayerBlock(maxBoostDp = 2.2f),
                        onDrawSurface = {
                            drawRect(LiquidGlassDefaults.surfaceTint(isDark, strong = false))
                            if (hasRunningSummary) {
                                drawRect(palette.ember.copy(alpha = if (isDark) 0.14f else 0.08f))
                            }
                        },
                        onDrawFallbackSurface = {
                            drawRect(LiquidGlassDefaults.fallbackSurfaceTint(isDark, strong = false))
                            if (hasRunningSummary) {
                                drawRect(palette.ember.copy(alpha = if (isDark) 0.16f else 0.10f))
                            }
                        },
                    )
                    .liquidGlassRimOverlay(
                        shape = pillShape,
                        isDark = isDark,
                        accentBorder = if (hasRunningSummary) palette.ember.copy(alpha = 0.32f) else null,
                    )
                    .then(pillHighlight.drawModifier)
                    .then(pillHighlight.gestureModifier)
                    .clickable(
                        interactionSource = pillInteraction,
                        indication = null,
                        role = Role.Button,
                        onClick = {
                            haptics.performFlameLightTick()
                            onOpenAccountSwitcher()
                        },
                    )
                    .heightIn(min = if (isShortLandscape) 30.dp else 34.dp)
                    .semantics {
                        role = Role.Button
                        contentDescription = "多账号执行状态：$summaryPillText，点击查看详情"
                    }
                    .padding(horizontal = 11.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (hasRunningSummary) palette.ember else palette.inkTertiary),
                )
                Text(
                    text = summaryPillText,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = palette.inkSecondary,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }

        val unreadIndicator = remember(unreadFeedbackCount, formFactor) {
            resolveSimpleUnreadFeedbackIndicator(
                unreadFeedbackCount = unreadFeedbackCount,
                formFactor = formFactor,
            )
        }

        if (!isCompactPortrait) {
            FlameFeedbackTopButton(
                onClick = onOpenFeedback,
                compact = true,
                unreadCount = unreadFeedbackCount,
            )
        }

        Box {
            Box(
                modifier = Modifier
                    .size(if (isShortLandscape) 38.dp else 40.dp)
                    .drawLiquidBackdrop(
                        backdrop = backdrop,
                        shape = { CircleShape },
                        effects = {
                            vibrancy()
                            blur(10.dp.toPx())
                            lens(
                                refractionHeight = 9.dp.toPx(),
                                refractionAmount = 14.dp.toPx(),
                                chromaticAberration = true,
                                chromaticStrength = 0.65f,
                            )
                        },
                        highlight = { LiquidGlassDefaults.highlight(isDark, intensity = 0.88f) },
                        shadow = { LiquidGlassDefaults.shadow(isDark, elevationDp = 8.dp) },
                        layerBlock = settingsHighlight.createJellyLayerBlock(maxBoostDp = 2.6f),
                        onDrawSurface = {
                            drawRect(LiquidGlassDefaults.surfaceTint(isDark, strong = false))
                        },
                        onDrawFallbackSurface = {
                            drawRect(LiquidGlassDefaults.fallbackSurfaceTint(isDark, strong = false))
                        },
                    )
                    .liquidGlassRimOverlay(shape = CircleShape, isDark = isDark)
                    .then(settingsHighlight.drawModifier)
                    .then(settingsHighlight.gestureModifier)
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
                        contentDescription = unreadIndicator.settingsContentDescription
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = null,
                    tint = palette.inkSecondary,
                    modifier = Modifier.size(19.dp),
                )
            }
            if (unreadIndicator.showSettingsUnreadDot) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 2.dp, y = (-2).dp)
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(semantics.danger)
                        .border(1.5.dp, palette.canvas, CircleShape)
                        .testTag(SIMPLE_SETTINGS_UNREAD_DOT_TAG),
                )
            }
        }
    }
}

private fun resolveSimpleLiveNote(state: TodayUiState): Pair<String, FlameTone>? = when {
    state.executionState.running -> null
    !state.executionState.lastErrorSummary.isNullOrBlank() ->
        state.executionState.lastErrorSummary to FlameTone.DANGER

    !state.executionState.lastMessage.isNullOrBlank() -> {
        val tone = resolveHeroLiveStripTone(state.executionState, state.accountExecution)
        val displayTone = if (tone == FlameTone.HEALTHY) FlameTone.NEUTRAL else tone
        state.executionState.lastMessage to displayTone
    }

    else -> null
}

@Composable
private fun SimpleSafetyCalloutsBlock(
    state: TodayUiState,
    actionState: SimpleActionState,
    leftAligned: Boolean,
    compact: Boolean,
    unreadFeedbackCount: Int,
    onOpenHistory: () -> Unit,
    onOpenUnknownReview: (String?) -> Unit,
    onBindDefaultTemplateToUnbound: () -> Unit,
    onOpenFeedback: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val inlineAlert = resolveSimpleInlineAlert(actionState = actionState, state = state)
    val liveNote = remember(state.executionState) {
        if (inlineAlert == null) resolveSimpleLiveNote(state) else null
    }
    val showHistoricalUnknown = state.historicalUnknownReviewJobs.isNotEmpty() &&
        actionState !is SimpleActionState.NeedsUnknownReview
    val showUnbound = state.unboundEnabledTargetCount > 0 && state.boundEnabledTargetCount > 0
    val unreadIndicator = remember(unreadFeedbackCount) {
        resolveSimpleUnreadFeedbackIndicator(
            unreadFeedbackCount = unreadFeedbackCount,
            formFactor = FlameFormFactor.COMPACT_PORTRAIT,
        )
    }

    if (inlineAlert == null &&
        liveNote == null &&
        !showHistoricalUnknown &&
        !showUnbound &&
        !unreadIndicator.showInlineReminder
    ) {
        return
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = if (leftAligned) Alignment.Start else Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (inlineAlert != null) {
            SimpleInlineCallout(
                text = inlineAlert.message,
                tone = inlineAlert.tone,
                leftAligned = leftAligned,
                maxLines = if (compact) 2 else 4,
            )
        } else if (liveNote != null) {
            val isErrorNote = liveNote.second == FlameTone.DANGER
            SimpleInlineCallout(
                text = if (isErrorNote) "${liveNote.first} · 查看记录 ›" else liveNote.first,
                tone = liveNote.second,
                leftAligned = leftAligned,
                maxLines = if (compact) 2 else 3,
                onClick = if (isErrorNote) onOpenHistory else null,
            )
        }

        // 历史未明待核对始终独立外显（即使处于 COOLDOWN / DOM_BROKEN），不阻塞今日续火
        if (showHistoricalUnknown) {
            val hist = state.historicalUnknownReviewJobs
            SimpleInlineCallout(
                text = "历史有 ${hist.size} 条发送结果未明待核对（不阻塞今日续火）· 点此核对",
                tone = FlameTone.DANGER,
                leftAligned = leftAligned,
                maxLines = 2,
                onClick = { onOpenUnknownReview(hist.first().job.id) },
            )
        }

        if (showUnbound) {
            SimpleInlineCallout(
                text = "${state.unboundEnabledTargetCount} 位启用好友未绑模板，续火将跳过 · 点此一键绑定",
                tone = FlameTone.WARNING,
                leftAligned = leftAligned,
                maxLines = 2,
                onClick = onBindDefaultTemplateToUnbound,
            )
        }

        unreadIndicator.reminderLabel?.let { label ->
            SimpleUnreadFeedbackPill(
                label = label,
                unreadCount = unreadIndicator.unreadCount,
                onClick = onOpenFeedback,
            )
        }
    }
}

@Composable
private fun SimpleUnreadFeedbackPill(
    label: String,
    unreadCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pillShape = RoundedCornerShape(999.dp)

    Row(
        modifier = modifier
            .flamePressScale(interactionSource = interaction)
            .clip(pillShape)
            .background(palette.emberContainer)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = {
                    haptics.performFlameLightTick()
                    onClick()
                },
            )
            .semantics {
                role = Role.Button
                contentDescription = "收到 $unreadCount 条反馈新回复，点击查看"
            }
            .testTag(SIMPLE_UNREAD_FEEDBACK_REMINDER_TAG)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.5.dp)
                .clip(CircleShape)
                .background(semantics.danger),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = "tnum",
            ),
            color = palette.ember,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = palette.ember.copy(alpha = 0.85f),
            modifier = Modifier.size(14.dp),
        )
    }
}

@Composable
private fun SimpleHeroEditorialSection(
    state: TodayUiState,
    actionState: SimpleActionState,
    compactNextWake: String?,
    isInitialLoading: Boolean,
    formFactor: FlameFormFactor,
    metrics: SimpleLayoutMetrics,
    leftAligned: Boolean,
    homeHeatmapStyle: HomeHeatmapStyle,
    inlineRibbonSnapshot: AccountHeatmapSnapshot?,
    executionSnapshot: ExecutionSnapshot,
    selectedCellPair: Pair<String, LocalDate>?,
    onToggleCell: (String, io.github.oinzc.flamecontractor.domain.HeatmapDayCell) -> Unit,
    onOpenHistoryForDate: (LocalDate) -> Unit,
    onOpenTargets: () -> Unit,
    onOpenUnknownReview: (String?) -> Unit,
    onOpenCooldownDetail: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenSchedule: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val reducedMotion = rememberReducedMotion()
    val fontScale = LocalDensity.current.fontScale
    val largeFont = fontScale > 1.25f
    val isShortLandscape = formFactor == FlameFormFactor.COMPACT_HEIGHT_LANDSCAPE
    val isTablet = formFactor == FlameFormFactor.TABLET_LANDSCAPE ||
        formFactor == FlameFormFactor.TABLET_PORTRAIT
    val horizontalAlign = if (leftAligned) Alignment.Start else Alignment.CenterHorizontally
    val textAlign = if (leftAligned) TextAlign.Start else TextAlign.Center

    if (isInitialLoading) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 48.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.2.dp,
                color = palette.inkSecondary,
                trackColor = palette.hairline,
            )
            Text(
                text = "正在读取今日续火状态…",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.inkTertiary,
            )
        }
        return
    }

    val heroNumberSize = if (largeFont) {
        metrics.heroNumberSp.sp
    } else {
        when (formFactor) {
            FlameFormFactor.COMPACT_PORTRAIT -> 76.sp
            FlameFormFactor.TABLET_PORTRAIT -> 84.sp
            FlameFormFactor.TABLET_LANDSCAPE -> 88.sp
            FlameFormFactor.COMPACT_HEIGHT_LANDSCAPE -> 72.sp
        }
    }
    val heroDenomSize = if (largeFont) {
        metrics.heroDenomSp.sp
    } else {
        when (formFactor) {
            FlameFormFactor.COMPACT_PORTRAIT -> 28.sp
            FlameFormFactor.TABLET_PORTRAIT -> 34.sp
            FlameFormFactor.TABLET_LANDSCAPE -> 34.sp
            FlameFormFactor.COMPACT_HEIGHT_LANDSCAPE -> 26.sp
        }
    }
    val denomColor = if (isDark) Color(0xFF5E6778) else Color(0xFF9AA3B3)

    val showNumericHero = state.enabledTargetCount > 0 && when (actionState) {
        is SimpleActionState.Submitting,
        is SimpleActionState.Queued,
        is SimpleActionState.ReadyToSend,
        is SimpleActionState.AllCompletedToday,
        is SimpleActionState.Executing,
        is SimpleActionState.NeedsUnknownReview,
        -> true

        is SimpleActionState.Guided -> actionState.action !in setOf(
            SimpleGuidedAction.LOGIN,
            SimpleGuidedAction.SELECT_TARGETS,
        )
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = horizontalAlign,
    ) {
        AnimatedContent(
            targetState = showNumericHero,
            transitionSpec = {
                if (reducedMotion) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    fadeIn(tween(FlameMotionSpec.TAB_ENTER_MS, easing = FlameMotionSpec.easeOut)) togetherWith
                        fadeOut(tween(FlameMotionSpec.TAB_EXIT_MS, easing = FlameMotionSpec.easeOut))
                }
            },
            label = "simple_hero_editorial",
        ) { numeric ->
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = horizontalAlign,
            ) {
                if (numeric) {
                    // 首页大数字固定反映今日已完成 / 已启用好友数，与进度微格口径严格一致
                    val numerator = state.succeededTodayCount
                    val denominator = state.enabledTargetCount

                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = if (leftAligned) Arrangement.Start else Arrangement.Center,
                    ) {
                        io.github.oinzc.flamecontractor.ui.theme.liquidglass.LiquidGlassRollingCounter(
                            text = numerator.toString(),
                            style = MaterialTheme.typography.displaySmall.copy(
                                fontSize = heroNumberSize,
                                lineHeight = heroNumberSize * 0.94f,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-2.8).sp,
                                fontFeatureSettings = "tnum",
                            ),
                            color = palette.ink,
                            modifier = Modifier.alignByBaseline(),
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = "/ $denominator",
                            style = MaterialTheme.typography.headlineMedium.copy(
                                fontSize = heroDenomSize,
                                lineHeight = heroDenomSize * 1.02f,
                                fontWeight = FontWeight.Normal,
                                letterSpacing = (-0.8).sp,
                                fontFeatureSettings = "tnum",
                            ),
                            color = denomColor,
                            modifier = Modifier.alignByBaseline(),
                        )
                    }

                    Spacer(modifier = Modifier.height(if (isShortLandscape) 4.dp else 7.dp))

                    // 合并后的唯一一行状态 + 排班（彻底消除眉标 + 副标题 + 排班三处重复）
                    SimpleMergedStatusLine(
                        state = state,
                        actionState = actionState,
                        compactNextWake = compactNextWake,
                        leftAligned = leftAligned,
                        onClick = {
                            when (actionState) {
                                is SimpleActionState.NeedsUnknownReview ->
                                    onOpenUnknownReview(actionState.firstJobId)

                                is SimpleActionState.Guided -> when (actionState.action) {
                                    SimpleGuidedAction.RECOVER_COOLDOWN -> onOpenCooldownDetail()
                                    SimpleGuidedAction.OPEN_DIAGNOSTICS -> onOpenDiagnostics()
                                    else -> onOpenSchedule()
                                }

                                else -> onOpenSchedule()
                            }
                        },
                    )
                } else {
                    val (headline, description) = resolveGuidedHeroCopy(actionState = actionState, state = state)
                    val guidedTitleSp = when {
                        isShortLandscape -> if (largeFont) 24.sp else 28.sp
                        leftAligned -> if (largeFont) 32.sp else 36.sp
                        else -> if (largeFont) 28.sp else 31.sp
                    }
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.displaySmall.copy(
                            fontSize = guidedTitleSp,
                            lineHeight = guidedTitleSp * 1.18f,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.6).sp,
                        ),
                        color = palette.ink,
                        textAlign = textAlign,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.inkTertiary,
                        textAlign = textAlign,
                        modifier = Modifier.widthIn(max = if (leftAligned) 320.dp else 300.dp),
                    )
                }
            }
        }

        // 仅在启用好友 >= 2 时显示圆角进度微格（单好友 1/1 不再出现孤立单点；方案 C 仅在有待核对告警时保留）
        val showMicroSquares = showNumericHero &&
            state.enabledTargetCount >= 2 &&
            (homeHeatmapStyle != HomeHeatmapStyle.MINIMAL_TOP_ONLY || state.progressUnknownTodayCount > 0)
        if (showMicroSquares) {
            val dotModel = remember(
                state.enabledTargetCount,
                state.progressLocalSucceededTodayCount,
                state.progressOfficialLitOnlyTodayCount,
                state.progressUnknownTodayCount,
                actionState,
            ) {
                buildSimpleProgressDots(
                    totalCount = state.enabledTargetCount,
                    succeededCount = state.progressLocalSucceededTodayCount + state.progressOfficialLitOnlyTodayCount,
                    unknownCount = state.progressUnknownTodayCount,
                    allCompleted = actionState is SimpleActionState.AllCompletedToday,
                    officialLitOnlyCount = state.progressOfficialLitOnlyTodayCount,
                )
            }
            Spacer(modifier = Modifier.height(if (isShortLandscape) 6.dp else 10.dp))
            SimpleProgressDotStrip(
                model = dotModel,
                isTablet = isTablet,
                leftAligned = leftAligned,
                onClick = onOpenTargets,
            )
        }

        // 方案 C · 单行焰迹：大数字下方紧跟一条无框 1×14 丝带
        if (inlineRibbonSnapshot != null && showNumericHero) {
            Spacer(modifier = Modifier.height(if (isShortLandscape) 18.dp else 22.dp))
            SingleAccount14DayRibbon(
                snapshot = inlineRibbonSnapshot,
                execution = executionSnapshot.account(inlineRibbonSnapshot.accountId),
                selectedDate = selectedCellPair?.takeIf { it.first == inlineRibbonSnapshot.accountId }?.second,
                onSelectCell = { cell -> onToggleCell(inlineRibbonSnapshot.accountId, cell) },
                onOpenHistory = onOpenHistoryForDate,
                centered = !leftAligned,
                compact = isShortLandscape,
                maxCellSize = when (formFactor) {
                    FlameFormFactor.TABLET_LANDSCAPE, FlameFormFactor.TABLET_PORTRAIT -> 17.dp
                    FlameFormFactor.COMPACT_HEIGHT_LANDSCAPE -> 15.dp
                    FlameFormFactor.COMPACT_PORTRAIT -> 14.dp
                },
                tileGap = if (isTablet) 5.dp else 4.dp,
            )
        }
    }
}

@Composable
private fun SimpleMergedStatusLine(
    state: TodayUiState,
    actionState: SimpleActionState,
    compactNextWake: String?,
    leftAligned: Boolean,
    onClick: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val heatmap = FlameThemeTokens.heatmapColors
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }

    val authRecheckAt = state.authRecheckAtEpochMs
    val isSpinner = actionState is SimpleActionState.Executing || actionState is SimpleActionState.Submitting
    val isHollow = actionState is SimpleActionState.Queued
    val interactive = !isSpinner

    val dotColor = when {
        actionState is SimpleActionState.NeedsUnknownReview -> semantics.danger
        actionState is SimpleActionState.Executing -> heatmap.accent
        actionState is SimpleActionState.Queued -> if (actionState.isDuplicateUidWarning) semantics.warning else heatmap.accent
        actionState is SimpleActionState.Submitting -> palette.inkSecondary
        authRecheckAt != null -> semantics.warning
        actionState is SimpleActionState.Guided -> when (actionState.action) {
            SimpleGuidedAction.RECOVER_COOLDOWN -> semantics.warning
            SimpleGuidedAction.OPEN_DIAGNOSTICS -> semantics.danger
            else -> palette.inkTertiary
        }

        actionState is SimpleActionState.ReadyToSend -> heatmap.accent
        else -> semantics.healthy
    }

    val lineText = when {
        actionState is SimpleActionState.Submitting ->
            "正在提交 · ${actionState.label}"

        actionState is SimpleActionState.Queued -> buildString {
            append("排队中 · ")
            append(actionState.reasonText)
            if (actionState.aheadCount > 0) append(" · 前方 ${actionState.aheadCount} 项")
        }

        actionState is SimpleActionState.Executing -> buildString {
            val base = state.executionState.currentTask?.takeIf { it.isNotBlank() }
                ?: actionState.stageLabel
                ?: "正在逐位确认送达…"
            append(base)
            if (actionState.progressTotal > 0 && !base.contains("/")) {
                append(" · ${actionState.progressCurrent}/${actionState.progressTotal}")
            }
        }

        actionState is SimpleActionState.NeedsUnknownReview ->
            "${actionState.unknownCount} 位结果待核对"

        authRecheckAt != null && state.account != null -> {
            val recheck = formatSimpleWakeTime(authRecheckAt, state.account.timezone, Instant.now()).trim()
            if (state.account.pageRecheckAt != null) "聊天页还没加载好 · $recheck 再查" else "登录态待复检 · 预计 $recheck"
        }

        actionState is SimpleActionState.AllCompletedToday -> buildString {
            append(actionState.statusLabel(state.officialLitOnlyTodayCount))
            if (!compactNextWake.isNullOrBlank()) append(" · $compactNextWake")
        }

        actionState is SimpleActionState.ReadyToSend -> buildString {
            append("待续 ${actionState.pendingCount} 位")
            if (!compactNextWake.isNullOrBlank()) append(" · $compactNextWake")
        }

        actionState is SimpleActionState.Guided -> when (actionState.action) {
            SimpleGuidedAction.RECOVER_COOLDOWN -> "连续失败已暂停"
            SimpleGuidedAction.OPEN_DIAGNOSTICS -> "页面结构异常"
            SimpleGuidedAction.OPEN_SCHEDULE -> "自动续火已暂停"
            else -> actionState.subtitle
        }

        else -> compactNextWake.orEmpty()
    }

    Row(
        modifier = Modifier
            .flamePressScale(interactionSource = interaction, enabled = interactive)
            .clip(RoundedCornerShape(999.dp))
            .then(
                if (interactive) {
                    Modifier.clickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onClick = {
                            haptics.performFlameLightTick()
                            onClick()
                        },
                    )
                } else {
                    Modifier
                },
            )
            .heightIn(min = 28.dp)
            .padding(
                start = if (leftAligned) 0.dp else 8.dp,
                end = 6.dp,
                top = 2.dp,
                bottom = 2.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        when {
            isSpinner -> CircularProgressIndicator(
                modifier = Modifier.size(11.dp),
                strokeWidth = 1.7.dp,
                color = dotColor,
                trackColor = dotColor.copy(alpha = 0.22f),
            )

            isHollow -> Box(
                modifier = Modifier
                    .size(6.dp)
                    .border(1.4.dp, dotColor, CircleShape),
            )

            else -> Box(
                modifier = Modifier
                    .size(5.5.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
        }
        Text(
            text = lineText,
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.Normal,
                fontFeatureSettings = "tnum",
            ),
            color = palette.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (interactive) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = "调整定时或查看详情",
                tint = palette.inkTertiary,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

private fun resolveGuidedHeroCopy(
    actionState: SimpleActionState,
    state: TodayUiState,
): Pair<String, String> = when (actionState) {
    is SimpleActionState.Guided -> when (actionState.action) {
        SimpleGuidedAction.LOGIN -> when (state.account?.status) {
            AccountStatus.AUTH_EXPIRED -> "登录已失效" to "重新登录抖音账号后，即可恢复自动续火"
            AccountStatus.VERIFICATION_REQUIRED -> "需要安全验证" to "网页触发了安全验证，请亲自打开页面完成验证"
            else -> "先登录抖音" to "绑定后按设定时间自动续火"
        }

        SimpleGuidedAction.SELECT_TARGETS -> if (state.enabledTargetCount == 0) {
            "准备开始" to "先扫描会话挑选续火好友，之后每天一键完成"
        } else {
            "绑定发送模板" to "已启用 ${state.enabledTargetCount} 位好友，先选择默认续火内容"
        }

        SimpleGuidedAction.RECOVER_COOLDOWN -> "续火已暂停" to "连续失败触发保护，查看原因并恢复后再继续"
        SimpleGuidedAction.OPEN_DIAGNOSTICS -> "页面结构变动" to "检测到聊天页改版，为防误发已暂停自动发送"
        SimpleGuidedAction.OPEN_SCHEDULE -> "自动续火已关" to "开启排班开关后，每天会在设定时段自动续火"
    }

    else -> "今日续火" to "一切就绪"
}

private data class SimpleInlineAlert(
    val message: String,
    val tone: FlameTone,
)

private fun resolveSimpleInlineAlert(
    actionState: SimpleActionState,
    state: TodayUiState,
): SimpleInlineAlert? = when (actionState) {
    is SimpleActionState.NeedsUnknownReview -> SimpleInlineAlert(
        message = "系统无法确认 ${actionState.unknownCount} 位好友是否已收到消息。为防重复发送，请先在手机抖音里看一眼再手动确认。",
        tone = FlameTone.DANGER,
    )

    is SimpleActionState.Guided -> when (actionState.action) {
        SimpleGuidedAction.RECOVER_COOLDOWN -> SimpleInlineAlert(
            message = "已连续 ${state.account?.failureStreak ?: 0} 轮发送失败，自动续火已暂停保护。点击按钮查看原因并恢复。",
            tone = FlameTone.WARNING,
        )

        SimpleGuidedAction.OPEN_DIAGNOSTICS -> SimpleInlineAlert(
            message = "检测到抖音网页结构变化，为防误发已暂停自动续火，请前往诊断页核查。",
            tone = FlameTone.DANGER,
        )

        else -> null
    }

    else -> null
}

@Composable
private fun SimpleProgressDotStrip(
    model: SimpleProgressDotStripModel,
    isTablet: Boolean,
    leftAligned: Boolean,
    onClick: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val heatmap = FlameThemeTokens.heatmapColors
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val rows = remember(model.dots) { layoutSimpleProgressDotRows(model.dots) }
    val tileSize = if (isTablet) 8.dp else 7.dp
    val tileGap = if (isTablet) 6.dp else 5.dp
    val tileShape = RoundedCornerShape(2.dp)
    val horizontalAlign = if (leftAligned) Alignment.Start else Alignment.CenterHorizontally

    Column(
        modifier = Modifier
            .flamePressScale(interactionSource = interaction)
            .clip(RoundedCornerShape(10.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = {
                    haptics.performFlameLightTick()
                    onClick()
                },
            )
            .semantics { contentDescription = "查看续火好友列表" }
            .padding(
                start = if (leftAligned) 0.dp else 10.dp,
                end = 10.dp,
                top = 4.dp,
                bottom = 4.dp,
            ),
        horizontalAlignment = horizontalAlign,
        verticalArrangement = Arrangement.spacedBy(tileGap),
    ) {
        rows.forEach { rowDots ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(tileGap, horizontalAlign),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                rowDots.forEach { kind ->
                    val dotColor = when (kind) {
                        SimpleProgressDotKind.DONE_EMBER -> heatmap.scale[3]
                        SimpleProgressDotKind.DONE_OFFICIAL -> heatmap.officialDot
                        SimpleProgressDotKind.DONE_HEALTHY -> heatmap.scale[3]
                        SimpleProgressDotKind.UNKNOWN_DANGER -> semantics.danger
                        SimpleProgressDotKind.PENDING -> heatmap.colorForLevel(0)
                    }
                    Box(
                        modifier = Modifier
                            .size(tileSize)
                            .clip(tileShape)
                            .background(dotColor),
                    )
                }
            }
        }
        if (model.overflowCount > 0) {
            Text(
                text = "+${model.overflowCount} 位好友",
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = palette.inkTertiary,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun SimpleInlineCallout(
    text: String,
    tone: FlameTone,
    leftAligned: Boolean = false,
    maxLines: Int = 4,
    onClick: (() -> Unit)? = null,
) {
    val palette = FlameThemeTokens.palette
    val toneColors = resolveFlameToneColors(tone)
    val bgColor = if (tone == FlameTone.NEUTRAL) palette.surfaceSubtle else toneColors.container
    val textColor = if (tone == FlameTone.NEUTRAL) palette.inkSecondary else toneColors.onContainer

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bgColor)
            .then(
                if (onClick != null) {
                    Modifier.clickable(role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = textColor,
            textAlign = if (leftAligned) TextAlign.Start else TextAlign.Center,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

internal data class SimpleSetupHint(
    val text: String,
    val isRequiredPending: Boolean,
)

internal fun resolveSimpleSetupHint(readiness: SetupReadinessSnapshot?): SimpleSetupHint? {
    if (readiness == null || readiness.allCompleted) return null
    val remaining = (readiness.totalCount - readiness.completedCount).coerceAtLeast(1)
    return if (!readiness.allRequiredCompleted) {
        SimpleSetupHint(
            text = "初始化待补齐 · 还差 $remaining 项",
            isRequiredPending = true,
        )
    } else {
        SimpleSetupHint(
            text = "推荐设置未开启 · $remaining 项",
            isRequiredPending = false,
        )
    }
}

@Composable
private fun SimpleForceResendGlassPill(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val reducedMotion = rememberReducedMotion()
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pillShape = RoundedCornerShape(999.dp)
    val backdrop = LocalLiquidGlassBackdrop.current ?: rememberAmbientFlameBackdrop(
        isDark = isDark,
        baseColor = palette.canvas,
        accentColor = FlameThemeTokens.heatmapColors.accent,
    )

    Row(
        modifier = modifier
            .flamePressScale(interactionSource = interaction)
            .drawLiquidBackdrop(
                backdrop = backdrop,
                shape = { pillShape },
                effects = {
                    blur(8.dp.toPx())
                    lens(
                        refractionHeight = 6.dp.toPx(),
                        refractionAmount = 10.dp.toPx(),
                        chromaticAberration = false,
                    )
                },
                highlight = { LiquidGlassDefaults.highlight(isDark, intensity = 0.62f) },
                onDrawSurface = {
                    drawRect(
                        if (isDark) Color.White.copy(alpha = 0.055f) else Color(0x9EFFFFFF),
                    )
                },
                onDrawFallbackSurface = {
                    drawRect(
                        if (isDark) Color(0xCC1E222A) else Color(0xE0FFFFFF),
                    )
                },
            )
            .liquidGlassRimOverlay(shape = pillShape, isDark = isDark)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = {
                    haptics.performFlameLightTick()
                    onClick()
                },
            )
            .padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = "全量强制重发",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = palette.inkSecondary,
            maxLines = 1,
            softWrap = false,
        )
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = palette.inkTertiary,
            modifier = Modifier.size(14.dp),
        )
    }
}

// One outline and one click target. Only the neck between the two end caps
// changes during the press, so the label and the surrounding layout stay put.
private fun actionDropShape(apart: Float) = GenericShape { size, direction ->
    val w = size.width
    val h = size.height
    val r = h / 2f
    val dropX = w - r
    val distance = (1.16f * h * apart).coerceAtMost((w - h).coerceAtLeast(0f))
    val bodyX = dropX - distance
    if (distance > h) {
        addRoundRect(androidx.compose.ui.geometry.RoundRect(Rect(0f, 0f, bodyX + r, h), androidx.compose.ui.geometry.CornerRadius(r)))
        addOval(Rect(w - h, 0f, w, h))
    } else {
        val middle = (bodyX + dropX) / 2f
        val t = distance / h.coerceAtLeast(1f)
        val notch = r * t * t * t
        val handle = distance * 0.29f
        moveTo(r, 0f)
        lineTo(bodyX, 0f)
        cubicTo(bodyX + handle, 0f, middle, notch, middle, notch)
        cubicTo(middle, notch, dropX - handle, 0f, dropX, 0f)
        arcTo(Rect(w - h, 0f, w, h), -90f, 180f, false)
        cubicTo(dropX - handle, h, middle, h - notch, middle, h - notch)
        cubicTo(middle, h - notch, bodyX + handle, h, bodyX, h)
        lineTo(r, h)
        arcTo(Rect(0f, 0f, h, h), 90f, 180f, false)
        close()
    }
    if (direction == LayoutDirection.Rtl) {
        transform(Matrix().apply {
            translate(w, 0f)
            scale(-1f, 1f)
        })
    }
}

@Composable
internal fun SimpleBottomPrimaryButton(
    actionState: SimpleActionState,
    state: TodayUiState,
    minHeightDp: Int = 50,
    fillWidth: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val heatmap = FlameThemeTokens.heatmapColors
    val isDark = FlameThemeTokens.isDark
    val reducedMotion = rememberReducedMotion()
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val enabled = actionState !is SimpleActionState.Executing && actionState !is SimpleActionState.Submitting
    val animDuration = if (reducedMotion) 0 else 180

    val backdrop = LocalLiquidGlassBackdrop.current ?: rememberAmbientFlameBackdrop(
        isDark = isDark,
        baseColor = palette.canvas,
        accentColor = heatmap.accent,
    )
    val interactiveHighlight = rememberLiquidInteractiveHighlight(
        reducedMotion = reducedMotion,
        glowColor = if (isDark && actionState is SimpleActionState.ReadyToSend) heatmap.accent else Color.White,
    )

    val isSolidPrimary = actionState is SimpleActionState.ReadyToSend ||
        (actionState is SimpleActionState.Guided && actionState.action != SimpleGuidedAction.OPEN_DIAGNOSTICS)
    val isDanger = actionState is SimpleActionState.NeedsUnknownReview ||
        (actionState is SimpleActionState.Guided && actionState.action == SimpleGuidedAction.OPEN_DIAGNOSTICS)

    val quietGlassBg = if (isDark) Color(0x96222731) else Color(0xC9FFFFFF)
    val quietFallbackBg = if (isDark) Color(0xE0212630) else Color(0xF0FFFFFF)
    val quietFg = if (isDark) Color(0xFFEDF1F7) else Color(0xFF141820)

    val targetContainer = when {
        isDanger -> Color(0xDFDC2626)
        actionState is SimpleActionState.Executing -> heatmap.softBg.copy(alpha = if (isDark) 0.86f else 0.90f)
        isSolidPrimary -> palette.monoCtaContainer.copy(alpha = if (isDark) 0.90f else 0.88f)
        else -> quietGlassBg
    }
    val targetFallbackContainer = when {
        isDanger -> Color(0xFFDC2626)
        actionState is SimpleActionState.Executing -> heatmap.softBg
        isSolidPrimary -> palette.monoCtaContainer
        else -> quietFallbackBg
    }
    val targetContent = when (actionState) {
        is SimpleActionState.Submitting -> palette.inkSecondary
        is SimpleActionState.Queued -> palette.ink
        is SimpleActionState.Executing -> heatmap.accent
        is SimpleActionState.NeedsUnknownReview -> Color.White
        is SimpleActionState.AllCompletedToday -> quietFg
        is SimpleActionState.ReadyToSend -> palette.monoCtaContent
        is SimpleActionState.Guided -> when (actionState.action) {
            SimpleGuidedAction.OPEN_DIAGNOSTICS -> Color.White
            else -> palette.monoCtaContent
        }
    }

    val containerColor by animateColorAsState(
        targetValue = targetContainer,
        animationSpec = tween(durationMillis = animDuration, easing = FlameMotionSpec.easeOut),
        label = "simple_cta_bg",
    )
    val fallbackContainerColor by animateColorAsState(
        targetValue = targetFallbackContainer,
        animationSpec = tween(durationMillis = animDuration, easing = FlameMotionSpec.easeOut),
        label = "simple_cta_fallback_bg",
    )
    val contentColor by animateColorAsState(
        targetValue = targetContent,
        animationSpec = tween(durationMillis = animDuration, easing = FlameMotionSpec.easeOut),
        label = "simple_cta_fg",
    )

    val accentBorder = when {
        isDanger -> Color(0x88FCA5A5)
        actionState is SimpleActionState.Executing -> heatmap.accent.copy(alpha = 0.40f)
        actionState is SimpleActionState.ReadyToSend -> heatmap.accent.copy(alpha = if (isDark) 0.34f else 0.28f)
        else -> null
    }

    val label = remember(actionState, state.account?.status, state.enabledTargetCount) {
        resolveSimplePrimaryCtaLabel(actionState = actionState, state = state)
    }

    val pressed by interaction.collectIsPressedAsState()
    val layoutDirection = LocalLayoutDirection.current
    val withDrop = isSolidPrimary || actionState is SimpleActionState.AllCompletedToday
    val apart by animateFloatAsState(
        targetValue = if (withDrop && !pressed) 1f else 0f,
        animationSpec = tween(if (reducedMotion) 0 else if (pressed) 115 else 240, easing = FlameMotionSpec.easeOut),
        label = "simple_cta_drop",
    )
    // 箭头和占位移除时，标签会立即居中，裁剪轮廓也必须在同一帧合拢。
    val capsuleShape = if (withDrop && apart > 0f) {
        remember(apart) { actionDropShape(apart) }
    } else {
        CircleShape
    }
    Box(
        modifier = modifier
            .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
            .heightIn(min = minHeightDp.dp)
            .drawLiquidBackdrop(
                backdrop = backdrop,
                shape = { capsuleShape },
                effects = {
                    vibrancy()
                    blur(12.dp.toPx())
                    lens(
                        refractionHeight = 13.dp.toPx(),
                        refractionAmount = 22.dp.toPx(),
                        depthEffect = true,
                        chromaticAberration = true,
                        chromaticStrength = 0.85f,
                    )
                },
                highlight = {
                    LiquidGlassDefaults.highlight(
                        isDark = isDark || isDanger || (isSolidPrimary && !isDark),
                        intensity = 0.96f,
                    )
                },
                shadow = {
                    LiquidGlassDefaults.shadow(
                        isDark = isDark,
                        elevationDp = if (isSolidPrimary || isDanger) 18.dp else 12.dp,
                    )
                },
                innerShadow = { LiquidGlassDefaults.innerShadow(isDark) },
                layerBlock = if (enabled) interactiveHighlight.createJellyLayerBlock(maxBoostDp = 3.8f) else null,
                onDrawSurface = {
                    drawRect(containerColor)
                    // 顶部柔和镜面高光带，提升液态通透感且保持字色锐利
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.White.copy(alpha = if (isSolidPrimary && !isDark) 0.16f else 0.20f),
                                Color.Transparent,
                            ),
                            endY = size.height * 0.52f,
                        ),
                    )
                },
                onDrawFallbackSurface = {
                    drawRect(fallbackContainerColor)
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.White.copy(alpha = if (isSolidPrimary && !isDark) 0.12f else 0.18f),
                                Color.Transparent,
                            ),
                            endY = size.height * 0.48f,
                        ),
                    )
                },
            )
            .liquidGlassRimOverlay(
                shape = capsuleShape,
                isDark = isDark || (isSolidPrimary && !isDark),
                accentBorder = accentBorder,
            )
            .then(if (enabled) interactiveHighlight.drawModifier else Modifier)
            .then(if (enabled) interactiveHighlight.gestureModifier else Modifier)
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = {
                    haptics.performFlameLightTick()
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (withDrop) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(minHeightDp.dp)
                    .padding((minHeightDp * 0.29f).dp)
                    .graphicsLayer {
                        alpha = apart
                        translationX = (if (layoutDirection == LayoutDirection.Ltr) -1 else 1) *
                            (1f - apart) * 12.dp.toPx()
                    },
            )
        }
        Row(
            modifier = Modifier
                .padding(end = if (withDrop) (minHeightDp * 1.16f).dp else 0.dp)
                .padding(horizontal = if (fillWidth) 14.dp else 9.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            when (actionState) {
                is SimpleActionState.Submitting -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        strokeWidth = 2.dp,
                        color = contentColor,
                        trackColor = contentColor.copy(alpha = 0.22f),
                    )
                    Spacer(modifier = Modifier.width(7.dp))
                }

                is SimpleActionState.Queued -> {
                    Icon(
                        imageVector = Icons.Outlined.Schedule,
                        contentDescription = null,
                        tint = palette.inkSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(7.dp))
                }

                is SimpleActionState.Executing -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = contentColor,
                        trackColor = contentColor.copy(alpha = 0.22f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }

                is SimpleActionState.ReadyToSend -> {
                    Icon(
                        imageVector = Icons.Filled.LocalFireDepartment,
                        contentDescription = null,
                        tint = heatmap.accent,
                        modifier = Modifier.size(17.dp),
                    )
                    Spacer(modifier = Modifier.width(7.dp))
                }

                is SimpleActionState.AllCompletedToday -> {
                    Icon(
                        imageVector = Icons.Outlined.Check,
                        contentDescription = null,
                        tint = semantics.healthy,
                        modifier = Modifier.size(17.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                }

                is SimpleActionState.NeedsUnknownReview -> {
                    Icon(
                        imageVector = Icons.Outlined.ErrorOutline,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(17.dp),
                    )
                    Spacer(modifier = Modifier.width(7.dp))
                }

                is SimpleActionState.Guided -> {
                    val guidedIcon = when (actionState.action) {
                        SimpleGuidedAction.LOGIN -> Icons.Outlined.QrCodeScanner
                        SimpleGuidedAction.SELECT_TARGETS -> Icons.Outlined.GroupAdd
                        SimpleGuidedAction.RECOVER_COOLDOWN -> Icons.Outlined.WarningAmber
                        SimpleGuidedAction.OPEN_DIAGNOSTICS -> Icons.Outlined.Build
                        SimpleGuidedAction.OPEN_SCHEDULE -> Icons.Outlined.Schedule
                    }
                    Icon(
                        imageVector = guidedIcon,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(17.dp),
                    )
                    Spacer(modifier = Modifier.width(7.dp))
                }
            }

            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.15).sp,
                ),
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SimpleQuietFooterLinks(
    enabledTargetCount: Int,
    showReloginHint: Boolean,
    leftAligned: Boolean = false,
    largerTouchTargets: Boolean = false,
    onOpenTargets: () -> Unit,
    onOpenTemplates: () -> Unit,
    onOpenHistory: () -> Unit,
    onReloginClick: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val haptics = LocalHapticFeedback.current
    val targetsInteraction = remember { MutableInteractionSource() }
    val templatesInteraction = remember { MutableInteractionSource() }
    val historyInteraction = remember { MutableInteractionSource() }
    val reloginInteraction = remember { MutableInteractionSource() }
    val textStyle = MaterialTheme.typography.bodySmall.copy(
        fontSize = if (largerTouchTargets) 13.sp else 12.5.sp,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = "tnum",
    )
    val linkMinHeight = if (largerTouchTargets) 40.dp else 36.dp
    val separatorColor = palette.inkTertiary.copy(alpha = 0.48f)

    val friendsLabel = remember(enabledTargetCount, palette.inkSecondary, palette.inkTertiary) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = palette.inkSecondary)) {
                append("好友")
            }
            if (enabledTargetCount > 0) {
                withStyle(SpanStyle(color = palette.inkTertiary)) {
                    append(" $enabledTargetCount")
                }
            }
        }
    }

    Row(
        modifier = if (leftAligned) Modifier else Modifier.fillMaxWidth(),
        horizontalArrangement = if (leftAligned) Arrangement.Start else Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .flamePressScale(interactionSource = targetsInteraction)
                .clip(RoundedCornerShape(999.dp))
                .clickable(
                    interactionSource = targetsInteraction,
                    indication = null,
                    role = Role.Button,
                    onClick = {
                        haptics.performFlameLightTick()
                        onOpenTargets()
                    },
                )
                .heightIn(min = linkMinHeight)
                .padding(
                    start = if (leftAligned) 4.dp else 10.dp,
                    end = 10.dp,
                    top = 6.dp,
                    bottom = 6.dp,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = friendsLabel, style = textStyle, maxLines = 1)
        }

        Text(text = "·", style = textStyle, color = separatorColor)

        if (showReloginHint) {
            Box(
                modifier = Modifier
                    .flamePressScale(interactionSource = reloginInteraction)
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(
                        interactionSource = reloginInteraction,
                        indication = null,
                        role = Role.Button,
                        onClick = {
                            haptics.performFlameLightTick()
                            onReloginClick()
                        },
                    )
                    .heightIn(min = linkMinHeight)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(text = "重登", style = textStyle, color = palette.inkSecondary, maxLines = 1)
            }
            Text(text = "·", style = textStyle, color = separatorColor)
        }

        Box(
            modifier = Modifier
                .flamePressScale(interactionSource = templatesInteraction)
                .clip(RoundedCornerShape(999.dp))
                .clickable(
                    interactionSource = templatesInteraction,
                    indication = null,
                    role = Role.Button,
                    onClick = {
                        haptics.performFlameLightTick()
                        onOpenTemplates()
                    },
                )
                .heightIn(min = linkMinHeight)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = "模板", style = textStyle, color = palette.inkSecondary, maxLines = 1)
        }

        Text(text = "·", style = textStyle, color = separatorColor)

        Box(
            modifier = Modifier
                .flamePressScale(interactionSource = historyInteraction)
                .clip(RoundedCornerShape(999.dp))
                .clickable(
                    interactionSource = historyInteraction,
                    indication = null,
                    role = Role.Button,
                    onClick = {
                        haptics.performFlameLightTick()
                        onOpenHistory()
                    },
                )
                .heightIn(min = linkMinHeight)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = "记录", style = textStyle, color = palette.inkSecondary, maxLines = 1)
        }
    }
}

private fun isInitialLoading(state: TodayUiState): Boolean =
    state.isLoading && state.account == null

@Composable
private fun SimpleHomeHeatmapBand(
    style: HomeHeatmapStyle,
    snapshots: List<AccountHeatmapSnapshot>,
    activeSnapshot: AccountHeatmapSnapshot?,
    activeAccountId: String,
    executionSnapshot: ExecutionSnapshot,
    selectedCellPair: Pair<String, LocalDate>?,
    onSwitchAccount: (String) -> Unit,
    onToggleCell: (String, io.github.oinzc.flamecontractor.domain.HeatmapDayCell) -> Unit,
    onOpenAccountManager: () -> Unit,
    onOpenHistory: (LocalDate) -> Unit,
    compact: Boolean,
    captionAbove: Boolean = false,
    isTablet: Boolean = false,
) {
    when {
        style == HomeHeatmapStyle.MULTI_ACCOUNT_ROWS && snapshots.size >= 2 -> {
            MultiAccountHeatmapRowsBand(
                snapshots = snapshots,
                activeAccountId = activeAccountId,
                executionSnapshot = executionSnapshot,
                selectedCellPair = selectedCellPair,
                onSwitchAccount = onSwitchAccount,
                onSelectCell = onToggleCell,
                onOpenAccountManager = onOpenAccountManager,
                onOpenHistory = onOpenHistory,
                compact = compact,
                maxCellSize = when {
                    isTablet -> 18.dp
                    compact -> 16.dp
                    else -> 14.5.dp
                },
                tileGap = when {
                    isTablet -> 4.5.dp
                    compact -> 4.dp
                    else -> 3.5.dp
                },
                modifier = if (compact || isTablet) {
                    Modifier.widthIn(max = if (isTablet) 440.dp else 390.dp)
                } else {
                    Modifier
                },
            )
        }

        style != HomeHeatmapStyle.MINIMAL_TOP_ONLY && activeSnapshot != null -> {
            GitHeatmap7x12Card(
                snapshot = activeSnapshot,
                execution = executionSnapshot.account(activeSnapshot.accountId),
                selectedDate = selectedCellPair?.takeIf { it.first == activeSnapshot.accountId }?.second,
                onSelectCell = { cell -> onToggleCell(activeSnapshot.accountId, cell) },
                caption = "近 12 周",
                showInspector = true,
                onOpenHistory = onOpenHistory,
                compact = compact,
                frameless = true,
                captionAbove = captionAbove,
                maxCellSize = when {
                    isTablet -> 24.dp
                    compact -> 21.dp
                    else -> 21.dp
                },
                tileGap = when {
                    isTablet -> 6.dp
                    compact -> 5.5.dp
                    else -> 5.dp
                },
            )
        }
    }
}
