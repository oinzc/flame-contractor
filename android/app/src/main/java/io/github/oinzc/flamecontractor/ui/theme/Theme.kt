package io.github.oinzc.flamecontractor.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.oinzc.flamecontractor.core.theme.HeatmapPalette
import io.github.oinzc.flamecontractor.core.theme.ThemePreference
import io.github.oinzc.flamecontractor.core.theme.ThemePreferencesStore

@Immutable
data class FlamePaletteTokens(
    val canvas: Color,
    val surface: Color,
    val surfaceSubtle: Color,
    val surfacePress: Color,
    val hairline: Color,
    val hairlineStrong: Color,
    val ink: Color,
    val inkSecondary: Color,
    val inkTertiary: Color,
    val monoCtaContainer: Color,
    val monoCtaContent: Color,
    val ember: Color,
    val emberBright: Color,
    val emberContainer: Color,
    val emberBorder: Color,
    val dockContainer: Color,
    val dockActiveContainer: Color,
)

@Immutable
data class FlameSemanticColors(
    val healthy: Color,
    val healthyContainer: Color,
    val onHealthyContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val danger: Color,
    val dangerContainer: Color,
    val onDangerContainer: Color,
    val sparkGold: Color,
    val sparkGoldContainer: Color,
    val onSparkGoldContainer: Color,
    val neutral: Color,
    val neutralContainer: Color,
    val onNeutralContainer: Color,
    val warningBorder: Color = warning,
    val dangerBorder: Color = danger,
    val sparkGoldBorder: Color = sparkGold,
)

private val LightFlamePalette = FlamePaletteTokens(
    canvas = Color(0xFFF5F6F8),
    surface = Color(0xFFFFFFFF),
    surfaceSubtle = Color(0xFFF0F2F5),
    surfacePress = Color(0xFFE9ECF1),
    hairline = Color(0xFFE6E8EE),
    hairlineStrong = Color(0xFFD4D8E1),
    ink = Color(0xFF111318),
    inkSecondary = Color(0xFF4B5262),
    inkTertiary = Color(0xFF8A92A3),
    monoCtaContainer = Color(0xFF111318),
    monoCtaContent = Color(0xFFFFFFFF),
    ember = Color(0xFFEA580C),
    emberBright = Color(0xFFF97316),
    emberContainer = Color(0xFFFFF4EC),
    emberBorder = Color(0xFFFED7AA),
    dockContainer = Color(0xFFFFFFFF),
    dockActiveContainer = Color(0xFFF0F2F5),
)

private val DarkFlamePalette = FlamePaletteTokens(
    canvas = Color(0xFF0E1013),
    surface = Color(0xFF171A1F),
    surfaceSubtle = Color(0xFF20242B),
    surfacePress = Color(0xFF272C35),
    hairline = Color(0xFF262B34),
    hairlineStrong = Color(0xFF343B47),
    ink = Color(0xFFF4F5F7),
    inkSecondary = Color(0xFFA9B1BF),
    inkTertiary = Color(0xFF6E7787),
    monoCtaContainer = Color(0xFFF4F5F7),
    monoCtaContent = Color(0xFF0E1013),
    ember = Color(0xFFFB923C),
    emberBright = Color(0xFFF97316),
    emberContainer = Color(0xFF2B1C12),
    emberBorder = Color(0xFF5A351E),
    dockContainer = Color(0xFF171A1F),
    dockActiveContainer = Color(0xFF20242B),
)

private val LightSemanticColors = FlameSemanticColors(
    healthy = Color(0xFF059669),
    healthyContainer = Color(0xFFECFDF5),
    onHealthyContainer = Color(0xFF065F46),
    warning = Color(0xFFB45309),
    warningContainer = Color(0xFFFFFBEB),
    onWarningContainer = Color(0xFF78350F),
    danger = Color(0xFFDC2626),
    dangerContainer = Color(0xFFFEF2F2),
    onDangerContainer = Color(0xFF991B1B),
    sparkGold = Color(0xFFEA580C),
    sparkGoldContainer = Color(0xFFFFF4EC),
    onSparkGoldContainer = Color(0xFF9A3412),
    neutral = Color(0xFF4B5262),
    neutralContainer = Color(0xFFF0F2F5),
    onNeutralContainer = Color(0xFF111318),
    warningBorder = Color(0xFFFDE68A),
    dangerBorder = Color(0xFFFECACA),
    sparkGoldBorder = Color(0xFFFED7AA),
)

