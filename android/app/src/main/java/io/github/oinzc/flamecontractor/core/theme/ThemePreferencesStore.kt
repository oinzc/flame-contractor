package io.github.oinzc.flamecontractor.core.theme

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
    ;

    companion object {
        fun fromStorageValue(raw: String?): ThemeMode {
            val normalized = raw?.trim()?.uppercase()
            return entries.firstOrNull { it.name == normalized } ?: SYSTEM
        }
    }
}

enum class UiDisplayMode {
    STANDARD,
    SIMPLE,
    ;

    companion object {
        fun fromStorageValue(raw: String?): UiDisplayMode {
            val normalized = raw?.trim()?.uppercase()
            return entries.firstOrNull { it.name == normalized } ?: SIMPLE
        }
    }
}

enum class HeatmapPalette(
    val displayName: String,
    val subtitle: String,
) {
    EMBER("炽焰暖橙", "默认 · 贴合品牌与暖橙热力"),
    GREEN("GitHub 翡翠绿", "经典代码提交热力图"),
    MONO("极简碳灰", "历史纯灰 · 运行点亮暖橙"),
    COBALT("极客钴蓝", "冷静高对比工具风"),
    VIOLET("星云紫", "低饱和暮色紫阶"),
    ;

    companion object {
        fun fromStorageValue(raw: String?): HeatmapPalette {
            val normalized = raw?.trim()?.uppercase()
            return entries.firstOrNull { it.name == normalized } ?: EMBER
        }
    }
}

enum class HomeHeatmapStyle(
    val displayName: String,
    val shortLabel: String,
    val subtitle: String,
) {
    CURRENT_ACCOUNT_GRID("无框草坪（7×12 周）", "无框草坪", "默认 · 顶栏多号状态格 + 首页浮空 7×12 周热力阵"),
    MULTI_ACCOUNT_ROWS("多号丝带（14 天直切）", "多号丝带", "顶栏去重，每号一条无框 14 天热力带，点行切号（单号自动显示草坪）"),
    MINIMAL_TOP_ONLY("单行焰迹（1×14 留白）", "单行焰迹", "极致留白 · 大数字下方一条 14 天方格带，完整周阵留在「记录」"),
    ;

    companion object {
        fun fromStorageValue(raw: String?): HomeHeatmapStyle {
            val normalized = raw?.trim()?.uppercase()
            return entries.firstOrNull { it.name == normalized } ?: CURRENT_ACCOUNT_GRID
        }
    }
}

data class ThemePreference(
    val mode: ThemeMode = ThemeMode.SYSTEM,
    val displayMode: UiDisplayMode = UiDisplayMode.SIMPLE,
    val heatmapPalette: HeatmapPalette = HeatmapPalette.EMBER,
    val homeHeatmapStyle: HomeHeatmapStyle = HomeHeatmapStyle.CURRENT_ACCOUNT_GRID,
)

class ThemePreferencesStore(
    initialPreference: ThemePreference = ThemePreference(),
    private val onPersist: (ThemePreference) -> Unit = {},
) {
    private val _preference = MutableStateFlow(initialPreference.copy(displayMode = UiDisplayMode.SIMPLE))
    val preference: StateFlow<ThemePreference> = _preference.asStateFlow()

    fun setThemeMode(mode: ThemeMode) = updatePreference { it.copy(mode = mode) }

    @Suppress("UNUSED_PARAMETER")
    fun setDisplayMode(mode: UiDisplayMode) = updatePreference { it.copy(displayMode = UiDisplayMode.SIMPLE) }

    fun setHeatmapPalette(palette: HeatmapPalette) = updatePreference { it.copy(heatmapPalette = palette) }

    fun setHomeHeatmapStyle(style: HomeHeatmapStyle) = updatePreference { it.copy(homeHeatmapStyle = style) }

    @Synchronized
    private fun updatePreference(transform: (ThemePreference) -> ThemePreference) {
        val next = transform(_preference.value)
        _preference.value = next
        onPersist(next)
    }

    companion object {
        private const val PREFS_NAME = "flame_theme_prefs"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_UI_DISPLAY_MODE = "ui_display_mode"
        private const val KEY_HEATMAP_PALETTE = "heatmap_palette"
        private const val KEY_HOME_HEATMAP_STYLE = "home_heatmap_style"
        internal const val KEY_SIMPLE_DEFAULT_MIGRATION_V1 = "ui_display_mode_simple_default_v1_migrated"
        private const val LEGACY_KEY_DYNAMIC_COLOR_ENABLED = "dynamic_color_enabled"

        internal fun resolveInitialDisplayMode(
            rawStoredMode: String?,
            migratedV1: Boolean,
        ): Pair<UiDisplayMode, Boolean> {
            val isStoredSimple = UiDisplayMode.SIMPLE.name.equals(rawStoredMode?.trim(), ignoreCase = true)
            return UiDisplayMode.SIMPLE to (!migratedV1 || !isStoredSimple)
        }

        fun fromContext(context: Context): ThemePreferencesStore {
            val prefs = (context.applicationContext ?: context)
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.contains(LEGACY_KEY_DYNAMIC_COLOR_ENABLED)) {
                prefs.edit().remove(LEGACY_KEY_DYNAMIC_COLOR_ENABLED).apply()
            }
            val savedMode = ThemeMode.fromStorageValue(prefs.getString(KEY_THEME_MODE, null))
            val migratedV1 = prefs.getBoolean(KEY_SIMPLE_DEFAULT_MIGRATION_V1, false)
            val (initialDisplayMode, needsMigrationPersist) = resolveInitialDisplayMode(
                rawStoredMode = prefs.getString(KEY_UI_DISPLAY_MODE, null),
                migratedV1 = migratedV1,
            )
            if (needsMigrationPersist) {
                prefs.edit()
                    .putString(KEY_UI_DISPLAY_MODE, initialDisplayMode.name)
                    .putBoolean(KEY_SIMPLE_DEFAULT_MIGRATION_V1, true)
                    .apply()
            }
            return ThemePreferencesStore(
                initialPreference = ThemePreference(
                    mode = savedMode,
                    displayMode = initialDisplayMode,
                    heatmapPalette = HeatmapPalette.fromStorageValue(prefs.getString(KEY_HEATMAP_PALETTE, null)),
                    homeHeatmapStyle = HomeHeatmapStyle.fromStorageValue(prefs.getString(KEY_HOME_HEATMAP_STYLE, null)),
                ),
                onPersist = { pref ->
                    prefs.edit()
                        .putString(KEY_THEME_MODE, pref.mode.name)
                        .putString(KEY_UI_DISPLAY_MODE, pref.displayMode.name)
                        .putString(KEY_HEATMAP_PALETTE, pref.heatmapPalette.name)
                        .putString(KEY_HOME_HEATMAP_STYLE, pref.homeHeatmapStyle.name)
                        .putBoolean(KEY_SIMPLE_DEFAULT_MIGRATION_V1, true)
                        .apply()
                },
            )
        }

        fun resolveIsDark(mode: ThemeMode, systemDark: Boolean): Boolean = when (mode) {
            ThemeMode.SYSTEM -> systemDark
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
        }
    }
}
