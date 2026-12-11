package io.github.oinzc.flamecontractor.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.oinzc.flamecontractor.domain.AccountHeatmapSnapshot
import io.github.oinzc.flamecontractor.domain.FlameHeatmapCalculator
import io.github.oinzc.flamecontractor.domain.HeatmapDayCell
import io.github.oinzc.flamecontractor.execution.AccountExecutionSnapshot
import io.github.oinzc.flamecontractor.execution.ExecutionSnapshot
import io.github.oinzc.flamecontractor.ui.theme.FlameHeatmapColors
import io.github.oinzc.flamecontractor.ui.theme.FlameThemeTokens
import java.time.LocalDate

private val ISO_DAY_LABELS = listOf("一", "", "", "四", "", "", "日")

private fun tileCornerRadius(size: Dp): Dp = (size * 0.22f).coerceIn(2.dp, 5.dp)

@Composable
private fun rememberPulseProgress(active: Boolean): Float {
    val reducedMotion = rememberReducedMotion()
    if (!active || reducedMotion) return 0.55f
    val transition = rememberInfiniteTransition(label = "heatmap_tile_pulse")
    val value by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "heatmap_tile_pulse_value",
    )
    return value
}

/**
 * 顶栏无框多账号实时状态小方格（2 个及以上账号时常驻）：
 * - 零外框描边与背景胶囊，直接漂浮在画布顶栏；
 * - 2–6 个账号：单行 `1×N`（每格 8dp，圆角 2.2dp）；
 * - 7+ 个账号：`2×3` 双行紧凑格（每格 7dp）+ `+N` 溢出计数；
 * - 忙碌态附紧凑计数（`2·1` / `2执行` / `3排队`）；任意账号失效或待核对时右上角微点提醒。
 */
@Composable
fun TopMultiAccountMatrixPill(
    snapshots: List<AccountHeatmapSnapshot>,
    activeAccountId: String,
    executionSnapshot: ExecutionSnapshot,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    if (snapshots.size <= 1) return

    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val heatmap = FlameThemeTokens.heatmapColors
    val interaction = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current

    val runCount = executionSnapshot.summary.runningAccountCount
    val queuedCount = executionSnapshot.summary.queuedTaskCount
    val is2x3 = snapshots.size > 6
    val visibleSnapshots = if (is2x3) snapshots.take(6) else snapshots
    val overflowCount = (snapshots.size - visibleSnapshots.size).coerceAtLeast(0)
    val overflowHasAlert = overflowCount > 0 && snapshots.drop(6).any { it.hasAttention }
    val countText = FlameHeatmapCalculator.formatTopSquarePillCount(
        runningAccountCount = runCount,
        queuedTaskCount = queuedCount,
        overflowAccountCount = overflowCount,
    )

    val accessibilityLabel = buildString {
        append("多账号状态矩阵，共 ${snapshots.size} 个账号")
        if (runCount > 0) append("，$runCount 个执行中")
        if (queuedCount > 0) append("，$queuedCount 项排队中")
        if (snapshots.any { it.hasAttention }) append("，有账号待处理")
        append("，点击管理账号")
    }

    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .flamePressScale(interactionSource = interaction)
                .clip(RoundedCornerShape(999.dp))
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                    onClick = {
                        haptics.performFlameLightTick()
                        onClick()
                    },
                )
                .heightIn(min = if (compact) 32.dp else 36.dp)
                .padding(horizontal = if (compact) 7.dp else 9.dp, vertical = 6.dp)
                .semantics {
                    role = Role.Button
                    contentDescription = accessibilityLabel
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (is2x3) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    for (rowIndex in 0..1) {
                        val rowItems = visibleSnapshots.drop(rowIndex * 3).take(3)
                        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            rowItems.forEach { snap ->
                                TopAccountMiniSquare(
                                    snapshot = snap,
                                    isSelected = snap.accountId == activeAccountId,
                                    execution = executionSnapshot.account(snap.accountId),
                                    size = 7.dp,
                                    heatmap = heatmap,
                                    alertColor = semantics.warning,
                                    dangerColor = semantics.danger,
                                    canvasColor = palette.canvas,
                                )
                            }
                        }
                    }
                }
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(if (compact) 4.5.dp else 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    visibleSnapshots.forEach { snap ->
                        TopAccountMiniSquare(
                            snapshot = snap,
                            isSelected = snap.accountId == activeAccountId,
                            execution = executionSnapshot.account(snap.accountId),
                            size = if (compact) 8.dp else 8.5.dp,
                            heatmap = heatmap,
                            alertColor = semantics.warning,
                            dangerColor = semantics.danger,
                            canvasColor = palette.canvas,
                        )
                    }
                }
            }

            if (overflowCount > 0 && (runCount > 0 || queuedCount > 0)) {
                Text(
                    text = "+$overflowCount",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        fontFeatureSettings = "tnum",
                    ),
                    color = palette.inkTertiary,
                    maxLines = 1,
                    softWrap = false,
                )
            }

            if (!countText.isNullOrBlank()) {
                Text(
                    text = countText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    color = if (runCount > 0) heatmap.accent else palette.inkSecondary,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }

        if (overflowHasAlert) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = (-1).dp, y = 4.dp)
                    .size(5.5.dp)
                    .clip(CircleShape)
                    .background(semantics.danger)
                    .border(1.dp, palette.canvas, CircleShape),
            )
        }
    }
}

