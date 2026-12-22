package io.github.oinzc.flamecontractor.ui.components

import androidx.compose.runtime.Immutable
import kotlin.math.abs
import kotlin.math.floor

internal enum class HeatmapDragDecision {
    UNDECIDED,
    CLAIM_HORIZONTAL_SCRUB,
    YIELD_VERTICAL_SCROLL,
}

internal enum class HeatmapPointerRelease {
    STILL_PRESSED,
    COMMIT_RELEASE,
    CANCEL_RELEASE,
}

/**
 * 区分热力图横向滑扫的正常抬指与系统手势取消（Compose 1.7+ 将取消派发为 `pressed == false && isConsumed == true`）：
 * 仅未消费的正常抬指提交选中日期，已消费/取消态走取消回滚。
 */
internal fun evaluateHeatmapPointerRelease(
    pressed: Boolean,
    isConsumed: Boolean,
): HeatmapPointerRelease = when {
    pressed -> HeatmapPointerRelease.STILL_PRESSED
    !isConsumed -> HeatmapPointerRelease.COMMIT_RELEASE
    else -> HeatmapPointerRelease.CANCEL_RELEASE
}

/**
 * 方向感知的热力图滑扫判定：仅在水平位移明显占优（超过触控阈值且 `|dx| > |dy| * 1.25`）时认领水平滑扫，
 * 避免斜向上下滚动页面时被热力图抢占纵向滚动手势。
 */
internal fun evaluateHeatmapDragDirection(
    totalDxPx: Float,
    totalDyPx: Float,
    touchSlopPx: Float,
): HeatmapDragDecision {
    val absX = abs(totalDxPx)
    val absY = abs(totalDyPx)
    if (absX < touchSlopPx && absY < touchSlopPx) return HeatmapDragDecision.UNDECIDED
    return if (absX > absY * 1.25f && absX >= touchSlopPx) {
        HeatmapDragDecision.CLAIM_HORIZONTAL_SCRUB
    } else {
        HeatmapDragDecision.YIELD_VERTICAL_SCROLL
    }
}

/**
 * 供单 Canvas 热力图 TalkBack 自定义操作与方向键步进使用的纯函数日期索引跳转。
 */
internal fun <T> stepSelectableHeatmapItem(
    items: List<T>,
    currentIndex: Int,
    delta: Int,
): T? {
    if (items.isEmpty()) return null
    if (currentIndex !in items.indices) {
        return items.last()
    }
    val next = (currentIndex + delta).coerceIn(0, items.lastIndex)
    return items[next]
}

@Immutable
data class HeatmapCellCoord(
    val col: Int,
    val row: Int,
)

/**
 * 严格整数像素坐标系下的热力图网格几何结果：
 * - 每一列与每一行均固定使用完全一致的整数 [cellPx] 与 [gapPx]；
 * - 总网格宽严格等于 `cellPx * columns + gapPx * (columns - 1)`，彻底消除小数 Dp 进位累积导致的末列压扁（0px 宽差）。
 */
