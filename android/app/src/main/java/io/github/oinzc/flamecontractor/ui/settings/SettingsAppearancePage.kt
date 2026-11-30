package io.github.oinzc.flamecontractor.ui.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrightnessAuto
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.LocalFireDepartment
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.oinzc.flamecontractor.core.theme.ThemeMode
import io.github.oinzc.flamecontractor.core.theme.ThemePreference
import io.github.oinzc.flamecontractor.core.theme.UiDisplayMode
import io.github.oinzc.flamecontractor.ui.components.FlameCard
import io.github.oinzc.flamecontractor.ui.components.FlameGroupedSection
import io.github.oinzc.flamecontractor.ui.components.FlameListRow
import io.github.oinzc.flamecontractor.ui.components.FlameMiniTag
import io.github.oinzc.flamecontractor.ui.components.FlameMotionSpec
import io.github.oinzc.flamecontractor.ui.components.FlameRowAvatar
import io.github.oinzc.flamecontractor.ui.components.FlameStreakBadge
import io.github.oinzc.flamecontractor.ui.components.FlameSubpageScaffold
import io.github.oinzc.flamecontractor.ui.components.FlameTone
import io.github.oinzc.flamecontractor.ui.components.flamePressScale
import io.github.oinzc.flamecontractor.ui.components.performFlameLightTick
import io.github.oinzc.flamecontractor.ui.components.rememberReducedMotion
import io.github.oinzc.flamecontractor.ui.shell.SettingsSection
import io.github.oinzc.flamecontractor.ui.theme.FlameThemeTokens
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

private data class DisplayModeOption(
    val mode: UiDisplayMode,
    val title: String,
    val badge: String,
    val subtitle: String,
    val icon: ImageVector,
)

private val DISPLAY_MODE_OPTIONS = listOf(
    DisplayModeOption(
        mode = UiDisplayMode.SIMPLE,
        title = "极简模式",
        badge = "默认推荐",
        subtitle = "无底栏单页排版数字流，首页直达续火、好友、模板与定时，顶栏可随时切回标准模式",
        icon = Icons.Outlined.LocalFireDepartment,
    ),
    DisplayModeOption(
        mode = UiDisplayMode.STANDARD,
        title = "标准模式",
        badge = "完整工作台",
        subtitle = "保留底部 4 栏导航、执行动态时间线、消息模板库与 30 日发送记录",
        icon = Icons.Outlined.Dashboard,
    ),
)

@Composable
internal fun SettingsAppearancePage(
    themePreference: ThemePreference,
    onSelectThemeMode: (ThemeMode) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    embeddedInSplitPane: Boolean = false,
    onSelectDisplayMode: (UiDisplayMode) -> Unit = {},
    onOpenWidgets: () -> Unit = {},
) {
    val context = LocalContext.current
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val isDark = FlameThemeTokens.isDark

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
            // 1. 当前生效外观预览条
            FlameCard(contentPadding = PaddingValues(15.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            text = "当前生效外观",
                            style = MaterialTheme.typography.titleSmall,
                            color = palette.ink,
                        )
                        Text(
                            text = "${if (isDark) "深色碳黑" else "浅色模式"} · ${displayModeLabel(themePreference.displayMode)} · 烈焰橙",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary,
                        )
                    }
                    FlameStreakBadge(days = 15)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SwatchPill(label = "画布", color = palette.canvas)
                    SwatchPill(label = "主操作", color = palette.monoCtaContainer)
                    SwatchPill(label = "续火主钮", color = palette.ember)
                    SwatchPill(label = "火花", color = semantics.sparkGold)
                }
            }

            // 2. 界面模式（标准模式 vs 极简模式，即时生效）
            FlameGroupedSection(title = "界面模式") {
                val modeHaptics = LocalHapticFeedback.current
                val modeReducedMotion = rememberReducedMotion()
                val modeAnimMs = if (modeReducedMotion) 0 else 160
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    DISPLAY_MODE_OPTIONS.forEach { option ->
                        val selected = themePreference.displayMode == option.mode
                        val cardInteraction = remember(option.mode) { MutableInteractionSource() }
                        val cardBorder by animateColorAsState(
                            targetValue = if (selected) {
                                if (option.mode == UiDisplayMode.SIMPLE) palette.ember else palette.monoCtaContainer
                            } else {
                                palette.hairline
                            },
                            animationSpec = tween(modeAnimMs, easing = FlameMotionSpec.easeOut),
                            label = "display_mode_border_${option.mode.name}",
                        )
                        val cardBg by animateColorAsState(
                            targetValue = if (selected) {
                                if (option.mode == UiDisplayMode.SIMPLE) {
                                    palette.emberContainer.copy(alpha = if (isDark) 0.55f else 0.72f)
                                } else {
                                    palette.surfaceSubtle
                                }
                            } else {
                                palette.surface
                            },
                            animationSpec = tween(modeAnimMs, easing = FlameMotionSpec.easeOut),
                            label = "display_mode_bg_${option.mode.name}",
                        )

                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .flamePressScale(interactionSource = cardInteraction)
                                .clip(RoundedCornerShape(16.dp))
                                .selectable(
                                    selected = selected,
                                    interactionSource = cardInteraction,
                                    indication = LocalIndication.current,
                                    role = Role.RadioButton,
                                    onClick = {
                                        if (!selected) {
                                            modeHaptics.performFlameLightTick()
                                            onSelectDisplayMode(option.mode)
                                        }
                                    },
                                ),
                            shape = RoundedCornerShape(16.dp),
                            color = cardBg,
                            contentColor = palette.ink,
                            border = BorderStroke(
                                width = if (selected) 1.8.dp else 1.dp,
                                color = cardBorder,
                            ),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                FlameRowAvatar(
                                    tone = if (option.mode == UiDisplayMode.SIMPLE) {
                                        FlameTone.EMBER
                                    } else {
                                        FlameTone.NEUTRAL
                                    },
                                ) {
                                    Icon(
                                        imageVector = option.icon,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = option.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = palette.ink,
                                        )
                                        FlameMiniTag(
                                            text = if (selected) "当前使用" else option.badge,
                                            tone = if (selected) {
                                                if (option.mode == UiDisplayMode.SIMPLE) FlameTone.EMBER else FlameTone.HEALTHY
                                            } else {
                                                FlameTone.NEUTRAL
                                            },
                                        )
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
                                        selectedColor = if (option.mode == UiDisplayMode.SIMPLE) {
                                            palette.ember
                                        } else {
                                            palette.monoCtaContainer
                                        },
                                        unselectedColor = palette.hairlineStrong,
                                    ),
                                )
                            }
                        }
                    }

                    Text(
                        text = "切换即时生效且不影响已有好友、模板与续火记录；极简模式与标准模式首页顶栏均可一键互切。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkTertiary,
                    )
                }
            }

            // 3. App 主题模式 3 选 1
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

            // 4. 桌面小组件独立中心快捷入口
            FlameGroupedSection(title = "桌面延伸") {
                FlameListRow(
                    title = "桌面小组件",
                    subtitle = "把今日续火状态放到桌面，支持 5 种尺寸预览与隐私开关",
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
        border = BorderStroke(1.dp, palette.hairline),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(color),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = palette.inkSecondary,
            )
        }
    }
}
