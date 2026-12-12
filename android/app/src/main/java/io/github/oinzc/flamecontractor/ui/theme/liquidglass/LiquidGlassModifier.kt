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

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private val DefaultLiquidHighlight = { LiquidHighlight.Default }
private val DefaultOnDrawBackdrop: DrawScope.(DrawScope.() -> Unit) -> Unit = { it() }

/**
 * 硬件级液态玻璃核心 Modifier：
 * - API 33+：GraphicsLayer 背景实时采样 + RenderEffect(blur + vibrancy + AGSL 透镜折射/色散) + 定向高光 Shader + 内/外阴影；
 * - API 31–32：GraphicsLayer 实时模糊背景 + 内阴影 + 梯度镜面描边；
 * - API 26–30：自动优雅降级为 [onDrawFallbackSurface]（或高对比半透明毛玻璃）+ 梯度镜面描边，绝不崩溃。
 */
fun Modifier.drawLiquidBackdrop(
    backdrop: LiquidBackdrop,
    shape: () -> Shape,
    effects: LiquidBackdropEffectScope.() -> Unit,
    highlight: (() -> LiquidHighlight?)? = DefaultLiquidHighlight,
    shadow: (() -> LiquidShadow?)? = null,
    innerShadow: (() -> LiquidInnerShadow?)? = null,
    layerBlock: (GraphicsLayerScope.() -> Unit)? = null,
    onDrawBehind: (DrawScope.() -> Unit)? = null,
    onDrawBackdrop: DrawScope.(drawBackdrop: DrawScope.() -> Unit) -> Unit = DefaultOnDrawBackdrop,
    onDrawSurface: (DrawScope.() -> Unit)? = null,
    onDrawFallbackSurface: (DrawScope.() -> Unit)? = null,
    onDrawFront: (DrawScope.() -> Unit)? = null,
): Modifier {
    val shapeProvider = LiquidShapeProvider(shape)
    return this
        .then(if (layerBlock != null) Modifier.graphicsLayer(layerBlock) else Modifier)
        .then(
            if (innerShadow != null) {
                LiquidInnerShadowElement(shapeProvider = shapeProvider, shadow = innerShadow)
            } else {
                Modifier
            },
        )
        .then(
            if (shadow != null) {
                LiquidShadowElement(shapeProvider = shapeProvider, shadow = shadow)
            } else {
                Modifier
            },
        )
        .then(
            if (highlight != null) {
                LiquidHighlightElement(shapeProvider = shapeProvider, highlight = highlight)
            } else {
                Modifier
            },
        )
        .then(
            DrawLiquidBackdropElement(
                backdrop = backdrop,
                shapeProvider = shapeProvider,
                effects = effects,
                layerBlock = layerBlock,
                onDrawBehind = onDrawBehind,
                onDrawBackdrop = onDrawBackdrop,
                onDrawSurface = onDrawSurface,
                onDrawFallbackSurface = onDrawFallbackSurface,
                onDrawFront = onDrawFront,
            ),
        )
}

