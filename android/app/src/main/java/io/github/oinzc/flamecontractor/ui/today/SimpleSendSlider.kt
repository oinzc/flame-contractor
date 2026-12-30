package io.github.oinzc.flamecontractor.ui.today

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.oinzc.flamecontractor.ui.components.FlameMotionSpec
import io.github.oinzc.flamecontractor.ui.components.performFlameLightTick
import io.github.oinzc.flamecontractor.ui.components.rememberReducedMotion
import io.github.oinzc.flamecontractor.ui.theme.FlameThemeTokens
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.LiquidControlLensSpec
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.SlideToConfirmMath
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.drawUnclippedControlLens
import kotlinx.coroutines.delay
import kotlin.math.abs

private const val SEND_THRESHOLD = 0.9f

// 用本次手势的实际位移判断，不用带惯性的显示位置。即使已经滑到底，松手前仍可撤回。
private suspend fun PointerInputScope.dragToSend(
    ltr: Boolean,
    onDrag: (Float?) -> Unit,
    onConfirm: () -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown()
    val width = size.width.toFloat()
    val height = size.height.toFloat()
    val travel = width - height
    val start = if (ltr) down.position.x else width - down.position.x
    val slop = viewConfiguration.touchSlop
    if (travel < slop * 2 || start !in 0f..(height + 4.dp.toPx())) return@awaitEachGesture

    var dragging = false
    onDrag(0f)
    try {
        while (true) {
            val change = awaitPointerEvent().changes.singleOrNull() ?: break
            if (change.id != down.id || change.isConsumed) break
            val delta = change.position - down.position
            if (abs(delta.y) > height) break
            if (!dragging) {
                if (!change.pressed || (abs(delta.y) > slop && abs(delta.y) > abs(delta.x))) break
                if (abs(delta.x) <= slop || abs(delta.x) <= abs(delta.y)) continue
                dragging = true
            }
            val progress = SlideToConfirmMath.advanceProgress(0f, delta.x, travel, ltr)
            change.consume()
            if (!change.pressed) {
                if (SlideToConfirmMath.shouldConfirmOnRelease(progress, SEND_THRESHOLD)) onConfirm()
                break
            }
            onDrag(progress)
        }
    } finally {
        onDrag(null)
    }
}

