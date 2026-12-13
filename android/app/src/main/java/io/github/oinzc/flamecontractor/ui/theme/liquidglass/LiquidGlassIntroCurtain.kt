package io.github.oinzc.flamecontractor.ui.theme.liquidglass

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.oinzc.flamecontractor.ui.components.FlameMotionSpec
import io.github.oinzc.flamecontractor.ui.components.performFlameLightTick
import io.github.oinzc.flamecontractor.ui.components.rememberReducedMotion
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.coroutines.launch

/**
 * 炽焰 → 琥珀 → 暖金 → 暮紫品牌色散光谱（与官网 `FLAME_SWEEP_COLORS` 保持严格同源）。
 */
internal val FLAME_WAVE_SPECTRUM = listOf(
    Color(0xFFFF5A1F),
    Color(0xFFFF8C2A),
    Color(0xFFFFC46B),
    Color(0xFF7C5CFF),
)

private data class IntroStarDust(
    val xFrac: Float,
    val yFrac: Float,
    val radiusDp: Float,
    val phase: Float,
    val speed: Float,
    val warm: Boolean,
)

private val INTRO_STAR_FIELD = List(34) { idx ->
    val seed = idx + 1
    IntroStarDust(
        xFrac = ((seed * 37) % 100) / 100f,
        yFrac = ((seed * 61 + 17) % 100) / 100f,
        radiusDp = if (idx % 5 == 0) 1.8f else 1.15f,
        phase = (seed * 0.73f) % (2f * PI.toFloat()),
        speed = 0.65f + (idx % 4) * 0.25f,
        warm = idx % 3 == 0,
    )
}

/**
 * 原生 Android 曜石液态玻璃开场幕布（1:1 复刻 `liquidglass.onemorethink.dev` 开场体验）：
 * - 极暗曜石星尘画布 + 巨幅居中标题「焰不可熄。」+ 白晶雕塑滑球 `LiquidGlassSlideToConfirm`；
 * - 滑动确认后从中心绽放炽焰→琥珀→暮紫色散光波并平滑揭开幕布，进入主界面；
 * - 仅在首次引导与设置「外观与主题 → 体验液态玻璃开场」手动触发，日常冷启动零延迟秒开；
 * - 完整尊重 `prefers-reduced-motion`（直接瞬时切换，零动画阻塞）。
 */
