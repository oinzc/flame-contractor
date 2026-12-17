package io.github.oinzc.flamecontractor.ui.theme.liquidglass

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidGlassEngineTest {

    @Test
    fun centerWaveGathersBeforeTravellingAndReachesTheFarCorner() {
        assertEquals(0f, ThemeWaveTiming.gathered(0f), 0f)
        assertEquals(0.5f, ThemeWaveTiming.gathered(125f), 0.001f)
        assertEquals(1f, ThemeWaveTiming.gathered(250f), 0f)
        assertEquals(0f, ThemeWaveTiming.progress(250f), 0f)
        // At the old end time the front should still be crossing the screen.
        assertTrue(ThemeWaveTiming.progress(680f) in 0.45f..0.60f)
        assertTrue(ThemeWaveTiming.progress(1000f) in 0.70f..0.85f)
        assertEquals(1f, ThemeWaveTiming.progress(ThemeWaveTiming.durationMs.toFloat()), 0.0001f)
        assertTrue((0..ThemeWaveTiming.durationMs step 16).map { ThemeWaveTiming.progress(it.toFloat()) }
            .zipWithNext().all { (a, b) -> b >= a && b <= 1f })
    }

    @Test
    fun slowThemeRecompositionCannotSkipTheStartOfTheWave() {
        val afterStall = ThemeWaveTiming.advance(240f, 700f, 1f)
        assertTrue(afterStall > 240f && ThemeWaveTiming.progress(afterStall) < 0.1f)
        assertEquals(256f, ThemeWaveTiming.advance(240f, 16f, 1f), 0f)
        assertEquals(248f, ThemeWaveTiming.advance(240f, 16f, 2f), 0f)
        assertEquals(272f, ThemeWaveTiming.advance(240f, 16f, 0.5f), 0f)
        val end = ThemeWaveTiming.durationMs.toFloat()
        assertEquals(end, ThemeWaveTiming.advance(100f, 16f, 0f), 0f)
        assertEquals(end, ThemeWaveTiming.advance(100f, 5000f, 1f), 0f)
        assertEquals(end, ThemeWaveTiming.advance(end - 10f, 16f, 1f), 0f)
    }

    @Test
    fun centerWaveKeepsTextStillUntilLaunchAndSettlesBeforeTheEnd() {
        assertEquals(0f, ThemeWaveTiming.energy(250f), 0f)
        assertEquals(1f, ThemeWaveTiming.energy(500f), 0f)
        assertTrue(ThemeWaveTiming.energy(1500f) in 0.4f..0.6f)
        assertEquals(0f, ThemeWaveTiming.energy(2200f), 0f)
    }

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
    fun `switch drag math handles tap toggle, drag midpoint, flick velocity, and RTL direction`() {
        assertEquals(45f, SwitchDragMath.maxTravelPx(trackWidthPx = 150f, thumbWidthPx = 90f, insetPx = 7.5f), 0.01f)
        assertEquals(0.5f, SwitchDragMath.advanceProgress(0f, 22.5f, 45f, isLtr = true), 0.001f)
        assertEquals(0.5f, SwitchDragMath.advanceProgress(0f, -22.5f, 45f, isLtr = false), 0.001f)

        // Tap without move toggles state
        assertTrue(SwitchDragMath.resolveReleaseChecked(startChecked = false, moved = false, progress = 0f))
        assertFalse(SwitchDragMath.resolveReleaseChecked(startChecked = true, moved = false, progress = 1f))

        // Slow drag settles by midpoint
        assertTrue(SwitchDragMath.resolveReleaseChecked(startChecked = false, moved = true, progress = 0.51f))
        assertFalse(SwitchDragMath.resolveReleaseChecked(startChecked = true, moved = true, progress = 0.49f))

        // Fast flick overrides midpoint in both LTR and RTL
        assertTrue(
            SwitchDragMath.resolveReleaseChecked(
                startChecked = false,
                moved = true,
                progress = 0.2f,
                velocityPxPerSec = 420f,
                isLtr = true,
            ),
        )
        assertTrue(
            SwitchDragMath.resolveReleaseChecked(
                startChecked = false,
                moved = true,
                progress = 0.2f,
                velocityPxPerSec = -420f,
                isLtr = false,
            ),
        )
    }

    @Test
    fun `rolling counter math preserves right-aligned digit slot keys and detects roll direction`() {
        assertEquals(1, RollingCounterMath.resolveRollDirection("11", "12"))
        assertEquals(-1, RollingCounterMath.resolveRollDirection("98.5", "97.2"))
        assertEquals(1, RollingCounterMath.resolveRollDirection("--", "100"))

        val twoDigit = RollingCounterMath.tokenizeDisplayText("99")
        val threeDigit = RollingCounterMath.tokenizeDisplayText("100")
        // Rightmost ones digit always has slotKey == 1, tens digit slotKey == 2
        assertEquals(1, twoDigit.last().slotKey)
        assertEquals(2, twoDigit.first().slotKey)
        assertEquals(1, threeDigit.last().slotKey)
        assertEquals(3, threeDigit.first().slotKey)
    }

    @Test
    fun `wheel drum 3d math tilts symmetrically around center and flattens under reduced motion`() {
        val center = WheelDrum3DMath.computeTransform(offsetFromCenterPx = 0f, drumRadiusPx = 110f, reducedMotion = false)
        assertEquals(0f, center.rotationXDeg, 0.01f)
        assertEquals(1.02f, center.scale, 0.01f)
        assertEquals(1.02f, center.scaleY, 0.01f)
        assertEquals(0f, center.translationYDeltaPx, 0.01f)
        assertEquals(1f, center.alpha, 0.01f)

        val top = WheelDrum3DMath.computeTransform(offsetFromCenterPx = -55f, drumRadiusPx = 110f, reducedMotion = false)
        val bottom = WheelDrum3DMath.computeTransform(offsetFromCenterPx = 55f, drumRadiusPx = 110f, reducedMotion = false)
        assertTrue(top.rotationXDeg > 20f)
        assertEquals(-top.rotationXDeg, bottom.rotationXDeg, 0.01f)
        assertTrue(top.scale < center.scale)
        assertTrue(top.scaleY < top.scale)
        assertTrue(top.translationYDeltaPx > 0f)
        assertEquals(-top.translationYDeltaPx, bottom.translationYDeltaPx, 0.01f)
        assertTrue(top.alpha < center.alpha)

        val reduced = WheelDrum3DMath.computeTransform(offsetFromCenterPx = 55f, drumRadiusPx = 110f, reducedMotion = true)
        assertEquals(0f, reduced.rotationXDeg, 0.001f)
        assertEquals(1f, reduced.scale, 0.001f)
        assertEquals(1f, reduced.scaleY, 0.001f)
        assertEquals(0f, reduced.translationYDeltaPx, 0.001f)
    }
}
