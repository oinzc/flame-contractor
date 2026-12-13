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

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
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
import io.github.oinzc.flamecontractor.ui.components.FlameMotionSpec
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
        isDark && strong -> Color(0xC8141820)
        isDark -> Color(0x96141820)
        strong -> Color(0xE8FFFFFF)
        else -> Color(0xCCFFFFFF)
    }

    fun fallbackSurfaceTint(isDark: Boolean, strong: Boolean = false): Color = when {
        isDark && strong -> Color(0xEE151922)
        isDark -> Color(0xDF131720)
        strong -> Color(0xF6FFFFFF)
        else -> Color(0xEEFFFFFF)
    }

    fun rimStrokeColor(isDark: Boolean): Color =
        if (isDark) Color.White.copy(alpha = 0.16f) else Color(0xFF0F172A).copy(alpha = 0.10f)

    fun topSpecularColor(isDark: Boolean): Color =
        if (isDark) Color.White.copy(alpha = 0.44f) else Color.White.copy(alpha = 0.96f)

    fun bottomBounceColor(isDark: Boolean): Color =
        if (isDark) Color.White.copy(alpha = 0.14f) else Color(0xFF0F172A).copy(alpha = 0.08f)

    fun crystalCardFillBrush(
        isDark: Boolean,
        baseColor: Color,
        elevated: Boolean = false,
    ): Brush = if (isDark) {
        val topTint = if (elevated) Color(0xFF232834) else Color(0xFF191D26)
        val bottomTint = if (elevated) Color(0xFF12151D) else Color(0xFF10131A)
        Brush.verticalGradient(
            colors = listOf(
                topTint.copy(alpha = if (elevated) 0.92f else 0.88f),
                baseColor.copy(alpha = 0.86f),
                bottomTint.copy(alpha = 0.92f),
            ),
        )
    } else {
        Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = if (elevated) 0.98f else 0.95f),
                baseColor.copy(alpha = 0.92f),
                Color(0xFFF6F8FC).copy(alpha = 0.94f),
            ),
        )
    }

    fun crystalRimBrush(
        isDark: Boolean,
        accentBorder: Color? = null,
    ): Brush = Brush.verticalGradient(
        colors = listOf(
            topSpecularColor(isDark),
            accentBorder ?: rimStrokeColor(isDark),
            bottomBounceColor(isDark),
        ),
    )

    fun highlight(isDark: Boolean, intensity: Float = 1f): LiquidHighlight = LiquidHighlight(
        width = 1.dp,
        blurRadius = 0.5.dp,
        alpha = intensity.coerceIn(0f, 1f),
        style = LiquidHighlightStyle.Default(
            color = if (isDark) {
                Color.White.copy(alpha = 0.62f)
            } else {
                Color.White.copy(alpha = 0.90f)
            },
            blendMode = if (isDark) androidx.compose.ui.graphics.BlendMode.Plus else androidx.compose.ui.graphics.BlendMode.SrcOver,
            angle = 48f,
            falloff = 1.1f,
        ),
    )

    fun shadow(isDark: Boolean, elevationDp: Dp = 14.dp): LiquidShadow = LiquidShadow(
        radius = elevationDp,
        offset = DpOffset(0.dp, 5.dp),
        color = if (isDark) Color.Black.copy(alpha = 0.42f) else Color(0xFF0F172A).copy(alpha = 0.11f),
    )

    fun innerShadow(isDark: Boolean): LiquidInnerShadow = LiquidInnerShadow(
        radius = 12.dp,
        offset = DpOffset(0.dp, 3.dp),
        color = if (isDark) Color.Black.copy(alpha = 0.28f) else Color(0xFF0F172A).copy(alpha = 0.06f),
    )
}

/**
 * 顶部 1px 镜面高光与极细光学外描边修饰，适用于弹层容器、浮窗与玻璃胶囊。
 */
