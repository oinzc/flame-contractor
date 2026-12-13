package io.github.oinzc.flamecontractor.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Feedback
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.oinzc.flamecontractor.core.theme.UiDisplayMode
import io.github.oinzc.flamecontractor.ui.theme.FlameThemeTokens
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.LiquidGlassDefaults
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.LocalLiquidGlassBackdrop
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.blur
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.drawLiquidBackdrop
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.lens
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.liquidBackdropSource
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.liquidCrystalSurface
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.liquidFocusRing
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.liquidGlassRimOverlay
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.rememberAmbientFlameBackdrop
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.rememberLayerLiquidBackdrop
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.rememberLiquidInteractiveHighlight
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.vibrancy

/**
 * 手机端悬浮圆角胶囊底栏的统一列表底部预留高度，确保末行内容与按钮永远不被遮挡。
 */
val FLAME_DOCK_BOTTOM_CLEARANCE: Dp = 104.dp

@Composable
fun flameDockBottomPadding(): Dp =
    FLAME_DOCK_BOTTOM_CLEARANCE + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

enum class FlameTone {
    NEUTRAL,
    HEALTHY,
    WARNING,
    DANGER,
    EMBER,
}

@Immutable
data class FlameToneColors(
    val fg: Color,
    val onContainer: Color,
    val container: Color,
    val border: Color,
    val accent: Color,
)

@Composable
fun resolveFlameToneColors(tone: FlameTone): FlameToneColors {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    return when (tone) {
        FlameTone.NEUTRAL -> FlameToneColors(
            fg = palette.inkSecondary,
            onContainer = semantics.onNeutralContainer,
            container = semantics.neutralContainer,
            border = palette.hairline,
            accent = palette.inkSecondary,
        )

        FlameTone.HEALTHY -> FlameToneColors(
            fg = semantics.healthy,
            onContainer = semantics.onHealthyContainer,
            container = semantics.healthyContainer,
            border = semantics.healthy.copy(alpha = 0.28f),
            accent = semantics.healthy,
        )

        FlameTone.WARNING -> FlameToneColors(
            fg = semantics.warning,
            onContainer = semantics.onWarningContainer,
            container = semantics.warningContainer,
            border = semantics.warningBorder,
            accent = semantics.warning,
        )

        FlameTone.DANGER -> FlameToneColors(
            fg = semantics.danger,
            onContainer = semantics.onDangerContainer,
            container = semantics.dangerContainer,
            border = semantics.dangerBorder,
            accent = semantics.danger,
        )

        FlameTone.EMBER -> FlameToneColors(
            fg = palette.ember,
            onContainer = palette.ember,
            container = palette.emberContainer,
            border = palette.emberBorder,
            accent = palette.ember,
        )
    }
}