@Composable
private fun TopAccountMiniSquare(
    snapshot: AccountHeatmapSnapshot,
    isSelected: Boolean,
    execution: AccountExecutionSnapshot,
    size: Dp,
    heatmap: FlameHeatmapColors,
    alertColor: Color,
    dangerColor: Color,
    canvasColor: Color,
) {
    val isDark = FlameThemeTokens.isDark
    val isRunning = execution.isRunning
    val isQueued = !isRunning && (execution.isQueued || execution.isSubmitting)
    val pulse = rememberPulseProgress(isRunning)
    val radius = 2.2.dp
    val shape = RoundedCornerShape(radius)
    val fill = when {
        isRunning -> heatmap.accent
        isQueued -> heatmap.colorForLevel(1)
        else -> heatmap.colorForLevel(snapshot.todayLevel)
    }
    val showGlow = isDark && !isRunning && !isSelected && snapshot.todayLevel >= 3
    val hasDangerAlert = snapshot.unknownTotalCount > 0 ||
        snapshot.status == io.github.oinzc.flamecontractor.data.db.AccountStatus.AUTH_EXPIRED ||
        snapshot.status == io.github.oinzc.flamecontractor.data.db.AccountStatus.DOM_BROKEN

    Box(
        modifier = Modifier
            .size(size)
            .drawBehind {
                val cornerPx = radius.toPx()
                if (isRunning) {
                    val spread = (1.6.dp + 2.dp * pulse).toPx()
                    drawRoundRect(
                        color = heatmap.ring.copy(alpha = heatmap.ring.alpha * (0.45f + 0.55f * pulse)),
                        topLeft = Offset(-spread, -spread),
                        size = Size(this.size.width + spread * 2f, this.size.height + spread * 2f),
                        cornerRadius = CornerRadius(cornerPx + spread * 0.6f, cornerPx + spread * 0.6f),
                    )
                } else if (isSelected) {
                    val gapPx = 1.3.dp.toPx()
                    val strokePx = 1.25.dp.toPx()
                    val outerOffset = gapPx + strokePx / 2f
                    drawRoundRect(
                        color = canvasColor,
                        topLeft = Offset(-gapPx, -gapPx),
                        size = Size(this.size.width + gapPx * 2f, this.size.height + gapPx * 2f),
                        cornerRadius = CornerRadius(cornerPx + gapPx * 0.6f, cornerPx + gapPx * 0.6f),
                    )
                    drawRoundRect(
                        color = heatmap.selectedRing,
                        topLeft = Offset(-outerOffset, -outerOffset),
                        size = Size(this.size.width + outerOffset * 2f, this.size.height + outerOffset * 2f),
                        cornerRadius = CornerRadius(cornerPx + outerOffset * 0.55f, cornerPx + outerOffset * 0.55f),
                        style = Stroke(width = strokePx),
                    )
                } else if (showGlow) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(heatmap.glow, Color.Transparent),
                            center = center,
                            radius = this.size.maxDimension * 1.05f,
                        ),
                        radius = this.size.maxDimension * 1.05f,
                        center = center,
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(shape)
                .background(fill),
        )
        if (snapshot.hasAttention) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 2.dp, y = (-2).dp)
                    .size(4.2.dp)
                    .clip(CircleShape)
                    .background(if (hasDangerAlert) dangerColor else alertColor)
                    .border(0.7.dp, canvasColor, CircleShape),
            )
        }
    }
}

/**
 * 方案 A · 无框草坪（首页默认 `frameless = true`）& 记录页复用的 `7×12` ISO 自然周 Git 热力图。
 * - `frameless = true`：0 外框卡片、0 空方格描边、0 未来虚线框、0 图例与轴标签，点格原地 0dp 跳动替换单行摘要；
 * - `frameless = false`（记录页）：保留轻量分组卡片、周轴标签与无描边图例，方格同样采用 HabitKit 无框微染色块与未来日留白。
 */
