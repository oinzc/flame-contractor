package io.github.oinzc.flamecontractor.ui.components

import kotlin.math.ceil
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlameHeatmapGeometryTest {

    @Test
    fun `xiaomi pad 5 pro density 2_25 keeps all 12 columns strictly equal width with 0px delta`() {
        val density = 2.25f
        val testWidthsDp = listOf(340f, 360f, 380f, 400f, 440f, 500f, 560f)
        for (widthDp in testWidthsDp) {
            val availableWidthPx = (widthDp * density).roundToInt()
            val edgePx = ceil(3.5f * density).toInt()
            val gapPx = (6f * density).roundToInt()
            val minCellPx = (8f * density).roundToInt()
            val maxCellPx = (24f * density).roundToInt()

            val metrics = computeHeatmapGridPixelMetrics(
                availableWidthPx = availableWidthPx,
                columns = 12,
                rows = 7,
                preferredGapPx = gapPx,
                minCellPx = minCellPx,
                maxCellPx = maxCellPx,
                edgePaddingPx = edgePx,
            )

            assertEquals(12, metrics.columns)
            assertEquals(7, metrics.rows)
            assertEquals(metrics.cellPx * 12 + metrics.gapPx * 11, metrics.gridWidthPx)
            assertTrue(
                "canvasWidthPx=${metrics.canvasWidthPx} exceeded availableWidthPx=$availableWidthPx at widthDp=$widthDp",
                metrics.canvasWidthPx <= availableWidthPx,
            )

            val widths = (0 until 12).map { col -> metrics.columnWidthPx(col) }
            assertEquals(widths.min(), widths.max())
            assertEquals(metrics.cellPx, widths.first())
            assertEquals(metrics.cellPx, widths.last())
            assertEquals(metrics.canvasWidthPx - edgePx, metrics.cellRightPx(11))
        }
    }

    @Test
    fun `all standard android densities and screen widths maintain exact integer grid width and zero clipping`() {
        val densities = listOf(1.0f, 1.5f, 1.75f, 2.0f, 2.25f, 2.625f, 2.75f, 3.0f, 3.5f, 4.0f)
        val widthsDp = listOf(280f, 320f, 360f, 412f, 480f, 600f)

        for (density in densities) {
            for (widthDp in widthsDp) {
                val availablePx = (widthDp * density).roundToInt()
                val edgePx = ceil(3.5f * density).toInt()
                val gapPx = (5f * density).roundToInt().coerceAtLeast(1)
                val minCellPx = (8f * density).roundToInt().coerceAtLeast(1)
                val maxCellPx = (21f * density).roundToInt()

                val metrics = computeHeatmapGridPixelMetrics(
                    availableWidthPx = availablePx,
                    columns = 12,
                    rows = 7,
                    preferredGapPx = gapPx,
                    minCellPx = minCellPx,
                    maxCellPx = maxCellPx,
                    edgePaddingPx = edgePx,
                )

                assertTrue(metrics.cellPx in 1..maxCellPx)
                assertEquals(metrics.cellPx * 12 + metrics.gapPx * 11, metrics.gridWidthPx)
                assertEquals(metrics.cellPx * 7 + metrics.gapPx * 6, metrics.gridHeightPx)
                assertTrue(metrics.canvasWidthPx <= availablePx)
                for (col in 0 until 12) {
                    assertEquals(metrics.cellPx, metrics.columnWidthPx(col))
                    if (col > 0) {
                        assertEquals(metrics.gapPx, metrics.cellLeftPx(col) - metrics.cellRightPx(col - 1))
                    }
                }
            }
        }
    }

    @Test
    fun `bounded height clamps cell size cleanly in compact landscape without overflowing height`() {
        val metrics = computeHeatmapGridPixelMetrics(
            availableWidthPx = 900,
            availableHeightPx = 300,
            columns = 12,
            rows = 7,
            preferredGapPx = 12,
            minCellPx = 18,
            maxCellPx = 54,
            edgePaddingPx = 8,
        )
        assertTrue(metrics.canvasHeightPx <= 300)
        assertEquals(metrics.cellPx * 7 + metrics.gapPx * 6 + 16, metrics.canvasHeightPx)
    }

    @Test
    fun `1x14 ribbon maintains equal integer cell width without right-edge squeeze`() {
        val density = 2.25f
        val availablePx = (320f * density).roundToInt()
        val metrics = computeHeatmapGridPixelMetrics(
            availableWidthPx = availablePx,
            columns = 14,
            rows = 1,
            preferredGapPx = (4f * density).roundToInt(),
            minCellPx = (8f * density).roundToInt(),
            maxCellPx = (17f * density).roundToInt(),
            edgePaddingPx = ceil(3f * density).toInt(),
        )
        assertEquals(metrics.cellPx * 14 + metrics.gapPx * 13, metrics.gridWidthPx)
        assertTrue(metrics.canvasWidthPx <= availablePx)
        assertEquals(metrics.cellPx, metrics.columnWidthPx(13))
    }

    @Test
    fun `hitTest resolves tap coordinates accurately and clamps safely during horizontal scrub`() {
        val metrics = HeatmapGridPixelMetrics(
            columns = 12,
            rows = 7,
            cellPx = 54,
            gapPx = 14,
            edgePaddingPx = 8,
        )

        // First cell center (col=0, row=0)
        assertEquals(
            HeatmapCellCoord(0, 0),
            metrics.hitTest(xPx = 8f + 27f, yPx = 8f + 27f, clampForScrub = false),
        )
        // Last cell center (col=11, row=6)
        assertEquals(
            HeatmapCellCoord(11, 6),
            metrics.hitTest(
                xPx = metrics.cellLeftPx(11) + 27f,
                yPx = metrics.cellTopPx(6) + 27f,
                clampForScrub = false,
            ),
        )
        // Far outside returns null on tap
        assertNull(metrics.hitTest(xPx = -20f, yPx = 50f, clampForScrub = false))
        assertNull(metrics.hitTest(xPx = metrics.canvasWidthPx + 30f, yPx = 50f, clampForScrub = false))
        assertNull(metrics.hitTest(xPx = Float.NaN, yPx = 50f, clampForScrub = true))

        // Scrubbing beyond left/right/top/bottom clamps cleanly to edge columns and rows
        assertEquals(
            HeatmapCellCoord(0, 0),
            metrics.hitTest(xPx = -100f, yPx = -50f, clampForScrub = true),
        )
        assertEquals(
            HeatmapCellCoord(11, 6),
            metrics.hitTest(xPx = 9999f, yPx = 9999f, clampForScrub = true),
        )
    }
}