private class DrawLiquidBackdropElement(
    val backdrop: LiquidBackdrop,
    val shapeProvider: LiquidShapeProvider,
    val effects: LiquidBackdropEffectScope.() -> Unit,
    val layerBlock: (GraphicsLayerScope.() -> Unit)?,
    val onDrawBehind: (DrawScope.() -> Unit)?,
    val onDrawBackdrop: DrawScope.(drawBackdrop: DrawScope.() -> Unit) -> Unit,
    val onDrawSurface: (DrawScope.() -> Unit)?,
    val onDrawFallbackSurface: (DrawScope.() -> Unit)?,
    val onDrawFront: (DrawScope.() -> Unit)?,
) : ModifierNodeElement<DrawLiquidBackdropNode>() {

    override fun create(): DrawLiquidBackdropNode = DrawLiquidBackdropNode(
        backdrop = backdrop,
        shapeProvider = shapeProvider,
        effects = effects,
        layerBlock = layerBlock,
        onDrawBehind = onDrawBehind,
        onDrawBackdrop = onDrawBackdrop,
        onDrawSurface = onDrawSurface,
        onDrawFallbackSurface = onDrawFallbackSurface,
        onDrawFront = onDrawFront,
    )

    override fun update(node: DrawLiquidBackdropNode) {
        node.updateBackdrop(backdrop)
        node.shapeProvider = shapeProvider
        node.effects = effects
        node.layerBlock = layerBlock
        node.onDrawBehind = onDrawBehind
        node.onDrawBackdrop = onDrawBackdrop
        node.onDrawSurface = onDrawSurface
        node.onDrawFallbackSurface = onDrawFallbackSurface
        node.onDrawFront = onDrawFront
        node.invalidateDrawCache()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "drawLiquidBackdrop"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DrawLiquidBackdropElement) return false
        return backdrop == other.backdrop &&
            shapeProvider == other.shapeProvider &&
            effects == other.effects &&
            layerBlock == other.layerBlock &&
            onDrawBehind == other.onDrawBehind &&
            onDrawBackdrop == other.onDrawBackdrop &&
            onDrawSurface == other.onDrawSurface &&
            onDrawFallbackSurface == other.onDrawFallbackSurface &&
            onDrawFront == other.onDrawFront
    }

    override fun hashCode(): Int {
        var result = backdrop.hashCode()
        result = 31 * result + shapeProvider.hashCode()
        result = 31 * result + effects.hashCode()
        result = 31 * result + (layerBlock?.hashCode() ?: 0)
        result = 31 * result + (onDrawBehind?.hashCode() ?: 0)
        result = 31 * result + onDrawBackdrop.hashCode()
        result = 31 * result + (onDrawSurface?.hashCode() ?: 0)
        result = 31 * result + (onDrawFallbackSurface?.hashCode() ?: 0)
        result = 31 * result + (onDrawFront?.hashCode() ?: 0)
        return result
    }
}

private class DrawLiquidBackdropNode(
    var backdrop: LiquidBackdrop,
    var shapeProvider: LiquidShapeProvider,
    var effects: LiquidBackdropEffectScope.() -> Unit,
    var layerBlock: (GraphicsLayerScope.() -> Unit)?,
    var onDrawBehind: (DrawScope.() -> Unit)?,
    var onDrawBackdrop: DrawScope.(drawBackdrop: DrawScope.() -> Unit) -> Unit,
    var onDrawSurface: (DrawScope.() -> Unit)?,
    var onDrawFallbackSurface: (DrawScope.() -> Unit)?,
    var onDrawFront: (DrawScope.() -> Unit)?,
) : LayoutModifierNode, DrawModifierNode, GlobalPositionAwareModifierNode, ObserverModifierNode, Modifier.Node() {

    private val effectScope = object : LiquidBackdropEffectScopeImpl() {
        override val shape: Shape get() = shapeProvider.shape
    }

    private var graphicsLayer: GraphicsLayer? = null

    private val clipLayerBlock: GraphicsLayerScope.() -> Unit = {
        clip = true
        shape = shapeProvider.shape
        compositingStrategy = CompositingStrategy.Offscreen
    }

    private var layoutCoordinates: LayoutCoordinates? by mutableStateOf(null, neverEqualPolicy())
    private var padding by mutableFloatStateOf(0f)

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(IntOffset.Zero, layerBlock = clipLayerBlock)
        }
    }

    override fun ContentDrawScope.draw() {
        if (effectScope.update(this)) {
            updateEffects()
        }

        onDrawBehind?.invoke(this)
        if (isLiquidRenderEffectSupported()) {
            drawHardwareBackdropLayer()
            onDrawSurface?.invoke(this)
        } else {
            val fallback = onDrawFallbackSurface ?: onDrawSurface
            fallback?.invoke(this)
        }
        drawContent()
        onDrawFront?.invoke(this)
    }

    private fun ContentDrawScope.drawHardwareBackdropLayer() {
        val layer = graphicsLayer ?: return
        if (size.width < 1f || size.height < 1f) return

        val pad = padding
        val padInt = ceil(pad).toInt().coerceAtLeast(0)
        val recordWidth = ceil(size.width).toInt() + padInt * 2
        val recordHeight = ceil(size.height).toInt() + padInt * 2
        if (recordWidth <= 0 || recordHeight <= 0) return

        val nodeDensity = requireDensity()
        recordLiquidLayer(
            layer = layer,
            density = nodeDensity,
            size = IntSize(recordWidth, recordHeight),
        ) {
            val canvas = drawContext.canvas
            if (pad != 0f) {
                canvas.translate(pad, pad)
            }
            onDrawBackdrop {
                with(backdrop) {
                    drawBackdrop(
                        density = effectScope,
                        coordinates = layoutCoordinates,
                        layerBlock = layerBlock,
                    )
                }
            }
            if (pad != 0f) {
                canvas.translate(-pad, -pad)
            }
        }

        layer.topLeft = if (padInt > 0) IntOffset(-padInt, -padInt) else IntOffset.Zero
        drawLayer(layer)
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (coordinates.isAttached) {
            layoutCoordinates = if (backdrop.isCoordinatesDependent) coordinates else null
        }
    }

    override fun onObservedReadsChanged() {
        invalidateDrawCache()
    }

    fun invalidateDrawCache() {
        observeReads { updateEffects() }
    }

    private fun updateEffects() {
        if (!isLiquidRenderEffectSupported()) return
        effectScope.apply(effects)
        graphicsLayer?.renderEffect = effectScope.renderEffect
        padding = effectScope.padding
    }

    private var consumerRegistered = false

    fun updateBackdrop(next: LiquidBackdrop) {
        if (backdrop === next) return
        if (consumerRegistered) {
            backdrop.detachConsumer()
            backdrop = next
            backdrop.attachConsumer()
        } else {
            backdrop = next
        }
    }

    override fun onAttach() {
        if (isLiquidRenderEffectSupported()) {
            graphicsLayer = requireGraphicsContext().createGraphicsLayer()
            backdrop.attachConsumer()
            consumerRegistered = true
            observeReads { updateEffects() }
        }
    }

    override fun onDetach() {
        if (consumerRegistered) {
            backdrop.detachConsumer()
            consumerRegistered = false
        }
        graphicsLayer?.let {
            requireGraphicsContext().releaseGraphicsLayer(it)
            graphicsLayer = null
        }
        effectScope.reset()
        layoutCoordinates = null
    }
}

