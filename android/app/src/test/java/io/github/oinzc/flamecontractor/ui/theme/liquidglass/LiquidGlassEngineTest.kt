package io.github.oinzc.flamecontractor.ui.theme.liquidglass

import android.os.Build
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidGlassEngineTest {

    @Test
    fun `capability tier resolves AGSL on API 33+, RenderEffect blur on API 31-32, and fallback on API 26-30`() {
        for (sdk in Build.VERSION_CODES.O..Build.VERSION_CODES.R) {
            assertEquals(LiquidGlassTier.FROSTED_FALLBACK, resolveLiquidGlassTier(sdk))
            assertFalse(isLiquidRenderEffectSupported(sdk))
            assertFalse(isLiquidRuntimeShaderSupported(sdk))
        }

        for (sdk in Build.VERSION_CODES.S..Build.VERSION_CODES.S_V2) {
            assertEquals(LiquidGlassTier.BLUR_RENDER_EFFECT, resolveLiquidGlassTier(sdk))
            assertTrue(isLiquidRenderEffectSupported(sdk))
            assertFalse(isLiquidRuntimeShaderSupported(sdk))
        }

        for (sdk in Build.VERSION_CODES.TIRAMISU..35) {
            assertEquals(LiquidGlassTier.FULL_AGSL_REFRACTION, resolveLiquidGlassTier(sdk))
            assertTrue(isLiquidRenderEffectSupported(sdk))
            assertTrue(isLiquidRuntimeShaderSupported(sdk))
        }
    }

    @Test
    fun `reduced motion disables jelly press scale and drag translation cleanly`() {
        assertEquals(
            1f,
            LiquidGlassMotionMath.resolvePressScale(pressProgress = 1f, maxScaleBoost = 0.06f, reducedMotion = true),
            0.0001f,
        )
        assertEquals(
            0f,
            LiquidGlassMotionMath.resolveDampedDragTranslation(rawDeltaPx = 120f, maxTravelPx = 80f, reducedMotion = true),
            0.0001f,
        )

        val activeScale = LiquidGlassMotionMath.resolvePressScale(pressProgress = 1f, maxScaleBoost = 0.06f, reducedMotion = false)
        assertEquals(1.06f, activeScale, 0.0001f)

        val dampedRight = LiquidGlassMotionMath.resolveDampedDragTranslation(rawDeltaPx = 500f, maxTravelPx = 40f, reducedMotion = false)
        val dampedLeft = LiquidGlassMotionMath.resolveDampedDragTranslation(rawDeltaPx = -500f, maxTravelPx = 40f, reducedMotion = false)
        assertTrue(dampedRight in 0f..40f)
        assertEquals(-dampedRight, dampedLeft, 0.0001f)
        assertEquals(0f, LiquidGlassMotionMath.resolveDampedDragTranslation(Float.NaN, 40f), 0.0001f)
    }

    @Test
    fun `slide to confirm math enforces travel bounds, threshold gating, RTL support, and label fade`() {
        assertEquals(200f, SlideToConfirmMath.maxTravelPx(trackWidthPx = 280f, thumbWidthPx = 64f, horizontalInsetPx = 8f), 0.01f)
        assertEquals(1f, SlideToConfirmMath.maxTravelPx(trackWidthPx = 40f, thumbWidthPx = 64f, horizontalInsetPx = 8f), 0.01f)

        val midLtr = SlideToConfirmMath.advanceProgress(currentProgress = 0f, dragDeltaPx = 100f, maxTravelPx = 200f, isLtr = true)
        assertEquals(0.5f, midLtr, 0.0001f)
        val clampedHigh = SlideToConfirmMath.advanceProgress(currentProgress = 0.9f, dragDeltaPx = 100f, maxTravelPx = 200f, isLtr = true)
        assertEquals(1f, clampedHigh, 0.0001f)
        val rtlAdvance = SlideToConfirmMath.advanceProgress(currentProgress = 0f, dragDeltaPx = -100f, maxTravelPx = 200f, isLtr = false)
        assertEquals(0.5f, rtlAdvance, 0.0001f)
        assertEquals(0.4f, SlideToConfirmMath.advanceProgress(0.4f, Float.NaN, 200f), 0.0001f)

        assertFalse(SlideToConfirmMath.shouldConfirmOnRelease(0.0f))
        assertFalse(SlideToConfirmMath.shouldConfirmOnRelease(0.859f))
        assertTrue(SlideToConfirmMath.shouldConfirmOnRelease(0.86f))
        assertTrue(SlideToConfirmMath.shouldConfirmOnRelease(1.0f))

        assertEquals(1f, SlideToConfirmMath.hintLabelAlpha(0f), 0.0001f)
        assertTrue(SlideToConfirmMath.hintLabelAlpha(0.3f) in 0.4f..0.6f)
        assertEquals(0f, SlideToConfirmMath.hintLabelAlpha(0.75f), 0.0001f)
    }

    @Test
    fun `backdrop recording is skipped on API 26-30 fallback or when no glass consumer is active`() {
        assertFalse(shouldRecordLiquidBackdrop(renderEffectSupported = false, activeConsumerCount = 0))
        assertFalse(shouldRecordLiquidBackdrop(renderEffectSupported = false, activeConsumerCount = 3))
        assertFalse(shouldRecordLiquidBackdrop(renderEffectSupported = true, activeConsumerCount = 0))
        assertTrue(shouldRecordLiquidBackdrop(renderEffectSupported = true, activeConsumerCount = 1))
    }

    @Test
    fun `intro wave spectrum matches canonical 4-stop ember-amber-gold-violet brand palette`() {
        assertEquals(4, FLAME_WAVE_SPECTRUM.size)
        assertEquals(Color(0xFFFF5A1F), FLAME_WAVE_SPECTRUM[0])
        assertEquals(Color(0xFFFF8C2A), FLAME_WAVE_SPECTRUM[1])
        assertEquals(Color(0xFFFFC46B), FLAME_WAVE_SPECTRUM[2])
        assertEquals(Color(0xFF7C5CFF), FLAME_WAVE_SPECTRUM[3])
    }
}
