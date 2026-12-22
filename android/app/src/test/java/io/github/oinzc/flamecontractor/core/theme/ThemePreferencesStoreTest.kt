package io.github.oinzc.flamecontractor.core.theme

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemePreferencesStoreTest {

    @Test
    fun `invalid storage value falls back to SYSTEM`() {
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStorageValue(null))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStorageValue(""))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStorageValue("BROKEN_VALUE"))
        assertEquals(ThemeMode.DARK, ThemeMode.fromStorageValue("DARK"))
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromStorageValue("light"))
    }

    @Test
    fun `invalid display mode storage value falls back to SIMPLE`() {
        assertEquals(UiDisplayMode.SIMPLE, UiDisplayMode.fromStorageValue(null))
        assertEquals(UiDisplayMode.SIMPLE, UiDisplayMode.fromStorageValue(""))
        assertEquals(UiDisplayMode.SIMPLE, UiDisplayMode.fromStorageValue("UNKNOWN"))
        assertEquals(UiDisplayMode.STANDARD, UiDisplayMode.fromStorageValue("standard"))
        assertEquals(UiDisplayMode.SIMPLE, UiDisplayMode.fromStorageValue("SIMPLE"))
        assertEquals(UiDisplayMode.SIMPLE, UiDisplayMode.fromStorageValue("  simple  "))
    }

    @Test
    fun `updates persist and emit new state`() {
        val persisted = mutableListOf<ThemePreference>()
        val store = ThemePreferencesStore(
            initialPreference = ThemePreference(displayMode = UiDisplayMode.STANDARD),
            onPersist = { persisted += it },
        )
        assertEquals(UiDisplayMode.SIMPLE, store.preference.value.displayMode)

        store.setThemeMode(ThemeMode.DARK)
        store.setDisplayMode(UiDisplayMode.STANDARD)
        store.setHeatmapPalette(HeatmapPalette.GREEN)
        store.setHomeHeatmapStyle(HomeHeatmapStyle.MULTI_ACCOUNT_ROWS)

        val simple = ThemePreference(ThemeMode.DARK)
        val green = simple.copy(heatmapPalette = HeatmapPalette.GREEN)
        val rows = green.copy(homeHeatmapStyle = HomeHeatmapStyle.MULTI_ACCOUNT_ROWS)
        assertEquals(rows, store.preference.value)
        assertEquals(listOf(simple, simple, green, rows), persisted)
    }

    @Test
    fun `resolveIsDark respects explicit override and system fallback`() {
        assertTrue(ThemePreferencesStore.resolveIsDark(ThemeMode.DARK, systemDark = false))
        assertFalse(ThemePreferencesStore.resolveIsDark(ThemeMode.LIGHT, systemDark = true))
        assertTrue(ThemePreferencesStore.resolveIsDark(ThemeMode.SYSTEM, systemDark = true))
        assertFalse(ThemePreferencesStore.resolveIsDark(ThemeMode.SYSTEM, systemDark = false))
    }

    @Test
    fun `fromContext normalizes legacy display modes and reloads heatmap preferences`() {
        val fakeContext = FakeSharedPrefsContext()
        fakeContext.prefs.edit()
            .putBoolean("dynamic_color_enabled", true)
            .putString("ui_display_mode", "STANDARD")
            .apply()

        val initialStore = ThemePreferencesStore.fromContext(fakeContext)
        assertEquals(ThemePreference(), initialStore.preference.value)
        assertFalse(fakeContext.prefs.contains("dynamic_color_enabled"))
        assertEquals("SIMPLE", fakeContext.prefs.getString("ui_display_mode", null))
        assertTrue(fakeContext.prefs.getBoolean(ThemePreferencesStore.KEY_SIMPLE_DEFAULT_MIGRATION_V1, false))

        initialStore.setThemeMode(ThemeMode.LIGHT)
        initialStore.setHeatmapPalette(HeatmapPalette.VIOLET)
        initialStore.setHomeHeatmapStyle(HomeHeatmapStyle.MINIMAL_TOP_ONLY)
        initialStore.setDisplayMode(UiDisplayMode.STANDARD)
        assertEquals("SIMPLE", fakeContext.prefs.getString("ui_display_mode", null))
        assertEquals("VIOLET", fakeContext.prefs.getString("heatmap_palette", null))
        assertEquals("MINIMAL_TOP_ONLY", fakeContext.prefs.getString("home_heatmap_style", null))

        fakeContext.prefs.edit().putString("ui_display_mode", "STANDARD").apply()
        val reloadedStore = ThemePreferencesStore.fromContext(fakeContext)
        assertEquals(
            ThemePreference(ThemeMode.LIGHT, UiDisplayMode.SIMPLE, HeatmapPalette.VIOLET, HomeHeatmapStyle.MINIMAL_TOP_ONLY),
            reloadedStore.preference.value,
        )
        assertEquals("SIMPLE", fakeContext.prefs.getString("ui_display_mode", null))

        fakeContext.prefs.edit()
            .putString("theme_mode", "UNKNOWN_CORRUPTED")
            .putString("ui_display_mode", "INVALID_MODE")
            .putString("heatmap_palette", "invalid")
            .putString("home_heatmap_style", "invalid")
            .apply()
        val recoveredStore = ThemePreferencesStore.fromContext(fakeContext)
        assertEquals(ThemePreference(), recoveredStore.preference.value)
        assertEquals("SIMPLE", fakeContext.prefs.getString("ui_display_mode", null))
    }

    @Test
    fun `display mode migration rewrites missing or legacy values even after v1`() {
        for (raw in listOf(null, "", "STANDARD", "invalid")) {
            assertEquals(UiDisplayMode.SIMPLE to true, ThemePreferencesStore.resolveInitialDisplayMode(raw, true))
        }
        assertEquals(UiDisplayMode.SIMPLE to true, ThemePreferencesStore.resolveInitialDisplayMode("SIMPLE", false))
        assertEquals(UiDisplayMode.SIMPLE to false, ThemePreferencesStore.resolveInitialDisplayMode("  simple  ", true))
    }

    @Test
    fun `heatmap storage values are case insensitive and have safe defaults`() {
        assertEquals(HeatmapPalette.COBALT, HeatmapPalette.fromStorageValue(" cobalt "))
        assertEquals(HeatmapPalette.EMBER, HeatmapPalette.fromStorageValue(null))
        assertEquals(HomeHeatmapStyle.MULTI_ACCOUNT_ROWS, HomeHeatmapStyle.fromStorageValue(" multi_account_rows "))
        assertEquals(HomeHeatmapStyle.CURRENT_ACCOUNT_GRID, HomeHeatmapStyle.fromStorageValue(null))
    }

    private class FakeSharedPrefsContext : ContextWrapper(null) {
        val prefs = InMemorySharedPreferences()
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? =
            (data[key] as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            (data[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putStringSet(
                key: String?,
                values: MutableSet<String>?,
            ): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = values?.toSet()
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = null
            }

            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) data.clear()
                for ((k, v) in pending) {
                    if (v == null) data.remove(k) else data[k] = v
                }
            }
        }

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {}

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {}
    }
}
