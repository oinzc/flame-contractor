package io.github.oinzc.flamecontractor.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.oinzc.flamecontractor.ui.theme.FlameThemeTokens
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.LiquidBackdrop
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.LiquidGlassDefaults
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.blur
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.drawLiquidBackdrop
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.lens
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.liquidGlassRimOverlay
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.vibrancy
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class FlameToastTone {
    SUCCESS,
    INFO,
    WARNING,
    ERROR,
}

@Immutable
data class FlameToastMessage(
    val id: Long,
    val text: String,
    val tone: FlameToastTone = FlameToastTone.INFO,
    val autoDismissMs: Long = FlameToastDefaults.AUTO_DISMISS_MS,
)

object FlameToastDefaults {
    const val AUTO_DISMISS_MS: Long = 4_500L
    const val ENTER_DURATION_MS: Int = 200
    const val EXIT_DURATION_MS: Int = 170
    const val SLIDE_OFFSET_DP: Float = 10f
    const val SWIPE_DISMISS_THRESHOLD_DP: Float = 26f
    const val MAX_WIDTH_DP: Int = 420

    fun formatPostUpgradeMessage(rawVersionName: String): String {
        val core = rawVersionName.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .trim()
        val label = if (core.isEmpty()) "新版本" else "v$core"
        return "已升级至 $label · 定时续火闹钟已恢复"
    }

    fun shouldDismissOnSwipeUp(offsetYPx: Float, thresholdPx: Float): Boolean {
        if (!offsetYPx.isFinite() || !thresholdPx.isFinite() || thresholdPx <= 0f) return false
        return offsetYPx <= -thresholdPx
    }
}

@Stable
class FlameToastHostState {
    var currentToast: FlameToastMessage? by mutableStateOf(null)
        private set

    private var counter: Long = 1L

    fun show(
        text: String,
        tone: FlameToastTone = FlameToastTone.INFO,
        autoDismissMs: Long = FlameToastDefaults.AUTO_DISMISS_MS,
    ): Long {
        val clean = text.trim()
        if (clean.isEmpty()) return 0L
        val id = counter++
        currentToast = FlameToastMessage(
            id = id,
            text = clean,
            tone = tone,
            autoDismissMs = autoDismissMs.coerceAtLeast(1_000L),
        )
        return id
    }

    fun dismiss(id: Long? = null) {
        val active = currentToast ?: return
        if (id == null || active.id == id) {
            currentToast = null
        }
    }
}

@Composable
fun rememberFlameToastHostState(): FlameToastHostState = remember { FlameToastHostState() }

val LocalFlameToastHost = staticCompositionLocalOf<FlameToastHostState?> { null }

private data class ActiveFloatingToast(
    val key: String,
    val text: String,
    val tone: FlameToastTone,
    val autoDismissMs: Long,
    val onDismiss: () -> Unit,
)

/**
 * 顶层 0dp 布局跳动悬浮液态玻璃 Toast 胶囊宿主：
 * - 挂在根 `Box` 顶层（`Alignment.TopCenter` + `statusBarsPadding()` + 高 `zIndex`）；
 * - 自适应宽度 `wrapContentWidth()` + `widthIn(max = 420.dp)`，平板上自然悬浮于顶栏留白处、零遮挡、关闭 0px 跳动；
 * - 支持默认 4.5s 自动淡出、`×` 点击关闭与向上轻滑手势收起（`fade + -10dp slide`，`< 220ms ease-out`）；
 * - 同步承接版本升级完成提示与全局瞬态消息，彻底取代生硬系统 Toast。
 */