private val DarkSemanticColors = FlameSemanticColors(
    healthy = Color(0xFF34D399),
    healthyContainer = Color(0xFF122922),
    onHealthyContainer = Color(0xFFA7F3D0),
    warning = Color(0xFFFBBF24),
    warningContainer = Color(0xFF2B2310),
    onWarningContainer = Color(0xFFFDE68A),
    danger = Color(0xFFF87171),
    dangerContainer = Color(0xFF2E1618),
    onDangerContainer = Color(0xFFFECACA),
    sparkGold = Color(0xFFFB923C),
    sparkGoldContainer = Color(0xFF2B1C12),
    onSparkGoldContainer = Color(0xFFFED7AA),
    neutral = Color(0xFFA9B1BF),
    neutralContainer = Color(0xFF20242B),
    onNeutralContainer = Color(0xFFF4F5F7),
    warningBorder = Color(0xFF5C4718),
    dangerBorder = Color(0xFF5F262A),
    sparkGoldBorder = Color(0xFF5A351E),
)

private fun buildMaterialColorScheme(
    palette: FlamePaletteTokens,
    semanticColors: FlameSemanticColors,
    isDark: Boolean,
): ColorScheme {
    return if (isDark) {
        darkColorScheme(
            primary = palette.monoCtaContainer,
            onPrimary = palette.monoCtaContent,
            primaryContainer = palette.surfaceSubtle,
            onPrimaryContainer = palette.ink,
            secondary = palette.inkSecondary,
            onSecondary = palette.canvas,
            secondaryContainer = palette.surfaceSubtle,
            onSecondaryContainer = palette.ink,
            tertiary = palette.ember,
            onTertiary = Color(0xFF1A0C04),
            tertiaryContainer = palette.emberContainer,
            onTertiaryContainer = palette.ember,
            error = semanticColors.danger,
            onError = Color(0xFF1F0A0B),
            errorContainer = semanticColors.dangerContainer,
            onErrorContainer = semanticColors.onDangerContainer,
            background = palette.canvas,
            onBackground = palette.ink,
            surface = palette.surface,
            onSurface = palette.ink,
            surfaceVariant = palette.surfaceSubtle,
            onSurfaceVariant = palette.inkSecondary,
            outline = palette.hairlineStrong,
            outlineVariant = palette.hairline,
            surfaceContainerLowest = palette.canvas,
            surfaceContainerLow = palette.surface,
            surfaceContainer = palette.surface,
            surfaceContainerHigh = palette.surfaceSubtle,
            surfaceContainerHighest = palette.surfacePress,
        )
    } else {
        lightColorScheme(
            primary = palette.monoCtaContainer,
            onPrimary = palette.monoCtaContent,
            primaryContainer = palette.surfaceSubtle,
            onPrimaryContainer = palette.ink,
            secondary = palette.inkSecondary,
            onSecondary = Color.White,
            secondaryContainer = palette.surfaceSubtle,
            onSecondaryContainer = palette.ink,
            tertiary = palette.ember,
            onTertiary = Color.White,
            tertiaryContainer = palette.emberContainer,
            onTertiaryContainer = palette.ember,
            error = semanticColors.danger,
            onError = Color.White,
            errorContainer = semanticColors.dangerContainer,
            onErrorContainer = semanticColors.onDangerContainer,
            background = palette.canvas,
            onBackground = palette.ink,
            surface = palette.surface,
            onSurface = palette.ink,
            surfaceVariant = palette.surfaceSubtle,
            onSurfaceVariant = palette.inkSecondary,
            outline = palette.hairlineStrong,
            outlineVariant = palette.hairline,
            surfaceContainerLowest = palette.surface,
            surfaceContainerLow = palette.surface,
            surfaceContainer = palette.surfaceSubtle,
            surfaceContainerHigh = palette.surfaceSubtle,
            surfaceContainerHighest = palette.surfacePress,
        )
    }
}

@Immutable
data class FlameHeatmapColors(
    val scale: List<Color>,
    val accent: Color,
    val ring: Color,
    val softBg: Color,
    val softBorder: Color,
    val officialDot: Color,
    val l0Border: Color,
    val selectedRing: Color,
    val futureDash: Color,
    val glow: Color = Color.Transparent,
    val l0OnSurface: Color = scale.firstOrNull() ?: Color.Transparent,
) {
    fun colorForLevel(level: Int, onElevatedSurface: Boolean = false): Color {
        val idx = level.coerceIn(0, scale.lastIndex)
        return if (idx == 0 && onElevatedSurface) l0OnSurface else scale[idx]
    }
}

