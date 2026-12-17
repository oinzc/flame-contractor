/*
 * Adapted from Kyant0/AndroidLiquidGlass (https://github.com/Kyant0/AndroidLiquidGlass)
 * Copyright 2025 Kyant
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.github.oinzc.flamecontractor.ui.theme.liquidglass

import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.oinzc.flamecontractor.ui.components.FlameMotionSpec
import io.github.oinzc.flamecontractor.ui.components.performFlameLightTick
import io.github.oinzc.flamecontractor.ui.components.rememberReducedMotion
import io.github.oinzc.flamecontractor.ui.theme.FlameThemeTokens
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 浅/深双主题校准后的液态玻璃光学 Token：
 * - 浅色模式强调清透微白磨砂 + 极细外描边 + 顶部 1px 亮白镜面高光，保证文字对比度锐利；
 * - 深色模式强调深碳黑半透晶体 + AGSL 棱镜边光，绝不发灰发脏。
 */
object LiquidGlassDefaults {

    fun surfaceTint(isDark: Boolean, strong: Boolean = false): Color = when {
        isDark && strong -> Color(0xCC1B1F27)
        isDark -> Color(0x9C1A1E26)
        strong -> Color(0xE0FFFFFF)
        else -> Color(0xC2FFFFFF)
    }

    fun fallbackSurfaceTint(isDark: Boolean, strong: Boolean = false): Color = when {
        isDark && strong -> Color(0xF01C2028)
        isDark -> Color(0xE01A1E26)
        strong -> Color(0xF5FFFFFF)
        else -> Color(0xEBFFFFFF)
    }

    fun rimStrokeColor(isDark: Boolean): Color =
        if (isDark) Color.White.copy(alpha = 0.16f) else Color(0xFF111318).copy(alpha = 0.10f)

    fun topSpecularColor(isDark: Boolean): Color =
        if (isDark) Color.White.copy(alpha = 0.42f) else Color.White.copy(alpha = 0.88f)

    fun highlight(isDark: Boolean, intensity: Float = 1f): LiquidHighlight = LiquidHighlight(
        width = 1.dp,
        blurRadius = 0.5.dp,
        alpha = intensity.coerceIn(0f, 1f),
        style = LiquidHighlightStyle.Default(
            color = if (isDark) {
                Color.White.copy(alpha = 0.56f)
            } else {
                Color.White.copy(alpha = 0.85f)
            },
            blendMode = if (isDark) androidx.compose.ui.graphics.BlendMode.Plus else androidx.compose.ui.graphics.BlendMode.SrcOver,
            angle = 50f,
            falloff = 1.15f,
        ),
    )

    fun shadow(isDark: Boolean, elevationDp: Dp = 14.dp): LiquidShadow = LiquidShadow(
        radius = elevationDp,
        offset = DpOffset(0.dp, 5.dp),
        color = if (isDark) Color.Black.copy(alpha = 0.34f) else Color(0xFF111318).copy(alpha = 0.11f),
    )

    fun innerShadow(isDark: Boolean): LiquidInnerShadow = LiquidInnerShadow(
        radius = 12.dp,
        offset = DpOffset(0.dp, 3.dp),
        color = if (isDark) Color.Black.copy(alpha = 0.24f) else Color(0xFF111318).copy(alpha = 0.06f),
    )
}

/**
 * 顶部 1px 镜面高光与极细光学外描边修饰，适用于弹层容器、浮窗与玻璃胶囊。
 */
fun Modifier.liquidGlassRimOverlay(
    shape: androidx.compose.ui.graphics.Shape,
    isDark: Boolean,
    accentBorder: Color? = null,
    borderWidth: Dp = 1.dp,
): Modifier = this
    .border(
        width = borderWidth,
        brush = Brush.verticalGradient(
            colors = listOf(
                LiquidGlassDefaults.topSpecularColor(isDark),
                accentBorder ?: LiquidGlassDefaults.rimStrokeColor(isDark),
                LiquidGlassDefaults.rimStrokeColor(isDark).copy(alpha = if (isDark) 0.10f else 0.07f),
            ),
        ),
        shape = shape,
    )

private fun lerpFloat(a: Float, b: Float, t: Float): Float = a + (b - a) * t

/**
 * 右滑液态玻璃确认条纯数学状态与几何换算（供 JVM 单元测试验证零误差与防误触边界）。
 */
object SlideToConfirmMath {
    const val DEFAULT_CONFIRM_THRESHOLD: Float = 0.86f

    fun maxTravelPx(trackWidthPx: Float, thumbWidthPx: Float, horizontalInsetPx: Float): Float =
        (trackWidthPx - thumbWidthPx - horizontalInsetPx * 2f).coerceAtLeast(1f)

    fun clampProgress(rawProgress: Float): Float =
        if (rawProgress.isFinite()) rawProgress.coerceIn(0f, 1f) else 0f

    fun advanceProgress(
        currentProgress: Float,
        dragDeltaPx: Float,
        maxTravelPx: Float,
        isLtr: Boolean = true,
    ): Float {
        if (maxTravelPx <= 0f || !dragDeltaPx.isFinite()) return clampProgress(currentProgress)
        val signedDelta = if (isLtr) dragDeltaPx else -dragDeltaPx
        return clampProgress(currentProgress + signedDelta / maxTravelPx)
    }

    fun shouldConfirmOnRelease(
        progress: Float,
        threshold: Float = DEFAULT_CONFIRM_THRESHOLD,
    ): Boolean = clampProgress(progress) >= threshold.coerceIn(0.5f, 0.99f)

    fun hintLabelAlpha(progress: Float): Float {
        val p = clampProgress(progress)
        return (1f - p * 1.65f).coerceIn(0f, 1f)
    }
}

/**
 * 旗舰级防误触「液态玻璃右滑确认胶囊条」（1:1 对齐 WebGL2 `CONTROL_LENS_SHADER_AGSL` 光学模型）：
 * - 轨道与引导文字统一录制成 `sceneLayer`，按压/拖动滑块瞬间退霜化为 `1.24x` 溢出清透放大水滴；
 * - 滑过文字与琥珀渐变进度带时产生真实曲面放大、法线折射与 RGB 色散，零重影、零边缘裁切；
 * - 右滑 >= 86% 触发确认，中途松手弹簧回弹，完整保留键盘 `Enter`/`Space` 与 TalkBack `onClick` 无障碍激活。
 */