@Composable
internal fun SimpleSendSlider(
    action: SimpleActionState,
    label: String,
    enabled: Boolean,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 64.dp,
) {
    val dark = FlameThemeTokens.isDark
    val palette = FlameThemeTokens.palette
    val successColor = FlameThemeTokens.semanticColors.healthy
    val reduced = rememberReducedMotion()
    val ltr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val wave = LocalSendWave.current
    val haptic = LocalHapticFeedback.current
    val latestConfirm by rememberUpdatedState(onConfirm)
    val running = action is SimpleActionState.Executing
    val busy = running || action is SimpleActionState.Submitting
    val done = action is SimpleActionState.AllCompletedToday && action.allSucceeded
    var wasRunning by remember { mutableStateOf(false) }
    var latched by remember(action, enabled) { mutableStateOf(false) }
    var drag by remember(action, enabled) { mutableStateOf<Float?>(null) }
    var touched by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }

    // 滑动只提交意图。实际运行结束且今日全部成功时才显示对勾，打开重发确认框不算成功。
    val success = wasRunning && done && !reduced
    LaunchedEffect(running, done, reduced) {
        if (success) delay(650)
        wasRunning = running
    }
    // 预检可能只给出提示而不入队，不能让滑块永久卡在终点。
    LaunchedEffect(latched) {
        if (latched) {
            delay(600)
            latched = false
        }
    }
    val interactive = enabled && !busy && !success && !latched
    val activate = {
        if (interactive && !latched) {
            latched = true
            touched = true
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            wave?.release()
            latestConfirm()
            true
        } else false
    }

    val target = if (latched || busy || success) 1f else drag ?: 0f
    val progress = animateFloatAsState(
        target,
        when {
            reduced -> snap()
            drag != null -> spring(dampingRatio = 0.92f, stiffness = 3200f)
            else -> spring(dampingRatio = 0.69f, stiffness = 540f)
        },
        label = "send.thumb",
    )
    val lift = animateFloatAsState(
        if (drag != null && !reduced) 1f else 0f,
        if (reduced) snap() else spring(dampingRatio = 0.68f, stiffness = 540f),
        label = "send.lift",
    )
    val collapse = animateFloatAsState(
        if (busy || success) 1f else 0f,
        tween(if (reduced) 0 else 240, easing = FlameMotionSpec.easeOut),
        label = "send.track",
    )
    val check = animateFloatAsState(
        if (success) 1f else 0f,
        if (reduced) snap() else spring(dampingRatio = 0.60f, stiffness = 580f),
        label = "send.check",
    )
    val loop = if (!reduced && (interactive || busy)) rememberInfiniteTransition(label = "send") else null
    val sweep = if (interactive) loop?.animateFloat(
        -0.25f, 1.25f, infiniteRepeatable(tween(2000, easing = LinearEasing)), label = "send.shimmer",
    ) else null
    val nudge = if (interactive && !touched) loop?.animateFloat(
        0f, 0f,
        infiniteRepeatable(keyframes {
            durationMillis = 4200
            0f at 3420 using FlameMotionSpec.easeOut
            1f at 3610 using FlameMotionSpec.easeOut
            0f at 3880
        }),
        label = "send.hint",
    ) else null
    val spin = if (busy) loop?.animateFloat(
        0f, 360f, infiniteRepeatable(tween(800, easing = LinearEasing)), label = "send.spin",
    ) else null

    val visibleLabel = if (success) "今日已续完" else label
    val textMeasurer = rememberTextMeasurer()
    val fontScale = LocalDensity.current.fontScale
    val style = MaterialTheme.typography.titleMedium.copy(
        fontSize = if (height < 56.dp) 14.sp else 16.sp,
        lineHeight = if (height < 56.dp) 17.sp else 20.sp,
        fontWeight = FontWeight.Medium,
        textAlign = TextAlign.Center,
    )
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(height + (fontScale - 1.2f).coerceIn(0f, 1f).times(32f).dp)
            .sendWaveOrigin(wave, ltr)
            .then(if (focused) Modifier.border(2.dp, palette.inkSecondary, CircleShape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent {
                val confirmKey = it.key == Key.Enter || it.key == Key.NumPadEnter ||
                    it.key == Key.Spacebar || it.key == Key.DirectionCenter
                if (!confirmKey || !interactive) false else {
                    if (it.type == KeyEventType.KeyDown && it.nativeKeyEvent.repeatCount == 0) activate()
                    true
                }
            }
            .focusable(interactive)
            .semantics {
                role = Role.Button
                text = AnnotatedString(visibleLabel)
                if (interactive) onClick(label = label, action = activate) else disabled()
            }
            .pointerInput(action, interactive, ltr) {
                if (!interactive) return@pointerInput
                dragToSend(ltr, onDrag = { value ->
                    if (value != null && drag == null) {
                        touched = true
                        haptic.performFlameLightTick()
                    }
                    drag = value
                }, onConfirm = { activate() })
            },
    ) {
        val textWidth = with(LocalDensity.current) {
            // 两端对称预留滑块和提示动画的空间，文案始终以整条轨道为中心。
            (constraints.maxWidth - 2 * (constraints.maxHeight + 8.dp.roundToPx())).coerceAtLeast(1)
        }
        val resend = action is SimpleActionState.AllCompletedToday
        val textLayout = remember(textMeasurer, style, textWidth, visibleLabel, resend) {
            val bounds = Constraints(maxWidth = textWidth)
            val single = textMeasurer.measure(visibleLabel, style, maxLines = 1, constraints = bounds)
            if (!single.hasVisualOverflow) return@remember single
            val wrapped = textMeasurer.measure(
                visibleLabel.replace(" · ", "\n"), style, maxLines = 2,
                overflow = TextOverflow.Ellipsis, constraints = bounds,
            )
            // 窄屏配超大字号时优先给出动作，完整状态仍由无障碍朗读。
            if (!wrapped.hasVisualOverflow || " · " !in visibleLabel) return@remember wrapped
            val verb = if (resend) visibleLabel.substringAfter(" · ") else visibleLabel.substringBefore(" · ")
            textMeasurer.measure(verb, style, maxLines = 2, overflow = TextOverflow.Ellipsis, constraints = bounds)
        }
        val path = remember { Path() }
        val direction = if (ltr) 1f else -1f
        val track = lerp(palette.canvas, if (dark) Color.White else Color.Black, if (dark) 0.10f else 0.063f)
        val restingInk = lerp(track, palette.ink, if (dark) 0.58f else 0.62f)
        val status = busy || success

        fun DrawScope.thumbCenter(): Offset {
            val h = size.height
            val x = h / 2f + (size.width - h) * progress.value.coerceIn(0f, 1f) + h * 0.135f * (nudge?.value ?: 0f)
            return Offset(if (ltr) x else size.width - x, h / 2f)
        }

        fun DrawScope.thumbRadius(): Float {
            val flourish = (check.value - 1f).coerceAtLeast(0f)
            return size.height * (0.454f + 0.058f * lift.value.coerceIn(0f, 1.12f) +
                0.035f * (nudge?.value ?: 0f) + 0.48f * flourish)
        }

        fun DrawScope.drawLabel() = drawSliderLabel(
            textLayout, progress.value.coerceIn(0f, 1f), collapse.value, sweep?.value,
            palette.ink, restingInk, status, enabled, ltr,
        )

        // 仅在滑块可能经过文字时将文字录入折射层。静止扫光和忙碌转圈只重绘前景。
        fun labelUnderGlass() = progress.value > 0f || (nudge?.value ?: 0f) > 0f || lift.value > 0f

        val glassTrack = Modifier.drawUnclippedControlLens(
            overflowDp = 18.dp,
            spec = {
                val h = size.height
                val held = lift.value.coerceIn(0f, 1.12f)
                val checked = check.value.coerceIn(0f, 1f)
                val closed = collapse.value
                // 弹簧追随手指时的距离反映滑动速度。停下即恢复圆形，触底时轻微压扁。
                val stretch = if (reduced) 0f else (abs(target - progress.value) * 0.44f).coerceAtMost(0.13f)
                val squash = maxOf(-progress.value, progress.value - 1f).coerceIn(0f, 0.06f)
                val radius = thumbRadius()
                val glass = if (dark) Color(0xFF38393C) else Color(0xFFF9FAFD)
                val tint = lerp(glass, lerp(Color.White, successColor, checked), closed)
                LiquidControlLensSpec(
                    center = thumbCenter(),
                    halfSize = Size(radius, radius),
                    cornerRadiusPx = radius,
                    stretchX = 1f + stretch - squash,
                    stretchY = 1f - stretch * 0.45f + squash,
                    bevelPx = radius * (0.36f + 0.42f * held),
                    refractPx = h * (0.045f + 0.14f * held),
                    magnify = 0.14f * held,
                    dispersion = 0.08f + 0.21f * held,
                    surfaceColor = palette.canvas,
                    frostCenterColor = tint,
                    frostEdgeColor = tint,
                    frost = (0.61f - 0.46f * held + closed).coerceIn(0f, 1f),
                    topReflection = if (dark) 0.09f else 0.18f,
                    innerShading = 0.06f,
                    rimIntensity = 0.21f + held * 0.24f,
                    causticStrength = 0.036f,
                    shadowSoftnessPx = h * (0.13f + 0.09f * held),
                    shadowOffsetYPx = h * (0.03f + 0.05f * held),
                    shadowOpacity = if (dark) 0.2f else 0.12f,
                )
            },
            onDrawScene = {
                val p = progress.value.coerceIn(0f, 1f)
                drawSliderBed(
                    path, track,
                    start = (size.width - size.height) * minOf(p, collapse.value),
                    centerX = size.height / 2f + (size.width - size.height) * p,
                    bulge = 0.044f * size.height * lift.value.coerceIn(0f, 1f),
                    ltr = ltr,
                )
                if (labelUnderGlass()) drawLabel()
            },
            onDrawFallbackLens = { lens -> drawFallbackGlass(lens) },
            onDrawAfterLens = { lens ->
                val r = lens.halfSize.width
                val edge = if (dark) Color.White else Color.Black
                val rim = Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = if (dark) 0.18f else 0.95f),
                        edge.copy(alpha = 0.06f),
                        edge.copy(alpha = if (dark) 0.34f else 0.14f),
                    ),
                    lens.center - Offset(r, r), lens.center + Offset(r, r),
                )
                val radii = Offset(r * lens.stretchX, r * lens.stretchY)
                drawOval(rim, lens.center - radii, Size(radii.x * 2f, radii.y * 2f), style = Stroke(1.dp.toPx()))
            },
        )
        Spacer(
            Modifier.fillMaxSize().graphicsLayer().then(glassTrack).graphicsLayer().drawBehind {
                if (!labelUnderGlass()) drawLabel()
                val morph = check.value.coerceIn(0f, 1f)
                drawSliderMark(
                    center = thumbCenter(), r = thumbRadius(), direction = direction,
                    morph = morph, closed = collapse.value, rotation = spin?.value ?: 0f,
                    ink = lerp(palette.ink, if (dark) palette.canvas else Color.White, morph),
                )
            },
        )
    }
}

