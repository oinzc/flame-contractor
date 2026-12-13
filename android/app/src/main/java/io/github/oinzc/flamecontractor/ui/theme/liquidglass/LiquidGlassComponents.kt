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

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.oinzc.flamecontractor.ui.components.performFlameLightTick
import io.github.oinzc.flamecontractor.ui.components.rememberReducedMotion
import io.github.oinzc.flamecontractor.ui.theme.FlameThemeTokens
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
 * 旗舰级防误触「液态玻璃右滑确认胶囊条」：
 * - 轨道内嵌独立 `LayerLiquidBackdrop`，拖动时折射透镜滑块实时采样并色散放大下方进度条与文案；
 * - 右滑至终点触发触觉确认与弹簧回弹，中途松手自动弹簧回弹至起点；
 * - 严格遵守 `prefers-reduced-motion` 并内置无障碍语义动作（TalkBack 用户可直接激活确认）。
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

    val parentBackdrop = LocalLiquidGlassBackdrop.current ?: rememberAmbientFlameBackdrop(
        isDark = isDark,
        baseColor = palette.surface,
        accentColor = accentColor,
    )
    val trackBackdrop = rememberLayerLiquidBackdrop()
    val combinedThumbBackdrop = rememberCombinedLiquidBackdrop(
        parentBackdrop,
        remember(trackBackdrop) {
            TransformedLiquidBackdrop(trackBackdrop) { drawInner ->
                scale(1.06f, 1.04f) {
                    drawInner()
                }
            }
        },
    )

    val latestOnConfirmed by rememberUpdatedState(onConfirmed)
    var isConfirmed by remember(resetKey) { mutableStateOf(false) }
    var isDragging by remember(resetKey) { mutableStateOf(false) }
    var crossedMidpoint by remember(resetKey) { mutableStateOf(false) }
    var dragVelocityPx by remember(resetKey) { mutableFloatStateOf(0f) }

    val progressAnim = remember(resetKey) { Animatable(0f) }
    val pressAnim = remember(resetKey) { Animatable(0f) }

    LaunchedEffect(enabled) {
        if (!enabled && !isConfirmed && progressAnim.value > 0f) {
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
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = a11yDesc
                stateDescription = if (isConfirmed) "已确认" else "待滑动确认"
                if (enabled && !isConfirmed) {
                    onClick(label = label) {
                        isConfirmed = true
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        scope.launch {
                            progressAnim.snapTo(1f)
                        }
                        latestOnConfirmed()
                        true
                    }
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val trackWidthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val thumbWidthPx = with(density) { thumbWidth.toPx() }
        val insetPx = with(density) { thumbInset.toPx() }
        val maxTravelPx = SlideToConfirmMath.maxTravelPx(trackWidthPx, thumbWidthPx, insetPx)
        val progress = progressAnim.value
        val pressProgress = pressAnim.value

        // 轨道层（作为 thumb 的实时背景折射源）
        Box(
            modifier = Modifier
                .fillMaxSize()
                .liquidBackdropSource(trackBackdrop)
                .drawLiquidBackdrop(
                    backdrop = parentBackdrop,
                    shape = { capsuleShape },
                    effects = {
                        vibrancy()
                        blur(10.dp.toPx())
                        lens(
                            refractionHeight = 10.dp.toPx(),
                            refractionAmount = 14.dp.toPx(),
                            depthEffect = false,
                            chromaticAberration = false,
                        )
                    },
                    highlight = { LiquidGlassDefaults.highlight(isDark, intensity = 0.72f) },
                    innerShadow = { LiquidGlassDefaults.innerShadow(isDark) },
                    onDrawSurface = {
                        drawRect(
                            if (isDark) Color(0xAD1A1F28) else Color(0xCCFFFFFF),
                        )
                        drawRect(accentColor.copy(alpha = if (isDark) 0.08f else 0.06f))
                    },
                    onDrawFallbackSurface = {
                        drawRect(
                            if (isDark) Color(0xEB1D222C) else Color(0xF0FFFFFF),
                        )
                        drawRect(accentColor.copy(alpha = if (isDark) 0.11f else 0.08f))
                    },
                )
                .liquidGlassRimOverlay(
                    shape = capsuleShape,
                    isDark = isDark,
                    accentBorder = accentColor.copy(alpha = if (isDark) 0.34f else 0.28f),
                ),
            contentAlignment = Alignment.Center,
        ) {
            // 随滑动进度平滑推进的炽焰光带
            val fillWidthDp = with(density) {
                (insetPx * 2f + thumbWidthPx + maxTravelPx * progress).coerceIn(0f, trackWidthPx).toDp()
            }
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxHeight()
                    .width(fillWidthDp)
                    .clip(capsuleShape)
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                accentColor.copy(alpha = if (isDark) 0.38f else 0.24f),
                                accentColor.copy(alpha = if (isDark) 0.62f else 0.42f),
                            ),
                        ),
                    ),
            )

            // 居中引导文案（随拖动渐隐，确认后切换确认文案）
            val hintAlpha = if (isConfirmed) 1f else SlideToConfirmMath.hintLabelAlpha(progress)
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
                        palette.ink.copy(alpha = 0.86f)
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
                        color = accentColor.copy(alpha = 0.88f),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        // 可拖动液态玻璃透镜滑块（带实时折射色散 + 速度果冻微胀 + 弹簧回弹）
        val thumbOffsetPx = (insetPx + maxTravelPx * progress) * if (isLtr) 1f else -1f
        Box(
            modifier = Modifier
                .graphicsLayer {
                    translationX = thumbOffsetPx
                }
                .size(width = thumbWidth, height = thumbHeight)
                .drawLiquidBackdrop(
                    backdrop = combinedThumbBackdrop,
                    shape = { capsuleShape },
                    effects = {
                        val active = pressProgress.coerceIn(0f, 1f)
                        blur((2.5f - 1.5f * active).coerceAtLeast(0.5f).dp.toPx())
                        lens(
                            refractionHeight = (9f + 4f * active).dp.toPx(),
                            refractionAmount = (14f + 8f * active).dp.toPx(),
                            depthEffect = true,
                            chromaticAberration = true,
                            chromaticStrength = 0.9f,
                        )
                    },
                    highlight = {
                        LiquidHighlight(
                            width = 1.15.dp,
                            blurRadius = 0.5.dp,
                            alpha = 0.95f,
                            style = LiquidHighlightStyle.Default(
                                color = Color.White.copy(alpha = 0.85f),
                                angle = 45f,
                                falloff = 1.0f,
                            ),
                        )
                    },
                    shadow = {
                        LiquidShadow(
                            radius = 10.dp,
                            offset = DpOffset(0.dp, 3.dp),
                            color = accentColor.copy(alpha = if (isDark) 0.34f else 0.24f),
                        )
                    },
                    innerShadow = { LiquidGlassDefaults.innerShadow(isDark) },
                    layerBlock = {
                        if (!reducedMotion) {
                            val active = pressProgress
                            val velStretch = (dragVelocityPx / 1400f).coerceIn(-0.08f, 0.08f)
                            scaleX = (1f + 0.06f * active + kotlin.math.abs(velStretch)).coerceAtMost(1.14f)
                            scaleY = (1f + 0.04f * active - kotlin.math.abs(velStretch) * 0.45f).coerceIn(0.92f, 1.08f)
                        }
                    },
                    onDrawSurface = {
                        val alpha = if (isConfirmed) 0.92f else (0.86f - 0.18f * pressProgress)
                        drawRect(accentColor.copy(alpha = alpha))
                        drawRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    Color.White.copy(alpha = 0.32f),
                                    Color.Transparent,
                                ),
                            ),
                        )
                    },
                    onDrawFallbackSurface = {
                        drawRect(accentColor)
                        drawRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    Color.White.copy(alpha = 0.28f),
                                    Color.Transparent,
                                ),
                            ),
                        )
                    },
                )
                .pointerInput(enabled, isConfirmed, maxTravelPx, isLtr, reducedMotion) {
                    if (!enabled || isConfirmed) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragStart = {
                            isDragging = true
                            crossedMidpoint = false
                            dragVelocityPx = 0f
                            haptics.performFlameLightTick()
                            scope.launch {
                                if (reducedMotion) {
                                    pressAnim.snapTo(1f)
                                } else {
                                    pressAnim.animateTo(
                                        1f,
                                        spring(dampingRatio = 0.6f, stiffness = 420f),
                                    )
                                }
                            }
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            dragVelocityPx = dragAmount * 24f
                            val next = SlideToConfirmMath.advanceProgress(
                                currentProgress = progressAnim.value,
                                dragDeltaPx = dragAmount,
                                maxTravelPx = maxTravelPx,
                                isLtr = isLtr,
                            )
                            if (!crossedMidpoint && next >= 0.55f) {
                                crossedMidpoint = true
                                haptics.performFlameLightTick()
                            } else if (crossedMidpoint && next < 0.45f) {
                                crossedMidpoint = false
                            }
                            scope.launch {
                                progressAnim.snapTo(next)
                            }
                        },
                        onDragEnd = {
                            isDragging = false
                            dragVelocityPx = 0f
                            val reached = SlideToConfirmMath.shouldConfirmOnRelease(progressAnim.value)
                            scope.launch {
                                if (reached) {
                                    isConfirmed = true
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    launch {
                                        if (reducedMotion) {
                                            progressAnim.snapTo(1f)
                                        } else {
                                            progressAnim.animateTo(
                                                1f,
                                                spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMedium),
                                            )
                                        }
                                    }
                                    launch {
                                        if (reducedMotion) pressAnim.snapTo(0f) else pressAnim.animateTo(0f, spring(0.65f, 380f))
                                    }
                                    latestOnConfirmed()
                                } else {
                                    launch {
                                        if (reducedMotion) {
                                            progressAnim.snapTo(0f)
                                        } else {
                                            progressAnim.animateTo(
                                                0f,
                                                spring(dampingRatio = 0.66f, stiffness = Spring.StiffnessMediumLow),
                                            )
                                        }
                                    }
                                    launch {
                                        if (reducedMotion) pressAnim.snapTo(0f) else pressAnim.animateTo(0f, spring(0.65f, 380f))
                                    }
                                }
                            }
                        },
                        onDragCancel = {
                            isDragging = false
                            dragVelocityPx = 0f
                            scope.launch {
                                launch {
                                    if (reducedMotion) {
                                        progressAnim.snapTo(0f)
                                    } else {
                                        progressAnim.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 360f))
                                    }
                                }
                                launch {
                                    if (reducedMotion) pressAnim.snapTo(0f) else pressAnim.animateTo(0f, spring(0.72f, 360f))
                                }
                            }
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isConfirmed) Icons.Outlined.Check else leadingIcon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