@Composable
fun FlameFloatingToastOverlay(
    toastHostState: FlameToastHostState,
    backdrop: LiquidBackdrop,
    modifier: Modifier = Modifier,
    postUpgradeVersion: String? = null,
    onDismissPostUpgrade: () -> Unit = {},
    suspendPostUpgradeTimer: Boolean = false,
) {
    val reducedMotion = rememberReducedMotion()
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val transient = toastHostState.currentToast
    val activeToast = when {
        transient != null -> ActiveFloatingToast(
            key = "toast_${transient.id}",
            text = transient.text,
            tone = transient.tone,
            autoDismissMs = transient.autoDismissMs,
            onDismiss = { toastHostState.dismiss(transient.id) },
        )

        !postUpgradeVersion.isNullOrBlank() && !suspendPostUpgradeTimer -> ActiveFloatingToast(
            key = "upgrade_$postUpgradeVersion",
            text = FlameToastDefaults.formatPostUpgradeMessage(postUpgradeVersion),
            tone = FlameToastTone.SUCCESS,
            autoDismissMs = FlameToastDefaults.AUTO_DISMISS_MS,
            onDismiss = onDismissPostUpgrade,
        )

        else -> null
    }

    // 保留退出过渡期间的最后一帧内容，避免淡出瞬间文本闪烁消失
    var lastRendered by remember { mutableStateOf<ActiveFloatingToast?>(null) }
    if (activeToast != null) {
        lastRendered = activeToast
    }

    LaunchedEffect(activeToast?.key) {
        val current = activeToast ?: return@LaunchedEffect
        delay(current.autoDismissMs)
        current.onDismiss()
    }

    val slidePx = with(density) { FlameToastDefaults.SLIDE_OFFSET_DP.dp.roundToPx() }
    val swipeThresholdPx = with(density) { FlameToastDefaults.SWIPE_DISMISS_THRESHOLD_DP.dp.toPx() }
    val swipeOffsetY = remember(activeToast?.key) { Animatable(0f) }

    Box(
        modifier = modifier
            .statusBarsPadding()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        AnimatedVisibility(
            visible = activeToast != null,
            enter = if (reducedMotion) {
                EnterTransition.None
            } else {
                fadeIn(
                    animationSpec = tween(
                        durationMillis = FlameToastDefaults.ENTER_DURATION_MS,
                        easing = FlameMotionSpec.easeOut,
                    ),
                ) + slideInVertically(
                    animationSpec = tween(
                        durationMillis = FlameToastDefaults.ENTER_DURATION_MS,
                        easing = FlameMotionSpec.easeOut,
                    ),
                    initialOffsetY = { -slidePx },
                )
            },
            exit = if (reducedMotion) {
                ExitTransition.None
            } else {
                fadeOut(
                    animationSpec = tween(
                        durationMillis = FlameToastDefaults.EXIT_DURATION_MS,
                        easing = FlameMotionSpec.easeOut,
                    ),
                ) + slideOutVertically(
                    animationSpec = tween(
                        durationMillis = FlameToastDefaults.EXIT_DURATION_MS,
                        easing = FlameMotionSpec.easeOut,
                    ),
                    targetOffsetY = { -slidePx },
                )
            },
            label = "flame_floating_glass_toast",
        ) {
            val item = activeToast ?: lastRendered ?: return@AnimatedVisibility
            val dragFraction = (-swipeOffsetY.value / (swipeThresholdPx * 2.2f)).coerceIn(0f, 0.55f)
            FlameFloatingGlassToastPill(
                text = item.text,
                tone = item.tone,
                backdrop = backdrop,
                onDismiss = {
                    haptics.performFlameLightTick()
                    item.onDismiss()
                },
                modifier = Modifier
                    .graphicsLayer {
                        translationY = swipeOffsetY.value
                        alpha = (1f - dragFraction).coerceIn(0.35f, 1f)
                    }
                    .pointerInput(item.key, reducedMotion) {
                        detectVerticalDragGestures(
                            onVerticalDrag = { change, dragAmount ->
                                change.consume()
                                val next = (swipeOffsetY.value + dragAmount).coerceIn(-swipeThresholdPx * 2.6f, 8f)
                                scope.launch { swipeOffsetY.snapTo(next) }
                            },
                            onDragEnd = {
                                if (FlameToastDefaults.shouldDismissOnSwipeUp(swipeOffsetY.value, swipeThresholdPx)) {
                                    haptics.performFlameLightTick()
                                    item.onDismiss()
                                } else {
                                    scope.launch {
                                        if (reducedMotion) {
                                            swipeOffsetY.snapTo(0f)
                                        } else {
                                            swipeOffsetY.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 420f))
                                        }
                                    }
                                }
                            },
                            onDragCancel = {
                                scope.launch {
                                    if (reducedMotion) {
                                        swipeOffsetY.snapTo(0f)
                                    } else {
                                        swipeOffsetY.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 420f))
                                    }
                                }
                            },
                        )
                    },
            )
        }
    }
}