private fun DrawScope.drawSliderLabel(
    textLayout: TextLayoutResult,
    p: Float,
    closed: Float,
    band: Float?,
    ink: Color,
    restingInk: Color,
    status: Boolean,
    enabled: Boolean,
    ltr: Boolean,
) {
    val origin = Offset(
        (size.width - textLayout.size.width) / 2f,
        // 中文字面的上留白略高于下留白，按字号补偿基线，不随拖动进度移动。
        (size.height - textLayout.size.height) / 2f - textLayout.layoutInput.style.fontSize.toPx() / 16f,
    )
    if (status || band == null) {
        drawText(textLayout, color = if (enabled || status) ink else restingInk, topLeft = origin)
    } else {
        val width = textLayout.size.width.toFloat()
        val light = width * (if (ltr) band else 1f - band)
        val span = minOf(0.24f * width, 34.dp.toPx()).coerceAtLeast(1f)
        drawText(
            textLayout,
            brush = Brush.horizontalGradient(
                listOf(restingInk, ink, restingInk),
                startX = light - span, endX = light + span,
            ),
            topLeft = origin,
            alpha = (1f - 0.70f * p) * (1f - closed),
        )
    }
}

private fun DrawScope.drawFallbackGlass(lens: LiquidControlLensSpec) {
    val radius = lens.halfSize.width
    val radii = Offset(radius * lens.stretchX, radius * lens.stretchY)
    val bounds = Size(radii.x * 2f, radii.y * 2f)
    val topLeft = lens.center - radii
    val shadowCenter = lens.center + Offset(0f, lens.shadowOffsetYPx)
    val shadowRadius = radius + lens.shadowSoftnessPx
    drawCircle(
        Brush.radialGradient(
            0.52f to Color.Black.copy(alpha = lens.shadowOpacity), 1f to Color.Transparent,
            center = shadowCenter, radius = shadowRadius,
        ),
        shadowRadius, shadowCenter,
    )
    drawOval(lens.frostCenterColor.copy(alpha = 0.32f + 0.68f * lens.frost), topLeft, bounds)
    drawOval(
        Brush.verticalGradient(
            listOf(Color.White.copy(alpha = lens.topReflection), Color.Transparent, Color.White.copy(alpha = 0.04f)),
            startY = topLeft.y, endY = topLeft.y + bounds.height,
        ),
        topLeft, bounds,
    )
}