fun Modifier.liquidGlassRimOverlay(
    shape: Shape,
    isDark: Boolean,
    accentBorder: Color? = null,
    borderWidth: Dp = 1.dp,
): Modifier = this.border(
    width = borderWidth,
    brush = LiquidGlassDefaults.crystalRimBrush(isDark = isDark, accentBorder = accentBorder),
    shape = shape,
)

/**
 * 键盘 / 方向键焦点高亮环：触控态零视觉干扰，外接键盘或无障碍焦点移入时呈现清晰 2dp 光学焦点外环。
 */
@Composable
fun Modifier.liquidFocusRing(
    interactionSource: InteractionSource,
    shape: Shape,
    isDark: Boolean = FlameThemeTokens.isDark,
): Modifier {
    val focused by interactionSource.collectIsFocusedAsState()
    if (!focused) return this
    val ringColor = if (isDark) Color.White.copy(alpha = 0.88f) else Color(0xFF2563EB)
    return this.border(width = 2.dp, color = ringColor, shape = shape)
}

/**
 * 高性能曜石晶体表面修饰（适用于卡片、列表分组、搜索胶囊、导航胶囊等全 App 表面）：
 * 兼具液态玻璃的垂直镜面柔光带 + 1px 定向高光外边 + 底部折返光边，无额外离屏图层开销，在 60/120Hz 长列表滚动下始终顺滑。
 */
fun Modifier.liquidCrystalSurface(
    shape: Shape,
    isDark: Boolean,
    baseColor: Color,
    elevated: Boolean = false,
    accentBorder: Color? = null,
    borderWidth: Dp = 1.dp,
    shadowElevation: Dp = if (isDark) 0.dp else 4.dp,
): Modifier = this
    .then(
        if (shadowElevation > 0.dp) {
            Modifier.shadow(
                elevation = shadowElevation,
                shape = shape,
                ambientColor = if (isDark) Color.Black.copy(alpha = 0.45f) else Color(0xFF0F172A).copy(alpha = 0.12f),
                spotColor = if (isDark) Color.Black.copy(alpha = 0.55f) else Color(0xFF0F172A).copy(alpha = 0.16f),
            )
        } else {
            Modifier
        },
    )
    .clip(shape)
    .background(
        brush = LiquidGlassDefaults.crystalCardFillBrush(
            isDark = isDark,
            baseColor = baseColor,
            elevated = elevated,
        ),
    )
    .drawWithContent {
        drawContent()
        // 顶部极细腻的镜面柔光反射带（对标 liquidglass.onemorethink.dev 的晶体光泽）
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = if (isDark) (if (elevated) 0.085f else 0.055f) else 0.55f),
                    Color.Transparent,
                ),
                endY = (size.height * 0.42f).coerceAtMost(48.dp.toPx()),
            ),
        )
    }
    .border(
        width = borderWidth,
        brush = LiquidGlassDefaults.crystalRimBrush(isDark = isDark, accentBorder = accentBorder),
        shape = shape,
    )

/**
 * 统一悬浮液态玻璃胶囊组（对标 liquidglass.onemorethink.dev 的 `GlassButtonGroup`）：
 * 将一组相关顶栏操作或快捷入口包裹在同一块折射晶体胶囊中，带硬件 AGSL 折射、1px 镜面描边与果冻微交互。
 */