@Immutable
data class HeatmapGridPixelMetrics(
    val columns: Int,
    val rows: Int,
    val cellPx: Int,
    val gapPx: Int,
    val edgePaddingPx: Int,
) {
    val gridWidthPx: Int
        get() = cellPx * columns + gapPx * (columns - 1).coerceAtLeast(0)

    val gridHeightPx: Int
        get() = cellPx * rows + gapPx * (rows - 1).coerceAtLeast(0)

    val canvasWidthPx: Int
        get() = gridWidthPx + edgePaddingPx * 2

    val canvasHeightPx: Int
        get() = gridHeightPx + edgePaddingPx * 2

    val stridePx: Int
        get() = cellPx + gapPx

    fun cellLeftPx(col: Int): Int = edgePaddingPx + col * stridePx

    fun cellRightPx(col: Int): Int = cellLeftPx(col) + cellPx

    fun cellTopPx(row: Int): Int = edgePaddingPx + row * stridePx

    fun cellBottomPx(row: Int): Int = cellTopPx(row) + cellPx

    fun columnWidthPx(col: Int): Int = cellRightPx(col) - cellLeftPx(col)

    /**
     * 将画布局部像素坐标映射到网格行列：
     * - [clampForScrub] = `false`（点击态）：允许半格间距吸附，超出外边界返回 `null`；
     * - [clampForScrub] = `true`（滑扫预览态）：钳位至有效行列区间，保证手指拖到边缘仍顺滑不跳空。
     */
    fun hitTest(
        xPx: Float,
        yPx: Float,
        clampForScrub: Boolean,
    ): HeatmapCellCoord? {
        if (columns <= 0 || rows <= 0 || cellPx <= 0) return null
        if (!xPx.isFinite() || !yPx.isFinite()) return null

        val halfGap = gapPx * 0.5f
        val stride = stridePx.coerceAtLeast(1).toFloat()

        if (clampForScrub) {
            val relX = (xPx - edgePaddingPx).coerceIn(0f, (gridWidthPx - 1).coerceAtLeast(0).toFloat())
            val relY = (yPx - edgePaddingPx).coerceIn(0f, (gridHeightPx - 1).coerceAtLeast(0).toFloat())
            val col = floor((relX + halfGap) / stride).toInt().coerceIn(0, columns - 1)
            val row = floor((relY + halfGap) / stride).toInt().coerceIn(0, rows - 1)
            return HeatmapCellCoord(col = col, row = row)
        }

        val minX = edgePaddingPx - halfGap
        val maxX = edgePaddingPx + gridWidthPx + halfGap
        val minY = edgePaddingPx - halfGap
        val maxY = edgePaddingPx + gridHeightPx + halfGap
        if (xPx < minX || xPx > maxX || yPx < minY || yPx > maxY) return null

        val col = floor((xPx - edgePaddingPx + halfGap) / stride).toInt()
        val row = floor((yPx - edgePaddingPx + halfGap) / stride).toInt()
        if (col !in 0 until columns || row !in 0 until rows) return null
        return HeatmapCellCoord(col = col, row = row)
    }
}

/**
 * 以严格整数像素计算热力图网格尺寸：
 * - 先扣对称整数边距 [edgePaddingPx] * 2 与间隙总像素，再以整数向下取整计算单格边长；
 * - 极窄容器下先适度收敛间隙再保底单格尺寸，始终满足 `canvasWidthPx <= availableWidthPx`（除非可用宽度连每列 1px 都不够）。
 */
fun computeHeatmapGridPixelMetrics(
    availableWidthPx: Int,
    columns: Int,
    rows: Int,
    preferredGapPx: Int,
    minCellPx: Int,
    maxCellPx: Int,
    edgePaddingPx: Int,
    availableHeightPx: Int? = null,
): HeatmapGridPixelMetrics {
    val safeCols = columns.coerceAtLeast(1)
    val safeRows = rows.coerceAtLeast(1)
    val safeEdge = edgePaddingPx.coerceAtLeast(0)
    val safeMaxCell = maxCellPx.coerceAtLeast(1)
    val safeMinCell = minCellPx.coerceIn(1, safeMaxCell)
    val gapCountX = (safeCols - 1).coerceAtLeast(0)
    val gapCountY = (safeRows - 1).coerceAtLeast(0)

    var gapPx = preferredGapPx.coerceAtLeast(0)
    val innerAvailableW = (availableWidthPx - safeEdge * 2).coerceAtLeast(safeCols)
    if (gapCountX > 0 && innerAvailableW - gapPx * gapCountX < safeCols * safeMinCell) {
        val tightenedGap = (innerAvailableW - safeCols * safeMinCell) / gapCountX
        gapPx = tightenedGap.coerceIn(1.coerceAtMost(gapPx), gapPx)
    }

    val widthBoundCellPx = ((innerAvailableW - gapPx * gapCountX) / safeCols).coerceAtLeast(1)
    val heightBoundCellPx = if (availableHeightPx != null && availableHeightPx > 0) {
        val innerAvailableH = (availableHeightPx - safeEdge * 2).coerceAtLeast(safeRows)
        ((innerAvailableH - gapPx * gapCountY) / safeRows).coerceAtLeast(1)
    } else {
        safeMaxCell
    }

    val cellPx = minOf(widthBoundCellPx, heightBoundCellPx, safeMaxCell).coerceAtLeast(1)

    return HeatmapGridPixelMetrics(
        columns = safeCols,
        rows = safeRows,
        cellPx = cellPx,
        gapPx = gapPx,
        edgePaddingPx = safeEdge,
    )
}