@Composable
fun FlameTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val palette = FlameThemeTokens.palette
    val layout = LocalFlameWindowLayout.current
    val horizontalPadding = layout.horizontalGutterDp.dp
    val verticalPadding = if (layout.isShortLandscape) 6.dp else 12.dp
    val titleStyle = if (layout.isShortLandscape) {
        MaterialTheme.typography.titleLarge
    } else {
        MaterialTheme.typography.headlineMedium
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (subtitle.isNullOrBlank()) {
            Text(
                text = title,
                style = titleStyle,
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        } else {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(if (layout.isShortLandscape) 1.dp else 2.dp),
            ) {
                Text(
                    text = title,
                    style = titleStyle,
                    color = palette.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = if (layout.isShortLandscape) {
                        MaterialTheme.typography.labelSmall
                    } else {
                        MaterialTheme.typography.bodySmall
                    },
                    color = palette.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = actions,
        )
    }
}

@Composable
fun FlameTopPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
) {
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val pillShape = RoundedCornerShape(999.dp)
    val targetContainer = when {
        !enabled && primary -> palette.surfaceSubtle
        !enabled -> palette.surfaceSubtle
        primary && isDark -> Color(0xFF293142)
        primary -> Color(0xFF13161F)
        isDark -> Color(0xFF151923)
        else -> Color(0xFFFFFFFF)
    }
    val targetContent = when {
        !enabled -> palette.inkTertiary
        primary -> Color.White
        else -> palette.ink
    }
    val containerColor by animateColorAsState(
        targetValue = targetContainer,
        animationSpec = tween(durationMillis = 170, easing = FlameMotionSpec.easeOut),
        label = "flame_top_pill_bg",
    )
    val contentColor by animateColorAsState(
        targetValue = targetContent,
        animationSpec = tween(durationMillis = 170, easing = FlameMotionSpec.easeOut),
        label = "flame_top_pill_fg",
    )
    val accentBorder = when {
        !enabled -> null
        primary && isDark -> Color.White.copy(alpha = 0.44f)
        primary -> Color(0xFF0F172A).copy(alpha = 0.34f)
        else -> null
    }

    Row(
        modifier = modifier
            .flamePressScale(interactionSource = interactionSource, enabled = enabled)
            .heightIn(min = 38.dp)
            .liquidCrystalSurface(
                shape = pillShape,
                isDark = if (primary) true else isDark,
                baseColor = containerColor,
                elevated = primary || enabled,
                accentBorder = accentBorder,
                shadowElevation = if (enabled && !isDark) (if (primary) 5.dp else 3.dp) else 0.dp,
            )
            .liquidFocusRing(interactionSource = interactionSource, shape = pillShape, isDark = isDark)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = {
                    haptics.performFlameLightTick()
                    onClick()
                },
            )
            .padding(horizontal = 13.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(15.dp),
            )
            Spacer(modifier = Modifier.width(5.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun FlameIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showBadge: Boolean = false,
) {
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val semantics = FlameThemeTokens.semanticColors
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .flamePressScale(interactionSource = interactionSource)
                .size(38.dp)
                .liquidCrystalSurface(
                    shape = CircleShape,
                    isDark = isDark,
                    baseColor = if (isDark) Color(0xFF151923) else Color(0xFFFFFFFF),
                    elevated = true,
                    shadowElevation = if (isDark) 0.dp else 3.dp,
                )
                .liquidFocusRing(interactionSource = interactionSource, shape = CircleShape, isDark = isDark)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onClick = {
                        haptics.performFlameLightTick()
                        onClick()
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = palette.ink,
                modifier = Modifier.size(19.dp),
            )
        }
        if (showBadge) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = (-1).dp, y = 1.dp)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(semantics.danger)
                    .border(1.5.dp, palette.canvas, CircleShape),
            )
        }
    }
}

/**
 * 顶部栏全局 1 步直达「问题反馈」快捷入口：
 * - 常规态采用克制的轻量胶囊（微暖火光描边 + 图标 +「反馈」标签），与设置齿轮清晰区分又不抢主操作风头；
 * - 窄屏多按钮场景支持 [compact] 圆形图标态，避免挤压页面标题与主操作胶囊。
 */