@Composable
fun LiquidGlassButtonGroup(
    modifier: Modifier = Modifier,
    height: Dp = 40.dp,
    horizontalPadding: Dp = 4.dp,
    accentBorder: Color? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val capsuleShape = RoundedCornerShape(999.dp)
    val backdrop = LocalLiquidGlassBackdrop.current ?: rememberAmbientFlameBackdrop(
        isDark = isDark,
        baseColor = palette.canvas,
        accentColor = palette.ember,
    )

    Row(
        modifier = modifier
            .heightIn(min = height)
            .drawLiquidBackdrop(
                backdrop = backdrop,
                shape = { capsuleShape },
                effects = {
                    vibrancy()
                    blur(12.dp.toPx())
                    lens(
                        refractionHeight = 9.dp.toPx(),
                        refractionAmount = 14.dp.toPx(),
                        depthEffect = false,
                        chromaticAberration = true,
                        chromaticStrength = 0.55f,
                    )
                },
                highlight = { LiquidGlassDefaults.highlight(isDark, intensity = 0.90f) },
                shadow = { LiquidGlassDefaults.shadow(isDark, elevationDp = if (isDark) 14.dp else 10.dp) },
                innerShadow = { LiquidGlassDefaults.innerShadow(isDark) },
                onDrawSurface = {
                    drawRect(
                        if (isDark) Color(0xB8171B24) else Color(0xDCFFFFFF),
                    )
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.White.copy(alpha = if (isDark) 0.11f else 0.65f),
                                Color.Transparent,
                            ),
                            endY = size.height * 0.52f,
                        ),
                    )
                },
                onDrawFallbackSurface = {
                    drawRect(
                        if (isDark) Color(0xE8161B24) else Color(0xF5FFFFFF),
                    )
                },
            )
            .liquidGlassRimOverlay(
                shape = capsuleShape,
                isDark = isDark,
                accentBorder = accentBorder,
            )
            .padding(horizontal = horizontalPadding),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/**
 * 胶囊组内部 1px 晶体竖向分隔线。
 */
@Composable
fun LiquidGlassGroupDivider(
    modifier: Modifier = Modifier,
    height: Dp = 18.dp,
) {
    val isDark = FlameThemeTokens.isDark
    Box(
        modifier = modifier
            .width(1.dp)
            .height(height)
            .background(
                if (isDark) Color.White.copy(alpha = 0.12f) else Color(0xFF0F172A).copy(alpha = 0.10f),
            ),
    )
}

/**
 * 液态玻璃晶体开关（替换全 App 所有原生 Material Switch）：
 * - 52×30dp 磨砂玻璃轨道，开启态柔和点亮翡翠/暖橙晶体光泽；
 * - 24dp 雕塑感白晶折射滑球，切换过程带物理弹簧位移与中段微拉伸（`scaleX` 最高 1.15x）+ 顶部高光月牙；
 * - 完整保留 `Role.Switch` 无障碍语义、轻触觉反馈与 `prefers-reduced-motion` 降级。
 */
