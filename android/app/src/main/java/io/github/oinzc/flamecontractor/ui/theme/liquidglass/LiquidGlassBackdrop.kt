/*
 * Adapted from Kyant0/AndroidLiquidGlass (https://github.com/Kyant0/AndroidLiquidGlass)
 * Copyright 2025 Kyant
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.github.oinzc.flamecontractor.ui.theme.liquidglass

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.DefaultCameraDistance
import androidx.compose.ui.graphics.DefaultShadowColor
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawTransform
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

@Immutable
interface LiquidBackdrop {
    val isCoordinatesDependent: Boolean

    fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    )

    fun attachConsumer() {}

    fun detachConsumer() {}
}

@Stable
class LayerLiquidBackdrop internal constructor(
    val graphicsLayer: GraphicsLayer,
    internal val onDraw: ContentDrawScope.() -> Unit,
) : LiquidBackdrop {

    override val isCoordinatesDependent: Boolean = true

    internal var layerCoordinates: LayoutCoordinates? by mutableStateOf(null)
    internal var onConsumersChanged: (() -> Unit)? = null
    internal var activeConsumerCount: Int = 0
        private set

    private var inverseLayerScope: InverseLayerScope? = null

    override fun attachConsumer() {
        val wasZero = activeConsumerCount == 0
        activeConsumerCount += 1
        if (wasZero) {
            onConsumersChanged?.invoke()
        }
    }

    override fun detachConsumer() {
        if (activeConsumerCount > 0) {
            activeConsumerCount -= 1
        }
    }

    internal fun shouldRecord(renderEffectSupported: Boolean = isLiquidRenderEffectSupported()): Boolean =
        shouldRecordLiquidBackdrop(renderEffectSupported, activeConsumerCount)

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        val targetCoords = coordinates ?: return
        val sourceCoords = layerCoordinates ?: return
        if (!targetCoords.isAttached || !sourceCoords.isAttached) return
        if (graphicsLayer.size.width <= 0 || graphicsLayer.size.height <= 0) return

        withTransform({
            if (layerBlock != null) {
                with(obtainInverseLayerScope()) { inverseTransform(density, layerBlock) }
            }
            val offset = try {
                sourceCoords.localPositionOf(targetCoords, Offset.Zero)
            } catch (_: Exception) {
                targetCoords.positionInWindow() - sourceCoords.positionInWindow()
            }
            translate(-offset.x, -offset.y)
        }) {
            drawLayer(graphicsLayer)
        }
    }

    private fun obtainInverseLayerScope(): InverseLayerScope {
        return inverseLayerScope?.apply { reset() }
            ?: InverseLayerScope().also { inverseLayerScope = it }
    }
}

@Immutable
class CanvasLiquidBackdrop(
    val onDraw: DrawScope.() -> Unit,
) : LiquidBackdrop {
    override val isCoordinatesDependent: Boolean = false

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        onDraw()
    }
}

@Immutable
class CombinedLiquidBackdrop(
    val backdrops: List<LiquidBackdrop>,
) : LiquidBackdrop {
    override val isCoordinatesDependent: Boolean = backdrops.any { it.isCoordinatesDependent }

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        backdrops.forEach { backdrop ->
            with(backdrop) {
                drawBackdrop(density, coordinates, layerBlock)
            }
        }
    }

    override fun attachConsumer() {
        backdrops.forEach { it.attachConsumer() }
    }

    override fun detachConsumer() {
        backdrops.forEach { it.detachConsumer() }
    }
}

@Immutable
class TransformedLiquidBackdrop(
    val backdrop: LiquidBackdrop,
    val onDraw: DrawScope.(drawBackdrop: DrawScope.() -> Unit) -> Unit,
) : LiquidBackdrop {
    override val isCoordinatesDependent: Boolean = backdrop.isCoordinatesDependent

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        onDraw {
            with(backdrop) {
                drawBackdrop(density, coordinates, layerBlock)
            }
        }
    }

    override fun attachConsumer() {
        backdrop.attachConsumer()
    }

    override fun detachConsumer() {
        backdrop.detachConsumer()
    }
}

private val DefaultLayerOnDraw: ContentDrawScope.() -> Unit = { drawContent() }

@Composable
fun rememberLayerLiquidBackdrop(
    graphicsLayer: GraphicsLayer = rememberGraphicsLayer(),
    onDraw: ContentDrawScope.() -> Unit = DefaultLayerOnDraw,
): LayerLiquidBackdrop = remember(graphicsLayer, onDraw) {
    LayerLiquidBackdrop(graphicsLayer, onDraw)
}

@Composable
fun rememberCombinedLiquidBackdrop(
    vararg backdrops: LiquidBackdrop,
): LiquidBackdrop = remember(*backdrops) {
    CombinedLiquidBackdrop(backdrops.toList())
}

/**
 * 为缺乏外部背景层的弹层/静态卡片提供柔和的光学环境背景，
 * 让 AGSL 透镜在浅/深双主题下始终具备自然折射深度而不破坏极简可读性。
 */