fun resolveFlameHeatmapColors(
    palette: HeatmapPalette,
    isDark: Boolean,
): FlameHeatmapColors = if (isDark) {
    // 无框 HabitKit 技法：L0 仅混入 3–4% 主题色温，零描边；卡片内提供微提亮的 l0OnSurface 保障辨识度
    val selectedRing = Color(0xE0F4F5F7)
    val futureDash = Color(0xFF343B47)
    when (palette) {
        HeatmapPalette.EMBER -> FlameHeatmapColors(
            scale = listOf(Color(0xFF1B1918), Color(0xFF4F2D19), Color(0xFFB8430E), Color(0xFFFB923C)),
            accent = Color(0xFFFB923C),
            ring = Color(0x47FB923C),
            softBg = Color(0xFF2B1C12),
            softBorder = Color(0xFF5A351E),
            officialDot = Color(0xFF34D399),
            l0Border = Color.Transparent,
            selectedRing = selectedRing,
            futureDash = futureDash,
            glow = Color(0x57FB923C),
            l0OnSurface = Color(0xFF272422),
        )

        HeatmapPalette.GREEN -> FlameHeatmapColors(
            scale = listOf(Color(0xFF151B19), Color(0xFF144232), Color(0xFF0D8A60), Color(0xFF34D399)),
            accent = Color(0xFF34D399),
            ring = Color(0x4234D399),
            softBg = Color(0xFF122922),
            softBorder = Color(0xFF1E4A3B),
            officialDot = Color(0xFF2DD4BF),
            l0Border = Color.Transparent,
            selectedRing = selectedRing,
            futureDash = futureDash,
            glow = Color(0x4D34D399),
            l0OnSurface = Color(0xFF202825),
        )

        HeatmapPalette.MONO -> FlameHeatmapColors(
            scale = listOf(Color(0xFF181B20), Color(0xFF2E3440), Color(0xFF5D6676), Color(0xFFD0D6E0)),
            accent = Color(0xFFFB923C),
            ring = Color(0x47FB923C),
            softBg = Color(0xFF2B1C12),
            softBorder = Color(0xFF5A351E),
            officialDot = Color(0xFF8F98A8),
            l0Border = Color.Transparent,
            selectedRing = selectedRing,
            futureDash = futureDash,
            glow = Color(0x33D0D6E0),
            l0OnSurface = Color(0xFF242830),
        )

        HeatmapPalette.COBALT -> FlameHeatmapColors(
            scale = listOf(Color(0xFF161A21), Color(0xFF1B365D), Color(0xFF2563EB), Color(0xFF60A5FA)),
            accent = Color(0xFF60A5FA),
            ring = Color(0x4760A5FA),
            softBg = Color(0xFF132136),
            softBorder = Color(0xFF1E3A5F),
            officialDot = Color(0xFF34D399),
            l0Border = Color.Transparent,
            selectedRing = selectedRing,
            futureDash = futureDash,
            glow = Color(0x5260A5FA),
            l0OnSurface = Color(0xFF212630),
        )

        HeatmapPalette.VIOLET -> FlameHeatmapColors(
            scale = listOf(Color(0xFF1A1721), Color(0xFF382461), Color(0xFF7C3AED), Color(0xFFA78BFA)),
            accent = Color(0xFFA78BFA),
            ring = Color(0x47A78BFA),
            softBg = Color(0xFF1F1633),
            softBorder = Color(0xFF3B2667),
            officialDot = Color(0xFF34D399),
            l0Border = Color.Transparent,
            selectedRing = selectedRing,
            futureDash = futureDash,
            glow = Color(0x52A78BFA),
            l0OnSurface = Color(0xFF262230),
        )
    }
} else {
    val selectedRing = Color(0xD9111318)
    val futureDash = Color(0xFFC9D0DC)
    when (palette) {
        HeatmapPalette.EMBER -> FlameHeatmapColors(
            scale = listOf(Color(0xFFEAE6E3), Color(0xFFFED7AA), Color(0xFFFB923C), Color(0xFFEA580C)),
            accent = Color(0xFFEA580C),
            ring = Color(0x3DEA580C),
            softBg = Color(0xFFFFF4EC),
            softBorder = Color(0xFFFED7AA),
            officialDot = Color(0xFF059669),
            l0Border = Color.Transparent,
            selectedRing = selectedRing,
            futureDash = futureDash,
            glow = Color(0x2EEA580C),
            l0OnSurface = Color(0xFFE6E1DD),
        )

        HeatmapPalette.GREEN -> FlameHeatmapColors(
            scale = listOf(Color(0xFFE4ECE8), Color(0xFFBBF7D0), Color(0xFF34D399), Color(0xFF059669)),
            accent = Color(0xFF059669),
            ring = Color(0x38059669),
            softBg = Color(0xFFECFDF5),
            softBorder = Color(0xFFA7F3D0),
            officialDot = Color(0xFF0D9488),
            l0Border = Color.Transparent,
            selectedRing = selectedRing,
            futureDash = futureDash,
            glow = Color(0x2E059669),
            l0OnSurface = Color(0xFFDFE8E3),
        )

        HeatmapPalette.MONO -> FlameHeatmapColors(
            scale = listOf(Color(0xFFE7EAF0), Color(0xFFC9CFD9), Color(0xFF7B8494), Color(0xFF262B35)),
            accent = Color(0xFFEA580C),
            ring = Color(0x3DEA580C),
            softBg = Color(0xFFFFF4EC),
            softBorder = Color(0xFFFED7AA),
            officialDot = Color(0xFF4E5565),
            l0Border = Color.Transparent,
            selectedRing = selectedRing,
            futureDash = futureDash,
            glow = Color(0x1F262B35),
            l0OnSurface = Color(0xFFE1E5EC),
        )

        HeatmapPalette.COBALT -> FlameHeatmapColors(
            scale = listOf(Color(0xFFE5EAF2), Color(0xFFBFDBFE), Color(0xFF60A5FA), Color(0xFF2563EB)),
            accent = Color(0xFF2563EB),
            ring = Color(0x382563EB),
            softBg = Color(0xFFEFF6FF),
            softBorder = Color(0xFFBFDBFE),
            officialDot = Color(0xFF059669),
            l0Border = Color.Transparent,
            selectedRing = selectedRing,
            futureDash = futureDash,
            glow = Color(0x2E2563EB),
            l0OnSurface = Color(0xFFDFE5EF),
        )

        HeatmapPalette.VIOLET -> FlameHeatmapColors(
            scale = listOf(Color(0xFFEAE7F2), Color(0xFFDDD6FE), Color(0xFFA78BFA), Color(0xFF7C3AED)),
            accent = Color(0xFF7C3AED),
            ring = Color(0x387C3AED),
            softBg = Color(0xFFF5F3FF),
            softBorder = Color(0xFFDDD6FE),
            officialDot = Color(0xFF059669),
            l0Border = Color.Transparent,
            selectedRing = selectedRing,
            futureDash = futureDash,
            glow = Color(0x2E7C3AED),
            l0OnSurface = Color(0xFFE4E0EE),
        )
    }
}