@Composable
private fun FlameFloatingGlassToastPill(
    text: String,
    tone: FlameToastTone,
    backdrop: LiquidBackdrop,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val isDark = FlameThemeTokens.isDark
    val capsuleShape = RoundedCornerShape(999.dp)
    val closeInteraction = remember { MutableInteractionSource() }

    val (icon, accentColor, tintOverlay) = when (tone) {
        FlameToastTone.SUCCESS -> Triple(
            Icons.Outlined.CheckCircle,
            semantics.healthy,
            semantics.healthy.copy(alpha = if (isDark) 0.14f else 0.10f),
        )

        FlameToastTone.WARNING -> Triple(
            Icons.Outlined.WarningAmber,
            semantics.warning,
            semantics.warning.copy(alpha = if (isDark) 0.15f else 0.11f),
        )

        FlameToastTone.ERROR -> Triple(
            Icons.Outlined.ErrorOutline,
            semantics.danger,
            semantics.danger.copy(alpha = if (isDark) 0.16f else 0.11f),
        )

        FlameToastTone.INFO -> Triple(
            Icons.Outlined.Info,
            palette.inkSecondary,
            Color.Transparent,
        )
    }

    Row(
        modifier = modifier
            .wrapContentWidth()
            .widthIn(max = FlameToastDefaults.MAX_WIDTH_DP.dp)
            .drawLiquidBackdrop(
                backdrop = backdrop,
                shape = { capsuleShape },
                effects = {
                    vibrancy()
                    blur(14.dp.toPx())
                    lens(
                        refractionHeight = 11.dp.toPx(),
                        refractionAmount = 16.dp.toPx(),
                        depthEffect = true,
                        chromaticAberration = true,
                        chromaticStrength = 0.75f,
                    )
                },
                highlight = { LiquidGlassDefaults.highlight(isDark, intensity = 0.92f) },
                shadow = { LiquidGlassDefaults.shadow(isDark, elevationDp = 16.dp) },
                innerShadow = { LiquidGlassDefaults.innerShadow(isDark) },
                onDrawSurface = {
                    drawRect(LiquidGlassDefaults.surfaceTint(isDark, strong = true))
                    if (tintOverlay.alpha > 0f) {
                        drawRect(tintOverlay)
                    }
                },
                onDrawFallbackSurface = {
                    drawRect(LiquidGlassDefaults.fallbackSurfaceTint(isDark, strong = true))
                    if (tintOverlay.alpha > 0f) {
                        drawRect(tintOverlay)
                    }
                },
            )
            .liquidGlassRimOverlay(
                shape = capsuleShape,
                isDark = isDark,
                accentBorder = accentColor.copy(alpha = if (isDark) 0.34f else 0.24f),
            )
            .semantics(mergeDescendants = false) {
                liveRegion = LiveRegionMode.Polite
            }
            .padding(start = 13.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accentColor,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = palette.ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .clickable(
                    interactionSource = closeInteraction,
                    indication = null,
                    role = Role.Button,
                    onClick = onDismiss,
                )
                .semantics {
                    contentDescription = "关闭提示"
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = null,
                tint = palette.inkSecondary,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}