/**
 * 弹簧果冻按压形变 + 跟随指尖的 AGSL 镜面光晕（严格支持可打断 spring 与 `reducedMotion` 降级）。
 */
class LiquidInteractiveHighlight(
    private val animationScope: CoroutineScope,
    private val reducedMotion: Boolean,
    private val glowColor: Color = Color.White,
) {
    private val pressSpec = spring(dampingRatio = 0.56f, stiffness = 340f, visibilityThreshold = 0.001f)
    private val positionSpec = spring(dampingRatio = 0.62f, stiffness = 340f, visibilityThreshold = Offset.VisibilityThreshold)

    private val pressAnim = Animatable(0f, 0.001f)
    private val positionAnim = Animatable(Offset.Zero, Offset.VectorConverter, Offset.VisibilityThreshold)

    private var startPosition: Offset = Offset.Zero

    val pressProgress: Float get() = pressAnim.value
    val dragOffset: Offset get() = positionAnim.value - startPosition

    private val glowShader: Any? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        RuntimeShader(INTERACTIVE_GLOW_SHADER_AGSL)
    } else {
        null
    }

    val drawModifier: Modifier = Modifier.drawWithContent {
        val progress = pressAnim.value
        if (progress > 0.001f && size.width >= 2f && size.height >= 2f) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && glowShader is RuntimeShader) {
                drawRect(glowColor.copy(alpha = 0.07f * progress), blendMode = BlendMode.Plus)
                val pos = positionAnim.value
                glowShader.apply {
                    setFloatUniform("size", size.width, size.height)
                    setComposeColorUniform("color", glowColor.copy(alpha = 0.16f * progress))
                    setFloatUniform("radius", size.minDimension * 1.6f)
                    setFloatUniform(
                        "position",
                        pos.x.coerceIn(0f, size.width),
                        pos.y.coerceIn(0f, size.height),
                    )
                }
                drawRect(ShaderBrush(glowShader), blendMode = BlendMode.Plus)
            } else {
                drawRect(glowColor.copy(alpha = 0.14f * progress), blendMode = BlendMode.Plus)
            }
        }
        drawContent()
    }

    val gestureModifier: Modifier = Modifier.pointerInput(animationScope, reducedMotion) {
        inspectLiquidDragGestures(
            onDragStart = { down ->
                startPosition = down.position
                animationScope.launch {
                    if (reducedMotion) {
                        pressAnim.snapTo(1f)
                        positionAnim.snapTo(startPosition)
                    } else {
                        launch { pressAnim.animateTo(1f, pressSpec) }
                        launch { positionAnim.snapTo(startPosition) }
                    }
                }
            },
            onDragEnd = {
                animationScope.launch {
                    if (reducedMotion) {
                        pressAnim.snapTo(0f)
                        positionAnim.snapTo(startPosition)
                    } else {
                        launch { pressAnim.animateTo(0f, pressSpec) }
                        launch { positionAnim.animateTo(startPosition, positionSpec) }
                    }
                }
            },
            onDragCancel = {
                animationScope.launch {
                    if (reducedMotion) {
                        pressAnim.snapTo(0f)
                        positionAnim.snapTo(startPosition)
                    } else {
                        launch { pressAnim.animateTo(0f, pressSpec) }
                        launch { positionAnim.animateTo(startPosition, positionSpec) }
                    }
                }
            },
        ) { change, _ ->
            animationScope.launch {
                positionAnim.snapTo(change.position)
            }
        }
    }

    fun createJellyLayerBlock(maxBoostDp: Float = 3.2f): GraphicsLayerScope.() -> Unit = {
        if (!reducedMotion && size.width >= 2f && size.height >= 2f) {
            val progress = pressProgress
            val boost = (maxBoostDp.dp.toPx() / size.height).coerceIn(0f, 0.08f)
            val baseScale = LiquidGlassMotionMath.resolvePressScale(progress, boost, reducedMotion = false)

            val maxOffset = size.minDimension
            val offset = dragOffset
            translationX = LiquidGlassMotionMath.resolveDampedDragTranslation(offset.x, maxOffset, 0.045f)
            translationY = LiquidGlassMotionMath.resolveDampedDragTranslation(offset.y, maxOffset, 0.045f)

            val dragBoost = (maxBoostDp.dp.toPx() / size.height).coerceIn(0f, 0.06f)
            val angle = atan2(offset.y, offset.x)
            val ratioX = (size.width / size.height).coerceAtMost(1f)
            val ratioY = (size.height / size.width).coerceAtMost(1f)
            scaleX = baseScale + dragBoost * abs(cos(angle) * offset.x / size.maxDimension) * ratioX
            scaleY = baseScale + dragBoost * abs(sin(angle) * offset.y / size.maxDimension) * ratioY
        }
    }
}