@Composable
fun FlameFeedbackTopButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    unreadCount: Int = 0,
) {
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val reducedMotion = rememberReducedMotion()
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val highlight = rememberLiquidInteractiveHighlight(reducedMotion = reducedMotion, glowColor = palette.ember)
    val backdrop = LocalLiquidGlassBackdrop.current ?: rememberAmbientFlameBackdrop(
        isDark = isDark,
        baseColor = palette.canvas,
        accentColor = palette.ember,
    )
    val normalizedUnread = unreadCount.coerceAtLeast(0)
    val unreadBadgeLabel = if (normalizedUnread > 99) "99+" else normalizedUnread.toString()
    val a11yDescription = if (normalizedUnread > 0) {
        "问题反馈，有 $normalizedUnread 条新回复"
    } else {
        "问题反馈"
    }

    if (compact) {
        Box(modifier = modifier) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .drawLiquidBackdrop(
                        backdrop = backdrop,
                        shape = { CircleShape },
                        effects = {
                            vibrancy()
                            blur(10.dp.toPx())
                            lens(
                                refractionHeight = 8.dp.toPx(),
                                refractionAmount = 13.dp.toPx(),
                                chromaticAberration = true,
                                chromaticStrength = 0.6f,
                            )
                        },
                        highlight = { LiquidGlassDefaults.highlight(isDark, intensity = 0.85f) },
                        shadow = { LiquidGlassDefaults.shadow(isDark, elevationDp = 8.dp) },
                        layerBlock = highlight.createJellyLayerBlock(maxBoostDp = 2.4f),
                        onDrawSurface = {
                            drawRect(palette.emberContainer.copy(alpha = if (isDark) 0.78f else 0.86f))
                        },
                        onDrawFallbackSurface = {
                            drawRect(palette.emberContainer)
                        },
                    )
                    .liquidGlassRimOverlay(
                        shape = CircleShape,
                        isDark = isDark,
                        accentBorder = palette.emberBorder,
                    )
                    .then(highlight.drawModifier)
                    .then(highlight.gestureModifier)
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        role = Role.Button,
                        onClick = {
                            haptics.performFlameLightTick()
                            onClick()
                        },
                    )
                    .semantics {
                        contentDescription = a11yDescription
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Feedback,
                    contentDescription = null,
                    tint = palette.ember,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (normalizedUnread > 0) {
                Surface(
                    shape = CircleShape,
                    color = palette.ember,
                    contentColor = Color.White,
                    border = BorderStroke(1.5.dp, palette.canvas),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 3.dp, y = (-3).dp),
                ) {
                    Text(
                        text = unreadBadgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
        }
    } else {
        val pillShape = RoundedCornerShape(999.dp)
        Row(
            modifier = modifier
                .heightIn(min = 38.dp)
                .drawLiquidBackdrop(
                    backdrop = backdrop,
                    shape = { pillShape },
                    effects = {
                        vibrancy()
                        blur(10.dp.toPx())
                        lens(
                            refractionHeight = 8.dp.toPx(),
                            refractionAmount = 13.dp.toPx(),
                            chromaticAberration = true,
                            chromaticStrength = 0.6f,
                        )
                    },
                    highlight = { LiquidGlassDefaults.highlight(isDark, intensity = 0.85f) },
                    shadow = { LiquidGlassDefaults.shadow(isDark, elevationDp = 8.dp) },
                    layerBlock = highlight.createJellyLayerBlock(maxBoostDp = 2.4f),
                    onDrawSurface = {
                        drawRect(palette.emberContainer.copy(alpha = if (isDark) 0.78f else 0.86f))
                    },
                    onDrawFallbackSurface = {
                        drawRect(palette.emberContainer)
                    },
                )
                .liquidGlassRimOverlay(
                    shape = pillShape,
                    isDark = isDark,
                    accentBorder = palette.emberBorder,
                )
                .then(highlight.drawModifier)
                .then(highlight.gestureModifier)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onClick = {
                        haptics.performFlameLightTick()
                        onClick()
                    },
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = a11yDescription
                }
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Feedback,
                contentDescription = null,
                tint = palette.ember,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = "反馈",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = palette.ember,
                maxLines = 1,
                softWrap = false,
            )
            if (normalizedUnread > 0) {
                Surface(
                    shape = CircleShape,
                    color = palette.ember,
                    contentColor = Color.White,
                ) {
                    Text(
                        text = unreadBadgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun FlameSubpageScaffold(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    trailingAction: @Composable RowScope.() -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    snackbarHostState: SnackbarHostState? = null,
    embeddedInSplitPane: Boolean = false,
    content: @Composable (PaddingValues) -> Unit,
) {
    if (!embeddedInSplitPane) {
        BackHandler(onBack = onBack)
    }

    val palette = FlameThemeTokens.palette
    val layout = LocalFlameWindowLayout.current
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.canvas,
        contentColor = palette.ink,
        contentWindowInsets = WindowInsets.navigationBars,
        snackbarHost = {
            if (snackbarHostState != null) {
                SnackbarHost(hostState = snackbarHostState)
            }
        },
        bottomBar = bottomBar,
        topBar = {
            val isDark = FlameThemeTokens.isDark
            val glassDividerColor = if (isDark) {
                Color.White.copy(alpha = 0.08f)
            } else {
                Color(0xFF0F172A).copy(alpha = 0.08f)
            }
            if (embeddedInSplitPane) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.canvas),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = layout.horizontalGutterDp.dp,
                                vertical = if (layout.isShortLandscape) 10.dp else 13.dp,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = title,
                            style = if (layout.isShortLandscape) {
                                MaterialTheme.typography.titleMedium
                            } else {
                                MaterialTheme.typography.titleLarge
                            },
                            color = palette.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            content = trailingAction,
                        )
                    }
                    HorizontalDivider(thickness = 1.dp, color = glassDividerColor)
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.canvas)
                        .statusBarsPadding(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        FlameIconButton(
                            icon = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "返回",
                            onClick = onBack,
                        )
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleLarge,
                            color = palette.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            content = trailingAction,
                        )
                    }
                    HorizontalDivider(thickness = 1.dp, color = glassDividerColor)
                }
            }
        },
        content = content,
    )
}