@Composable
fun LiquidGlassIntroCurtain(
    visible: Boolean,
    onDismissed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!visible) return

    val reducedMotion = rememberReducedMotion()
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var sweeping by remember { mutableStateOf(false) }
    val waveProgress = remember { Animatable(0f) }
    val curtainAlpha = remember { Animatable(1f) }
    val introBackdrop = rememberLayerLiquidBackdrop()

    LaunchedEffect(visible) {
        if (visible) {
            sweeping = false
            waveProgress.snapTo(0f)
            curtainAlpha.snapTo(1f)
        }
    }

    fun triggerReveal(fast: Boolean) {
        if (sweeping) return
        sweeping = true
        scope.launch {
            if (reducedMotion) {
                onDismissed()
                return@launch
            }
            val waveJob = launch {
                waveProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(
                        durationMillis = if (fast) 420 else 680,
                        easing = FastOutSlowInEasing,
                    ),
                )
            }
            val fadeJob = launch {
                curtainAlpha.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(
                        durationMillis = if (fast) 320 else 520,
                        delayMillis = if (fast) 80 else 180,
                        easing = FlameMotionSpec.easeOut,
                    ),
                )
            }
            waveJob.join()
            fadeJob.join()
            onDismissed()
        }
    }

    BackHandler(enabled = visible) {
        triggerReveal(fast = true)
    }

    val dustPhase by if (reducedMotion) {
        remember { mutableStateOf(0f) }
    } else {
        val infinite = rememberInfiniteTransition(label = "intro_star_dust")
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = (2f * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 12_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "intro_dust_phase",
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer { alpha = curtainAlpha.value }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
    ) {
        // 底层曜石星尘画布（同步作为居中折射滑块的实时硬件采样背景）
        Box(
            modifier = Modifier
                .fillMaxSize()
                .liquidBackdropSource(introBackdrop)
                .background(Color(0xFF050608)),
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                // 极克制的中心冷白晶体暗晕，衬托白晶滑块轮廓而不泛棕
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0x16FFFFFF),
                            Color(0x097C5CFF),
                            Color.Transparent,
                        ),
                        center = Offset(w * 0.5f, h * 0.58f),
                        radius = maxOf(w, h) * 0.46f,
                    ),
                )
                INTRO_STAR_FIELD.forEach { star ->
                    val driftX = cos((dustPhase * star.speed + star.phase).toDouble()).toFloat() * 10.dp.toPx()
                    val driftY = sin((dustPhase * star.speed + star.phase).toDouble()).toFloat() * 8.dp.toPx()
                    val twinkle = 0.28f + 0.42f * (0.5f + 0.5f * sin((dustPhase * 1.4f + star.phase).toDouble()).toFloat())
                    drawCircle(
                        color = if (star.warm) {
                            Color(0xFFFFA552).copy(alpha = twinkle * 0.55f)
                        } else {
                            Color.White.copy(alpha = twinkle * 0.48f)
                        },
                        radius = star.radiusDp.dp.toPx(),
                        center = Offset(w * star.xFrac + driftX, h * star.yFrac + driftY),
                    )
                }
            }
        }

        CompositionLocalProvider(LocalLiquidGlassBackdrop provides introBackdrop) {
            // 顶栏：左侧品牌标记 + 右侧悬浮玻璃「跳过」胶囊
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .windowInsetsPadding(WindowInsets(left = 24.dp, right = 24.dp))
                    .padding(top = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.LocalFireDepartment,
                        contentDescription = null,
                        tint = Color(0xFFFF7A38),
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "Flame Contractor",
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.2).sp,
                        ),
                        color = Color.White.copy(alpha = 0.88f),
                    )
                }

                val skipInteraction = remember { MutableInteractionSource() }
                val skipShape = RoundedCornerShape(999.dp)
                Box(
                    modifier = Modifier
                        .liquidCrystalSurface(
                            shape = skipShape,
                            isDark = true,
                            baseColor = Color(0xFF171B24),
                            elevated = true,
                            shadowElevation = 0.dp,
                        )
                        .clickable(
                            interactionSource = skipInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = {
                                haptics.performFlameLightTick()
                                triggerReveal(fast = true)
                            },
                        )
                        .semantics {
                            role = Role.Button
                            contentDescription = "跳过液态玻璃开场"
                        }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "跳过",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                        color = Color.White.copy(alpha = 0.88f),
                    )
                }
            }

            // 居中核心舞台（复刻图二构图：巨幅标题 + 副标题 + 白晶折射右滑开启胶囊）
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .padding(horizontal = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = "焰不可熄。",
                    style = MaterialTheme.typography.displayLarge.copy(
                        fontSize = 54.sp,
                        lineHeight = 60.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-1.6).sp,
                    ),
                    color = Color.White,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "原生硬件级液态玻璃 · 每日一次温柔续火",
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontSize = 16.sp,
                        letterSpacing = 0.2.sp,
                    ),
                    color = Color.White.copy(alpha = 0.56f),
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(42.dp))
                LiquidGlassSlideToConfirm(
                    label = "右滑开启探索",
                    confirmedLabel = "正在点亮",
                    onConfirmed = { triggerReveal(fast = false) },
                    accentColor = Color(0xFFFF6A2B),
                    crystalOrbStyle = true,
                    leadingIcon = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    trackHeight = 64.dp,
                    resetKey = visible,
                    modifier = Modifier.widthIn(max = 316.dp),
                )
            }
        }

        // 炽焰 → 琥珀 → 暖金 → 暮紫 色散光波径向扫屏动效
        val p = waveProgress.value
        if (p > 0.001f && p < 0.999f) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(size.width * 0.5f, size.height * 0.56f)
                val maxRadius = hypot(size.width, size.height) * 0.78f
                val radius = (maxRadius * p).coerceAtLeast(1f)
                val fade = (1f - p).coerceIn(0f, 1f)
                val strokeBase = (56.dp.toPx() * (0.4f + 0.6f * fade)).coerceAtLeast(6f)

                // 四层色散光谱错位扩散，模拟 WebGL2 棱镜光波扫屏
                FLAME_WAVE_SPECTRUM.forEachIndexed { idx, color ->
                    val offsetRadius = (radius - idx * 14.dp.toPx()).coerceAtLeast(1f)
                    val bandAlpha = (fade * (0.72f - idx * 0.12f)).coerceIn(0f, 1f)
                    drawCircle(
                        color = color.copy(alpha = bandAlpha),
                        radius = offsetRadius,
                        center = center,
                        style = Stroke(width = strokeBase * (1f - idx * 0.16f)),
                        blendMode = BlendMode.Plus,
                    )
                }
                // 中心光晕柔化
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = fade * 0.34f),
                            Color(0xFFFF8C2A).copy(alpha = fade * 0.18f),
                            Color.Transparent,
                        ),
                        center = center,
                        radius = radius,
                    ),
                    radius = radius,
                    center = center,
                    blendMode = BlendMode.Plus,
                )
            }
        }
    }
}