@Composable
fun rememberLiquidInteractiveHighlight(
    reducedMotion: Boolean,
    glowColor: Color = Color.White,
): LiquidInteractiveHighlight {
    val scope = rememberCoroutineScope()
    return remember(scope, reducedMotion, glowColor) {
        LiquidInteractiveHighlight(
            animationScope = scope,
            reducedMotion = reducedMotion,
            glowColor = glowColor,
        )
    }
}

internal suspend fun PointerInputScope.inspectLiquidDragGestures(
    onDragStart: (down: PointerInputChange) -> Unit = {},
    onDragEnd: (change: PointerInputChange) -> Unit = {},
    onDragCancel: () -> Unit = {},
    onDrag: (change: PointerInputChange, dragAmount: Offset) -> Unit,
) {
    awaitEachGesture {
        val initialDown = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val down = awaitFirstDown(requireUnconsumed = false)
        onDragStart(down)
        onDrag(initialDown, Offset.Zero)
        val upEvent = trackLiquidDrag(initialDown.id) { change ->
            onDrag(change, change.positionChange())
        }
        if (upEvent == null) {
            onDragCancel()
        } else {
            onDragEnd(upEvent)
        }
    }
}

private suspend fun AwaitPointerEventScope.trackLiquidDrag(
    pointerId: PointerId,
    onDrag: (PointerInputChange) -> Unit,
): PointerInputChange? {
    val isUp = currentEvent.changes.firstOrNull { it.id == pointerId }?.pressed != true
    if (isUp) return null
    var pointer = pointerId
    while (true) {
        val change = awaitLiquidDragOrUp(pointer) ?: return null
        if (change.isConsumed) return null
        if (change.changedToUpIgnoreConsumed()) return change
        onDrag(change)
        pointer = change.id
    }
}

private suspend fun AwaitPointerEventScope.awaitLiquidDragOrUp(
    pointerId: PointerId,
): PointerInputChange? {
    var pointer = pointerId
    while (true) {
        val event = awaitPointerEvent()
        val dragEvent = event.changes.firstOrNull { it.id == pointer } ?: return null
        if (dragEvent.changedToUpIgnoreConsumed()) {
            val otherDown = event.changes.firstOrNull { it.pressed }
            if (otherDown == null) return dragEvent
            pointer = otherDown.id
        } else if (dragEvent.previousPosition != dragEvent.position) {
            return dragEvent
        }
    }
}