@Composable
fun rememberAmbientFlameBackdrop(
    isDark: Boolean,
    baseColor: Color,
    accentColor: Color,
): LiquidBackdrop = remember(isDark, baseColor, accentColor) {
    CanvasLiquidBackdrop {
        drawRect(baseColor)
        val w = size.width.coerceAtLeast(1f)
        val h = size.height.coerceAtLeast(1f)
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    accentColor.copy(alpha = if (isDark) 0.22f else 0.14f),
                    Color.Transparent,
                ),
                center = Offset(w * 0.18f, h * 0.15f),
                radius = maxOf(w, h) * 0.95f,
            ),
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    (if (isDark) Color(0xFF7C8CE6) else Color(0xFFFFFFFF)).copy(alpha = if (isDark) 0.16f else 0.62f),
                    Color.Transparent,
                ),
                center = Offset(w * 0.85f, h * 0.85f),
                radius = maxOf(w, h) * 0.9f,
            ),
        )
    }
}

/**
 * 将某个背景兄弟节点实时捕获到 [LayerLiquidBackdrop] 中，供上层液态玻璃元素进行硬件折射。
 * 注意：绝不可将使用同一 [backdrop] 的 `drawLiquidBackdrop` 放入此 Modifier 的子树内部（避免自递归）。
 */
fun Modifier.liquidBackdropSource(backdrop: LayerLiquidBackdrop): Modifier =
    this then LayerLiquidBackdropElement(backdrop)

private class LayerLiquidBackdropElement(
    val backdrop: LayerLiquidBackdrop,
) : ModifierNodeElement<LayerLiquidBackdropNode>() {

    override fun create(): LayerLiquidBackdropNode = LayerLiquidBackdropNode(backdrop)

    override fun update(node: LayerLiquidBackdropNode) {
        if (node.backdrop != backdrop) {
            node.backdrop.onConsumersChanged = null
            node.backdrop.layerCoordinates = null
            node.backdrop = backdrop
            backdrop.onConsumersChanged = {
                if (node.isAttached) node.invalidateDraw()
            }
        }
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "liquidBackdropSource"
        properties["backdrop"] = backdrop
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LayerLiquidBackdropElement) return false
        return backdrop == other.backdrop
    }

    override fun hashCode(): Int = backdrop.hashCode()
}