@Composable
fun LiquidGlassSlideToConfirm(
    label: String,
    confirmedLabel: String,
    onConfirmed: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accentColor: Color = FlameThemeTokens.heatmapColors.accent,
    leadingIcon: ImageVector = Icons.AutoMirrored.Outlined.ArrowForward,
    trackHeight: Dp = 54.dp,
    resetKey: Any? = Unit,
) {
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val reducedMotion = rememberReducedMotion()
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val scope = rememberCoroutineScope()

    val latestOnConfirmed by rememberUpdatedState(onConfirmed)
    val latestEnabled by rememberUpdatedState(enabled)
    var isConfirmed by remember(resetKey) { mutableStateOf(false) }
    var isPressed by remember(resetKey) { mutableStateOf(false) }
    var isDragging by remember(resetKey) { mutableStateOf(false) }
    var isFocused by remember(resetKey) { mutableStateOf(false) }
    var crossedMidpoint by remember(resetKey) { mutableStateOf(false) }
    var dragVelocityPx by remember(resetKey) { mutableFloatStateOf(0f) }
    var touchRelOffset by remember(resetKey) { mutableStateOf(Offset.Zero) }

    val progressAnim = remember(resetKey) { Animatable(0f) }
    val pressAnim = remember(resetKey) { Animatable(0f) }

    val isReturning = !isDragging && !isConfirmed && progressAnim.value > 0.02f
    val lensOpen = (isPressed || isDragging || isReturning) && !reducedMotion

    LaunchedEffect(lensOpen, reducedMotion) {
        val target = if (lensOpen) 1f else 0f
        if (reducedMotion) {
            pressAnim.snapTo(target)
        } else {
            pressAnim.animateTo(
                target,
                spring(dampingRatio = 0.58f, stiffness = 290f),
            )
        }
    }

    fun triggerConfirm() {
        if (!latestEnabled || isConfirmed) return
        isConfirmed = true
        isPressed = false
        isDragging = false
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        scope.launch {
            if (reducedMotion) {
                progressAnim.snapTo(1f)
            } else {
                progressAnim.animateTo(
                    1f,
                    spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMedium),
                )
            }
        }
        latestOnConfirmed()
    }

    LaunchedEffect(enabled) {
        if (!enabled && !isConfirmed && progressAnim.value > 0f) {
            isPressed = false
            isDragging = false
            progressAnim.snapTo(0f)
            pressAnim.snapTo(0f)
        }
    }

    val capsuleShape = RoundedCornerShape(999.dp)
    val thumbInset = 4.dp
    val thumbHeight = trackHeight - thumbInset * 2
    val thumbWidth = thumbHeight + 12.dp

    val a11yDesc = if (isConfirmed) confirmedLabel else "$label，向右滑动至终点确认"

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(trackHeight)
            .let { base ->
                if (isFocused && enabled && !isConfirmed) {
                    base.border(width = 2.dp, color = accentColor, shape = capsuleShape)
                } else {
                    base
                }
            }
            .onFocusChanged { isFocused = it.isFocused }
            .onPreviewKeyEvent { event ->
                if (!enabled || isConfirmed || event.type != KeyEventType.KeyDown) {
                    false
                } else if (event.nativeKeyEvent.repeatCount > 0) {
                    event.key == Key.Enter ||
                        event.key == Key.NumPadEnter ||
                        event.key == Key.DirectionCenter ||
                        event.key == Key.Spacebar
                } else {
                    when (event.key) {
                        Key.Enter, Key.NumPadEnter, Key.DirectionCenter, Key.Spacebar -> {
                            triggerConfirm()
                            true
                        }
                        else -> false
                    }
                }
            }
            .focusable(enabled = enabled && !isConfirmed)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = a11yDesc
                stateDescription = if (isConfirmed) "已确认" else "待滑动确认"
                if (enabled && !isConfirmed) {
                    onClick(label = label) {
                        triggerConfirm()
                        true
                    }
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val trackWidthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val trackHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val thumbWidthPx = with(density) { thumbWidth.toPx() }
        val thumbHeightPx = with(density) { thumbHeight.toPx() }
        val insetPx = with(density) { thumbInset.toPx() }
        val maxTravelPx = SlideToConfirmMath.maxTravelPx(trackWidthPx, thumbWidthPx, insetPx)
        val progress = progressAnim.value.coerceIn(0f, 1f)
        val pressRaw = pressAnim.value
        val pressClamped = pressRaw.coerceIn(0f, 1f)

        val thumbStartPx = if (isLtr) {
            insetPx + maxTravelPx * progress
        } else {
            trackWidthPx - insetPx - thumbWidthPx - maxTravelPx * progress
        }
        val thumbCenterX = thumbStartPx + thumbWidthPx * 0.5f
        val thumbCenterY = trackHeightPx * 0.5f

        val trackBgColor = if (isDark) Color(0xFF171B22) else Color(0xFFF1F3F7)
        val trackStrokeColor = accentColor.copy(alpha = if (isDark) 0.36f else 0.28f)
        val restingFrostCenter = lerp(Color.White, accentColor, if (isDark) 0.86f else 0.88f)
        val restingFrostEdge = lerp(Color(0xFFE8ECF2), accentColor, if (isDark) 0.92f else 0.94f)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawUnclippedControlLens(
                    overflowDp = 22.dp,
                    captureContentAsScene = true,
                    spec = {
                        val p = pressRaw.coerceIn(-0.10f, 1.15f)
                        val pc = pressClamped
                        val frost = if (isConfirmed) 0.94f else (0.90f * (1f - pc)).coerceIn(0.03f, 0.92f)
                        val clear = 1f - frost
                        val swellW = 1f + 0.22f * p
                        val swellH = 1f + 0.28f * p
                        val velStretch = if (reducedMotion) 0f else (dragVelocityPx / 1800f).coerceIn(-0.08f, 0.08f)
                        val hx = (thumbWidthPx * 0.5f) * swellW
                        val hy = (thumbHeightPx * 0.5f) * swellH
                        LiquidControlLensSpec(
                            center = Offset(thumbCenterX, thumbCenterY),
                            halfSize = Size(hx, hy),
                            cornerRadiusPx = minOf(hx, hy),
                            stretchX = 1f + abs(velStretch),
                            stretchY = (1f - abs(velStretch) * 0.45f).coerceAtLeast(0.88f),
                            bevelPx = lerpFloat(thumbHeightPx * 0.42f, hy * 1.05f, pc),
                            refractPx = lerpFloat(4.dp.toPx(), 15.dp.toPx(), pc) * lerpFloat(0.12f, 1f, clear),
                            magnify = 0.16f * pc,
                            dispersion = 0.44f * clear,
                            blurCenterPx = lerpFloat(0.2f, 2.2f, frost),
                            blurEdgePx = lerpFloat(1.6f, 2.8f, frost),
                            surfaceColor = palette.surface,
                            frostCenterColor = if (isConfirmed) accentColor else restingFrostCenter,
                            frostEdgeColor = if (isConfirmed) accentColor else restingFrostEdge,
                            frost = frost,
                            topReflection = 0.28f * clear + 0.06f,
                            innerShading = 0.11f * clear,
                            rimIntensity = lerpFloat(0.24f, 0.78f, clear),
                            causticStrength = 0.12f * clear,
                            touchLightOffset = touchRelOffset,
                            touchLightRadiusPx = 56.dp.toPx(),
                            touchLightIntensity = 0.24f * pc,
                            shadowSoftnessPx = lerpFloat(10.dp.toPx(), 18.dp.toPx(), pc),
                            shadowOffsetYPx = lerpFloat(4.dp.toPx(), 9.dp.toPx(), pc),
                            shadowOpacity = lerpFloat(0.12f, 0.22f, pc),
                        )
                    },
                    onDrawScene = {
                        val cr = CornerRadius(size.height * 0.5f, size.height * 0.5f)
                        drawRoundRect(color = trackBgColor, cornerRadius = cr)
                        drawRoundRect(color = accentColor.copy(alpha = if (isDark) 0.08f else 0.05f), cornerRadius = cr)
                        val fillW = (insetPx * 2f + thumbWidthPx + maxTravelPx * progress).coerceIn(thumbWidthPx, size.width)
                        val fillLeft = if (isLtr) 0f else (size.width - fillW).coerceAtLeast(0f)
                        drawRoundRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(
                                    accentColor.copy(alpha = if (isDark) 0.30f else 0.20f),
                                    accentColor.copy(alpha = if (isDark) 0.62f else 0.46f),
                                ),
                                startX = fillLeft,
                                endX = fillLeft + fillW,
                            ),
                            topLeft = Offset(fillLeft, 0f),
                            size = Size(fillW, size.height),
                            cornerRadius = cr,
                        )
                        drawRoundRect(
                            color = trackStrokeColor,
                            cornerRadius = cr,
                            style = Stroke(width = 1.dp.toPx()),
                        )
                    },
                    onDrawFallbackLens = { lensSpec ->
                        val rectTopLeft = Offset(
                            lensSpec.center.x - lensSpec.halfSize.width,
                            lensSpec.center.y - lensSpec.halfSize.height,
                        )
                        val rectSize = Size(lensSpec.halfSize.width * 2f, lensSpec.halfSize.height * 2f)
                        drawRoundRect(
                            color = accentColor,
                            topLeft = rectTopLeft,
                            size = rectSize,
                            cornerRadius = CornerRadius(lensSpec.cornerRadiusPx, lensSpec.cornerRadiusPx),
                        )
                    },
                )
                .pointerInput(enabled, isConfirmed, resetKey, maxTravelPx, thumbWidthPx, insetPx, isLtr, reducedMotion) {
                    if (!enabled || isConfirmed) return@pointerInput
                    val dragSlopPx = 3.dp.toPx()
                    val verticalAbortSlopPx = 10.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (down.isConsumed) return@awaitEachGesture
                        val curThumbLeft = if (isLtr) {
                            insetPx + maxTravelPx * progressAnim.value
                        } else {
                            size.width - insetPx - thumbWidthPx - maxTravelPx * progressAnim.value
                        }
                        val hitPad = 18.dp.toPx()
                        if (down.position.x < curThumbLeft - hitPad || down.position.x > curThumbLeft + thumbWidthPx + hitPad) {
                            return@awaitEachGesture
                        }
                        isPressed = true
                        crossedMidpoint = false
                        dragVelocityPx = 0f
                        val startX = down.position.x
                        val startY = down.position.y
                        val startProgress = progressAnim.value
                        var lastX = startX
                        var moved = false
                        var cancelled = false
                        touchRelOffset = Offset(
                            down.position.x - (curThumbLeft + thumbWidthPx * 0.5f),
                            down.position.y - size.height * 0.5f,
                        )
                        haptics.performFlameLightTick()

                        var releasedCleanly = false
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                if (change == null) {
                                    cancelled = true
                                    break
                                }
                                if (change.isConsumed) {
                                    cancelled = true
                                    break
                                }
                                if (!change.pressed) {
                                    releasedCleanly = true
                                    break
                                }
                                val dxFromStart = change.position.x - startX
                                val dyFromStart = change.position.y - startY
                                val stepDx = change.position.x - lastX
                                lastX = change.position.x
                                if (!moved) {
                                    if (abs(dyFromStart) > verticalAbortSlopPx && abs(dyFromStart) > abs(dxFromStart)) {
                                        cancelled = true
                                        break
                                    }
                                    if (abs(dxFromStart) >= dragSlopPx && abs(dxFromStart) >= abs(dyFromStart)) {
                                        moved = true
                                        isDragging = true
                                    }
                                }
                                if (moved) {
                                    change.consume()
                                    dragVelocityPx = stepDx * 28f
                                    val signedDelta = if (isLtr) dxFromStart else -dxFromStart
                                    val next = SlideToConfirmMath.clampProgress(startProgress + signedDelta / maxTravelPx)
                                    if (!crossedMidpoint && next >= 0.55f) {
                                        crossedMidpoint = true
                                        haptics.performFlameLightTick()
                                    } else if (crossedMidpoint && next < 0.45f) {
                                        crossedMidpoint = false
                                    }
                                    val nextLeft = if (isLtr) {
                                        insetPx + maxTravelPx * next
                                    } else {
                                        size.width - insetPx - thumbWidthPx - maxTravelPx * next
                                    }
                                    touchRelOffset = Offset(
                                        change.position.x - (nextLeft + thumbWidthPx * 0.5f),
                                        change.position.y - size.height * 0.5f,
                                    )
                                    scope.launch {
                                        progressAnim.snapTo(next)
                                    }
                                }
                            }
                        } finally {
                            isPressed = false
                            isDragging = false
                            dragVelocityPx = 0f
                            touchRelOffset = Offset.Zero
                            if (!releasedCleanly || cancelled || !(moved && SlideToConfirmMath.shouldConfirmOnRelease(progressAnim.value))) {
                                if (!isConfirmed) {
                                    scope.launch {
                                        if (reducedMotion) {
                                            progressAnim.snapTo(0f)
                                        } else {
                                            progressAnim.animateTo(
                                                0f,
                                                spring(dampingRatio = 0.66f, stiffness = Spring.StiffnessMediumLow),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (releasedCleanly && !cancelled && moved && SlideToConfirmMath.shouldConfirmOnRelease(progressAnim.value)) {
                            triggerConfirm()
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            // 引导文案被录进 sceneLayer：水滴滑过文字时自动产生真实光学放大与折射弯曲
            val hintAlpha = if (isConfirmed) 1f else maxOf(SlideToConfirmMath.hintLabelAlpha(progress), 0.28f)
            Row(
                modifier = Modifier
                    .padding(start = thumbWidth + 8.dp, end = 20.dp)
                    .graphicsLayer { alpha = hintAlpha },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = if (isConfirmed) confirmedLabel else label,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.1).sp,
                    ),
                    color = if (isConfirmed) {
                        if (isDark) Color.White else palette.ink
                    } else {
                        palette.ink.copy(alpha = 0.88f)
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!isConfirmed) {
                    Text(
                        text = "››",
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = accentColor.copy(alpha = 0.90f),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        // 浮于液态玻璃水滴之上的前景矢量图标（退霜清透滑行时轻度透出，保持下方文字折射清晰）
        Box(
            modifier = Modifier
                .graphicsLayer {
                    translationX = thumbStartPx
                    alpha = if (isConfirmed) 1f else lerpFloat(1f, 0.72f, pressClamped)
                    val iconScale = if (reducedMotion) 1f else lerpFloat(1f, 1.08f, pressClamped)
                    scaleX = iconScale
                    scaleY = iconScale
                }
                .size(width = thumbWidth, height = thumbHeight),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isConfirmed) Icons.Outlined.Check else leadingIcon,
                contentDescription = null,
                tint = if (!isConfirmed && pressClamped > 0.55f && !isDark) accentColor else Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * 液态玻璃拨杆开关（LiquidGlassSwitch）纯数学换算，供 JVM 单元测试验证点击、拖拽、轻扫与 RTL 边界。
 */
object SwitchDragMath {
    const val FLICK_VELOCITY_PX_PER_SEC: Float = 320f

    fun maxTravelPx(trackWidthPx: Float, thumbWidthPx: Float, insetPx: Float): Float =
        (trackWidthPx - thumbWidthPx - insetPx * 2f).coerceAtLeast(1f)

    fun advanceProgress(
        currentProgress: Float,
        dragDeltaPx: Float,
        maxTravelPx: Float,
        isLtr: Boolean = true,
    ): Float {
        if (maxTravelPx <= 0f || !dragDeltaPx.isFinite()) return currentProgress.coerceIn(0f, 1f)
        val signed = if (isLtr) dragDeltaPx else -dragDeltaPx
        return (currentProgress + signed / maxTravelPx).coerceIn(0f, 1f)
    }

    fun resolveReleaseChecked(
        startChecked: Boolean,
        moved: Boolean,
        progress: Float,
        velocityPxPerSec: Float = 0f,
        isLtr: Boolean = true,
    ): Boolean {
        if (!moved) return !startChecked
        val signedVel = if (isLtr) velocityPxPerSec else -velocityPxPerSec
        if (signedVel.isFinite() && abs(signedVel) >= FLICK_VELOCITY_PX_PER_SEC) {
            return signedVel > 0f
        }
        return progress.coerceIn(0f, 1f) >= 0.5f
    }
}

/**
 * 1:1 复刻 WebGL2 `GlassSwitch.tsx` 的液态玻璃拨杆开关（零布局变化：严格保持 `50×29dp`）：
 * - 静止态：温润纯白磨砂胶囊（`30×24dp`, `frost = 0.98f`），内敛干净；
 * - 点按 / 按住 / 拖拽 / 滑行途经态（`isPressed || isDragging || isTravelling`）：
 *   水滴通过欠阻尼弹簧瞬间膨胀至 **`1.55×`（`46.5×37.2dp`）**，通过 `drawUnclippedControlLens(overflowDp = 22.dp)`
 *   上下完整溢出 `29dp` 轨道而不被裁切，并同步退霜至 **`frost = 0.0f` 纯透明高折射晶体**，
 *   将下方橙/灰胶囊轨道的上下边缘弯曲折射并拉出冷暖 Fresnel 光谱边光，落位后平滑收拢回磨砂白胶囊！
 */
@Composable
fun LiquidGlassSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accentColor: Color = FlameThemeTokens.heatmapColors.accent,
) {
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val reducedMotion = rememberReducedMotion()
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val scope = rememberCoroutineScope()

    val latestOnCheckedChange by rememberUpdatedState(onCheckedChange)
    val latestChecked by rememberUpdatedState(checked)

    val trackWidth = 50.dp
    val trackHeight = 29.dp
    val thumbInset = 2.5.dp
    val thumbHeight = trackHeight - thumbInset * 2
    val thumbWidth = 30.dp
    val capsuleShape = RoundedCornerShape(999.dp)

    val progressAnim = remember { Animatable(if (checked) 1f else 0f) }
    val pressAnim = remember { Animatable(0f) }
    var isPressed by remember { mutableStateOf(false) }
    var isDragging by remember { mutableStateOf(false) }
    var isFocused by remember { mutableStateOf(false) }
    var dragVelocityPx by remember { mutableFloatStateOf(0f) }
    var touchRelOffset by remember { mutableStateOf(Offset.Zero) }
    var pendingOptimistic by remember { mutableStateOf<Boolean?>(null) }
    var releaseSyncSeq by remember { mutableIntStateOf(0) }

    LaunchedEffect(checked, pendingOptimistic) {
        val optimistic = pendingOptimistic ?: return@LaunchedEffect
        if (checked == optimistic) {
            pendingOptimistic = null
        } else {
            delay(220)
            if (pendingOptimistic == optimistic) {
                pendingOptimistic = null
            }
        }
    }

    val visualChecked = pendingOptimistic ?: checked
    val latestVisualChecked by rememberUpdatedState(visualChecked)
    val targetProgress = if (visualChecked) 1f else 0f

    LaunchedEffect(targetProgress, isDragging, releaseSyncSeq, reducedMotion) {
        if (!isDragging) {
            if (reducedMotion) {
                progressAnim.snapTo(targetProgress)
            } else {
                progressAnim.animateTo(
                    targetProgress,
                    spring(dampingRatio = 0.70f, stiffness = 195f),
                )
            }
        }
    }

    val isTravelling = !isDragging && abs(progressAnim.value - targetProgress) > 0.06f
    val lensOpen = (isPressed || isDragging || isTravelling) && !reducedMotion

    LaunchedEffect(lensOpen, reducedMotion) {
        val targetPress = if (lensOpen) 1f else 0f
        if (reducedMotion) {
            pressAnim.snapTo(targetPress)
        } else {
            pressAnim.animateTo(
                targetPress,
                spring(dampingRatio = 0.58f, stiffness = 265f),
            )
        }
    }

    val trackWidthPx = with(density) { trackWidth.toPx() }
    val trackHeightPx = with(density) { trackHeight.toPx() }
    val thumbWidthPx = with(density) { thumbWidth.toPx() }
    val thumbHeightPx = with(density) { thumbHeight.toPx() }
    val insetPx = with(density) { thumbInset.toPx() }
    val maxTravelPx = SwitchDragMath.maxTravelPx(trackWidthPx, thumbWidthPx, insetPx)
    val progress = progressAnim.value.coerceIn(0f, 1f)
    val pressRaw = pressAnim.value
    val pressClamped = pressRaw.coerceIn(0f, 1f)

    val offTrackColor = if (isDark) Color(0xFF2B303B) else Color(0xFFDCE1EA)
    val trackFillColor = lerp(offTrackColor, accentColor, progress)
    val trackBorderColor = if (progress > 0.5f) {
        accentColor.copy(alpha = if (isDark) 0.55f else 0.35f)
    } else {
        palette.hairlineStrong.copy(alpha = 0.65f)
    }

    val thumbLeftPx = if (isLtr) {
        insetPx + maxTravelPx * progress
    } else {
        trackWidthPx - insetPx - thumbWidthPx - maxTravelPx * progress
    }
    val thumbCenterX = thumbLeftPx + thumbWidthPx * 0.5f
    val thumbCenterY = trackHeightPx * 0.5f

    fun requestToggle(next: Boolean) {
        haptics.performFlameLightTick()
        if (next != latestChecked) {
            pendingOptimistic = next
            releaseSyncSeq += 1
            latestOnCheckedChange?.invoke(next)
        } else {
            pendingOptimistic = null
            releaseSyncSeq += 1
        }
    }

    val interactiveModifier = if (onCheckedChange != null) {
        Modifier
            .let { base ->
                if (isFocused && enabled) {
                    base.border(2.dp, accentColor, capsuleShape)
                } else {
                    base
                }
            }
            .onFocusChanged { isFocused = it.isFocused }
            .onPreviewKeyEvent { event ->
                if (!enabled || event.type != KeyEventType.KeyDown) {
                    false
                } else if (event.nativeKeyEvent.repeatCount > 0) {
                    event.key == Key.Spacebar || event.key == Key.Enter || event.key == Key.DirectionCenter
                } else {
                    when (event.key) {
                        Key.Spacebar, Key.Enter, Key.DirectionCenter -> {
                            requestToggle(!latestVisualChecked)
                            true
                        }
                        else -> false
                    }
                }
            }
            .focusable(enabled = enabled)
            .semantics {
                role = Role.Switch
                toggleableState = ToggleableState(checked)
                if (enabled) {
                    onClick {
                        requestToggle(!latestVisualChecked)
                        true
                    }
                }
            }
            .pointerInput(enabled, maxTravelPx, isLtr, reducedMotion) {
                if (!enabled) return@pointerInput
                val moveSlopPx = 3.dp.toPx()
                val verticalAbortSlopPx = 8.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (down.isConsumed) return@awaitEachGesture
                    isPressed = true
                    dragVelocityPx = 0f
                    val startX = down.position.x
                    val startY = down.position.y
                    val startChecked = latestVisualChecked
                    val startPos = progressAnim.value
                    var lastX = startX
                    var moved = false
                    var cancelled = false
                    val trailX = FloatArray(6)
                    val trailT = LongArray(6)
                    var trailCount = 1
                    trailX[0] = startX
                    trailT[0] = down.uptimeMillis

                    val initLeft = if (isLtr) {
                        insetPx + maxTravelPx * startPos
                    } else {
                        size.width - insetPx - thumbWidthPx - maxTravelPx * startPos
                    }
                    touchRelOffset = Offset(
                        down.position.x - (initLeft + thumbWidthPx * 0.5f),
                        down.position.y - size.height * 0.5f,
                    )

                    var upTimeMs = down.uptimeMillis
                    var endX = startX
                    var releasedCleanly = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (change == null) {
                                cancelled = true
                                break
                            }
                            if (change.isConsumed) {
                                cancelled = true
                                break
                            }
                            if (!change.pressed) {
                                upTimeMs = change.uptimeMillis
                                endX = change.position.x
                                val outOfBounds = !moved && (
                                    change.position.x < -12.dp.toPx() ||
                                        change.position.x > size.width + 12.dp.toPx() ||
                                        change.position.y < -12.dp.toPx() ||
                                        change.position.y > size.height + 12.dp.toPx()
                                    )
                                if (outOfBounds) {
                                    cancelled = true
                                } else {
                                    releasedCleanly = true
                                }
                                break
                            }
                            val curX = change.position.x
                            val dx = curX - startX
                            val dy = change.position.y - startY
                            val stepDx = curX - lastX
                            lastX = curX
                            endX = curX
                            upTimeMs = change.uptimeMillis

                            if (!moved) {
                                if (abs(dy) > verticalAbortSlopPx && abs(dy) > abs(dx)) {
                                    cancelled = true
                                    break
                                }
                                if (abs(dx) >= moveSlopPx && abs(dx) >= abs(dy)) {
                                    moved = true
                                    isDragging = true
                                }
                            }

                            if (trailCount < trailX.size) {
                                trailX[trailCount] = curX
                                trailT[trailCount] = change.uptimeMillis
                                trailCount++
                            } else {
                                for (k in 0 until trailX.lastIndex) {
                                    trailX[k] = trailX[k + 1]
                                    trailT[k] = trailT[k + 1]
                                }
                                trailX[trailX.lastIndex] = curX
                                trailT[trailT.lastIndex] = change.uptimeMillis
                            }

                            if (moved) {
                                change.consume()
                                dragVelocityPx = stepDx * 32f
                                val signed = if (isLtr) dx else -dx
                                val nextPos = (startPos + signed / maxTravelPx).coerceIn(0f, 1f)
                                val curLeft = if (isLtr) {
                                    insetPx + maxTravelPx * nextPos
                                } else {
                                    size.width - insetPx - thumbWidthPx - maxTravelPx * nextPos
                                }
                                touchRelOffset = Offset(
                                    curX - (curLeft + thumbWidthPx * 0.5f),
                                    change.position.y - size.height * 0.5f,
                                )
                                scope.launch {
                                    progressAnim.snapTo(nextPos)
                                }
                            }
                        }
                    } finally {
                        isPressed = false
                        isDragging = false
                        dragVelocityPx = 0f
                        touchRelOffset = Offset.Zero
                        if (!releasedCleanly || cancelled) {
                            val revertTarget = if (latestVisualChecked) 1f else 0f
                            scope.launch {
                                if (reducedMotion) {
                                    progressAnim.snapTo(revertTarget)
                                } else {
                                    progressAnim.animateTo(revertTarget, spring(0.70f, 210f))
                                }
                            }
                        }
                    }

                    if (releasedCleanly && !cancelled) {
                        var anchorIdx = 0
                        while (anchorIdx < trailCount - 1 && (upTimeMs - trailT[anchorIdx]) > 90L) {
                            anchorIdx++
                        }
                        val dtMs = (upTimeMs - trailT[anchorIdx]).coerceAtLeast(1L)
                        val velPxPerSec = if (moved && dtMs <= 180L) {
                            ((endX - trailX[anchorIdx]) / dtMs.toFloat()) * 1000f
                        } else {
                            0f
                        }

                        val nextChecked = SwitchDragMath.resolveReleaseChecked(
                            startChecked = startChecked,
                            moved = moved,
                            progress = progressAnim.value,
                            velocityPxPerSec = velPxPerSec,
                            isLtr = isLtr,
                        )
                        requestToggle(nextChecked)
                    }
                }
            }
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .size(width = trackWidth, height = trackHeight)
            .alpha(if (enabled) 1f else 0.45f)
            .then(interactiveModifier)
            .drawUnclippedControlLens(
                overflowDp = 22.dp,
                captureContentAsScene = false,
                spec = {
                    val lensScale = 1.55f
                    val p = pressRaw.coerceIn(-0.12f, 1.15f)
                    val pc = pressClamped
                    val frost = (1f - pc).coerceIn(0f, 1f)
                    val clear = 1f - frost
                    val hx = lerpFloat(thumbWidthPx * 0.5f, thumbWidthPx * lensScale * 0.5f, p)
                    val hy = lerpFloat(thumbHeightPx * 0.5f, thumbHeightPx * lensScale * 0.5f, p)
                    val velStretch = if (reducedMotion) 0f else (dragVelocityPx / 1600f).coerceIn(-0.07f, 0.07f)
                    LiquidControlLensSpec(
                        center = Offset(thumbCenterX, thumbCenterY),
                        halfSize = Size(hx, hy),
                        cornerRadiusPx = minOf(hx, hy),
                        stretchX = 1f + abs(velStretch),
                        stretchY = (1f - abs(velStretch) * 0.45f).coerceAtLeast(0.88f),
                        bevelPx = lerpFloat(thumbHeightPx * 0.42f, 19.5.dp.toPx(), pc),
                        refractPx = lerpFloat(3.dp.toPx(), 13.5.dp.toPx(), pc) * lerpFloat(0.08f, 1f, clear),
                        magnify = 0.05f * pc,
                        dispersion = 0.36f * clear,
                        blurCenterPx = lerpFloat(0.25f, 2.2f, frost),
                        blurEdgePx = lerpFloat(1.4f, 2.6f, frost),
                        surfaceColor = palette.surface,
                        frostCenterColor = Color(0xFFFFFFFF),
                        frostEdgeColor = Color(0xFFE9EBEF),
                        frost = frost,
                        topReflection = 0.30f * clear,
                        innerShading = 0.11f * clear,
                        rimIntensity = 0.62f * lerpFloat(0.08f, 1f, clear),
                        causticStrength = 0.10f * clear,
                        touchLightOffset = touchRelOffset,
                        touchLightRadiusPx = 42.dp.toPx(),
                        touchLightIntensity = 0.22f * pc,
                        shadowSoftnessPx = lerpFloat(7.dp.toPx(), 16.dp.toPx(), pc),
                        shadowOffsetYPx = lerpFloat(2.5.dp.toPx(), 8.5.dp.toPx(), pc),
                        shadowOpacity = lerpFloat(0.09f, 0.16f, pc),
                    )
                },
                onDrawScene = {
                    val cr = CornerRadius(size.height * 0.5f, size.height * 0.5f)
                    drawRoundRect(
                        color = trackFillColor,
                        cornerRadius = cr,
                    )
                    drawRoundRect(
                        color = trackBorderColor,
                        cornerRadius = cr,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                },
                onDrawFallbackLens = { lensSpec ->
                    val rectTopLeft = Offset(
                        lensSpec.center.x - thumbWidthPx * 0.5f,
                        lensSpec.center.y - thumbHeightPx * 0.5f,
                    )
                    val rectSize = Size(thumbWidthPx, thumbHeightPx)
                    val cr = CornerRadius(thumbHeightPx * 0.5f, thumbHeightPx * 0.5f)
                    drawRoundRect(
                        color = Color.Black.copy(alpha = 0.14f),
                        topLeft = rectTopLeft + Offset(0f, 1.5.dp.toPx()),
                        size = rectSize,
                        cornerRadius = cr,
                    )
                    drawRoundRect(
                        color = Color.White,
                        topLeft = rectTopLeft,
                        size = rectSize,
                        cornerRadius = cr,
                    )
                },
            ),
    )
}

/**
 * 滚轮数字计数器（LiquidGlassRollingCounter）纯数学分词与滚动方向推导，供 JVM 单测直接验证。
 */
@Immutable
data class CounterCharToken(
    val char: Char,
    val isDigit: Boolean,
    val slotKey: Int,
)

object RollingCounterMath {
    private val FIRST_NUMBER_REGEX = Regex("-?\\d+(?:\\.\\d+)?")

    fun extractNumericValue(text: String): Double? =
        FIRST_NUMBER_REGEX.find(text)?.value?.toDoubleOrNull()

    fun resolveRollDirection(previousText: String, currentText: String): Int {
        val prev = extractNumericValue(previousText)
        val curr = extractNumericValue(currentText)
        if (prev == null || curr == null || prev == curr) return 1
        return if (curr > prev) 1 else -1
    }

    fun tokenizeDisplayText(text: String): List<CounterCharToken> {
        if (text.isEmpty()) return emptyList()
        // 从右向左为数字分配稳定列索引，个位/十位/百位在位数增减时不串列
        val tokens = ArrayList<CounterCharToken>(text.length)
        var digitRightIndex = 0
        for (i in text.lastIndex downTo 0) {
            val ch = text[i]
            if (ch in '0'..'9') {
                digitRightIndex += 1
                tokens.add(CounterCharToken(char = ch, isDigit = true, slotKey = digitRightIndex))
            } else {
                tokens.add(CounterCharToken(char = ch, isDigit = false, slotKey = -(i + 1)))
            }
        }
        tokens.reverse()
        return tokens
    }
}

/**
 * 机械滚筒式数字跳变组件（原地替代静态数字 `Text`）：
 * - 通过 `key(token.slotKey)` 锁定右对齐位值槽位（`99 -> 100` 不串列），变化位按数值增减方向弹性翻滚落位；
 * - 无障碍层面整串合并朗读，避免 TalkBack 逐字符碎读；
 * - 开启系统减弱动画（`prefers-reduced-motion`）时零开销退化为单节点静态 `Text`。
 */
@Composable
fun LiquidGlassRollingCounter(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = rememberReducedMotion()
    val tabularStyle = remember(style) {
        if (style.fontFeatureSettings?.contains("tnum") == true) {
            style
        } else {
            style.copy(fontFeatureSettings = "tnum")
        }
    }

    if (reducedMotion) {
        Text(
            text = text,
            style = tabularStyle,
            color = color,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            modifier = modifier,
        )
        return
    }

    var previousText by remember { mutableStateOf(text) }
    var rollDir by remember { mutableIntStateOf(1) }
    if (previousText != text) {
        rollDir = RollingCounterMath.resolveRollDirection(previousText, text)
        previousText = text
    }

    val tokens = remember(text) { RollingCounterMath.tokenizeDisplayText(text) }

    Row(
        modifier = modifier.clearAndSetSemantics {
            contentDescription = text
        },
        verticalAlignment = Alignment.Bottom,
    ) {
        tokens.forEach { token ->
            key(token.slotKey) {
                if (!token.isDigit) {
                    Text(
                        text = token.char.toString(),
                        style = tabularStyle,
                        color = color,
                        maxLines = 1,
                        softWrap = false,
                    )
                } else {
                    val direction = rollDir
                    AnimatedContent(
                        targetState = token.char,
                        transitionSpec = {
                            if (initialState == targetState) {
                                EnterTransition.None togetherWith ExitTransition.None
                            } else {
                                (slideInVertically(
                                    animationSpec = spring(
                                        dampingRatio = 0.76f,
                                        stiffness = 430f,
                                    ),
                                ) { fullH -> if (direction >= 0) (fullH * 0.76f).toInt() else -(fullH * 0.76f).toInt() } +
                                    fadeIn(tween(150, easing = FlameMotionSpec.easeOut))) togetherWith
                                    (slideOutVertically(
                                        animationSpec = spring(
                                            dampingRatio = 0.80f,
                                            stiffness = 460f,
                                        ),
                                    ) { fullH -> if (direction >= 0) -(fullH * 0.76f).toInt() else (fullH * 0.76f).toInt() } +
                                        fadeOut(tween(120, easing = FlameMotionSpec.easeOut)))
                            }
                        },
                        label = "rolling_digit_${token.slotKey}",
                    ) { digitChar ->
                        Text(
                            text = digitChar.toString(),
                            style = tabularStyle,
                            color = color,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 1:1 复刻 WebGL2 `GlassSegmentedTabs` / `glass-lens.tsx` 的等宽滑动液态玻璃分段选择器：
 * - 移除外层硬裁切，在静止态呈现清爽悬浮磨砂白卡片胶囊（浅色 `#FFFFFF` / 深色 `#2C313A` + 锐利高对比选中字）；
 * - 点按切换或按住横向拖拽滑行时（`isPressed || isDragging || isTravelling`），胶囊瞬间退霜化为
 *   **`1.12× 宽 × 1.35× 高` 溢出清透放大水滴透镜**，对途经的底层标签执行真实 `uMag` 光学放大与法线折射色散，
 *   零重影、零边缘截断，抵达目标 6% 邻域内平滑收拢回磨砂卡片。
 */
@Composable
fun <T> LiquidGlassSegmentedRow(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 14.dp,
    compact: Boolean = false,
) {
    if (options.isEmpty()) return
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val reducedMotion = rememberReducedMotion()
    val scope = rememberCoroutineScope()

    val latestOptions by rememberUpdatedState(options)
    val latestOnSelect by rememberUpdatedState(onSelect)
    val selectedIndex = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val latestSelectedIndex by rememberUpdatedState(selectedIndex)

    val slotAnim = remember { Animatable(selectedIndex.toFloat()) }
    val pressAnim = remember { Animatable(0f) }
    var isPressed by remember { mutableStateOf(false) }
    var isDragging by remember { mutableStateOf(false) }
    var touchRelOffset by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(selectedIndex, isDragging, reducedMotion) {
        if (!isDragging) {
            val target = selectedIndex.toFloat()
            if (reducedMotion) {
                slotAnim.snapTo(target)
            } else {
                slotAnim.animateTo(
                    target,
                    spring(dampingRatio = 0.74f, stiffness = 240f),
                )
            }
        }
    }

    val isTravelling = !isDragging && abs(slotAnim.value - selectedIndex.toFloat()) > 0.06f
    val lensOpen = (isPressed || isDragging || isTravelling) && !reducedMotion

    LaunchedEffect(lensOpen, reducedMotion) {
        val targetPress = if (lensOpen) 1f else 0f
        if (reducedMotion) {
            pressAnim.snapTo(targetPress)
        } else {
            pressAnim.animateTo(
                targetPress,
                spring(dampingRatio = 0.58f, stiffness = 285f),
            )
        }
    }

    val pad = if (compact) 3.dp else 4.dp
    val itemVerticalPad = if (compact) 7.dp else 10.dp
    val itemHorizontalPad = if (compact) 4.dp else 8.dp
    val innerRadius = if (cornerRadius >= 100.dp) 999.dp else (cornerRadius - 4.dp).coerceAtLeast(8.dp)
    val count = options.size

    BoxWithConstraints(
        modifier = modifier.fillMaxWidth(),
    ) {
        val padPx = with(density) { pad.toPx() }
        val outerRadiusPx = with(density) { cornerRadius.toPx() }
        val innerRadiusPx = with(density) { innerRadius.toPx() }
        val innerWidthDp = (maxWidth - pad * 2).coerceAtLeast(1.dp)
        val slotWidthDp = innerWidthDp / count
        val slotWidthPx = with(density) { slotWidthDp.toPx() }.coerceAtLeast(1f)

        val currentSlot = slotAnim.value.coerceIn(0f, (count - 1).coerceAtLeast(0).toFloat())
        val orderedSlot = if (isLtr) currentSlot else (count - 1) - currentSlot
        val pillCenterX = padPx + slotWidthPx * (orderedSlot + 0.5f)
        val pressRaw = pressAnim.value
        val pressClamped = pressRaw.coerceIn(0f, 1f)

        val frostCenterCol = if (isDark) Color(0xFF2D333E) else Color(0xFFFFFFFF)
        val frostEdgeCol = if (isDark) Color(0xFF252A34) else Color(0xFFF3F5F9)

        // 第一层：无裁切双层交互透镜（轨道 + 全体基础文案统一录制进 sceneLayer，清透滑行时单层折射放大零重影）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .drawUnclippedControlLens(
                    overflowDp = 18.dp,
                    captureContentAsScene = true,
                    spec = {
                        val pillH = (size.height - padPx * 2f).coerceAtLeast(4f)
                        val pillCenterY = size.height * 0.5f
                        val p = pressRaw.coerceIn(-0.10f, 1.15f)
                        val pc = pressClamped
                        val frost = (0.97f * (1f - pc)).coerceIn(0.02f, 0.97f)
                        val clear = 1f - frost
                        val swellW = 1f + 0.12f * p
                        val swellH = 1f + 0.35f * p
                        val hx = (slotWidthPx * 0.5f) * swellW
                        val hy = (pillH * 0.5f) * swellH
                        val rad = minOf(innerRadiusPx * swellH, hx, hy)
                        LiquidControlLensSpec(
                            center = Offset(pillCenterX, pillCenterY),
                            halfSize = Size(hx, hy),
                            cornerRadiusPx = rad,
                            bevelPx = lerpFloat(pillH * 0.40f, minOf(hy * 0.98f, rad * 1.25f), pc),
                            refractPx = lerpFloat(3.dp.toPx(), 13.dp.toPx(), pc) * lerpFloat(0.08f, 1f, clear),
                            magnify = 0.16f * pc,
                            dispersion = 0.38f * clear,
                            blurCenterPx = lerpFloat(0.15f, 2.4f, frost),
                            blurEdgePx = lerpFloat(1.3f, 2.8f, frost),
                            surfaceColor = palette.surface,
                            frostCenterColor = frostCenterCol,
                            frostEdgeColor = frostEdgeCol,
                            frost = frost,
                            topReflection = 0.28f * clear,
                            innerShading = 0.11f * clear,
                            rimIntensity = lerpFloat(if (isDark) 0.28f else 0.18f, 0.72f, clear),
                            causticStrength = 0.10f * clear,
                            touchLightOffset = touchRelOffset,
                            touchLightRadiusPx = 54.dp.toPx(),
                            touchLightIntensity = 0.20f * pc,
                            shadowSoftnessPx = lerpFloat(6.dp.toPx(), 16.dp.toPx(), pc),
                            shadowOffsetYPx = lerpFloat(2.dp.toPx(), 8.dp.toPx(), pc),
                            shadowOpacity = lerpFloat(if (isDark) 0.22f else 0.08f, 0.18f, pc),
                        )
                    },
                    onDrawScene = {
                        val cr = CornerRadius(outerRadiusPx, outerRadiusPx)
                        drawRoundRect(
                            color = palette.surfaceSubtle,
                            cornerRadius = cr,
                        )
                        drawRoundRect(
                            color = palette.hairline,
                            cornerRadius = cr,
                            style = Stroke(width = 1.dp.toPx()),
                        )
                    },
                    onDrawFallbackLens = { lensSpec ->
                        val rectTopLeft = Offset(
                            lensSpec.center.x - slotWidthPx * 0.5f,
                            padPx,
                        )
                        val rectSize = Size(
                            slotWidthPx,
                            (size.height - padPx * 2f).coerceAtLeast(4f),
                        )
                        val cr = CornerRadius(innerRadiusPx, innerRadiusPx)
                        drawRoundRect(
                            color = frostCenterCol,
                            topLeft = rectTopLeft,
                            size = rectSize,
                            cornerRadius = cr,
                        )
                        drawRoundRect(
                            color = palette.hairlineStrong,
                            topLeft = rectTopLeft,
                            size = rectSize,
                            cornerRadius = cr,
                            style = Stroke(width = 1.dp.toPx()),
                        )
                    },
                )
                .pointerInput(count, slotWidthPx, padPx, isLtr, reducedMotion) {
                    val dragSlopPx = 3.5.dp.toPx()
                    val verticalAbortSlopPx = 8.dp.toPx()
                    fun xToSlotFloat(localX: Float): Float {
                        val rel = ((localX - padPx) / slotWidthPx) - 0.5f
                        val clampedOrdered = rel.coerceIn(0f, (count - 1).coerceAtLeast(0).toFloat())
                        return if (isLtr) clampedOrdered else (count - 1) - clampedOrdered
                    }

                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (down.isConsumed) return@awaitEachGesture
                        isPressed = true
                        val downX = down.position.x
                        val downY = down.position.y
                        var moved = false
                        var cancelled = false
                        val tappedSlot = ((downX - padPx) / slotWidthPx).toInt().coerceIn(0, (count - 1).coerceAtLeast(0)).let {
                            if (isLtr) it else (count - 1) - it
                        }
                        touchRelOffset = Offset(
                            downX - pillCenterX,
                            down.position.y - size.height * 0.5f,
                        )

                        var lastX = downX
                        var releasedCleanly = false
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                if (change == null) {
                                    cancelled = true
                                    break
                                }
                                if (change.isConsumed) {
                                    cancelled = true
                                    break
                                }
                                if (!change.pressed) {
                                    val outOfBounds = !moved && (
                                        change.position.x < -8.dp.toPx() ||
                                            change.position.x > size.width + 8.dp.toPx() ||
                                            change.position.y < -12.dp.toPx() ||
                                            change.position.y > size.height + 12.dp.toPx()
                                        )
                                    if (outOfBounds) {
                                        cancelled = true
                                    } else {
                                        releasedCleanly = true
                                    }
                                    break
                                }
                                lastX = change.position.x
                                val dx = lastX - downX
                                val dy = change.position.y - downY
                                if (!moved) {
                                    if (abs(dy) > verticalAbortSlopPx && abs(dy) > abs(dx)) {
                                        cancelled = true
                                        break
                                    }
                                    if (abs(dx) >= dragSlopPx && abs(dx) >= abs(dy)) {
                                        moved = true
                                        isDragging = true
                                        haptics.performFlameLightTick()
                                    }
                                }
                                if (moved) {
                                    change.consume()
                                    val nextSlot = xToSlotFloat(lastX)
                                    val nextOrdered = if (isLtr) nextSlot else (count - 1) - nextSlot
                                    val nextCenter = padPx + slotWidthPx * (nextOrdered + 0.5f)
                                    touchRelOffset = Offset(
                                        lastX - nextCenter,
                                        change.position.y - size.height * 0.5f,
                                    )
                                    scope.launch {
                                        slotAnim.snapTo(nextSlot)
                                    }
                                }
                            }
                        } finally {
                            isPressed = false
                            isDragging = false
                            touchRelOffset = Offset.Zero
                            if (!releasedCleanly || cancelled) {
                                val revertTarget = latestSelectedIndex.toFloat()
                                scope.launch {
                                    if (reducedMotion) {
                                        slotAnim.snapTo(revertTarget)
                                    } else {
                                        slotAnim.animateTo(revertTarget, spring(0.74f, 240f))
                                    }
                                }
                            }
                        }

                        if (releasedCleanly && !cancelled) {
                            val targetIdx = if (moved) {
                                slotAnim.value.roundToInt().coerceIn(0, latestOptions.lastIndex)
                            } else {
                                tappedSlot.coerceIn(0, latestOptions.lastIndex)
                            }
                            if (targetIdx != latestSelectedIndex) {
                                haptics.performFlameLightTick()
                                latestOnSelect(latestOptions[targetIdx].first)
                            } else if (moved) {
                                scope.launch {
                                    if (reducedMotion) {
                                        slotAnim.snapTo(targetIdx.toFloat())
                                    } else {
                                        slotAnim.animateTo(targetIdx.toFloat(), spring(0.74f, 240f))
                                    }
                                }
                            }
                        }
                    }
                }
                .padding(pad),
        ) {
            Row(modifier = Modifier.fillMaxWidth()) {
                options.forEachIndexed { idx, (value, label) ->
                    val isSelected = idx == selectedIndex
                    var optionFocused by remember(idx) { mutableStateOf(false) }
                    val pillShape = RoundedCornerShape(innerRadius)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .let { base ->
                                if (optionFocused) {
                                    base.border(1.5.dp, FlameThemeTokens.heatmapColors.accent, pillShape)
                                } else {
                                    base
                                }
                            }
                            .onFocusChanged { optionFocused = it.isFocused }
                            .onPreviewKeyEvent { event ->
                                if (event.type != KeyEventType.KeyDown) {
                                    false
                                } else if (event.nativeKeyEvent.repeatCount > 0) {
                                    event.key == Key.Enter ||
                                        event.key == Key.NumPadEnter ||
                                        event.key == Key.DirectionCenter ||
                                        event.key == Key.Spacebar
                                } else {
                                    when (event.key) {
                                        Key.Enter, Key.NumPadEnter, Key.DirectionCenter, Key.Spacebar -> {
                                            if (!isSelected) {
                                                haptics.performFlameLightTick()
                                                onSelect(value)
                                            }
                                            true
                                        }
                                        else -> false
                                    }
                                }
                            }
                            .focusable()
                            .semantics {
                                role = Role.Tab
                                this.selected = isSelected
                                onClick(label = label) {
                                    if (!isSelected) {
                                        haptics.performFlameLightTick()
                                        onSelect(value)
                                    }
                                    true
                                }
                            }
                            .padding(horizontal = itemHorizontalPad, vertical = itemVerticalPad),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.Medium,
                            color = palette.inkSecondary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // 第二层：仅在磨砂静止态显现的锐利选中前景文字（滑行清透态立即隐藏，彻底消除双层文字重影）
        val restingOverlayAlpha = (1f - pressClamped * 1.45f).coerceIn(0f, 1f)
        if (restingOverlayAlpha > 0.01f) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(pad)
                    .graphicsLayer { alpha = restingOverlayAlpha },
            ) {
                options.forEachIndexed { idx, (_, label) ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = itemHorizontalPad, vertical = itemVerticalPad),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (idx == selectedIndex) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.SemiBold,
                                color = palette.ink,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 自适应内容宽度 + 窄屏自动横向滚动的液态玻璃胶囊筛选条（专供 `FlameFilterChipRow` 多槽位/带计数筛选）：
 * - 每个筛选项完整保留自然文字与计数宽度，窄屏/矮横屏/大字号超宽时自动平滑横向滚动，绝不截断文字或数字；
 * - 宽屏空间充裕时自动铺满胶囊轨道；点击或横向拖拽时同样激活 `1.12× × 1.32×` 退霜清透放大水滴透镜；
 * - 完整支持实体键盘焦点、方向键与手势取消复位。
 */
@Composable
fun LiquidGlassScrollableFilterRow(
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (options.isEmpty()) return
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val reducedMotion = rememberReducedMotion()
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()

    val latestOptions by rememberUpdatedState(options)
    val latestOnSelect by rememberUpdatedState(onSelect)
    val selectedIndex = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val latestSelectedIndex by rememberUpdatedState(selectedIndex)

    val slotCentersPx = remember(options.size) {
        mutableStateListOf<Float>().apply { repeat(options.size) { add(0f) } }
    }
    val slotWidthsPx = remember(options.size) {
        mutableStateListOf<Float>().apply { repeat(options.size) { add(0f) } }
    }

    val pad = 3.dp
    val padPx = with(density) { pad.toPx() }
    val targetCenterX = padPx + (slotCentersPx.getOrNull(selectedIndex) ?: 0f)
    val targetWidthPx = (slotWidthsPx.getOrNull(selectedIndex) ?: 0f).coerceAtLeast(1f)
    val hasValidMeasure = targetWidthPx > 2f

    val centerAnim = remember { Animatable(0f) }
    val widthAnim = remember { Animatable(0f) }
    val pressAnim = remember { Animatable(0f) }
    var initializedMeasure by remember(options.size) { mutableStateOf(false) }
    var isPressed by remember { mutableStateOf(false) }
    var isDragging by remember { mutableStateOf(false) }
    var touchRelOffset by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(hasValidMeasure, targetCenterX, targetWidthPx, isDragging, reducedMotion) {
        if (!hasValidMeasure) return@LaunchedEffect
        if (!initializedMeasure) {
            initializedMeasure = true
            centerAnim.snapTo(targetCenterX)
            widthAnim.snapTo(targetWidthPx)
            return@LaunchedEffect
        }
        if (!isDragging) {
            if (reducedMotion) {
                centerAnim.snapTo(targetCenterX)
                widthAnim.snapTo(targetWidthPx)
            } else {
                launch {
                    centerAnim.animateTo(targetCenterX, spring(dampingRatio = 0.74f, stiffness = 245f))
                }
                launch {
                    widthAnim.animateTo(targetWidthPx, spring(dampingRatio = 0.76f, stiffness = 260f))
                }
            }
        }
    }

    LaunchedEffect(selectedIndex, hasValidMeasure, scrollState.maxValue) {
        if (!hasValidMeasure || scrollState.maxValue <= 0) return@LaunchedEffect
        val itemLeft = targetCenterX - targetWidthPx * 0.5f - padPx * 2f
        val itemRight = targetCenterX + targetWidthPx * 0.5f + padPx * 2f
        val viewLeft = scrollState.value.toFloat()
        val viewRight = viewLeft + scrollState.viewportSize.toFloat()
        val desiredScroll = when {
            itemLeft < viewLeft -> itemLeft.roundToInt().coerceAtLeast(0)
            itemRight > viewRight -> (itemRight - scrollState.viewportSize).roundToInt().coerceIn(0, scrollState.maxValue)
            else -> null
        }
        if (desiredScroll != null) {
            if (reducedMotion) {
                scrollState.scrollTo(desiredScroll)
            } else {
                scrollState.animateScrollTo(desiredScroll, spring(0.82f, 320f))
            }
        }
    }

    val isTravelling = hasValidMeasure && !isDragging && abs(centerAnim.value - targetCenterX) > targetWidthPx * 0.06f
    val lensOpen = (isPressed || isDragging || isTravelling) && !reducedMotion

    LaunchedEffect(lensOpen, reducedMotion) {
        val targetPress = if (lensOpen) 1f else 0f
        if (reducedMotion) {
            pressAnim.snapTo(targetPress)
        } else {
            pressAnim.animateTo(targetPress, spring(dampingRatio = 0.58f, stiffness = 285f))
        }
    }

    val frostCenterCol = if (isDark) Color(0xFF2D333E) else Color(0xFFFFFFFF)
    val frostEdgeCol = if (isDark) Color(0xFF252A34) else Color(0xFFF3F5F9)
    val pressRaw = pressAnim.value
    val pressClamped = pressRaw.coerceIn(0f, 1f)

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val minTrackWidth = maxWidth
        val scrollThresholdPx = with(density) { 8.dp.toPx() }
        val canScrollHorizontally = scrollState.maxValue > scrollThresholdPx

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(state = scrollState, enabled = canScrollHorizontally)
                .padding(vertical = 3.dp),
        ) {
            Box(
                modifier = Modifier
                    .widthIn(min = minTrackWidth)
                    .drawUnclippedControlLens(
                        overflowDp = 14.dp,
                        captureContentAsScene = true,
                        spec = {
                            val pillH = (size.height - padPx * 2f).coerceAtLeast(4f)
                            val pillCenterY = size.height * 0.5f
                            val p = pressRaw.coerceIn(-0.10f, 1.15f)
                            val pc = pressClamped
                            val frost = (0.97f * (1f - pc)).coerceIn(0.02f, 0.97f)
                            val clear = 1f - frost
                            val curW = if (initializedMeasure) widthAnim.value.coerceAtLeast(8f) else targetWidthPx
                            val curCx = if (initializedMeasure) centerAnim.value else targetCenterX
                            val swellW = 1f + 0.12f * p
                            val swellH = 1f + 0.28f * p
                            val hx = (curW * 0.5f) * swellW
                            val hy = (pillH * 0.5f) * swellH
                            val rad = minOf(hx, hy)
                            LiquidControlLensSpec(
                                center = Offset(curCx, pillCenterY),
                                halfSize = Size(hx, hy),
                                cornerRadiusPx = rad,
                                bevelPx = lerpFloat(pillH * 0.40f, hy * 0.96f, pc),
                                refractPx = lerpFloat(3.dp.toPx(), 12.dp.toPx(), pc) * lerpFloat(0.08f, 1f, clear),
                                magnify = 0.16f * pc,
                                dispersion = 0.38f * clear,
                                blurCenterPx = lerpFloat(0.15f, 2.4f, frost),
                                blurEdgePx = lerpFloat(1.3f, 2.8f, frost),
                                surfaceColor = palette.surface,
                                frostCenterColor = frostCenterCol,
                                frostEdgeColor = frostEdgeCol,
                                frost = frost,
                                topReflection = 0.28f * clear,
                                innerShading = 0.11f * clear,
                                rimIntensity = lerpFloat(if (isDark) 0.28f else 0.18f, 0.72f, clear),
                                causticStrength = 0.10f * clear,
                                touchLightOffset = touchRelOffset,
                                touchLightRadiusPx = 48.dp.toPx(),
                                touchLightIntensity = 0.20f * pc,
                                shadowSoftnessPx = lerpFloat(6.dp.toPx(), 14.dp.toPx(), pc),
                                shadowOffsetYPx = lerpFloat(2.dp.toPx(), 6.dp.toPx(), pc),
                                shadowOpacity = lerpFloat(if (isDark) 0.22f else 0.08f, 0.18f, pc),
                            )
                        },
                        onDrawScene = {
                            val cr = CornerRadius(size.height * 0.5f, size.height * 0.5f)
                            drawRoundRect(color = palette.surfaceSubtle, cornerRadius = cr)
                            drawRoundRect(
                                color = palette.hairline,
                                cornerRadius = cr,
                                style = Stroke(width = 1.dp.toPx()),
                            )
                        },
                        onDrawFallbackLens = { lensSpec ->
                            val topLeft = Offset(
                                lensSpec.center.x - lensSpec.halfSize.width,
                                padPx,
                            )
                            val rectSize = Size(
                                lensSpec.halfSize.width * 2f,
                                (size.height - padPx * 2f).coerceAtLeast(4f),
                            )
                            val cr = CornerRadius(rectSize.height * 0.5f, rectSize.height * 0.5f)
                            drawRoundRect(color = frostCenterCol, topLeft = topLeft, size = rectSize, cornerRadius = cr)
                            drawRoundRect(
                                color = palette.hairlineStrong,
                                topLeft = topLeft,
                                size = rectSize,
                                cornerRadius = cr,
                                style = Stroke(width = 1.dp.toPx()),
                            )
                        },
                    )
                    .pointerInput(options.size, canScrollHorizontally, padPx, reducedMotion) {
                        val dragSlopPx = 3.5.dp.toPx()
                        val verticalAbortSlopPx = 8.dp.toPx()
                        fun nearestSlotIndex(localX: Float): Int {
                            var bestIdx = 0
                            var bestDist = Float.MAX_VALUE
                            for (i in 0 until latestOptions.size) {
                                val cx = padPx + (slotCentersPx.getOrNull(i) ?: 0f)
                                val d = abs(localX - cx)
                                if (d < bestDist) {
                                    bestDist = d
                                    bestIdx = i
                                }
                            }
                            return bestIdx
                        }

                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (down.isConsumed) return@awaitEachGesture
                            isPressed = true
                            val downX = down.position.x
                            val downY = down.position.y
                            val tappedIdx = nearestSlotIndex(downX)
                            var moved = false
                            var cancelled = false
                            touchRelOffset = Offset(
                                downX - centerAnim.value,
                                downY - size.height * 0.5f,
                            )

                            var releasedCleanly = false
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id }
                                    if (change == null || change.isConsumed) {
                                        cancelled = true
                                        break
                                    }
                                    if (!change.pressed) {
                                        val outOfBounds = !moved && (
                                            change.position.x < -8.dp.toPx() ||
                                                change.position.x > size.width + 8.dp.toPx() ||
                                                change.position.y < -12.dp.toPx() ||
                                                change.position.y > size.height + 12.dp.toPx()
                                            )
                                        if (outOfBounds) {
                                            cancelled = true
                                        } else {
                                            releasedCleanly = true
                                        }
                                        break
                                    }
                                    val dx = change.position.x - downX
                                    val dy = change.position.y - downY
                                    if (!moved) {
                                        if (abs(dy) > verticalAbortSlopPx && abs(dy) > abs(dx)) {
                                            cancelled = true
                                            break
                                        }
                                        if (canScrollHorizontally && abs(dx) >= dragSlopPx) {
                                            // 超宽可滚动模式下把横滑手势让给外层 horizontalScroll，保证全部筛选项可顺畅滚出查看
                                            cancelled = true
                                            break
                                        }
                                        if (!canScrollHorizontally && abs(dx) >= dragSlopPx && abs(dx) >= abs(dy)) {
                                            moved = true
                                            isDragging = true
                                            haptics.performFlameLightTick()
                                        }
                                    }
                                    if (moved) {
                                        change.consume()
                                        val minCx = padPx + (slotCentersPx.firstOrNull() ?: 0f)
                                        val maxCx = padPx + (slotCentersPx.lastOrNull() ?: size.width.toFloat())
                                        val clampedCx = change.position.x.coerceIn(minOf(minCx, maxCx), maxOf(minCx, maxCx))
                                        val nearIdx = nearestSlotIndex(clampedCx)
                                        val nearW = (slotWidthsPx.getOrNull(nearIdx) ?: widthAnim.value).coerceAtLeast(12f)
                                        touchRelOffset = Offset(0f, change.position.y - size.height * 0.5f)
                                        scope.launch {
                                            centerAnim.snapTo(clampedCx)
                                            widthAnim.snapTo(nearW)
                                        }
                                    }
                                }
                            } finally {
                                isPressed = false
                                isDragging = false
                                touchRelOffset = Offset.Zero
                                if (!releasedCleanly || cancelled) {
                                    val revCx = padPx + (slotCentersPx.getOrNull(latestSelectedIndex) ?: 0f)
                                    val revW = (slotWidthsPx.getOrNull(latestSelectedIndex) ?: widthAnim.value).coerceAtLeast(12f)
                                    scope.launch {
                                        if (reducedMotion) {
                                            centerAnim.snapTo(revCx)
                                            widthAnim.snapTo(revW)
                                        } else {
                                            launch { centerAnim.animateTo(revCx, spring(0.74f, 245f)) }
                                            launch { widthAnim.animateTo(revW, spring(0.76f, 260f)) }
                                        }
                                    }
                                }
                            }

                            if (releasedCleanly && !cancelled) {
                                val targetIdx = if (moved) nearestSlotIndex(centerAnim.value) else tappedIdx
                                if (targetIdx != latestSelectedIndex) {
                                    haptics.performFlameLightTick()
                                    latestOnSelect(latestOptions[targetIdx].first)
                                } else if (moved) {
                                    val revCx = padPx + (slotCentersPx.getOrNull(targetIdx) ?: 0f)
                                    val revW = (slotWidthsPx.getOrNull(targetIdx) ?: widthAnim.value).coerceAtLeast(12f)
                                    scope.launch {
                                        launch { centerAnim.animateTo(revCx, spring(0.74f, 245f)) }
                                        launch { widthAnim.animateTo(revW, spring(0.76f, 260f)) }
                                    }
                                }
                            }
                        }
                    }
                    .padding(pad),
            ) {
                Row(
                    modifier = Modifier.widthIn(min = (minTrackWidth - pad * 2).coerceAtLeast(1.dp)),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    options.forEachIndexed { idx, (value, label) ->
                        val isSelected = idx == selectedIndex
                        var optionFocused by remember(value) { mutableStateOf(false) }
                        val pillShape = RoundedCornerShape(999.dp)
                        Box(
                            modifier = Modifier
                                .onPlaced { coords ->
                                    val posX = coords.positionInParent().x
                                    val w = coords.size.width.toFloat()
                                    if (idx < slotCentersPx.size) {
                                        val cx = posX + w * 0.5f
                                        if (abs(slotCentersPx[idx] - cx) > 0.5f) slotCentersPx[idx] = cx
                                        if (abs(slotWidthsPx[idx] - w) > 0.5f) slotWidthsPx[idx] = w
                                    }
                                }
                                .let { base ->
                                    if (optionFocused) {
                                        base.border(1.5.dp, FlameThemeTokens.heatmapColors.accent, pillShape)
                                    } else {
                                        base
                                    }
                                }
                                .onFocusChanged { optionFocused = it.isFocused }
                                .onPreviewKeyEvent { event ->
                                    if (event.type != KeyEventType.KeyDown) {
                                        false
                                    } else if (event.nativeKeyEvent.repeatCount > 0) {
                                        event.key == Key.Enter ||
                                            event.key == Key.NumPadEnter ||
                                            event.key == Key.DirectionCenter ||
                                            event.key == Key.Spacebar
                                    } else {
                                        when (event.key) {
                                            Key.Enter, Key.NumPadEnter, Key.DirectionCenter, Key.Spacebar -> {
                                                if (!isSelected) {
                                                    haptics.performFlameLightTick()
                                                    onSelect(value)
                                                }
                                                true
                                            }
                                            else -> false
                                        }
                                    }
                                }
                                .focusable()
                                .semantics {
                                    role = Role.Tab
                                    this.selected = isSelected
                                    onClick(label = label) {
                                        if (!isSelected) {
                                            haptics.performFlameLightTick()
                                            onSelect(value)
                                        }
                                        true
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.Medium,
                                color = palette.inkSecondary,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }

            val restingOverlayAlpha = (1f - pressClamped * 1.45f).coerceIn(0f, 1f)
            if (restingOverlayAlpha > 0.01f) {
                Row(
                    modifier = Modifier
                        .widthIn(min = minTrackWidth)
                        .padding(pad)
                        .graphicsLayer { alpha = restingOverlayAlpha },
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    options.forEachIndexed { idx, (_, label) ->
                        Box(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                fontWeight = if (idx == selectedIndex) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (idx == selectedIndex) palette.ink else Color.Transparent,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 24 小时滚筒时间选择器 3D 圆柱透视纯数学模型（1:1 对齐 `GlassClockReel.tsx` 真实圆柱 Y 投影 + 纵向透视压缩）：
 * - [translationYDeltaPx] 将 `LazyColumn` 的线性行间距精确包裹到半径 [drumRadiusPx] 的三维圆柱表面（`R * sin(theta) - y`）；
 * - [scale] 为横向透视缩放 `p`，[scaleY] 为纵向圆柱余弦透视压缩 `p * cos(theta)`；
 * - 开启 `prefers-reduced-motion` 时完全展平。
 */
@Immutable
data class WheelItem3DTransform(
    val rotationXDeg: Float,
    val scale: Float,
    val alpha: Float,
    val scaleY: Float = scale,
    val translationYDeltaPx: Float = 0f,
)

object WheelDrum3DMath {
    private const val MAX_TILT_DEG = 66f
    private const val STEP_ANGLE_RAD = (21.0 * PI / 180.0).toFloat()

    fun computeTransform(
        offsetFromCenterPx: Float,
        drumRadiusPx: Float,
        reducedMotion: Boolean = false,
        rowHeightPx: Float = drumRadiusPx / 2.45f,
    ): WheelItem3DTransform {
        if (!offsetFromCenterPx.isFinite() || drumRadiusPx <= 1f || rowHeightPx <= 1f) {
            return WheelItem3DTransform(rotationXDeg = 0f, scale = 1f, alpha = 1f)
        }
        val norm = (offsetFromCenterPx / drumRadiusPx).coerceIn(-0.98f, 0.98f)
        if (reducedMotion) {
            val calmAlpha = (1f - abs(norm) * 0.72f).coerceIn(0.24f, 1f)
            return WheelItem3DTransform(
                rotationXDeg = 0f,
                scale = 1f,
                alpha = calmAlpha,
                scaleY = 1f,
                translationYDeltaPx = 0f,
            )
        }
        val rowOffset = offsetFromCenterPx / rowHeightPx
        val thetaRad = (rowOffset * STEP_ANGLE_RAD).coerceIn(-1.42f, 1.42f)
        val cosTheta = cos(thetaRad.toDouble()).toFloat().coerceIn(0.12f, 1f)
        val sinTheta = sin(thetaRad.toDouble()).toFloat()
        val depth = drumRadiusPx * 4f
        val p = depth / (depth + drumRadiusPx * (1f - cosTheta))
        val scaleX = (1.02f * p).coerceIn(0.76f, 1.02f)
        val foreshortenedY = (scaleX * cosTheta).coerceIn(0.18f, 1.02f)
        val projectedY = drumRadiusPx * sinTheta
        val deltaY = projectedY - offsetFromCenterPx
        val rotationX = -(thetaRad * (180f / PI.toFloat())).coerceIn(-MAX_TILT_DEG, MAX_TILT_DEG)
        val fadeAlpha = cosTheta.toDouble().pow(1.55).toFloat().coerceIn(0.12f, 1f)
        return WheelItem3DTransform(
            rotationXDeg = rotationX,
            scale = scaleX,
            alpha = fadeAlpha,
            scaleY = foreshortenedY,
            translationYDeltaPx = deltaY,
        )
    }
}

/**
 * 根级全屏主题切换冲击波触发控制器：
 * - 日常空闲帧 **0 离屏录制开销**；
 * - 仅在触发浅色/深色切换瞬间按需抓取 1 帧旧主题整屏 `ImageBitmap`，立即应用新主题，
 *   并在顶层通过 `THEME_SHOCKWAVE_SHADER_AGSL` 执行高斯曲面隆起折射 + RGB 色散 + 炽焰琥珀光环扫屏。
 */
@Stable
interface LiquidThemeWaveController {
    fun switchTheme(
        originInRootPx: Offset?,
        animateWave: Boolean = true,
        commitThemeChange: () -> Unit,
    )
}

private object NoOpLiquidThemeWaveController : LiquidThemeWaveController {
    override fun switchTheme(
        originInRootPx: Offset?,
        animateWave: Boolean,
        commitThemeChange: () -> Unit,
    ) {
        commitThemeChange()
    }
}

// Match the center sweep in glass-wave-model.ts. After 60% of the travel the
// front is offscreen. Android has no lingering edge particles to keep drawing.
internal object ThemeWaveTiming {
    const val gatherMs = 250
    const val travelMs = 3430
    const val durationMs = gatherMs + travelMs * 3 / 5
    private val travel = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
    private val finalRadius = travel.transform(0.6f)

    // A theme change can occupy the UI thread for several frames. Don't let
    // that first delayed frame consume the entire visible part of the sweep.
    fun advance(elapsedMs: Float, frameMs: Float, durationScale: Float): Float {
        val end = durationMs.toFloat()
        if (durationScale <= 0f || frameMs >= end) return end
        return (elapsedMs + frameMs.coerceIn(0f, 50f) / durationScale).coerceAtMost(end)
    }

    fun progress(elapsedMs: Float): Float {
        val fraction = ((elapsedMs - gatherMs) / travelMs).coerceIn(0f, 0.6f)
        return travel.transform(fraction) / finalRadius
    }

    fun gathered(elapsedMs: Float): Float = smooth(elapsedMs / gatherMs)

    // The center sweep builds its lens after launch, then settles before the tail ends.
    fun energy(elapsedMs: Float): Float {
        val t = (elapsedMs - gatherMs) / travelMs
        return smooth(t / 0.05f) * (1f - smooth((t - 0.2f) / 0.35f))
    }

    private fun smooth(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

private suspend fun MutableFloatState.playThemeWave() {
    val scale = coroutineContext[MotionDurationScale]
    floatValue = 0f
    var previous = withFrameNanos { it }
    while (floatValue < ThemeWaveTiming.durationMs) {
        val now = withFrameNanos { it }
        floatValue = ThemeWaveTiming.advance(floatValue, (now - previous) / 1_000_000f, scale?.scaleFactor ?: 1f)
        previous = now
    }
}

val LocalLiquidThemeWaveTrigger = staticCompositionLocalOf<LiquidThemeWaveController> {
    NoOpLiquidThemeWaveController
}

@Composable
fun LiquidGlassThemeWaveHost(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val reducedMotion = rememberReducedMotion()
    val scope = rememberCoroutineScope()
    val captureLayer = rememberGraphicsLayer()

    var captureArmed by remember { mutableStateOf(false) }
    var frozenBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var activeShockwaveShader by remember { mutableStateOf<Any?>(null) }
    var waveOriginPx by remember { mutableStateOf<Offset?>(null) }
    var requestGeneration by remember { mutableLongStateOf(0L) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    val waveTime = remember { mutableFloatStateOf(ThemeWaveTiming.durationMs.toFloat()) }

    val controller = remember(reducedMotion, scope, captureLayer) {
        object : LiquidThemeWaveController {
            override fun switchTheme(
                originInRootPx: Offset?,
                animateWave: Boolean,
                commitThemeChange: () -> Unit,
            ) {
                val myGen = requestGeneration + 1L
                requestGeneration = myGen
                activeJob?.cancel()
                activeJob = null
                captureArmed = false

                if (!animateWave || reducedMotion) {
                    frozenBitmap = null
                    activeShockwaveShader = null
                    commitThemeChange()
                    waveTime.floatValue = ThemeWaveTiming.durationMs.toFloat()
                    return
                }
                waveOriginPx = originInRootPx
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    frozenBitmap = null
                    activeShockwaveShader = null
                    commitThemeChange()
                    activeJob = scope.launch { waveTime.playThemeWave() }
                    return
                }
                activeJob = scope.launch {
                    try {
                        captureArmed = true
                        repeat(2) { withFrameNanos { } }
                        if (requestGeneration != myGen) return@launch
                        val captured = runCatching { captureLayer.toImageBitmap() }.getOrNull()
                        captureArmed = false
                        if (requestGeneration != myGen) return@launch
                        val freshShader = if (captured != null) {
                            runCatching { RuntimeShader(THEME_SHOCKWAVE_SHADER_AGSL) }.getOrNull()
                        } else {
                            null
                        }
                        frozenBitmap = captured
                        activeShockwaveShader = freshShader
                        commitThemeChange()
                        waveTime.playThemeWave()
                    } finally {
                        if (requestGeneration == myGen) {
                            captureArmed = false
                            frozenBitmap = null
                            activeShockwaveShader = null
                        }
                    }
                }
            }
        }
    }

    val cachedBitmapShader = remember(frozenBitmap) {
        val bmp = frozenBitmap
        if (bmp != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                BitmapShader(bmp.asAndroidBitmap(), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }.getOrNull()
        } else {
            null
        }
    }

    CompositionLocalProvider(LocalLiquidThemeWaveTrigger provides controller) {
        Box(modifier = modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        if (captureArmed) {
                            captureLayer.record {
                                this@drawWithContent.drawContent()
                            }
                            drawLayer(captureLayer)
                        } else {
                            drawContent()
                        }
                    },
            ) {
                content()
            }

            // Read the clock in draw, so sweeping does not recompose the entire shell.
            if (!reducedMotion) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val elapsed = waveTime.floatValue
                    if (elapsed >= ThemeWaveTiming.durationMs) return@Canvas
                    val p = ThemeWaveTiming.progress(elapsed)
                    val gathered = ThemeWaveTiming.gathered(elapsed)
                    val currentShader = activeShockwaveShader
                    val origin = waveOriginPx ?: Offset(size.width * 0.5f, size.height * 0.72f)
                    val cx = origin.x.coerceIn(0f, size.width)
                    val cy = origin.y.coerceIn(0f, size.height)
                    val cornerDist = maxOf(
                        hypot(cx, cy),
                        hypot(size.width - cx, cy),
                        hypot(cx, size.height - cy),
                        hypot(size.width - cx, size.height - cy),
                    )
                    val bandWidth = (size.minDimension * 0.16f).coerceIn(72f, 220f)
                    val maxR = cornerDist + bandWidth * 1.55f
                    val initialRadius = 18.dp.toPx() + 33.6.dp.toPx() * (1f - gathered)
                    val frontR = initialRadius + (maxR - initialRadius) * p
                    val fade = gathered * (1f - p * p)

                    if (
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        currentShader is RuntimeShader &&
                        cachedBitmapShader != null
                    ) {
                        currentShader.setInputShader("oldScreen", cachedBitmapShader)
                        currentShader.setFloatUniform("uSize", size.width.coerceAtLeast(2f), size.height.coerceAtLeast(2f))
                        currentShader.setFloatUniform("uOrigin", cx, cy)
                        currentShader.setFloatUniform("uFrontRadius", frontR)
                        currentShader.setFloatUniform("uBandWidth", bandWidth)
                        currentShader.setFloatUniform("uAmplitude", 20.4.dp.toPx() * ThemeWaveTiming.energy(elapsed))
                        currentShader.setFloatUniform("uFade", fade)
                        currentShader.setFloatUniform("uGather", gathered)
                        drawRect(brush = ShaderBrush(currentShader))
                    } else {
                        drawCircle(
                            brush = Brush.radialGradient(
                                // A constant-width crest instead of tinting the whole disc.
                                0f to Color.Transparent,
                                (1f - bandWidth / (frontR + bandWidth * 0.5f)).coerceAtLeast(0.001f) to Color.Transparent,
                                (1f - 0.5f * bandWidth / (frontR + bandWidth * 0.5f)) to
                                    Color(0xFFFB923C).copy(alpha = 0.44f * fade),
                                1f to Color.Transparent,
                                center = Offset(cx, cy),
                                radius = (frontR + bandWidth * 0.5f).coerceAtLeast(8f),
                            ),
                            radius = (frontR + bandWidth * 0.5f).coerceAtLeast(8f),
                            center = Offset(cx, cy),
                        )
                        drawCircle(
                            color = Color(0xFFFFEDD5).copy(alpha = 0.58f * fade),
                            radius = frontR.coerceAtLeast(2f),
                            center = Offset(cx, cy),
                            style = Stroke(width = 2.2.dp.toPx()),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 局部主题切换琥珀光波兼容层（当页面未包裹在根级 [LiquidGlassThemeWaveHost] 内时作为回退遮罩）。
 */
@Composable
fun LiquidGlassThemeWaveOverlay(
    triggerToken: Int,
    originNormalized: Offset = Offset(0.5f, 0.72f),
    modifier: Modifier = Modifier,
) {
    val reducedMotion = rememberReducedMotion()
    val waveTime = remember { mutableFloatStateOf(ThemeWaveTiming.durationMs.toFloat()) }

    LaunchedEffect(triggerToken) {
        if (triggerToken <= 0 || reducedMotion) {
            waveTime.floatValue = ThemeWaveTiming.durationMs.toFloat()
            return@LaunchedEffect
        }
        waveTime.playThemeWave()
    }

    if (reducedMotion) return
    Canvas(modifier = modifier.fillMaxSize()) {
        val elapsed = waveTime.floatValue
        if (elapsed >= ThemeWaveTiming.durationMs) return@Canvas
        val p = ThemeWaveTiming.progress(elapsed)
        val cx = size.width * originNormalized.x.coerceIn(0.05f, 0.95f)
        val cy = size.height * originNormalized.y.coerceIn(0.05f, 0.95f)
        val maxR = hypot(size.width, size.height) * 1.08f
        val frontR = maxR * p
        val fade = ThemeWaveTiming.gathered(elapsed) * (1f - p * p)
        val bandWidth = (size.minDimension * 0.22f * (0.55f + 0.45f * fade)).coerceAtLeast(24f)

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color.Transparent,
                    Color(0xFF9A3412).copy(alpha = 0.16f * fade),
                    Color(0xFFEA580C).copy(alpha = 0.34f * fade),
                    Color(0xFFFB923C).copy(alpha = 0.44f * fade),
                    Color(0xFFFFEDD5).copy(alpha = 0.52f * fade),
                    Color.Transparent,
                ),
                center = Offset(cx, cy),
                radius = (frontR + bandWidth * 0.5f).coerceAtLeast(8f),
            ),
            radius = (frontR + bandWidth * 0.5f).coerceAtLeast(8f),
            center = Offset(cx, cy),
        )
        drawCircle(
            color = Color(0xFFFFEDD5).copy(alpha = 0.58f * fade),
            radius = frontR.coerceAtLeast(2f),
            center = Offset(cx, cy),
            style = Stroke(width = 2.2.dp.toPx()),
        )
    }
}

/**
 * 升级版 A 款流焰液态丝绸背景 AGSL（对齐 WebGL2 `fluid-flame.tsx` `SG-F3` 色盘 + 高度场法线镜面高光 + 触控涡流尾迹）：
 * - 通过有限差分对域扭曲烟雾高度场求三维法线，叠加丝绸脊线镜面高光，呈现流体玻璃油墨质感而非平面雾团；
 * - 事件驱动推进相位：入场自动流淌 4.8 秒后优雅静置为 0 FPS，手指触摸/划动时立即重新注入流体动能，兼顾惊艳观感与零常驻耗电。
 */
private const val ONBOARDING_FLUID_AGSL = """
uniform float2 size;
uniform float time;
uniform float2 pointer;
uniform float2 prevPointer;
uniform float pointerEnergy;
uniform float isDark;

float hash21(float2 p) {
    return fract(sin(dot(p, float2(127.1, 311.7))) * 43758.5453123);
}

float noise2d(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    float2 u = f * f * (3.0 - 2.0 * f);
    return mix(
        mix(hash21(i + float2(0.0, 0.0)), hash21(i + float2(1.0, 0.0)), u.x),
        mix(hash21(i + float2(0.0, 1.0)), hash21(i + float2(1.0, 1.0)), u.x),
        u.y
    );
}

float fbm(float2 p) {
    float v = 0.0;
    float a = 0.5;
    for (int i = 0; i < 4; i++) {
        v += a * noise2d(p);
        p = float2(p.x * 1.6 - p.y * 1.2, p.x * 1.2 + p.y * 1.6) + float2(1.7, 9.2);
        a *= 0.5;
    }
    return v;
}

float fluidField(float2 p, float2 ptr, float2 prevPtr, float energy, float t) {
    float2 toPtr = p - ptr;
    float swirl1 = exp(-dot(toPtr, toPtr) * 5.6);
    float2 toPrev = p - prevPtr;
    float swirl2 = exp(-dot(toPrev, toPrev) * 4.2) * 0.65;
    float2 dragVec = ptr - prevPtr;
    float2 advected = p - dragVec * (swirl1 * (0.85 + 0.65 * energy)) +
        float2(-toPtr.y, toPtr.x) * (swirl1 * (0.36 + 0.28 * energy)) +
        float2(toPrev.y, -toPrev.x) * (swirl2 * 0.22);

    float2 q = float2(
        fbm(advected * 2.15 + float2(t * 0.18, -t * 0.13)),
        fbm(advected * 2.15 + float2(4.2 - t * 0.15, 1.9 + t * 0.16))
    );
    float2 r = float2(
        fbm(advected * 2.65 + 2.35 * q + float2(1.7, 9.2) + 0.20 * t),
        fbm(advected * 2.65 + 2.35 * q + float2(8.3, 2.8) - 0.16 * t)
    );
    return fbm(advected * 2.3 + 2.15 * r);
}

half4 main(float2 fragCoord) {
    float2 uv = fragCoord / max(size, float2(1.0));
    float aspect = size.x / max(1.0, size.y);
    float2 p = float2((uv.x - 0.5) * aspect, uv.y - 0.5);
    float2 ptr = float2((pointer.x - 0.5) * aspect, pointer.y - 0.5);
    float2 prevPtr = float2((prevPointer.x - 0.5) * aspect, prevPointer.y - 0.5);

    float eps = 0.008;
    float h = fluidField(p, ptr, prevPtr, pointerEnergy, time);
    float hx = fluidField(p + float2(eps, 0.0), ptr, prevPtr, pointerEnergy, time);
    float hy = fluidField(p + float2(0.0, eps), ptr, prevPtr, pointerEnergy, time);
    float3 normal = normalize(float3(-(hx - h) / eps * 0.26, -(hy - h) / eps * 0.26, 1.0));
    float3 lightDir = normalize(float3(-0.38, -0.52, 0.76));
    float spec = pow(max(0.0, dot(normal, lightDir)), 14.0);
    float rimCrest = pow(clamp(1.0 - normal.z, 0.0, 1.0), 2.2);

    float ptrGlow = exp(-dot(p - ptr, p - ptr) * 5.2) * (0.45 + 0.55 * pointerEnergy);
    float emberRibbon = smoothstep(0.24, 0.86, h) * (0.58 + 0.42 * ptrGlow);
    float goldCrest = smoothstep(0.48, 0.94, hx) * (0.45 + 0.55 * rimCrest);
    float cobaltWave = smoothstep(0.30, 0.90, hy) * (1.0 - uv.y * 0.30);

    if (isDark > 0.5) {
        float3 base = mix(float3(0.056, 0.060, 0.070), float3(0.066, 0.078, 0.104), uv.y);
        base += float3(0.92, 0.35, 0.05) * (emberRibbon * 0.32);
        base += float3(0.98, 0.66, 0.22) * (goldCrest * 0.22 + ptrGlow * 0.14);
        base += float3(0.22, 0.52, 0.96) * (cobaltWave * 0.24);
        base += float3(1.0, 0.88, 0.74) * (spec * 0.22);
        return half4(half3(clamp(base, 0.0, 1.0)), 1.0);
    } else {
        float3 base = mix(float3(0.980, 0.982, 0.990), float3(0.956, 0.965, 0.984), uv.y);
        base = mix(base, float3(0.994, 0.855, 0.742), clamp(emberRibbon * 0.44 + ptrGlow * 0.20, 0.0, 0.56));
        base = mix(base, float3(0.998, 0.924, 0.790), clamp(goldCrest * 0.30, 0.0, 0.38));
        base = mix(base, float3(0.848, 0.914, 0.994), clamp(cobaltWave * 0.36, 0.0, 0.44));
        base += float3(1.0, 0.98, 0.95) * (spec * 0.26);
        return half4(half3(clamp(base, 0.0, 1.0)), 1.0);
    }
}
"""

/**
 * 7 步新手向导专属「A 款流焰液态丝绸」触控交互背景 + 实时液态折射源提供器：
 * - 将动态流体 `Canvas` 直接录制进 `LayerLiquidBackdrop` 并注入 `LocalLiquidGlassBackdrop`，
 *   令上方所有玻璃卡片与滑块真实折射流动中的琥珀×钴蓝丝绸烟涡；
 * - 入场流淌 4.8 秒后自动收敛静置（0 FPS），手指滑动时实时唤醒并产生涡流拖拽高光。
 */
@Composable
fun OnboardingFluidFlameBackdrop(
    isDark: Boolean,
    baseColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val reducedMotion = rememberReducedMotion()
    val scope = rememberCoroutineScope()
    var touchNorm by remember { mutableStateOf(Offset(0.38f, 0.28f)) }
    var prevTouchNorm by remember { mutableStateOf(Offset(0.28f, 0.36f)) }
    var wakeNonce by remember { mutableIntStateOf(0) }
    var isTouching by remember { mutableStateOf(false) }

    var phase by remember { mutableFloatStateOf(1.25f) }
    val energyAnim = remember { Animatable(if (reducedMotion) 0f else 1f) }

    LaunchedEffect(wakeNonce, isTouching, reducedMotion) {
        if (reducedMotion) {
            energyAnim.snapTo(0f)
            return@LaunchedEffect
        }
        var lastNs = 0L
        val settleStartNs = System.nanoTime()
        while (true) {
            var shouldBreak = false
            withFrameNanos { nowNs ->
                val dt = if (lastNs == 0L) 0.016f else ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
                lastNs = nowNs
                val elapsedSec = (nowNs - settleStartNs) / 1_000_000_000f
                val activeBoost = when {
                    isTouching -> 1f
                    elapsedSec < 4.8f -> (1f - elapsedSec / 4.8f).coerceIn(0.08f, 1f)
                    else -> 0f
                }
                phase += dt * (0.45f + 1.35f * activeBoost)
                if (!isTouching && elapsedSec >= 4.8f) {
                    shouldBreak = true
                }
            }
            if (shouldBreak) break
        }
    }

    LaunchedEffect(isTouching, reducedMotion) {
        if (reducedMotion) {
            energyAnim.snapTo(0f)
        } else if (isTouching) {
            energyAnim.animateTo(1f, spring(0.75f, 300f))
        } else {
            energyAnim.animateTo(0.18f, tween(900, easing = FlameMotionSpec.easeOut))
        }
    }

    val agslShader: Any? = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { RuntimeShader(ONBOARDING_FLUID_AGSL) }.getOrNull()
        } else {
            null
        }
    }

    val liveFluidBackdrop = rememberLayerLiquidBackdrop()

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(reducedMotion) {
                if (reducedMotion) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    isTouching = true
                    wakeNonce += 1
                    if (size.width > 0 && size.height > 0) {
                        val next = Offset(
                            (down.position.x / size.width).coerceIn(0f, 1f),
                            (down.position.y / size.height).coerceIn(0f, 1f),
                        )
                        prevTouchNorm = touchNorm
                        touchNorm = next
                    }
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val active = event.changes.firstOrNull { it.pressed } ?: break
                        if (size.width > 0 && size.height > 0) {
                            val next = Offset(
                                (active.position.x / size.width).coerceIn(0f, 1f),
                                (active.position.y / size.height).coerceIn(0f, 1f),
                            )
                            prevTouchNorm = lerp(prevTouchNorm, touchNorm, 0.35f)
                            touchNorm = next
                        }
                    }
                    isTouching = false
                    scope.launch { wakeNonce += 1 }
                }
            },
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .liquidBackdropSource(liveFluidBackdrop),
        ) {
            if (!reducedMotion && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && agslShader is RuntimeShader) {
                agslShader.setFloatUniform("size", size.width.coerceAtLeast(1f), size.height.coerceAtLeast(1f))
                agslShader.setFloatUniform("time", phase)
                agslShader.setFloatUniform("pointer", touchNorm.x, touchNorm.y)
                agslShader.setFloatUniform("prevPointer", prevTouchNorm.x, prevTouchNorm.y)
                agslShader.setFloatUniform("pointerEnergy", energyAnim.value)
                agslShader.setFloatUniform("isDark", if (isDark) 1f else 0f)
                drawRect(brush = ShaderBrush(agslShader))
            } else {
                drawRect(baseColor)
                val emberCenter = Offset(
                    size.width * touchNorm.x.coerceIn(0.15f, 0.85f),
                    size.height * touchNorm.y.coerceIn(0.12f, 0.85f),
                )
                val cobaltCenter = Offset(size.width * 0.82f, size.height * 0.22f)
                val r = size.maxDimension * 0.65f
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0xFFEA580C).copy(alpha = if (isDark) 0.20f else 0.12f),
                            Color.Transparent,
                        ),
                        center = emberCenter,
                        radius = r,
                    ),
                )
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0xFF2563EB).copy(alpha = if (isDark) 0.16f else 0.09f),
                            Color.Transparent,
                        ),
                        center = cobaltCenter,
                        radius = r,
                    ),
                )
            }
        }
        CompositionLocalProvider(LocalLiquidGlassBackdrop provides liveFluidBackdrop) {
            content()
        }
    }
}

private fun lerp(a: Offset, b: Offset, t: Float): Offset =
    Offset(lerpFloat(a.x, b.x, t), lerpFloat(a.y, b.y, t))
