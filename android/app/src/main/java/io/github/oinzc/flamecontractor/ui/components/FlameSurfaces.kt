package io.github.oinzc.flamecontractor.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.oinzc.flamecontractor.ui.theme.FlameThemeTokens
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.liquidCrystalSurface
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.liquidFocusRing
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.liquidGlassRimOverlay

@Composable
fun FlameCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 22.dp,
    containerColor: Color = FlameThemeTokens.palette.surface,
    borderColor: Color = FlameThemeTokens.palette.hairline,
    contentPadding: PaddingValues = PaddingValues(15.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val haptics = LocalHapticFeedback.current
    val shape = RoundedCornerShape(cornerRadius)
    val customAccent = if (borderColor != palette.hairline) borderColor else null
    val interactionSource = remember { MutableInteractionSource() }

    val cardModifier = modifier
        .then(if (onClick != null) Modifier.flamePressScale(interactionSource = interactionSource) else Modifier)
        .liquidCrystalSurface(
            shape = shape,
            isDark = isDark,
            baseColor = containerColor,
            elevated = onClick != null,
            accentBorder = customAccent,
            shadowElevation = if (isDark) 0.dp else 5.dp,
        )
        .then(
            if (onClick != null) {
                Modifier
                    .liquidFocusRing(interactionSource = interactionSource, shape = shape, isDark = isDark)
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        role = Role.Button,
                        onClick = {
                            haptics.performFlameLightTick()
                            onClick()
                        },
                    )
            } else {
                Modifier
            },
        )

    CompositionLocalProvider(LocalContentColor provides palette.ink) {
        Column(
            modifier = cardModifier.padding(contentPadding),
            content = content,
        )
    }
}

@Composable
fun FlameGroupedSection(
    modifier: Modifier = Modifier,
    title: String? = null,
    trailingHeader: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val shape = RoundedCornerShape(22.dp)
    Column(modifier = modifier.fillMaxWidth()) {
        if (!title.isNullOrBlank() || trailingHeader != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 6.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!title.isNullOrBlank()) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.inkTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
                trailingHeader?.invoke()
            }
        }
        CompositionLocalProvider(LocalContentColor provides palette.ink) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidCrystalSurface(
                        shape = shape,
                        isDark = isDark,
                        baseColor = palette.surface,
                        elevated = false,
                        shadowElevation = if (isDark) 0.dp else 4.dp,
                    ),
                content = content,
            )
        }
    }
}

@Composable
fun FlameListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    titleTag: (@Composable () -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    showDivider: Boolean = true,
    dividerIndent: Dp = 52.dp,
    onClick: (() -> Unit)? = null,
) {
    val palette = FlameThemeTokens.palette
    Column(modifier = modifier.fillMaxWidth()) {
        val rowModifier = if (onClick != null) {
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
        } else {
            Modifier.fillMaxWidth()
        }
        Row(
            modifier = rowModifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (leading != null) {
                leading()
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
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    titleTag?.invoke()
                }
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailing != null) {
                trailing()
            }
        }
        if (showDivider) {
            val isDark = FlameThemeTokens.isDark
            val resolvedIndent = if (leading == null && dividerIndent == 52.dp) 14.dp else dividerIndent
            HorizontalDivider(
                modifier = Modifier.padding(start = resolvedIndent, end = 14.dp),
                thickness = 1.dp,
                color = if (isDark) Color.White.copy(alpha = 0.07f) else Color(0xFF0F172A).copy(alpha = 0.07f),
            )
        }
    }
}

@Composable
fun FlameRowAvatar(
    modifier: Modifier = Modifier,
    tone: FlameTone = FlameTone.NEUTRAL,
    content: @Composable BoxScope.() -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val toneColors = resolveFlameToneColors(tone)
    val bgColor = if (tone == FlameTone.NEUTRAL) palette.surfaceSubtle else toneColors.container
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .size(36.dp)
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        if (isDark) bgColor.copy(alpha = 0.95f) else bgColor,
                        bgColor.copy(alpha = if (isDark) 0.78f else 0.90f),
                    ),
                ),
            )
            .liquidGlassRimOverlay(
                shape = shape,
                isDark = isDark,
                accentBorder = if (tone == FlameTone.NEUTRAL) null else toneColors.border.copy(alpha = 0.45f),
                borderWidth = 0.85.dp,
            ),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides toneColors.fg) {
            content()
        }
    }
}

@Composable
fun FlameBentoCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueSuffix: String? = null,
    valueColor: Color = FlameThemeTokens.palette.ink,
    footer: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val palette = FlameThemeTokens.palette
    FlameCard(
        modifier = modifier,
        cornerRadius = 20.dp,
        contentPadding = PaddingValues(14.dp),
        onClick = onClick,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = palette.inkTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.displaySmall.copy(
                    fontSize = 24.sp,
                    lineHeight = 28.sp,
                ),
                color = valueColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            if (!valueSuffix.isNullOrBlank()) {
                Text(
                    text = valueSuffix,
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.inkTertiary,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(bottom = 3.dp),
                )
            }
        }
        if (footer != null) {
            Spacer(modifier = Modifier.height(8.dp))
            footer()
        }
    }
}

@Composable
fun FlameAlertStrip(
    title: String,
    subtitle: String,
    tone: FlameTone,
    actionLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Outlined.WarningAmber,
) {
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val haptics = LocalHapticFeedback.current
    val toneColors = resolveFlameToneColors(tone)
    val shape = RoundedCornerShape(18.dp)
    val pillShape = RoundedCornerShape(999.dp)
    val interaction = remember { MutableInteractionSource() }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .flamePressScale(interactionSource = interaction)
            .liquidCrystalSurface(
                shape = shape,
                isDark = isDark,
                baseColor = toneColors.container,
                elevated = true,
                accentBorder = toneColors.border.copy(alpha = 0.65f),
                shadowElevation = if (isDark) 0.dp else 4.dp,
            )
            .liquidFocusRing(interactionSource = interaction, shape = shape, isDark = isDark)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = {
                    haptics.performFlameLightTick()
                    onClick()
                },
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = toneColors.fg,
            modifier = Modifier.size(19.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = toneColors.onContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = toneColors.onContainer.copy(alpha = 0.85f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (actionLabel.isNotBlank()) {
            Box(
                modifier = Modifier
                    .liquidCrystalSurface(
                        shape = pillShape,
                        isDark = isDark,
                        baseColor = palette.surface,
                        elevated = true,
                        accentBorder = toneColors.border.copy(alpha = 0.55f),
                        shadowElevation = 0.dp,
                    )
                    .padding(horizontal = 11.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = toneColors.fg,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}