private val LocalFlamePalette = staticCompositionLocalOf { LightFlamePalette }
private val LocalFlameColors = staticCompositionLocalOf { LightSemanticColors }
private val LocalFlameHeatmapColors = staticCompositionLocalOf {
    resolveFlameHeatmapColors(HeatmapPalette.EMBER, isDark = false)
}
private val LocalFlameIsDark = staticCompositionLocalOf { false }

private val FlameTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 28.sp,
        lineHeight = 34.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    ),
    headlineMedium = TextStyle(
        fontSize = 24.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    ),
    headlineSmall = TextStyle(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    ),
    titleLarge = TextStyle(
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum",
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum",
    ),
    titleSmall = TextStyle(
        fontSize = 14.5.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum",
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = "tnum",
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = "tnum",
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 17.sp,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = "tnum",
    ),
    labelLarge = TextStyle(
        fontSize = 13.5.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum",
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
    ),
)

private val FlameShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun FlameTheme(
    preference: ThemePreference = ThemePreference(),
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val isDark = ThemePreferencesStore.resolveIsDark(preference.mode, systemDark)
    val palette = if (isDark) DarkFlamePalette else LightFlamePalette
    val semanticColors = if (isDark) DarkSemanticColors else LightSemanticColors
    val heatmapColors = resolveFlameHeatmapColors(
        palette = preference.heatmapPalette,
        isDark = isDark,
    )
    val colorScheme = buildMaterialColorScheme(
        palette = palette,
        semanticColors = semanticColors,
        isDark = isDark,
    )

    CompositionLocalProvider(
        LocalFlamePalette provides palette,
        LocalFlameColors provides semanticColors,
        LocalFlameHeatmapColors provides heatmapColors,
        LocalFlameIsDark provides isDark,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = FlameTypography,
            shapes = FlameShapes,
            content = content,
        )
    }
}

object FlameThemeTokens {
    val palette: FlamePaletteTokens
        @Composable
        @ReadOnlyComposable
        get() = LocalFlamePalette.current

    val semanticColors: FlameSemanticColors
        @Composable
        @ReadOnlyComposable
        get() = LocalFlameColors.current

    val heatmapColors: FlameHeatmapColors
        @Composable
        @ReadOnlyComposable
        get() = LocalFlameHeatmapColors.current

    val isDark: Boolean
        @Composable
        @ReadOnlyComposable
        get() = LocalFlameIsDark.current
}