@Composable
fun GitHeatmap7x12Card(
    snapshot: AccountHeatmapSnapshot,
    execution: AccountExecutionSnapshot,
    selectedDate: LocalDate?,
    onSelectCell: (HeatmapDayCell) -> Unit,
    modifier: Modifier = Modifier,
    caption: String = "近 12 周",
    heatmapColors: FlameHeatmapColors = FlameThemeTokens.heatmapColors,
    showInspector: Boolean = true,
    onOpenHistory: ((LocalDate) -> Unit)? = null,
    compact: Boolean = false,
    frameless: Boolean = false,
    captionAbove: Boolean = false,
    maxCellSize: Dp? = null,
    tileGap: Dp? = null,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val weeks = snapshot.weeksGrid
    if (weeks.isEmpty()) return

    val selectedCell = remember(weeks, selectedDate) {
        if (selectedDate == null) {
            null
        } else {
            weeks.asSequence().flatten().firstOrNull { !it.isFuture && it.date == selectedDate }
        }
    }
    val isRunning = execution.isRunning
    val isQueued = !isRunning && (execution.isQueued || execution.isSubmitting)

    if (frameless) {
        BoxWithConstraints(
            modifier = modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            val weekCount = weeks.size.coerceAtLeast(1)
            val edgeAllowance = 6.dp // 给边缘方格选中光环留出不裁切呼吸边距
            val gap = tileGap ?: if (compact) 5.dp else 5.dp
            val capCell = maxCellSize ?: if (compact) 21.dp else 21.dp
            val usableW = (maxWidth - edgeAllowance - gap * (weekCount - 1))
                .coerceAtLeast(weekCount.dp * 6f)
            val widthBoundCell = usableW / weekCount
            val heightBoundCell = if (constraints.hasBoundedHeight && maxHeight < 480.dp) {
                val captionAllowance = if (showInspector) 34.dp else 0.dp
                ((maxHeight - captionAllowance - edgeAllowance - gap * 6) / 7f)
                    .coerceAtLeast(8.dp)
            } else {
                capCell
            }
            val cellSize = minOf(widthBoundCell, heightBoundCell, capCell).coerceAtLeast(8.dp)
            val gridWidth = cellSize * weekCount + gap * (weekCount - 1)
            val captionGap = if (compact) 11.dp else 10.dp

            Column(
                modifier = Modifier.width(gridWidth + edgeAllowance),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (showInspector && captionAbove) {
                    HeatmapInPlaceCaption(
                        selectedCell = selectedCell,
                        accountNamePrefix = null,
                        defaultText = "$caption · ${snapshot.activeDaysInGrid} 天点亮",
                        accentColor = heatmapColors.accent,
                        onOpenHistory = onOpenHistory,
                        modifier = Modifier
                            .width(gridWidth)
                            .padding(bottom = captionGap),
                    )
                }

                Box(modifier = Modifier.padding(edgeAllowance / 2)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        weeks.forEach { weekColumn ->
                            Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                                weekColumn.forEach { cell ->
                                    HeatmapSquareCell(
                                        cell = cell,
                                        isSelected = !cell.isFuture && cell.date == selectedDate,
                                        isRunningToday = cell.isToday && isRunning,
                                        isQueuedToday = cell.isToday && isQueued,
                                        hasAccountAlertToday = cell.isToday && snapshot.hasAttention,
                                        size = cellSize,
                                        heatmap = heatmapColors,
                                        dangerColor = semantics.danger,
                                        warningColor = semantics.warning,
                                        canvasRingColor = palette.canvas,
                                        onElevatedSurface = false,
                                        interactive = !cell.isFuture,
                                        onClick = { onSelectCell(cell) },
                                    )
                                }
                            }
                        }
                    }
                }

                if (showInspector && !captionAbove) {
                    HeatmapInPlaceCaption(
                        selectedCell = selectedCell,
                        accountNamePrefix = null,
                        defaultText = "$caption · ${snapshot.activeDaysInGrid} 天点亮",
                        accentColor = heatmapColors.accent,
                        onOpenHistory = onOpenHistory,
                        modifier = Modifier
                            .width(gridWidth)
                            .padding(top = captionGap),
                    )
                }
            }
        }
        return
    }

    // 记录页带轻卡片容器形态（同样零空方格描边、零未来虚线框、0dp 跳动原地摘要）
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = caption,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.inkTertiary,
                )
                Text(
                    text = "·",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.hairlineStrong,
                )
                Text(
                    text = "${snapshot.activeDaysInGrid} 天",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                    color = palette.inkSecondary,
                )
            }
            HeatmapLegendRow(heatmap = heatmapColors, onElevatedSurface = true)
        }

        Spacer(modifier = Modifier.height(if (compact) 5.dp else 7.dp))

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = palette.surface,
            border = BorderStroke(1.dp, palette.hairline),
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = if (compact) 12.dp else 14.dp,
                        vertical = if (compact) 10.dp else 13.dp,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                val weekCount = weeks.size.coerceAtLeast(1)
                val labelColumnWidth = 14.dp
                val labelGap = if (compact) 6.dp else 7.dp
                val gap = tileGap ?: if (compact) 3.5.dp else 4.5.dp
                val capCell = maxCellSize ?: if (compact) 15.dp else 21.dp
                val usableWidth = (maxWidth - labelColumnWidth - labelGap - 6.dp - gap * (weekCount - 1))
                    .coerceAtLeast(weekCount.dp * 6f)
                val cellSize = (usableWidth / weekCount).coerceIn(8.dp, capCell)
                val gridTotalWidth = labelColumnWidth + labelGap + cellSize * weekCount + gap * (weekCount - 1)

                Column(
                    modifier = Modifier.width(gridTotalWidth + 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(
                        modifier = Modifier.padding(3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(labelGap),
                    ) {
                        Column(
                            modifier = Modifier.width(labelColumnWidth),
                            verticalArrangement = Arrangement.spacedBy(gap),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            ISO_DAY_LABELS.forEach { dayLabel ->
                                Box(
                                    modifier = Modifier.height(cellSize),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (dayLabel.isNotEmpty()) {
                                        Text(
                                            text = dayLabel,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontSize = 10.sp,
                                                lineHeight = 11.sp,
                                            ),
                                            color = palette.inkTertiary,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                            weeks.forEach { weekColumn ->
                                Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                                    weekColumn.forEach { cell ->
                                        HeatmapSquareCell(
                                            cell = cell,
                                            isSelected = !cell.isFuture && cell.date == selectedDate,
                                            isRunningToday = cell.isToday && isRunning,
                                            isQueuedToday = cell.isToday && isQueued,
                                            hasAccountAlertToday = cell.isToday && snapshot.hasAttention,
                                            size = cellSize,
                                            heatmap = heatmapColors,
                                            dangerColor = semantics.danger,
                                            warningColor = semantics.warning,
                                            canvasRingColor = palette.surface,
                                            onElevatedSurface = true,
                                            interactive = !cell.isFuture,
                                            onClick = { onSelectCell(cell) },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (showInspector) {
                        HeatmapInPlaceCaption(
                            selectedCell = selectedCell,
                            accountNamePrefix = null,
                            defaultText = "点任意方格按日期筛选",
                            accentColor = heatmapColors.accent,
                            onOpenHistory = onOpenHistory,
                            modifier = Modifier
                                .width(gridTotalWidth)
                                .padding(top = 9.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 方案 B · 多号丝带：多账号近 14 天无框横条直切热力带（2+ 账号）。
 * - 零 1px 边框；当前选中行仅用极轻 tonal 底色区分；
 * - 未选中行：点行任意处直接切换账号（防误触）；
 * - 已选中行：点方格原地 0dp 跳动替换底行单日摘要；
 * - 账号数 >= 5 时展示前 3 条 + `+N 个账号 · 全部 ›`。
 */
@Composable
fun MultiAccountHeatmapRowsBand(
    snapshots: List<AccountHeatmapSnapshot>,
    activeAccountId: String,
    executionSnapshot: ExecutionSnapshot,
    selectedCellPair: Pair<String, LocalDate>?,
    onSwitchAccount: (String) -> Unit,
    onSelectCell: (accountId: String, cell: HeatmapDayCell) -> Unit,
    onOpenAccountManager: () -> Unit,
    onOpenHistory: ((LocalDate) -> Unit)? = null,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
    maxCellSize: Dp? = null,
    tileGap: Dp? = null,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val heatmap = FlameThemeTokens.heatmapColors
    val isDark = FlameThemeTokens.isDark
    val haptics = LocalHapticFeedback.current
    val reducedMotion = rememberReducedMotion()
    val animMs = if (reducedMotion) 0 else 150

    val activeRowTone = if (isDark) {
        Color.White.copy(alpha = 0.045f)
    } else {
        Color(0xFF111318).copy(alpha = 0.045f)
    }
    val activeRowCompositeRing = if (isDark) Color(0xFF191C20) else Color(0xFFEBECEF)

    val slice = remember(snapshots, activeAccountId, executionSnapshot) {
        FlameHeatmapCalculator.selectVisibleMultiAccountRows(
            snapshots = snapshots,
            activeAccountId = activeAccountId,
            executionSnapshot = executionSnapshot,
        )
    }

    val inspectedPair = remember(snapshots, selectedCellPair, activeAccountId) {
        val pair = selectedCellPair ?: return@remember null
        if (pair.first != activeAccountId) return@remember null
        val snap = snapshots.firstOrNull { it.accountId == pair.first } ?: return@remember null
        val cell = snap.recent14Days.firstOrNull { !it.isFuture && it.date == pair.second }
            ?: return@remember null
        snap.displayName to cell
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (compact) 7.dp else 8.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 3.dp),
        ) {
            slice.visible.forEach { snap ->
                key(snap.accountId) {
                    val isActive = snap.accountId == activeAccountId
                    val exec = executionSnapshot.account(snap.accountId)
                    val isRunning = exec.isRunning
                    val isQueued = !isRunning && (exec.isQueued || exec.isSubmitting)

                    val rowBg by animateColorAsState(
                        targetValue = if (isActive) activeRowTone else Color.Transparent,
                        animationSpec = tween(animMs, easing = FlameMotionSpec.easeOut),
                        label = "heatmap_row_bg_${snap.accountId}",
                    )

                    val statusDotColor = when {
                        isRunning || isQueued -> heatmap.accent
                        snap.unknownTotalCount > 0 ||
                            snap.status == io.github.oinzc.flamecontractor.data.db.AccountStatus.AUTH_EXPIRED ||
                            snap.status == io.github.oinzc.flamecontractor.data.db.AccountStatus.DOM_BROKEN -> semantics.danger
                        snap.hasAttention -> semantics.warning
                        else -> semantics.healthy
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(rowBg)
                            .clickable(
                                role = Role.Button,
                                onClick = {
                                    if (!isActive) {
                                        haptics.performFlameLightTick()
                                        onSwitchAccount(snap.accountId)
                                    }
                                },
                            )
                            .semantics {
                                contentDescription = if (isActive) {
                                    "当前账号 ${snap.displayName} 近 14 天热力带"
                                } else {
                                    "切换到账号 ${snap.displayName}"
                                }
                            }
                            .padding(
                                horizontal = if (compact) 12.dp else 10.dp,
                                vertical = if (compact) 10.dp else 9.dp,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.width(if (compact) 84.dp else 78.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            val dotAlpha = if (isActive) 1f else 0.65f
                            if (isQueued) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .border(1.4.dp, statusDotColor.copy(alpha = dotAlpha), CircleShape),
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(statusDotColor.copy(alpha = dotAlpha)),
                                )
                            }
                            Text(
                                text = snap.displayName,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = 12.5.sp,
                                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                color = if (isActive) palette.ink else palette.inkTertiary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        BoxWithConstraints(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterEnd,
                        ) {
                            val days = snap.recent14Days
                            val count = days.size.coerceAtLeast(1)
                            val gap = tileGap ?: if (compact) 4.dp else 3.5.dp
                            val capCell = maxCellSize ?: if (compact) 16.dp else 14.5.dp
                            val cellSize = ((maxWidth - 6.dp - gap * (count - 1)) / count)
                                .coerceIn(7.5.dp, capCell)

                            Row(
                                modifier = Modifier.padding(horizontal = 3.dp),
                                horizontalArrangement = Arrangement.spacedBy(gap),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                days.forEach { cell ->
                                    val isCellSelected = isActive &&
                                        selectedCellPair?.first == snap.accountId &&
                                        selectedCellPair.second == cell.date
                                    HeatmapSquareCell(
                                        cell = cell,
                                        isSelected = isCellSelected,
                                        isRunningToday = cell.isToday && isRunning,
                                        isQueuedToday = cell.isToday && isQueued,
                                        hasAccountAlertToday = cell.isToday && snap.hasAttention,
                                        size = cellSize,
                                        heatmap = heatmap,
                                        dangerColor = semantics.danger,
                                        warningColor = semantics.warning,
                                        canvasRingColor = if (isActive) activeRowCompositeRing else palette.canvas,
                                        onElevatedSurface = false,
                                        interactive = isActive && !cell.isFuture,
                                        onClick = { onSelectCell(snap.accountId, cell) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        HeatmapInPlaceCaption(
            selectedCell = inspectedPair?.second,
            accountNamePrefix = inspectedPair?.first,
            defaultText = "近 14 天 · 点行切号",
            accentColor = heatmap.accent,
            onOpenHistory = onOpenHistory,
            defaultTrailingLabel = if (slice.hiddenCount > 0) "+${slice.hiddenCount} 个账号 ›" else null,
            onDefaultTrailingClick = if (slice.hiddenCount > 0) onOpenAccountManager else null,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp),
        )
    }
}

/**
 * 方案 C · 单行焰迹：大数字下方的单条 1×14 无框方格丝带 + 0dp 跳动原地摘要。
 */
@Composable
fun SingleAccount14DayRibbon(
    snapshot: AccountHeatmapSnapshot,
    execution: AccountExecutionSnapshot,
    selectedDate: LocalDate?,
    onSelectCell: (HeatmapDayCell) -> Unit,
    onOpenHistory: ((LocalDate) -> Unit)? = null,
    centered: Boolean = true,
    compact: Boolean = false,
    maxCellSize: Dp = if (compact) 15.dp else 14.dp,
    tileGap: Dp = if (compact) 4.dp else 4.dp,
    modifier: Modifier = Modifier,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val heatmap = FlameThemeTokens.heatmapColors
    val days = snapshot.recent14Days
    if (days.isEmpty()) return

    val selectedCell = remember(days, selectedDate) {
        if (selectedDate == null) null else days.firstOrNull { !it.isFuture && it.date == selectedDate }
    }
    val activeDays14 = remember(days) {
        days.count { !it.isFuture && it.displayTotalCount > 0 }
    }
    val isRunning = execution.isRunning
    val isQueued = !isRunning && (execution.isQueued || execution.isSubmitting)

    BoxWithConstraints(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = if (centered) Alignment.Center else Alignment.CenterStart,
    ) {
        val count = days.size.coerceAtLeast(1)
        val cellSize = ((maxWidth - 6.dp - tileGap * (count - 1)) / count)
            .coerceIn(8.dp, maxCellSize)
        val stripWidth = cellSize * count + tileGap * (count - 1)

        Column(
            modifier = Modifier.width(stripWidth + 6.dp),
            horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Row(
                modifier = Modifier.padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(tileGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                days.forEach { cell ->
                    HeatmapSquareCell(
                        cell = cell,
                        isSelected = !cell.isFuture && cell.date == selectedDate,
                        isRunningToday = cell.isToday && isRunning,
                        isQueuedToday = cell.isToday && isQueued,
                        hasAccountAlertToday = cell.isToday && snapshot.hasAttention,
                        size = cellSize,
                        heatmap = heatmap,
                        dangerColor = semantics.danger,
                        warningColor = semantics.warning,
                        canvasRingColor = palette.canvas,
                        onElevatedSurface = false,
                        interactive = !cell.isFuture,
                        onClick = { onSelectCell(cell) },
                    )
                }
            }

            HeatmapInPlaceCaption(
                selectedCell = selectedCell,
                accountNamePrefix = null,
                defaultText = "近 14 天 · $activeDays14 天",
                accentColor = heatmap.accent,
                onOpenHistory = onOpenHistory,
                centered = centered,
                modifier = Modifier
                    .width(stripWidth)
                    .padding(horizontal = if (centered) 0.dp else 3.dp),
            )
        }
    }
}

/**
 * 紧凑 14 天只读迷你热力条（用于多账号管理面板）。
 */
@Composable
fun CompactAccount14DayStrip(
    days: List<HeatmapDayCell>,
    execution: AccountExecutionSnapshot = AccountExecutionSnapshot(accountId = ""),
    hasAttention: Boolean = false,
    heatmap: FlameHeatmapColors = FlameThemeTokens.heatmapColors,
    modifier: Modifier = Modifier,
    cellSize: Dp = 10.dp,
    gap: Dp = 3.dp,
    onElevatedSurface: Boolean = true,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val isRunning = execution.isRunning
    val isQueued = !isRunning && (execution.isQueued || execution.isSubmitting)

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        days.forEach { cell ->
            HeatmapSquareCell(
                cell = cell,
                isSelected = false,
                isRunningToday = cell.isToday && isRunning,
                isQueuedToday = cell.isToday && isQueued,
                hasAccountAlertToday = cell.isToday && hasAttention,
                size = cellSize,
                heatmap = heatmap,
                dangerColor = semantics.danger,
                warningColor = semantics.warning,
                canvasRingColor = palette.surfaceSubtle,
                onElevatedSurface = onElevatedSurface,
                interactive = false,
                onClick = {},
            )
        }
    }
}

/**
 * 静态示例热力条（供「外观与主题」实时预览卡片零 DB 依赖渲染，无 L0 描边）。
 */
@Composable
fun HeatmapSamplePreviewStrip(
    levels: List<Int>,
    heatmap: FlameHeatmapColors,
    highlightLastAsRunning: Boolean = true,
    cellSize: Dp = 11.dp,
    gap: Dp = 3.dp,
    modifier: Modifier = Modifier,
    onElevatedSurface: Boolean = true,
) {
    val radius = tileCornerRadius(cellSize)
    val shape = RoundedCornerShape(radius)
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        levels.forEachIndexed { idx, level ->
            val isRunning = highlightLastAsRunning && idx == levels.lastIndex
            Box(
                modifier = Modifier
                    .size(cellSize)
                    .drawBehind {
                        if (isRunning) {
                            val spread = 2.dp.toPx()
                            val cornerPx = radius.toPx()
                            drawRoundRect(
                                color = heatmap.ring,
                                topLeft = Offset(-spread, -spread),
                                size = Size(this.size.width + spread * 2f, this.size.height + spread * 2f),
                                cornerRadius = CornerRadius(cornerPx + spread * 0.6f, cornerPx + spread * 0.6f),
                            )
                        }
                    }
                    .clip(shape)
                    .background(
                        if (isRunning) {
                            heatmap.accent
                        } else {
                            heatmap.colorForLevel(level, onElevatedSurface = onElevatedSurface)
                        },
                    ),
            )
        }
    }
}

/**
 * 极简无描边色阶图例（仅用于「记录」页等分析视图，首页不展示）。
 */
@Composable
fun HeatmapLegendRow(
    heatmap: FlameHeatmapColors = FlameThemeTokens.heatmapColors,
    modifier: Modifier = Modifier,
    onElevatedSurface: Boolean = true,
) {
    val palette = FlameThemeTokens.palette
    val shape = RoundedCornerShape(2.2.dp)
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = "少",
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
            color = palette.inkTertiary,
        )
        for (level in heatmap.scale.indices) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(shape)
                    .background(heatmap.colorForLevel(level, onElevatedSurface = onElevatedSurface)),
            )
        }
        Text(
            text = "多",
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
            color = palette.inkTertiary,
        )
    }
}

/**
 * 0dp 跳动原地单行摘要：默认态显示轻提示，点选方格后原地切换为日期详情 + `记录 ›`。
 */
@Composable
private fun HeatmapInPlaceCaption(
    selectedCell: HeatmapDayCell?,
    accountNamePrefix: String?,
    defaultText: String,
    accentColor: Color,
    onOpenHistory: ((LocalDate) -> Unit)?,
    modifier: Modifier = Modifier,
    centered: Boolean = false,
    defaultTrailingLabel: String? = null,
    onDefaultTrailingClick: (() -> Unit)? = null,
) {
    val palette = FlameThemeTokens.palette
    val reducedMotion = rememberReducedMotion()
    val haptics = LocalHapticFeedback.current

    AnimatedContent(
        targetState = selectedCell,
        contentKey = { it?.dateIso ?: "default" },
        modifier = modifier.heightIn(min = 20.dp),
        transitionSpec = {
            if (reducedMotion) {
                EnterTransition.None togetherWith ExitTransition.None
            } else {
                fadeIn(tween(150, easing = FlameMotionSpec.easeOut)) togetherWith
                    fadeOut(tween(100, easing = FlameMotionSpec.easeOut))
            }
        },
        label = "heatmap_inplace_caption",
    ) { cell ->
        if (cell != null && !cell.isFuture) {
            val annotated = remember(cell, accountNamePrefix, palette.ink, palette.inkSecondary) {
                buildAnnotatedString {
                    withStyle(SpanStyle(color = palette.ink, fontWeight = FontWeight.SemiBold)) {
                        append(if (cell.isToday) "今日" else cell.shortDateLabel)
                    }
                    withStyle(SpanStyle(color = palette.inkSecondary)) {
                        if (!accountNamePrefix.isNullOrBlank()) {
                            append(" · ")
                            append(accountNamePrefix)
                        }
                        append(" · 本机 ")
                        append(cell.localEffectiveCount.toString())
                        if (cell.isToday && cell.officialLitOnlyCount > 0) {
                            append(" · 官方 ")
                            append(cell.officialLitOnlyCount.toString())
                        }
                        if (!cell.isToday && cell.localManualCount > 0) {
                            append(" · 单发 ")
                            append(cell.localManualCount.toString())
                        }
                        if (cell.failedCount > 0) {
                            append(" · 失败 ")
                            append(cell.failedCount.toString())
                        }
                        if (cell.unknownCount > 0) {
                            append(" · 待核对 ")
                            append(cell.unknownCount.toString())
                        }
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (centered) {
                    Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)
                } else {
                    Arrangement.SpaceBetween
                },
            ) {
                Text(
                    text = annotated,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.5.sp,
                        fontFeatureSettings = "tnum",
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (centered) Modifier.weight(1f, fill = false) else Modifier.weight(1f),
                )
                if (onOpenHistory != null) {
                    Spacer(modifier = Modifier.width(if (centered) 0.dp else 8.dp))
                    Text(
                        text = "记录 ›",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = accentColor,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(role = Role.Button) {
                                haptics.performFlameLightTick()
                                onOpenHistory(cell.date)
                            }
                            .padding(horizontal = 2.dp, vertical = 1.dp),
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (centered && defaultTrailingLabel == null) {
                    Arrangement.Center
                } else {
                    Arrangement.SpaceBetween
                },
            ) {
                Text(
                    text = defaultText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.5.sp,
                        fontFeatureSettings = "tnum",
                    ),
                    color = palette.inkTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!defaultTrailingLabel.isNullOrBlank() && onDefaultTrailingClick != null) {
                    Text(
                        text = defaultTrailingLabel,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = accentColor,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(role = Role.Button) {
                                haptics.performFlameLightTick()
                                onDefaultTrailingClick()
                            }
                            .padding(horizontal = 2.dp, vertical = 1.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun HeatmapSquareCell(
    cell: HeatmapDayCell,
    isSelected: Boolean,
    isRunningToday: Boolean,
    isQueuedToday: Boolean,
    hasAccountAlertToday: Boolean,
    size: Dp,
    heatmap: FlameHeatmapColors,
    dangerColor: Color,
    warningColor: Color,
    canvasRingColor: Color,
    onElevatedSurface: Boolean,
    interactive: Boolean,
    onClick: () -> Unit,
) {
    if (cell.isFuture) {
        // 真实 GitHub 尾周风格：未来日期自然留白，零虚线铁丝框
        Spacer(modifier = Modifier.size(size))
        return
    }

    val isDark = FlameThemeTokens.isDark
    val haptics = LocalHapticFeedback.current
    val pulse = rememberPulseProgress(isRunningToday)
    val radius = tileCornerRadius(size)
    val shape = RoundedCornerShape(radius)

    val showCenterDangerDot = !cell.isToday &&
        (cell.unknownCount > 0 || (cell.localEffectiveCount == 0 && cell.failedCount > 0))
    val showTodayAlertPip = cell.isToday && (hasAccountAlertToday || cell.unknownCount > 0)
    val todayPipColor = if (cell.unknownCount > 0) dangerColor else warningColor

    val fillColor = when {
        isRunningToday -> heatmap.accent
        isQueuedToday -> heatmap.colorForLevel(1, onElevatedSurface = onElevatedSurface)
        else -> heatmap.colorForLevel(cell.level, onElevatedSurface = onElevatedSurface)
    }
    val showPeakGlow = isDark && !isRunningToday && !isSelected && cell.level >= 3

    val clickModifier = if (interactive) {
        Modifier
            .clickable(
                interactionSource = remember(cell.dateIso) { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = {
                    haptics.performFlameLightTick()
                    onClick()
                },
            )
            .semantics {
                contentDescription = "${if (cell.isToday) "今日" else cell.shortDateLabel}，完成 ${cell.displayTotalCount} 位"
            }
    } else {
        Modifier
    }

    Box(
        modifier = Modifier
            .size(size)
            .then(clickModifier)
            .drawBehind {
                val cornerPx = radius.toPx()
                if (isRunningToday) {
                    val spread = (1.5.dp + 2.2.dp * pulse).toPx()
                    drawRoundRect(
                        color = heatmap.ring.copy(alpha = heatmap.ring.alpha * (0.4f + 0.6f * pulse)),
                        topLeft = Offset(-spread, -spread),
                        size = Size(this.size.width + spread * 2f, this.size.height + spread * 2f),
                        cornerRadius = CornerRadius(cornerPx + spread * 0.55f, cornerPx + spread * 0.55f),
                    )
                } else if (showPeakGlow) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(heatmap.glow, Color.Transparent),
                            center = center,
                            radius = this.size.maxDimension * 0.92f,
                        ),
                        radius = this.size.maxDimension * 0.92f,
                        center = center,
                    )
                }

                if (isSelected) {
                    val gapPx = 1.4.dp.toPx()
                    val strokePx = 1.4.dp.toPx()
                    val outerOffset = gapPx + strokePx / 2f
                    drawRoundRect(
                        color = canvasRingColor,
                        topLeft = Offset(-gapPx, -gapPx),
                        size = Size(this.size.width + gapPx * 2f, this.size.height + gapPx * 2f),
                        cornerRadius = CornerRadius(cornerPx + gapPx * 0.55f, cornerPx + gapPx * 0.55f),
                    )
                    drawRoundRect(
                        color = heatmap.selectedRing,
                        topLeft = Offset(-outerOffset, -outerOffset),
                        size = Size(this.size.width + outerOffset * 2f, this.size.height + outerOffset * 2f),
                        cornerRadius = CornerRadius(cornerPx + outerOffset * 0.55f, cornerPx + outerOffset * 0.55f),
                        style = Stroke(width = strokePx),
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(shape)
                .background(fillColor),
        )

        if (showCenterDangerDot) {
            val dotSize = (size * 0.28f).coerceIn(3.dp, 5.dp)
            Box(
                modifier = Modifier
                    .size(dotSize)
                    .clip(CircleShape)
                    .background(dangerColor.copy(alpha = 0.85f)),
            )
        }

        if (showTodayAlertPip) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 1.dp, y = (-1).dp)
                    .size(4.2.dp)
                    .clip(CircleShape)
                    .background(todayPipColor)
                    .border(0.7.dp, canvasRingColor, CircleShape),
            )
        }
    }
}