/**
 * 首页顶栏「极简 | 标准」双段滑块胶囊，固定同一坐标系位置实现单点零跳转直切。
 */
@Composable
fun FlameDisplayModeToggle(
    mode: UiDisplayMode,
    onSelectMode: (UiDisplayMode) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val reducedMotion = rememberReducedMotion()
    val segWidth = if (compact) 48.dp else 56.dp
    val segHeight = if (compact) 28.dp else 30.dp
    val gapWidth = 2.dp
    val textAnimMs = if (reducedMotion) 0 else 160
    val capsuleShape = RoundedCornerShape(999.dp)
    val trackBackdrop = rememberLayerLiquidBackdrop()
    val thumbFraction by animateFloatAsState(
        targetValue = if (mode == UiDisplayMode.SIMPLE) 0f else 1f,
        animationSpec = if (reducedMotion) {
            snap()
        } else {
            spring(dampingRatio = 0.82f, stiffness = 500f)
        },
        label = "display_mode_thumb_fraction",
    )

    Box(
        modifier = modifier
            .clip(capsuleShape)
            .background(if (isDark) Color(0xCC1B1F27) else Color(0xDCEEEFF3))
            .liquidGlassRimOverlay(shape = capsuleShape, isDark = isDark)
            .padding(3.dp),
    ) {
        // 轨道背景采样层（供上方滑动液态玻璃透镜实时折射）
        Box(
            modifier = Modifier
                .matchParentSize()
                .liquidBackdropSource(trackBackdrop)
                .background(if (isDark) Color(0xFF1D222B) else Color(0xFFEBEFF5)),
        )

        // 滑动液态玻璃折射透镜指示器
        Box(
            modifier = Modifier
                .width(segWidth)
                .height(segHeight)
                .graphicsLayer {
                    translationX = thumbFraction * with(density) { (segWidth + gapWidth).toPx() }
                }
                .drawLiquidBackdrop(
                    backdrop = trackBackdrop,
                    shape = { capsuleShape },
                    effects = {
                        vibrancy()
                        blur(6.dp.toPx())
                        lens(
                            refractionHeight = 7.dp.toPx(),
                            refractionAmount = 12.dp.toPx(),
                            depthEffect = true,
                            chromaticAberration = true,
                            chromaticStrength = 0.7f,
                        )
                    },
                    highlight = { LiquidGlassDefaults.highlight(isDark, intensity = 0.92f) },
                    shadow = { LiquidGlassDefaults.shadow(isDark, elevationDp = 6.dp) },
                    onDrawSurface = {
                        drawRect(if (isDark) Color(0xCC2A303C) else Color(0xE8FFFFFF))
                    },
                    onDrawFallbackSurface = {
                        drawRect(palette.surface)
                    },
                )
                .liquidGlassRimOverlay(shape = capsuleShape, isDark = isDark),
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(gapWidth),
        ) {
            listOf(
                UiDisplayMode.SIMPLE to "极简",
                UiDisplayMode.STANDARD to "标准",
            ).forEach { (option, label) ->
                val isSelected = mode == option
                val interaction = remember(option) { MutableInteractionSource() }
                val fgColor by animateColorAsState(
                    targetValue = if (isSelected) palette.ink else palette.inkTertiary,
                    animationSpec = tween(durationMillis = textAnimMs, easing = FlameMotionSpec.easeOut),
                    label = "display_mode_seg_fg_${option.name}",
                )

                Box(
                    modifier = Modifier
                        .width(segWidth)
                        .height(segHeight)
                        .flamePressScale(interactionSource = interaction)
                        .clip(capsuleShape)
                        .clickable(
                            interactionSource = interaction,
                            indication = null,
                            role = Role.Tab,
                            onClick = {
                                if (!isSelected) {
                                    haptics.performFlameLightTick()
                                    onSelectMode(option)
                                }
                            },
                        )
                        .semantics {
                            role = Role.Tab
                            selected = isSelected
                            contentDescription = "切换至${label}模式"
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = fgColor,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}
