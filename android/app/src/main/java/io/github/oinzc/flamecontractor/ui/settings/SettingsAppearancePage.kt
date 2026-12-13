package io.github.oinzc.flamecontractor.ui.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BrightnessAuto
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.oinzc.flamecontractor.core.theme.HeatmapPalette
import io.github.oinzc.flamecontractor.core.theme.HomeHeatmapStyle
import io.github.oinzc.flamecontractor.core.theme.ThemeMode
import io.github.oinzc.flamecontractor.core.theme.ThemePreference
import io.github.oinzc.flamecontractor.ui.components.FlameCard
import io.github.oinzc.flamecontractor.ui.components.FlameGroupedSection
import io.github.oinzc.flamecontractor.ui.components.FlameListRow
import io.github.oinzc.flamecontractor.ui.components.FlameMiniTag
import io.github.oinzc.flamecontractor.ui.components.FlameMotionSpec
import io.github.oinzc.flamecontractor.ui.components.FlameRowAvatar
import io.github.oinzc.flamecontractor.ui.components.FlameSubpageScaffold
import io.github.oinzc.flamecontractor.ui.components.FlameTone
import io.github.oinzc.flamecontractor.ui.components.HeatmapSamplePreviewStrip
import io.github.oinzc.flamecontractor.ui.components.performFlameLightTick
import io.github.oinzc.flamecontractor.ui.components.rememberReducedMotion
import io.github.oinzc.flamecontractor.ui.shell.SettingsSection
import io.github.oinzc.flamecontractor.ui.theme.FlameThemeTokens
import io.github.oinzc.flamecontractor.ui.theme.resolveFlameHeatmapColors
import io.github.oinzc.flamecontractor.widget.FlameStatusWidgetUpdater

private data class ThemeModeOption(
    val mode: ThemeMode,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
)

private val THEME_MODE_OPTIONS = listOf(
    ThemeModeOption(
        mode = ThemeMode.SYSTEM,
        title = "跟随系统",
        subtitle = "自动同步系统当前的浅色或深色外观",
        icon = Icons.Outlined.BrightnessAuto,
    ),
    ThemeModeOption(
        mode = ThemeMode.LIGHT,
        title = "浅色模式",
        subtitle = "冷灰白画布与纯白分组卡片，通透明快",
        icon = Icons.Outlined.LightMode,
    ),
    ThemeModeOption(
        mode = ThemeMode.DARK,
        title = "深色碳黑",
        subtitle = "中性碳黑低眩光表面，夜间查看更舒适",
        icon = Icons.Outlined.DarkMode,
    ),
)