@Composable
fun LiquidGlassSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accentColor: Color = FlameThemeTokens.semanticColors.healthy,
) {
    val isDark = FlameThemeTokens.isDark
    val reducedMotion = rememberReducedMotion()
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }

    val progress by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = if (reducedMotion) {
            snap()
        } else {
            spring(dampingRatio = 0.66f, stiffness = 460f)
        },
        label = "liquid_switch_progress",
    )

    val trackOffColor = if (isDark) Color(0xFF1A1E28) else Color(0xFFDCE2EC)
    val trackOnColor = accentColor.copy(alpha = if (isDark) 0.88f else 0.92f)
    val trackColor by animateColorAsState(
        targetValue = if (checked) trackOnColor else trackOffColor,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 180, easing = FlameMotionSpec.easeOut),
        label = "liquid_switch_track",
    )

    val trackWidth = 52.dp
    val trackHeight = 30.dp
    val thumbSize = 24.dp
    val thumbInset = 3.dp
    val capsuleShape = RoundedCornerShape(999.dp)
    val density = LocalDensity.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val maxTravelPx = with(density) { (trackWidth - thumbSize - thumbInset * 2).toPx() }
    val clampedProgress = progress.coerceIn(0f, 1f)
    // 中段形变弹性拉伸（0 -> 0.5 达到峰值 1.15x -> 1 回弹 1.0x）
    val midFlight = (1f - kotlin.math.abs(clampedProgress * 2f - 1f)).coerceIn(0f, 1f)
    val stretchX = if (reducedMotion) 1f else 1f + 0.15f * midFlight
    val stretchY = if (reducedMotion) 1f else 1f - 0.05f * midFlight

    val baseModifier = modifier
        .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
        .size(width = trackWidth, height = trackHeight)
        .clip(capsuleShape)
        .background(trackColor)
        .border(
            width = 1.dp,
            brush = Brush.verticalGradient(
                colors = listOf(
                    if (checked) {
                        Color.White.copy(alpha = if (isDark) 0.42f else 0.72f)
                    } else {
                        if (isDark) Color.White.copy(alpha = 0.22f) else Color(0xFF0F172A).copy(alpha = 0.12f)
                    },
                    if (checked) {
                        accentColor.copy(alpha = 0.55f)
                    } else {
                        if (isDark) Color.White.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.85f)
                    },
                ),
            ),
            shape = capsuleShape,
        )
        .liquidFocusRing(interactionSource = interactionSource, shape = capsuleShape, isDark = isDark)
        .then(
            if (onCheckedChange != null) {
                Modifier.toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Switch,
                    interactionSource = interactionSource,
                    indication = null,
                    onValueChange = { next ->
                        haptics.performFlameLightTick()
                        onCheckedChange(next)
                    },
                )
            } else {
                Modifier
            },
        )

    Box(
        modifier = baseModifier.padding(thumbInset),
        contentAlignment = Alignment.CenterStart,
    ) {
        // 轨道顶部柔和镜面微光
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = if (checked) 0.22f else (if (isDark) 0.06f else 0.26f)),
                            Color.Transparent,
                        ),
                    ),
                ),
        )

        // 雕塑感白晶折射滑球
        val travelOffsetPx = (maxTravelPx * clampedProgress) * if (isLtr) 1f else -1f
        Box(
            modifier = Modifier
                .graphicsLayer {
                    translationX = travelOffsetPx
                    scaleX = stretchX
                    scaleY = stretchY
                }
                .size(thumbSize)
                .shadow(
                    elevation = 4.dp,
                    shape = CircleShape,
                    ambientColor = Color.Black.copy(alpha = 0.35f),
                    spotColor = Color.Black.copy(alpha = 0.45f),
                )
                .clip(CircleShape)
                .background(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0xFFFFFFFF),
                            Color(0xFFF1F5FB),
                            Color(0xFFD8E0EE),
                        ),
                        center = Offset(10f, 8f),
                        radius = 48f,
                    ),
                )
                .border(
                    width = 0.8.dp,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.White,
                            Color.White.copy(alpha = 0.35f),
                            Color(0xFF0F172A).copy(alpha = 0.14f),
                        ),
                    ),
                    shape = CircleShape,
                ),
        )
    }
}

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
    crystalOrbStyle: Boolean = false,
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
                        if (crystalOrbStyle) {
                            drawRect(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        Color(0xFFFFFFFF),
                                        Color(0xFFF0F4FA),
                                        Color(0xFFD6DFEE),
                                    ),
                                    center = Offset(size.width * 0.34f, size.height * 0.28f),
                                    radius = size.maxDimension * 0.92f,
                                ),
                            )
                            drawRect(
                                brush = Brush.verticalGradient(
                                    colors = listOf(
                                        Color.White.copy(alpha = 0.65f),
                                        Color.Transparent,
                                    ),
                                    endY = size.height * 0.45f,
                                ),
                            )
                        } else {
                            val alpha = if (isConfirmed) 0.92f else (0.86f - 0.18f * pressProgress)
                            drawRect(accentColor.copy(alpha = alpha))
                            drawRect(
                                brush = Brush.verticalGradient(
                                    colors = listOf(
                                        Color.White.copy(alpha = 0.36f),
                                        Color.Transparent,
                                    ),
                                ),
                            )
                        }
                    },
                    onDrawFallbackSurface = {
                        if (crystalOrbStyle) {
                            drawRect(Color(0xFFF5F8FD))
                        } else {
                            drawRect(accentColor)
                        }
                        drawRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    Color.White.copy(alpha = 0.30f),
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
                tint = if (crystalOrbStyle) Color(0xFF0A0C12) else Color.White,
                modifier = Modifier.size(if (crystalOrbStyle) 22.dp else 20.dp),
            )
        }
    }
}