private fun DrawScope.drawSliderMark(
    center: Offset,
    r: Float,
    direction: Float,
    morph: Float,
    closed: Float,
    rotation: Float,
    ink: Color,
) {
    val spinner = closed * (1f - morph)
    val weight = (r * 0.078f).coerceAtLeast(1.8.dp.toPx())
    if (spinner > 0f) {
        drawArc(
            Color(0xFF222328), rotation - 90f, 258f, false,
            center - Offset(r, r) * 0.29f, Size(r, r) * 0.58f,
            alpha = spinner, style = Stroke(width = weight, cap = StrokeCap.Round),
        )
    }
    val a = center + Offset(direction * (-0.10f - 0.19f * morph), -0.20f + 0.21f * morph) * r
    val b = center + Offset(direction * (0.10f - 0.19f * morph), 0.19f * morph) * r
    val c = center + Offset(direction * (-0.10f + 0.40f * morph), 0.20f - 0.40f * morph) * r
    drawLine(ink, a, b, weight, StrokeCap.Round, alpha = 1f - spinner)
    drawLine(ink, b, c, weight, StrokeCap.Round, alpha = 1f - spinner)
}

/** 轨道两端始终是圆弧，沿着滑块轻微隆起，收拢时只留下终点的圆环。 */
private fun DrawScope.drawSliderBed(
    path: Path,
    color: Color,
    start: Float,
    centerX: Float,
    bulge: Float,
    ltr: Boolean,
) {
    val h = size.height
    val r = h / 2f
    val left = if (ltr) start + r else r
    val right = if (ltr) size.width - r else size.width - start - r
    val peak = (if (ltr) centerX else size.width - centerX).coerceIn(left, maxOf(left, right))
    val rise = bulge * ((peak - left) / r).coerceIn(0f, 1f) * ((right - peak) / r).coerceIn(0f, 1f)
    val l = maxOf(left, peak - h * 1.35f)
    val end = minOf(right, peak + h * 1.35f)
    path.reset()
    path.moveTo(left, 0f)
    path.lineTo(l, 0f)
    path.cubicTo((l + peak) / 2, 0f, (l + peak) / 2, -rise, peak, -rise)
    path.cubicTo((end + peak) / 2, -rise, (end + peak) / 2, 0f, end, 0f)
    path.lineTo(right, 0f)
    path.arcTo(Rect(right - r, 0f, right + r, h), -90f, 180f, false)
    path.lineTo(end, h)
    path.cubicTo((end + peak) / 2, h, (end + peak) / 2, h + rise, peak, h + rise)
    path.cubicTo((l + peak) / 2, h + rise, (l + peak) / 2, h, l, h)
    path.lineTo(left, h)
    path.arcTo(Rect(left - r, 0f, left + r, h), 90f, 180f, false)
    path.close()
    drawPath(path, color)
}