private class LayerLiquidBackdropNode(
    var backdrop: LayerLiquidBackdrop,
) : DrawModifierNode, GlobalPositionAwareModifierNode, Modifier.Node() {

    override fun onAttach() {
        backdrop.onConsumersChanged = {
            if (isAttached) invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (!backdrop.shouldRecord()) return
        val widthPx = ceil(size.width).toInt()
        val heightPx = ceil(size.height).toInt()
        if (widthPx > 0 && heightPx > 0) {
            val nodeDensity = requireDensity()
            recordLiquidLayer(
                layer = backdrop.graphicsLayer,
                density = nodeDensity,
                size = IntSize(widthPx, heightPx),
            ) {
                backdrop.onDraw(this@draw)
            }
        }
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (coordinates.isAttached) {
            backdrop.layerCoordinates = coordinates
        }
    }

    override fun onDetach() {
        backdrop.onConsumersChanged = null
        backdrop.layerCoordinates = null
    }
}

internal fun DrawScope.recordLiquidLayer(
    layer: GraphicsLayer,
    density: Density,
    size: IntSize,
    block: DrawScope.() -> Unit,
) {
    if (size.width <= 0 || size.height <= 0) return
    val safeDensity = Density(density.density, density.fontScale)
    layer.record(size) {
        val prevDensity = drawContext.density
        drawContext.density = safeDensity
        try {
            this.block()
        } finally {
            drawContext.density = prevDensity
        }
    }
}

internal fun Canvas.clipLiquidOutline(outline: Outline, path: Path?) {
    when (outline) {
        is Outline.Rectangle -> clipRect(outline.rect)
        is Outline.Rounded -> {
            val targetPath = path ?: Path()
            targetPath.rewind()
            targetPath.addRoundRect(outline.roundRect)
            clipPath(targetPath)
        }
        is Outline.Generic -> clipPath(outline.path)
    }
}

internal class LiquidShapeProvider(shapeBlock: () -> Shape) {
    val shape: Shape get() = shapeBlockInternal()
    private var shapeBlockInternal: () -> Shape = shapeBlock

    fun update(next: () -> Shape) {
        shapeBlockInternal = next
    }
}

internal class InverseLayerScope : GraphicsLayerScope {
    override var size: Size = Size.Unspecified
    override var density: Float = 1f
    override var fontScale: Float = 1f

    override var scaleX: Float = 1f
    override var scaleY: Float = 1f
    override var alpha: Float = 1f
    override var translationX: Float = 0f
    override var translationY: Float = 0f
    override var shadowElevation: Float = 0f
    override var ambientShadowColor: Color = DefaultShadowColor
    override var spotShadowColor: Color = DefaultShadowColor
    override var rotationX: Float = 0f
    override var rotationY: Float = 0f
    override var rotationZ: Float = 0f
    override var cameraDistance: Float = DefaultCameraDistance
    override var transformOrigin: TransformOrigin = TransformOrigin.Center
    override var shape: Shape = RectangleShape
    override var clip: Boolean = false
    override var renderEffect: RenderEffect? = null
    override var compositingStrategy: CompositingStrategy = CompositingStrategy.Auto

    private var matrix: Matrix? = null

    fun DrawTransform.inverseTransform(
        density: Density,
        layerBlock: GraphicsLayerScope.() -> Unit,
    ) {
        this@InverseLayerScope.size = size
        this@InverseLayerScope.density = density.density
        fontScale = density.fontScale

        layerBlock()

        inverseTransformAtTopLeft(
            rotationZ = rotationZ,
            scaleX = scaleX,
            scaleY = scaleY,
        )
    }

    fun reset() {
        size = Size.Unspecified
        density = 1f
        fontScale = 1f
        scaleX = 1f
        scaleY = 1f
        alpha = 1f
        translationX = 0f
        translationY = 0f
        shadowElevation = 0f
        ambientShadowColor = DefaultShadowColor
        spotShadowColor = DefaultShadowColor
        rotationX = 0f
        rotationY = 0f
        rotationZ = 0f
        cameraDistance = DefaultCameraDistance
        transformOrigin = TransformOrigin.Center
        shape = RectangleShape
        clip = false
        renderEffect = null
        compositingStrategy = CompositingStrategy.Auto
        matrix = null
    }

    private fun DrawTransform.inverseTransformAtTopLeft(
        rotationZ: Float = 0f,
        scaleX: Float = 1f,
        scaleY: Float = 1f,
    ) {
        if (rotationZ == 0f) {
            if (scaleX != 0f && scaleY != 0f) {
                scale(1f / scaleX, 1f / scaleY, Offset.Zero)
            }
            return
        }

        val m = matrix ?: Matrix().also { matrix = it }
        if (m.values.size < 16) return

        val rz = rotationZ * (PI / 180.0)
        val rsz = sin(rz).toFloat()
        val rcz = cos(rz).toFloat()

        val a00 = rcz * scaleX
        val a01 = rsz * scaleY
        val a10 = -rsz * scaleX
        val a11 = rcz * scaleY

        val det = a00 * a11 - a01 * a10
        if (det == 0f) return
        val invDet = 1f / det
        m[0, 0] = a11 * invDet
        m[0, 1] = -a01 * invDet
        m[1, 0] = -a10 * invDet
        m[1, 1] = a00 * invDet

        transform(m)
    }
}