private val SAMPLE_PREVIEW_LEVELS = listOf(0, 1, 2, 3, 2, 3, 1, 0, 2, 3, 3, 2, 3, 3)
private val SAMPLE_PREVIEW_LEVELS_SECONDARY = listOf(0, 0, 2, 2, 1, 0, 3, 3, 1, 2, 0, 2, 3, 2)
private val SAMPLE_GRID_ROWS = listOf(
    listOf(0, 1, 2, 0, 3, 2, 1, 3, 2, 0, 3, 3),
    listOf(1, 0, 3, 2, 2, 0, 2, 3, 3, 1, 2, 0),
    listOf(0, 2, 1, 3, 0, 2, 3, 1, 2, 3, 3, -1),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsAppearancePage(
    themePreference: ThemePreference,
    onSelectThemeMode: (ThemeMode) -> Unit,
    onSelectHeatmapPalette: (HeatmapPalette) -> Unit = {},
    onSelectHomeHeatmapStyle: (HomeHeatmapStyle) -> Unit = {},
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    embeddedInSplitPane: Boolean = false,
    onOpenWidgets: () -> Unit = {},
    onReplayIntroCurtain: () -> Unit = {},
    onPreviewGlassToast: () -> Unit = {},
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val activeHeatmap = FlameThemeTokens.heatmapColors
    val isDark = FlameThemeTokens.isDark
    val reducedMotion = rememberReducedMotion()
    val animMs = if (reducedMotion) 0 else 160

    FlameSubpageScaffold(
        title = SettingsSection.APPEARANCE.title,
        onBack = onBack,
        modifier = modifier,
        embeddedInSplitPane = embeddedInSplitPane,
    ) { innerPadding ->
        SettingsPageScrollColumn(
            contentPadding = innerPadding,
            fullWidthInPane = embeddedInSplitPane,
        ) {
            // 1. 实时预览卡片（对齐 v2 原型）
            FlameCard(contentPadding = PaddingValues(15.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "实时预览",
                            style = MaterialTheme.typography.titleSmall,
                            color = palette.ink,
                        )
                        Text(
                            text = "${if (isDark) "深色碳黑" else "浅色模式"} · ${themePreference.heatmapPalette.displayName} · ${themePreference.homeHeatmapStyle.shortLabel}",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    FlameMiniTag(
                        text = themePreference.heatmapPalette.displayName,
                        tone = FlameTone.NEUTRAL,
                    )
                }

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = palette.canvas,
                ) {
                    when (themePreference.homeHeatmapStyle) {
                        HomeHeatmapStyle.CURRENT_ACCOUNT_GRID -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                BoxWithConstraints(
                                    modifier = Modifier.fillMaxWidth(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    val cols = SAMPLE_GRID_ROWS.first().size
                                    val gap = 4.dp
                                    val cell = ((maxWidth - gap * (cols - 1)) / cols).coerceIn(8.dp, 14.dp)
                                    val radius = (cell * 0.22f).coerceIn(2.dp, 3.5.dp)
                                    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                                        SAMPLE_GRID_ROWS.forEach { row ->
                                            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                                                row.forEach { lvl ->
                                                    if (lvl < 0) {
                                                        Box(modifier = Modifier.size(cell))
                                                    } else {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(cell)
                                                                .clip(RoundedCornerShape(radius))
                                                                .background(activeHeatmap.colorForLevel(lvl)),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                Text(
                                    text = "近 12 周 · 无框浮空草坪（未来日留白）",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.inkTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        HomeHeatmapStyle.MULTI_ACCOUNT_ROWS -> {
                            val activeRowTone = if (isDark) {
                                Color.White.copy(alpha = 0.045f)
                            } else {
                                Color(0xFF111318).copy(alpha = 0.045f)
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                listOf(
                                    Triple("主力号", SAMPLE_PREVIEW_LEVELS, true),
                                    Triple("备用号", SAMPLE_PREVIEW_LEVELS_SECONDARY, false),
                                ).forEach { (label, levels, active) ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (active) activeRowTone else Color.Transparent)
                                            .padding(horizontal = 9.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (active) palette.ink else palette.inkTertiary,
                                            maxLines = 1,
                                            modifier = Modifier.padding(end = 10.dp),
                                        )
                                        BoxWithConstraints(
                                            modifier = Modifier.weight(1f),
                                            contentAlignment = Alignment.CenterEnd,
                                        ) {
                                            val count = levels.size
                                            val gap = 2.6.dp
                                            val cellSize = ((maxWidth - gap * (count - 1) - 4.dp) / count)
                                                .coerceIn(7.dp, 12.dp)
                                            HeatmapSamplePreviewStrip(
                                                levels = levels,
                                                heatmap = activeHeatmap,
                                                highlightLastAsRunning = active,
                                                cellSize = cellSize,
                                                gap = gap,
                                                onElevatedSurface = false,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        HomeHeatmapStyle.MINIMAL_TOP_ONLY -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 14.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                BoxWithConstraints(
                                    modifier = Modifier.fillMaxWidth(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    val count = SAMPLE_PREVIEW_LEVELS.size
                                    val gap = 3.2.dp
                                    val cellSize = ((maxWidth - gap * (count - 1) - 4.dp) / count)
                                        .coerceIn(7.5.dp, 13.dp)
                                    HeatmapSamplePreviewStrip(
                                        levels = SAMPLE_PREVIEW_LEVELS,
                                        heatmap = activeHeatmap,
                                        highlightLastAsRunning = true,
                                        cellSize = cellSize,
                                        gap = gap,
                                        onElevatedSurface = false,
                                    )
                                }
                                Text(
                                    text = "近 14 天 · 单行焰迹（完整周阵在「记录」）",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.inkTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        text = "进度微格联动",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.inkTertiary,
                        modifier = Modifier.padding(end = 3.dp),
                    )
                    for (i in 0 until 6) {
                        val dotColor = when {
                            i < 4 -> activeHeatmap.scale[3]
                            i == 4 -> activeHeatmap.officialDot
                            else -> activeHeatmap.l0OnSurface
                        }
                        Box(
                            modifier = Modifier
                                .size(7.5.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(dotColor),
                        )
                    }
                }

                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 11.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SwatchPill(label = "主操作", color = palette.monoCtaContainer)
                    SwatchPill(label = "热力", color = activeHeatmap.scale[3])
                    SwatchPill(label = "官方亮", color = activeHeatmap.officialDot)
                    SwatchPill(label = "告警", color = semantics.danger)
                }
            }

            // 2. 5 套精选色盘（热力图 + 首页进度点联动，主按钮与告警色固定）
            FlameGroupedSection(title = "热力图与进度点配色（固定告警红）") {
                HeatmapPalette.entries.forEachIndexed { index, option ->
                    val selected = themePreference.heatmapPalette == option
                    val isLast = index == HeatmapPalette.entries.lastIndex
                    val previewColors = resolveFlameHeatmapColors(option, isDark = isDark)
                    val rowBg by animateColorAsState(
                        targetValue = if (selected) palette.surfaceSubtle else Color.Transparent,
                        animationSpec = tween(animMs, easing = FlameMotionSpec.easeOut),
                        label = "heatmap_palette_row_${option.name}",
                    )
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(rowBg)
                                .clickable(
                                    role = Role.RadioButton,
                                    onClick = {
                                        if (!selected) {
                                            haptics.performFlameLightTick()
                                            onSelectHeatmapPalette(option)
                                        }
                                    },
                                )
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = option.displayName,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.ink,
                                    )
                                    if (option == HeatmapPalette.EMBER) {
                                        FlameMiniTag(text = "默认", tone = FlameTone.NEUTRAL)
                                    }
                                }
                                Text(
                                    text = option.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.5.dp),
                            ) {
                                for (si in previewColors.scale.indices) {
                                    Box(
                                        modifier = Modifier
                                            .size(12.dp)
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(previewColors.colorForLevel(si, onElevatedSurface = true)),
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier.size(20.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (selected) {
                                    Icon(
                                        imageVector = Icons.Outlined.Check,
                                        contentDescription = "已选中",
                                        tint = palette.ink,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                        if (!isLast) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 14.dp),
                                thickness = 1.dp,
                                color = palette.hairline,
                            )
                        }
                    }
                }
            }

            // 3. 首页热力图样式（已统一极简骨架）
            FlameGroupedSection(title = "首页热力图样式") {
                HomeHeatmapStyle.entries.forEachIndexed { index, option ->
                    val selected = themePreference.homeHeatmapStyle == option
                    val isLast = index == HomeHeatmapStyle.entries.lastIndex
                    val rowBg by animateColorAsState(
                        targetValue = if (selected) palette.surfaceSubtle else Color.Transparent,
                        animationSpec = tween(animMs, easing = FlameMotionSpec.easeOut),
                        label = "heatmap_style_row_${option.name}",
                    )
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(rowBg)
                                .selectable(
                                    selected = selected,
                                    role = Role.RadioButton,
                                    onClick = {
                                        if (!selected) {
                                            haptics.performFlameLightTick()
                                            onSelectHomeHeatmapStyle(option)
                                        }
                                    },
                                )
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = option.displayName,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.ink,
                                    )
                                    if (option == HomeHeatmapStyle.CURRENT_ACCOUNT_GRID) {
                                        FlameMiniTag(
                                            text = if (selected) "当前默认" else "默认推荐",
                                            tone = if (selected) FlameTone.EMBER else FlameTone.NEUTRAL,
                                        )
                                    }
                                }
                                Text(
                                    text = option.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkSecondary,
                                )
                            }
                            RadioButton(
                                selected = selected,
                                onClick = null,
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = palette.monoCtaContainer,
                                    unselectedColor = palette.hairlineStrong,
                                ),
                            )
                        }
                        if (!isLast) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 14.dp),
                                thickness = 1.dp,
                                color = palette.hairline,
                            )
                        }
                    }
                }
            }

            // 4. App 主题模式 3 选 1
            FlameGroupedSection(title = "应用主题模式") {
                THEME_MODE_OPTIONS.forEachIndexed { index, option ->
                    val selected = themePreference.mode == option.mode
                    val isLast = index == THEME_MODE_OPTIONS.lastIndex
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = selected,
                                    onClick = {
                                        haptics.performFlameLightTick()
                                        onSelectThemeMode(option.mode)
                                        FlameStatusWidgetUpdater.requestUpdateAll(context)
                                    },
                                    role = Role.RadioButton,
                                )
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            FlameRowAvatar(tone = FlameTone.NEUTRAL) {
                                Icon(
                                    imageVector = option.icon,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = option.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = palette.ink,
                                )
                                Text(
                                    text = option.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkSecondary,
                                )
                            }
                            RadioButton(
                                selected = selected,
                                onClick = null,
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = palette.monoCtaContainer,
                                    unselectedColor = palette.hairlineStrong,
                                ),
                            )
                        }
                        if (!isLast) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 60.dp, end = 14.dp),
                                thickness = 1.dp,
                                color = palette.hairline,
                            )
                        }
                    }
                }
            }

            // 5. 液态玻璃动效体验（不影响日常冷启动秒开）
            FlameGroupedSection(title = "液态玻璃体验") {
                FlameListRow(
                    title = "体验液态玻璃开场动画",
                    subtitle = "曜石星尘画布 + 白晶右滑探索 + 炽焰光波扫屏（日常启动仍保持秒开）",
                    leading = {
                        FlameRowAvatar(tone = FlameTone.EMBER) {
                            Icon(
                                imageVector = Icons.Outlined.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                    onClick = onReplayIntroCurtain,
                )
                FlameListRow(
                    title = "预览顶部悬浮玻璃提示",
                    subtitle = "展示 0dp 零位移悬浮折射胶囊，支持上滑或点击关闭",
                    leading = {
                        FlameRowAvatar(tone = FlameTone.HEALTHY) {
                            Icon(
                                imageVector = Icons.Outlined.NotificationsActive,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                    showDivider = false,
                    onClick = onPreviewGlassToast,
                )
            }

            // 6. 桌面小组件独立中心快捷入口
            FlameGroupedSection(title = "桌面延伸") {
                FlameListRow(
                    title = "桌面小组件",
                    subtitle = "5 种尺寸预览与隐私开关 · 本期保持小组件独立配色",
                    leading = {
                        FlameRowAvatar(tone = FlameTone.EMBER) {
                            Icon(
                                imageVector = Icons.Outlined.Widgets,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                    onClick = onOpenWidgets,
                )
            }
        }
    }
}

@Composable
private fun SwatchPill(
    label: String,
    color: Color,
) {
    val palette = FlameThemeTokens.palette
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = palette.surfaceSubtle,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.5.dp)
                    .clip(RoundedCornerShape(2.5.dp))
                    .background(color),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = palette.inkSecondary,
                maxLines = 1,
            )
        }
    }
}
