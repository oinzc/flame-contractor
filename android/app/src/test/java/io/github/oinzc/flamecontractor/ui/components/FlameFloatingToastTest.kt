package io.github.oinzc.flamecontractor.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlameFloatingToastTest {

    @Test
    fun `floating toast motion timings stay under 220ms and defaults match spec`() {
        assertTrue(FlameToastDefaults.ENTER_DURATION_MS < 220)
        assertTrue(FlameToastDefaults.EXIT_DURATION_MS < 220)
        assertEquals(4_500L, FlameToastDefaults.AUTO_DISMISS_MS)
        assertEquals(420, FlameToastDefaults.MAX_WIDTH_DP)
        assertEquals(10f, FlameToastDefaults.SLIDE_OFFSET_DP, 0.01f)
    }

    @Test
    fun `post upgrade message formats version label concisely`() {
        assertEquals("已升级至 v0.11.4 · 定时续火闹钟已恢复", FlameToastDefaults.formatPostUpgradeMessage("0.11.4"))
        assertEquals("已升级至 v0.11.4 · 定时续火闹钟已恢复", FlameToastDefaults.formatPostUpgradeMessage("v0.11.4-debug"))
        assertEquals("已升级至 v1.2.0 · 定时续火闹钟已恢复", FlameToastDefaults.formatPostUpgradeMessage("V1.2.0-rc1"))
        assertEquals("已升级至 新版本 · 定时续火闹钟已恢复", FlameToastDefaults.formatPostUpgradeMessage("   "))
    }

    @Test
    fun `swipe up threshold dismisses only deliberate upward gestures`() {
        assertFalse(FlameToastDefaults.shouldDismissOnSwipeUp(offsetYPx = 12f, thresholdPx = 50f))
        assertFalse(FlameToastDefaults.shouldDismissOnSwipeUp(offsetYPx = -49.5f, thresholdPx = 50f))
        assertTrue(FlameToastDefaults.shouldDismissOnSwipeUp(offsetYPx = -50f, thresholdPx = 50f))
        assertTrue(FlameToastDefaults.shouldDismissOnSwipeUp(offsetYPx = -120f, thresholdPx = 50f))
        assertFalse(FlameToastDefaults.shouldDismissOnSwipeUp(offsetYPx = Float.NaN, thresholdPx = 50f))
        assertFalse(FlameToastDefaults.shouldDismissOnSwipeUp(offsetYPx = -60f, thresholdPx = 0f))
    }

    @Test
    fun `toast host state manages queue replacement and id-safe dismissal`() {
        val host = FlameToastHostState()
        assertNull(host.currentToast)

        // Blank strings are ignored
        assertEquals(0L, host.show("   "))
        assertNull(host.currentToast)

        val firstId = host.show("已是最新版本", tone = FlameToastTone.SUCCESS)
        assertTrue(firstId > 0L)
        assertEquals("已是最新版本", host.currentToast?.text)
        assertEquals(FlameToastTone.SUCCESS, host.currentToast?.tone)

        val secondId = host.show("全部初始化项已完成", tone = FlameToastTone.INFO)
        assertTrue(secondId > firstId)
        assertEquals("全部初始化项已完成", host.currentToast?.text)

        // Dismissing stale first id must not clear newer toast
        host.dismiss(firstId)
        assertNotNull(host.currentToast)
        assertEquals(secondId, host.currentToast?.id)

        // Dismissing current id clears toast
        host.dismiss(secondId)
        assertNull(host.currentToast)
    }
}
