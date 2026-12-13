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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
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
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.liquidCrystalSurface
import java.time.LocalDate
import kotlin.math.ceil
import kotlin.math.roundToInt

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
 * 单 `Canvas` 像素级等宽热力图渲染引擎：
 * - 零子组件膨胀（84 格仅 1 个 `Canvas` 节点）；
 * - 严格按 [HeatmapGridPixelMetrics] 整数像素尺寸布局，在任意屏幕密度（含 `density = 2.25`）下每列宽度 0px 偏差；
 * - 完整保留 L0–L3 色阶、深色 L3 柔光、今日运行态呼吸光环、选中/滑扫双环、异常中心点、今日右上角告警点与未来日留白；
 * - 支持点击选中与手指横向滑扫实时预览每日数据（与外层垂直滚动无冲突，滑过新日期触发轻触觉反馈）。
 */
@Composable
private fun HeatmapGridCanvas(
    columnsData: List<List<HeatmapDayCell>>,
    metrics: HeatmapGridPixelMetrics,
    highlightedDate: LocalDate?,
    isScrubbing: Boolean,
    isRunning: Boolean,
    isQueued: Boolean,
    hasAccountAlertToday: Boolean,
    heatmap: FlameHeatmapColors,
    dangerColor: Color,
    warningColor: Color,
    canvasRingColor: Color,
    onElevatedSurface: Boolean,
    interactive: Boolean,
    enableScrubPreview: Boolean,
    accessibilityLabel: String,
    accessibilityState: String,
    onTapCell: (HeatmapDayCell) -> Unit,
    onScrubCell: (HeatmapDayCell) -> Unit = {},
    onScrubFinish: (HeatmapDayCell?) -> Unit = {},
    onScrubCancel: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val isDark = FlameThemeTokens.isDark
    val haptics = LocalHapticFeedback.current
    val hasRunningToday = isRunning && remember(columnsData) {
        columnsData.any { col -> col.any { !it.isFuture && it.isToday } }
    }
    val pulse = rememberPulseProgress(hasRunningToday)

    val latestColumns by rememberUpdatedState(columnsData)
    val latestMetrics by rememberUpdatedState(metrics)
    val latestOnTap by rememberUpdatedState(onTapCell)
    val latestOnScrub by rememberUpdatedState(onScrubCell)
    val latestOnScrubFinish by rememberUpdatedState(onScrubFinish)
    val latestOnScrubCancel by rememberUpdatedState(onScrubCancel)

    fun cellAtCoord(coord: HeatmapCellCoord?): HeatmapDayCell? {
        if (coord == null) return null
        val col = latestColumns.getOrNull(coord.col) ?: return null
        val cell = col.getOrNull(coord.row) ?: return null
        return cell.takeUnless { it.isFuture }
    }

    val tapModifier = if (interactive) {
        Modifier.pointerInput(interactive) {
            detectTapGestures { offset ->
                val hit = cellAtCoord(latestMetrics.hitTest(offset.x, offset.y, clampForScrub = false))
                if (hit != null) {
                    haptics.performFlameLightTick()
                    latestOnTap(hit)
                }
            }
        }
    } else {
        Modifier
    }

    val selectableCells = remember(columnsData) {
        columnsData.asSequence().flatten().filterNot { it.isFuture }.sortedBy { it.date }.toList()
    }
    val latestSelectableCells by rememberUpdatedState(selectableCells)
    val latestHighlightedDate by rememberUpdatedState(highlightedDate)

    fun stepDateSelection(delta: Int): Boolean {
        val cells = latestSelectableCells
        if (cells.isEmpty()) return false
        val currentIdx = latestHighlightedDate?.let { date -> cells.indexOfFirst { it.date == date } } ?: -1
        val target = stepSelectableHeatmapItem(cells, currentIdx, delta) ?: return false
        if (target.date == latestHighlightedDate) return false
        haptics.performFlameLightTick()
        latestOnTap(target)
        return true
    }

    fun selectTodayOrLatest(): Boolean {
        val cells = latestSelectableCells
        if (cells.isEmpty()) return false
        val target = cells.firstOrNull { it.isToday } ?: cells.last()
        haptics.performFlameLightTick()
        latestOnTap(target)
        return true
    }

    val scrubModifier = if (interactive && enableScrubPreview) {
        Modifier.pointerInput(interactive, enableScrubPreview) {
            val slop = viewConfiguration.touchSlop
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val pointerId = down.id
                var totalDx = 0f
                var totalDy = 0f
                var decision = HeatmapDragDecision.UNDECIDED
                var lastScrubbed: HeatmapDayCell? = null
                var finished = false

                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        val releaseOutcome = evaluateHeatmapPointerRelease(
                            pressed = change.pressed,
                            isConsumed = change.isConsumed,
                        )
                        if (releaseOutcome != HeatmapPointerRelease.STILL_PRESSED) {
                            if (decision == HeatmapDragDecision.CLAIM_HORIZONTAL_SCRUB &&
                                releaseOutcome == HeatmapPointerRelease.COMMIT_RELEASE &&
                                change.changedToUp()
                            ) {
                                change.consume()
                                finished = true
                                latestOnScrubFinish(lastScrubbed)
                            }
                            break
                        }
                        if (change.isConsumed && decision != HeatmapDragDecision.CLAIM_HORIZONTAL_SCRUB) {
                            break
                        }
                        val delta = change.positionChange()
                        totalDx += delta.x
                        totalDy += delta.y

                        if (decision == HeatmapDragDecision.UNDECIDED) {
                            decision = evaluateHeatmapDragDirection(totalDx, totalDy, slop)
                            if (decision == HeatmapDragDecision.YIELD_VERTICAL_SCROLL) {
                                break
                            }
                            if (decision == HeatmapDragDecision.CLAIM_HORIZONTAL_SCRUB) {
                                change.consume()
                                val hit = cellAtCoord(
                                    latestMetrics.hitTest(change.position.x, change.position.y, clampForScrub = true),
                                )
                                if (hit != null) {
                                    lastScrubbed = hit
                                    haptics.performFlameLightTick()
                                    latestOnScrub(hit)
                                }
                            }
                        } else if (decision == HeatmapDragDecision.CLAIM_HORIZONTAL_SCRUB) {
                            change.consume()
                            val hit = cellAtCoord(
                                latestMetrics.hitTest(change.position.x, change.position.y, clampForScrub = true),
                            )
                            if (hit != null && hit.date != lastScrubbed?.date) {
                                lastScrubbed = hit
                                haptics.performFlameLightTick()
                                latestOnScrub(hit)
                            }
                        }
                    }
                } finally {
                    if (decision == HeatmapDragDecision.CLAIM_HORIZONTAL_SCRUB && !finished) {
                        latestOnScrubCancel()
                    }
                }
            }
        }
    } else {
        Modifier
    }

    val keyboardModifier = if (interactive) {
        Modifier
            .focusable()
            .onKeyEvent { keyEvent ->
                if (keyEvent.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (keyEvent.key) {
                    Key.DirectionLeft -> stepDateSelection(-1)
                    Key.DirectionRight -> stepDateSelection(1)
                    Key.Enter, Key.Spacebar -> selectTodayOrLatest()
                    else -> false
                }
            }
    } else {
        Modifier
    }

    Canvas(
        modifier = modifier
            .layout { measurable, _ ->
                val fixed = Constraints.fixed(
                    width = metrics.canvasWidthPx.coerceAtLeast(1),
                    height = metrics.canvasHeightPx.coerceAtLeast(1),
                )
                val placeable = measurable.measure(fixed)
                layout(placeable.width, placeable.height) {
                    placeable.place(0, 0)
                }
            }
            .then(keyboardModifier)
            .then(tapModifier)
            .then(scrubModifier)
            .semantics {
                if (interactive) {
                    role = Role.Button
                    onClick(label = "查看日期摘要") { selectTodayOrLatest() }
                    customActions = listOf(
                        CustomAccessibilityAction("查看前一天") { stepDateSelection(-1) },
                        CustomAccessibilityAction("查看后一天") { stepDateSelection(1) },
                        CustomAccessibilityAction("查看今天") { selectTodayOrLatest() },
                    )
                }
                contentDescription = accessibilityLabel
                if (accessibilityState.isNotEmpty()) {
                    stateDescription = accessibilityState
                }
            },
    ) {
        val cellSizeF = metrics.cellPx.toFloat()
        val tileSize = Size(cellSizeF, cellSizeF)
        val cornerPx = (cellSizeF * 0.22f).coerceIn(2.dp.toPx(), 5.dp.toPx())
        val tileCorner = CornerRadius(cornerPx, cornerPx)

        val ringGapPx = 1.4.dp.toPx()
        val ringStrokePx = (if (isScrubbing) 1.65.dp else 1.4.dp).toPx()
        val runningBaseSpreadPx = 1.5.dp.toPx()
        val runningPulseSpreadPx = 2.2.dp.toPx()
        val dangerDotRadiusPx = ((cellSizeF * 0.28f).coerceIn(3.dp.toPx(), 5.dp.toPx())) * 0.5f
        val alertPipRadiusPx = 2.1.dp.toPx()
        val alertPipBorderPx = 0.7.dp.toPx()
        val alertPipOffsetPx = 1.dp.toPx()

        // Pass 1：运行态呼吸光环 & 深色模式 L3 峰值柔光（位于色块下方，永不遮挡邻格）
        for (colIdx in columnsData.indices) {
            val weekCol = columnsData[colIdx]
            val left = metrics.cellLeftPx(colIdx).toFloat()
            for (rowIdx in weekCol.indices) {
                val cell = weekCol[rowIdx]
                if (cell.isFuture) continue
                val top = metrics.cellTopPx(rowIdx).toFloat()
                val isSelected = cell.date == highlightedDate
                val isRunningToday = cell.isToday && isRunning
                val showPeakGlow = isDark && !isRunningToday && !isSelected && cell.level >= 3

                if (isRunningToday) {
                    val spread = runningBaseSpreadPx + runningPulseSpreadPx * pulse
                    drawRoundRect(
                        color = heatmap.ring.copy(alpha = heatmap.ring.alpha * (0.4f + 0.6f * pulse)),
                        topLeft = Offset(left - spread, top - spread),
                        size = Size(cellSizeF + spread * 2f, cellSizeF + spread * 2f),
                        cornerRadius = CornerRadius(cornerPx + spread * 0.55f, cornerPx + spread * 0.55f),
                    )
                } else if (showPeakGlow) {
                    val center = Offset(left + cellSizeF * 0.5f, top + cellSizeF * 0.5f)
                    val radius = cellSizeF * 0.92f
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(heatmap.glow, Color.Transparent),
                            center = center,
                            radius = radius,
                        ),
                        radius = radius,
                        center = center,
                    )
                }
            }
        }

        // Pass 2：严格整数像素等宽等高方格色块填充
        for (colIdx in columnsData.indices) {
            val weekCol = columnsData[colIdx]
            val left = metrics.cellLeftPx(colIdx).toFloat()
            for (rowIdx in weekCol.indices) {
                val cell = weekCol[rowIdx]
                if (cell.isFuture) continue
                val top = metrics.cellTopPx(rowIdx).toFloat()
                val isRunningToday = cell.isToday && isRunning
                val isQueuedToday = cell.isToday && isQueued
                val fillColor = when {
                    isRunningToday -> heatmap.accent
                    isQueuedToday -> heatmap.colorForLevel(1, onElevatedSurface = onElevatedSurface)
                    else -> heatmap.colorForLevel(cell.level, onElevatedSurface = onElevatedSurface)
                }
                drawRoundRect(
                    color = fillColor,
                    topLeft = Offset(left, top),
                    size = tileSize,
                    cornerRadius = tileCorner,
                )
            }
        }

        // Pass 3：前景指示器（异常中心点、今日右上角告警点）与选中/滑扫双环
        for (colIdx in columnsData.indices) {
            val weekCol = columnsData[colIdx]
            val left = metrics.cellLeftPx(colIdx).toFloat()
            for (rowIdx in weekCol.indices) {
                val cell = weekCol[rowIdx]
                if (cell.isFuture) continue
                val top = metrics.cellTopPx(rowIdx).toFloat()

                val showCenterDangerDot = !cell.isToday &&
                    (cell.unknownCount > 0 || (cell.localEffectiveCount == 0 && cell.failedCount > 0))
                if (showCenterDangerDot) {
                    drawCircle(
                        color = dangerColor.copy(alpha = 0.85f),
                        radius = dangerDotRadiusPx,
                        center = Offset(left + cellSizeF * 0.5f, top + cellSizeF * 0.5f),
                    )
                }

                val showTodayAlertPip = cell.isToday && (hasAccountAlertToday || cell.unknownCount > 0)
                if (showTodayAlertPip) {
                    val todayPipColor = if (cell.unknownCount > 0) dangerColor else warningColor
                    val pipCenter = Offset(
                        x = left + cellSizeF + alertPipOffsetPx - alertPipRadiusPx,
                        y = top - alertPipOffsetPx + alertPipRadiusPx,
                    )
                    drawCircle(
                        color = canvasRingColor,
                        radius = alertPipRadiusPx + alertPipBorderPx,
                        center = pipCenter,
                    )
                    drawCircle(
                        color = todayPipColor,
                        radius = alertPipRadiusPx,
                        center = pipCenter,
                    )
                }

                if (cell.date == highlightedDate) {
                    val gapMid = ringGapPx * 0.5f
                    drawRoundRect(
                        color = canvasRingColor,
                        topLeft = Offset(left - gapMid, top - gapMid),
                        size = Size(cellSizeF + gapMid * 2f, cellSizeF + gapMid * 2f),
                        cornerRadius = CornerRadius(cornerPx + gapMid * 0.55f, cornerPx + gapMid * 0.55f),
                        style = Stroke(width = ringGapPx),
                    )
                    val outerMid = ringGapPx + ringStrokePx * 0.5f
                    drawRoundRect(
                        color = heatmap.selectedRing,
                        topLeft = Offset(left - outerMid, top - outerMid),
                        size = Size(cellSizeF + outerMid * 2f, cellSizeF + outerMid * 2f),
                        cornerRadius = CornerRadius(cornerPx + outerMid * 0.55f, cornerPx + outerMid * 0.55f),
                        style = Stroke(width = ringStrokePx),
                    )
                }
            }
        }
    }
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
 * 方案 A · 无框草坪（首页默认 `frameless = true`）& 记录页复用的 `7×12` ISO 自然周单 Canvas 热力图：
 * - 严格整数像素几何计算（`cellPx` 与 `gapPx` 均为整数，12 列 0px 宽差）；
 * - 单 `Canvas` 渲染 84 格并支持点击 + 手指横向滑扫实时预览每日数据；
 * - 0dp 跳动原地摘要。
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
    val density = LocalDensity.current
    val weeks = snapshot.weeksGrid
    if (weeks.isEmpty()) return

    var scrubbingCell by remember(snapshot.accountId) { mutableStateOf<HeatmapDayCell?>(null) }

    val selectedCell = remember(weeks, selectedDate) {
        if (selectedDate == null) {
            null
        } else {
            weeks.asSequence().flatten().firstOrNull { !it.isFuture && it.date == selectedDate }
        }
    }
    val inspectedCell = scrubbingCell ?: selectedCell
    val highlightedDate = inspectedCell?.date
    val isRunning = execution.isRunning
    val isQueued = !isRunning && (execution.isQueued || execution.isSubmitting)

    val accessibilityLabel = buildString {
        append("$caption 续火热力图，共 ${snapshot.activeDaysInGrid} 天点亮")
        append("，支持点击或横向滑动预览每日数据")
    }
    val accessibilityState = inspectedCell?.let { cell ->
        "${if (cell.isToday) "今日" else cell.shortDateLabel}，完成 ${cell.displayTotalCount} 位"
    }.orEmpty()

    val commitScrubSelection: (HeatmapDayCell?) -> Unit = { committed ->
        scrubbingCell = null
        if (committed != null && committed.date != selectedDate) {
            onSelectCell(committed)
        }
    }

    if (frameless) {
        val isDark = FlameThemeTokens.isDark
        val cardShape = RoundedCornerShape(24.dp)
        val cardHPad = if (compact) 14.dp else 18.dp
        val cardVPad = if (compact) 13.dp else 16.dp
        BoxWithConstraints(
            modifier = modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            val weekCount = weeks.size.coerceAtLeast(1)
            val rowCount = weeks.firstOrNull()?.size?.coerceAtLeast(1) ?: 7
            val edgePaddingPx = with(density) { ceil(3.5.dp.toPx()).toInt() }
            val cardHPadPx = with(density) { cardHPad.roundToPx() }
            val preferredGapPx = with(density) { (tileGap ?: 5.dp).toPx().roundToInt().coerceAtLeast(1) }
            val minCellPx = with(density) { 8.dp.toPx().roundToInt().coerceAtLeast(1) }
            val maxCellPx = with(density) { (maxCellSize ?: 21.dp).toPx().roundToInt().coerceAtLeast(minCellPx) }

            val boundedHeightPx = if (constraints.hasBoundedHeight && maxHeight < 480.dp) {
                val captionAllowancePx = with(density) { (if (showInspector) 34.dp else 0.dp).roundToPx() + cardVPad.roundToPx() * 2 }
                (constraints.maxHeight - captionAllowancePx).coerceAtLeast(rowCount + edgePaddingPx * 2)
            } else {
                null
            }

            val metrics = computeHeatmapGridPixelMetrics(
                availableWidthPx = (constraints.maxWidth - cardHPadPx * 2).coerceAtLeast(weekCount + edgePaddingPx * 2),
                availableHeightPx = boundedHeightPx,
                columns = weekCount,
                rows = rowCount,
                preferredGapPx = preferredGapPx,
                minCellPx = minCellPx,
                maxCellPx = maxCellPx,
                edgePaddingPx = edgePaddingPx,
            )
            val gridWidthDp = with(density) { metrics.gridWidthPx.toDp() }
            val canvasWidthDp = with(density) { metrics.canvasWidthPx.toDp() }
            val captionGap = if (compact) 11.dp else 10.dp

            Column(
                modifier = Modifier
                    .liquidCrystalSurface(
                        shape = cardShape,
                        isDark = isDark,
                        baseColor = if (isDark) Color(0xFF10131A) else Color(0xFFFFFFFF),
                        elevated = false,
                        shadowElevation = if (isDark) 0.dp else 6.dp,
                    )
                    .padding(horizontal = cardHPad, vertical = cardVPad),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (showInspector && captionAbove) {
                    HeatmapInPlaceCaption(
                        selectedCell = inspectedCell,
                        accountNamePrefix = null,
                        defaultText = "$caption · ${snapshot.activeDaysInGrid} 天点亮",
                        accentColor = heatmapColors.accent,
                        onOpenHistory = onOpenHistory,
                        modifier = Modifier
                            .width(gridWidthDp)
                            .padding(bottom = captionGap),
                    )
                }

                Box(modifier = Modifier.width(canvasWidthDp)) {
                    HeatmapGridCanvas(
                        columnsData = weeks,
                        metrics = metrics,
                        highlightedDate = highlightedDate,
                        isScrubbing = scrubbingCell != null,
                        isRunning = isRunning,
                        isQueued = isQueued,
                        hasAccountAlertToday = snapshot.hasAttention,
                        heatmap = heatmapColors,
                        dangerColor = semantics.danger,
                        warningColor = semantics.warning,
                        canvasRingColor = if (isDark) Color(0xFF10131A) else Color.White,
                        onElevatedSurface = true,
                        interactive = true,
                        enableScrubPreview = true,
                        accessibilityLabel = accessibilityLabel,
                        accessibilityState = accessibilityState,
                        onTapCell = { cell ->
                            scrubbingCell = null
                            onSelectCell(cell)
                        },
                        onScrubCell = { cell -> scrubbingCell = cell },
                        onScrubFinish = commitScrubSelection,
                        onScrubCancel = { scrubbingCell = null },
                    )
                }

                if (showInspector && !captionAbove) {
                    HeatmapInPlaceCaption(
                        selectedCell = inspectedCell,
                        accountNamePrefix = null,
                        defaultText = "$caption · ${snapshot.activeDaysInGrid} 天点亮",
                        accentColor = heatmapColors.accent,
                        onOpenHistory = onOpenHistory,
                        modifier = Modifier
                            .width(gridWidthDp)
                            .padding(top = captionGap),
                    )
                }
            }
        }
        return
    }

    // 记录页带轻卡片容器形态（单 Canvas 整数像素等宽 + 周轴精确行中心对齐 + 滑扫预览）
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

        val isDark = FlameThemeTokens.isDark
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .liquidCrystalSurface(
                    shape = RoundedCornerShape(22.dp),
                    isDark = isDark,
                    baseColor = palette.surface,
                    elevated = false,
                    shadowElevation = if (isDark) 0.dp else 4.dp,
                )
                .padding(
                    horizontal = if (compact) 12.dp else 14.dp,
                    vertical = if (compact) 10.dp else 13.dp,
                ),
            contentAlignment = Alignment.Center,
        ) {
                val weekCount = weeks.size.coerceAtLeast(1)
                val rowCount = weeks.firstOrNull()?.size?.coerceAtLeast(1) ?: 7
                val labelColumnWidth = 14.dp
                val labelGap = if (compact) 6.dp else 7.dp
                val labelColumnWidthPx = with(density) { labelColumnWidth.roundToPx() }
                val labelGapPx = with(density) { labelGap.roundToPx() }
                val edgePaddingPx = with(density) { ceil(3.5.dp.toPx()).toInt() }
                val preferredGapPx = with(density) {
                    (tileGap ?: if (compact) 3.5.dp else 4.5.dp).toPx().roundToInt().coerceAtLeast(1)
                }
                val minCellPx = with(density) { 8.dp.toPx().roundToInt().coerceAtLeast(1) }
                val maxCellPx = with(density) {
                    (maxCellSize ?: if (compact) 15.dp else 21.dp).toPx().roundToInt().coerceAtLeast(minCellPx)
                }

                val availableForGridPx = (constraints.maxWidth - labelColumnWidthPx - labelGapPx)
                    .coerceAtLeast(weekCount + edgePaddingPx * 2)

                val metrics = computeHeatmapGridPixelMetrics(
                    availableWidthPx = availableForGridPx,
                    columns = weekCount,
                    rows = rowCount,
                    preferredGapPx = preferredGapPx,
                    minCellPx = minCellPx,
                    maxCellPx = maxCellPx,
                    edgePaddingPx = edgePaddingPx,
                )

                val cellHeightDp = with(density) { metrics.cellPx.toDp() }
                val rowGapDp = with(density) { metrics.gapPx.toDp() }
                val edgePadDp = with(density) { metrics.edgePaddingPx.toDp() }
                val totalContentWidthDp = with(density) {
                    (labelColumnWidthPx + labelGapPx + metrics.canvasWidthPx).toDp()
                }
                val captionWidthDp = with(density) {
                    (labelColumnWidthPx + labelGapPx + metrics.gridWidthPx).toDp()
                }

                Column(
                    modifier = Modifier.width(totalContentWidthDp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(labelGap),
                    ) {
                        Column(
                            modifier = Modifier
                                .width(labelColumnWidth)
                                .padding(vertical = edgePadDp),
                            verticalArrangement = Arrangement.spacedBy(rowGapDp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            ISO_DAY_LABELS.forEach { dayLabel ->
                                Box(
                                    modifier = Modifier.height(cellHeightDp),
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

                        HeatmapGridCanvas(
                            columnsData = weeks,
                            metrics = metrics,
                            highlightedDate = highlightedDate,
                            isScrubbing = scrubbingCell != null,
                            isRunning = isRunning,
                            isQueued = isQueued,
                            hasAccountAlertToday = snapshot.hasAttention,
                            heatmap = heatmapColors,
                            dangerColor = semantics.danger,
                            warningColor = semantics.warning,
                            canvasRingColor = palette.surface,
                            onElevatedSurface = true,
                            interactive = true,
                            enableScrubPreview = true,
                            accessibilityLabel = accessibilityLabel,
                            accessibilityState = accessibilityState,
                            onTapCell = { cell ->
                                scrubbingCell = null
                                onSelectCell(cell)
                            },
                            onScrubCell = { cell -> scrubbingCell = cell },
                            onScrubFinish = commitScrubSelection,
                            onScrubCancel = { scrubbingCell = null },
                        )
                    }

                    if (showInspector) {
                        HeatmapInPlaceCaption(
                            selectedCell = inspectedCell,
                            accountNamePrefix = null,
                            defaultText = "点选或横滑方格按日期筛选",
                            accentColor = heatmapColors.accent,
                            onOpenHistory = onOpenHistory,
                            modifier = Modifier
                                .width(captionWidthDp)
                                .padding(top = 9.dp),
                        )
                    }
                }
            }
        }
    }

/**
 * 方案 B · 多号丝带：多账号近 14 天无框横条直切热力带（2+ 账号），同样使用整数像素单 Canvas 渲染与滑扫预览。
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
    val density = LocalDensity.current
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

    var scrubbingPair by remember(activeAccountId) { mutableStateOf<Pair<String, HeatmapDayCell>?>(null) }

    val inspectedPair = remember(snapshots, selectedCellPair, scrubbingPair, activeAccountId) {
        val activeScrub = scrubbingPair
        if (activeScrub != null && activeScrub.first == activeAccountId) {
            val snap = snapshots.firstOrNull { it.accountId == activeAccountId }
            if (snap != null) return@remember snap.displayName to activeScrub.second
        }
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
                                        scrubbingPair = null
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
                            val edgePaddingPx = with(density) { ceil(3.dp.toPx()).toInt() }
                            val preferredGapPx = with(density) {
                                (tileGap ?: if (compact) 4.dp else 3.5.dp).toPx().roundToInt().coerceAtLeast(1)
                            }
                            val minCellPx = with(density) { 7.5.dp.toPx().roundToInt().coerceAtLeast(1) }
                            val maxCellPx = with(density) {
                                (maxCellSize ?: if (compact) 16.dp else 14.5.dp).toPx().roundToInt().coerceAtLeast(minCellPx)
                            }
                            val metrics = computeHeatmapGridPixelMetrics(
                                availableWidthPx = constraints.maxWidth,
                                columns = count,
                                rows = 1,
                                preferredGapPx = preferredGapPx,
                                minCellPx = minCellPx,
                                maxCellPx = maxCellPx,
                                edgePaddingPx = edgePaddingPx,
                            )
                            val ribbonColumns = remember(days) { days.map { listOf(it) } }
                            val highlightedDate = when {
                                isActive && scrubbingPair?.first == snap.accountId -> scrubbingPair?.second?.date
                                isActive && selectedCellPair?.first == snap.accountId -> selectedCellPair.second
                                else -> null
                            }

                            val activeAccessibilityCell = if (isActive) {
                                days.firstOrNull { it.date == highlightedDate }
                                    ?: days.lastOrNull { it.isToday }
                                    ?: days.lastOrNull()
                            } else {
                                null
                            }
                            val ribbonAccessibilityState = activeAccessibilityCell?.let { cell ->
                                "${if (cell.isToday) "今日" else cell.shortDateLabel}，完成 ${cell.displayTotalCount} 位"
                            }.orEmpty()

                            HeatmapGridCanvas(
                                columnsData = ribbonColumns,
                                metrics = metrics,
                                highlightedDate = highlightedDate,
                                isScrubbing = isActive && scrubbingPair?.first == snap.accountId,
                                isRunning = isRunning,
                                isQueued = isQueued,
                                hasAccountAlertToday = snap.hasAttention,
                                heatmap = heatmap,
                                dangerColor = semantics.danger,
                                warningColor = semantics.warning,
                                canvasRingColor = if (isActive) activeRowCompositeRing else palette.canvas,
                                onElevatedSurface = false,
                                interactive = isActive,
                                enableScrubPreview = isActive,
                                accessibilityLabel = "${snap.displayName} 近 14 天热力带",
                                accessibilityState = ribbonAccessibilityState,
                                onTapCell = { cell ->
                                    scrubbingPair = null
                                    onSelectCell(snap.accountId, cell)
                                },
                                onScrubCell = { cell -> scrubbingPair = snap.accountId to cell },
                                onScrubFinish = { committed ->
                                    scrubbingPair = null
                                    if (committed != null &&
                                        (selectedCellPair?.first != snap.accountId || selectedCellPair.second != committed.date)
                                    ) {
                                        onSelectCell(snap.accountId, committed)
                                    }
                                },
                                onScrubCancel = { scrubbingPair = null },
                            )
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
 * 方案 C · 单行焰迹：大数字下方的单条 1×14 整数像素单 Canvas 无框方格丝带 + 滑扫预览。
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
    val density = LocalDensity.current
    val days = snapshot.recent14Days
    if (days.isEmpty()) return

    var scrubbingCell by remember(snapshot.accountId) { mutableStateOf<HeatmapDayCell?>(null) }

    val selectedCell = remember(days, selectedDate) {
        if (selectedDate == null) null else days.firstOrNull { !it.isFuture && it.date == selectedDate }
    }
    val inspectedCell = scrubbingCell ?: selectedCell
    val activeDays14 = remember(days) {
        days.count { !it.isFuture && it.displayTotalCount > 0 }
    }
    val isRunning = execution.isRunning
    val isQueued = !isRunning && (execution.isQueued || execution.isSubmitting)
    val ribbonColumns = remember(days) { days.map { listOf(it) } }

    BoxWithConstraints(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = if (centered) Alignment.Center else Alignment.CenterStart,
    ) {
        val count = days.size.coerceAtLeast(1)
        val edgePaddingPx = with(density) { ceil(3.dp.toPx()).toInt() }
        val preferredGapPx = with(density) { tileGap.toPx().roundToInt().coerceAtLeast(1) }
        val minCellPx = with(density) { 8.dp.toPx().roundToInt().coerceAtLeast(1) }
        val maxCellPx = with(density) { maxCellSize.toPx().roundToInt().coerceAtLeast(minCellPx) }

        val metrics = computeHeatmapGridPixelMetrics(
            availableWidthPx = constraints.maxWidth,
            columns = count,
            rows = 1,
            preferredGapPx = preferredGapPx,
            minCellPx = minCellPx,
            maxCellPx = maxCellPx,
            edgePaddingPx = edgePaddingPx,
        )
        val stripWidthDp = with(density) { metrics.gridWidthPx.toDp() }
        val canvasWidthDp = with(density) { metrics.canvasWidthPx.toDp() }
        val edgePadDp = with(density) { metrics.edgePaddingPx.toDp() }

        Column(
            modifier = Modifier.width(canvasWidthDp),
            horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            HeatmapGridCanvas(
                columnsData = ribbonColumns,
                metrics = metrics,
                highlightedDate = inspectedCell?.date,
                isScrubbing = scrubbingCell != null,
                isRunning = isRunning,
                isQueued = isQueued,
                hasAccountAlertToday = snapshot.hasAttention,
                heatmap = heatmap,
                dangerColor = semantics.danger,
                warningColor = semantics.warning,
                canvasRingColor = palette.canvas,
                onElevatedSurface = false,
                interactive = true,
                enableScrubPreview = true,
                accessibilityLabel = "近 14 天续火丝带，共 $activeDays14 天点亮，支持点击或横向滑动预览",
                accessibilityState = inspectedCell?.let {
                    "${if (it.isToday) "今日" else it.shortDateLabel}，完成 ${it.displayTotalCount} 位"
                }.orEmpty(),
                onTapCell = { cell ->
                    scrubbingCell = null
                    onSelectCell(cell)
                },
                onScrubCell = { cell -> scrubbingCell = cell },
                onScrubFinish = { committed ->
                    scrubbingCell = null
                    if (committed != null && committed.date != selectedDate) {
                        onSelectCell(committed)
                    }
                },
                onScrubCancel = { scrubbingCell = null },
            )

            HeatmapInPlaceCaption(
                selectedCell = inspectedCell,
                accountNamePrefix = null,
                defaultText = "近 14 天 · $activeDays14 天",
                accentColor = heatmap.accent,
                onOpenHistory = onOpenHistory,
                centered = centered,
                modifier = Modifier
                    .width(stripWidthDp)
                    .padding(horizontal = if (centered) 0.dp else edgePadDp),
            )
        }
    }
}

/**
 * 紧凑 14 天只读迷你热力条（用于多账号管理面板，同样使用单 Canvas 整数像素无裁切渲染）。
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
    if (days.isEmpty()) return
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val density = LocalDensity.current
    val isRunning = execution.isRunning
    val isQueued = !isRunning && (execution.isQueued || execution.isSubmitting)
    val ribbonColumns = remember(days) { days.map { listOf(it) } }

    val cellPx = with(density) { cellSize.toPx().roundToInt().coerceAtLeast(1) }
    val gapPx = with(density) { gap.toPx().roundToInt().coerceAtLeast(1) }
    val edgePadPx = with(density) { ceil(2.5.dp.toPx()).toInt() }
    val metrics = HeatmapGridPixelMetrics(
        columns = days.size,
        rows = 1,
        cellPx = cellPx,
        gapPx = gapPx,
        edgePaddingPx = edgePadPx,
    )

    HeatmapGridCanvas(
        columnsData = ribbonColumns,
        metrics = metrics,
        highlightedDate = null,
        isScrubbing = false,
        isRunning = isRunning,
        isQueued = isQueued,
        hasAccountAlertToday = hasAttention,
        heatmap = heatmap,
        dangerColor = semantics.danger,
        warningColor = semantics.warning,
        canvasRingColor = palette.surfaceSubtle,
        onElevatedSurface = onElevatedSurface,
        interactive = false,
        enableScrubPreview = false,
        accessibilityLabel = "账号近 14 天活跃热力条",
        accessibilityState = "",
        onTapCell = {},
        modifier = modifier,
    )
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
 * 0dp 跳动原地单行摘要：默认态显示轻提示，点选或滑扫方格后原地切换为日期详情 + `记录 ›`。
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
