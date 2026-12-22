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

import android.graphics.BlurMaskFilter
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.FloatRange
import androidx.annotation.RequiresApi
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ColorMatrixColorFilter
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asAndroidColorFilter
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.ceil

interface LiquidBackdropEffectScope : Density {
    val size: Size
    val layoutDirection: LayoutDirection
    val shape: Shape
    var padding: Float
    var renderEffect: RenderEffect?

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun obtainRuntimeShader(key: String, agslSource: String): RuntimeShader
}

internal abstract class LiquidBackdropEffectScopeImpl : LiquidBackdropEffectScope {
    override var density: Float = 1f
    override var fontScale: Float = 1f
    override var size: Size = Size.Unspecified
    override var layoutDirection: LayoutDirection = LayoutDirection.Ltr
    override var padding: Float = 0f
    override var renderEffect: RenderEffect? = null

    private val runtimeShaderCache = LiquidRuntimeShaderCache()

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun obtainRuntimeShader(key: String, agslSource: String): RuntimeShader {
        return runtimeShaderCache.obtain(key, agslSource)
    }

    fun update(scope: DrawScope): Boolean {
        val changed = scope.density != density ||
            scope.fontScale != fontScale ||
            scope.size != size ||
            scope.layoutDirection != layoutDirection
        if (changed) {
            density = scope.density
            fontScale = scope.fontScale
            size = scope.size
            layoutDirection = scope.layoutDirection
        }
        return changed
    }

    fun apply(effects: LiquidBackdropEffectScope.() -> Unit) {
        padding = 0f
        renderEffect = null
        effects()
    }

    fun reset() {
        density = 1f
        fontScale = 1f
        size = Size.Unspecified
        layoutDirection = LayoutDirection.Ltr
        padding = 0f
        renderEffect = null
        runtimeShaderCache.clear()
    }
}

fun LiquidBackdropEffectScope.blur(
    @FloatRange(from = 0.0) radius: Float,
    edgeTreatment: TileMode = TileMode.Clamp,
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    if (radius <= 0f || !radius.isFinite()) return

    if (edgeTreatment != TileMode.Clamp || renderEffect != null) {
        if (radius > padding) {
            padding = radius
        }
    }

    renderEffect = BlurEffect(
        renderEffect = renderEffect,
        radiusX = radius,
        radiusY = radius,
        edgeTreatment = edgeTreatment,
    )
}

fun LiquidBackdropEffectScope.colorFilter(colorFilter: ColorFilter) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val current = renderEffect
    renderEffect = if (current != null) {
        android.graphics.RenderEffect.createColorFilterEffect(
            colorFilter.asAndroidColorFilter(),
            current.asAndroidRenderEffect(),
        ).asComposeRenderEffect()
    } else {
        android.graphics.RenderEffect.createColorFilterEffect(
            colorFilter.asAndroidColorFilter(),
        ).asComposeRenderEffect()
    }
}

fun LiquidBackdropEffectScope.colorControls(
    brightness: Float = 0f,
    contrast: Float = 1f,
    saturation: Float = 1f,
) {
    if (brightness == 0f && contrast == 1f && saturation == 1f) return
    colorFilter(createColorControlsFilter(brightness, contrast, saturation))
}

private val DefaultVibrantColorFilter = createColorControlsFilter(saturation = 1.38f)

fun LiquidBackdropEffectScope.vibrancy() {
    colorFilter(DefaultVibrantColorFilter)
}

private fun createColorControlsFilter(
    brightness: Float = 0f,
    contrast: Float = 1f,
    saturation: Float = 1f,
): ColorFilter {
    val invSat = 1f - saturation
    val r = 0.213f * invSat
    val g = 0.715f * invSat
    val b = 0.072f * invSat
    val c = contrast
    val t = (0.5f - c * 0.5f + brightness) * 255f
    val s = saturation
    val cr = c * r
    val cg = c * g
    val cb = c * b
    val cs = c * s

    return ColorMatrixColorFilter(
        ColorMatrix(
            floatArrayOf(
                cr + cs, cg, cb, 0f, t,
                cr, cg + cs, cb, 0f, t,
                cr, cg, cb + cs, 0f, t,
                0f, 0f, 0f, 1f, 0f,
            ),
        ),
    )
}

/**
 * AGSL 硬件透镜折射与 7 段光谱色散（Android 13+ / API 33+ 启用；低版本静默跳过并保留上游模糊与毛玻璃描边）。
 */
fun LiquidBackdropEffectScope.lens(
    @FloatRange(from = 0.0) refractionHeight: Float,
    @FloatRange(from = 0.0) refractionAmount: Float,
    depthEffect: Boolean = false,
    chromaticAberration: Boolean = false,
    chromaticStrength: Float = 0.85f,
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    if (refractionHeight <= 0f || refractionAmount <= 0f) return
    if (size == Size.Unspecified || size.width < 2f || size.height < 2f) return

    if (padding > 0f) {
        padding = (padding - refractionHeight).coerceAtLeast(0f)
    }

    val cornerRadii = extractCornerRadii(shape, size, layoutDirection, this)
    val shader = if (!chromaticAberration) {
        obtainRuntimeShader("Refraction", ROUNDED_RECT_REFRACTION_SHADER_AGSL)
    } else {
        obtainRuntimeShader("RefractionWithDispersion", ROUNDED_RECT_REFRACTION_DISPERSION_SHADER_AGSL)
    }
    shader.apply {
        setFloatUniform("size", size.width, size.height)
        setFloatUniform("offset", -padding, -padding)
        setFloatUniform("cornerRadii", cornerRadii)
        setFloatUniform("refractionHeight", refractionHeight)
        setFloatUniform("refractionAmount", -refractionAmount)
        setFloatUniform("depthEffect", if (depthEffect) 1f else 0f)
        if (chromaticAberration) {
            setFloatUniform("chromaticAberration", chromaticStrength.coerceIn(0f, 1.5f))
        }
    }

    val shaderEffect = android.graphics.RenderEffect
        .createRuntimeShaderEffect(shader, "content")
        .asComposeRenderEffect()

    val existing = renderEffect
    renderEffect = if (existing != null) {
        android.graphics.RenderEffect.createChainEffect(
            shaderEffect.asAndroidRenderEffect(),
            existing.asAndroidRenderEffect(),
        ).asComposeRenderEffect()
    } else {
        shaderEffect
    }
}

internal fun extractCornerRadii(
    shape: Shape,
    size: Size,
    layoutDirection: LayoutDirection,
    density: Density,
): FloatArray {
    val maxRadius = (size.minDimension / 2f).coerceAtLeast(0f)
    return when (shape) {
        is AbsoluteRoundedCornerShape -> floatArrayOf(
            shape.topStart.toPx(size, density).coerceIn(0f, maxRadius),
            shape.topEnd.toPx(size, density).coerceIn(0f, maxRadius),
            shape.bottomEnd.toPx(size, density).coerceIn(0f, maxRadius),
            shape.bottomStart.toPx(size, density).coerceIn(0f, maxRadius),
        )

        is CornerBasedShape -> {
            val isLtr = layoutDirection == LayoutDirection.Ltr
            val tl = (if (isLtr) shape.topStart else shape.topEnd).toPx(size, density)
            val tr = (if (isLtr) shape.topEnd else shape.topStart).toPx(size, density)
            val br = (if (isLtr) shape.bottomEnd else shape.bottomStart).toPx(size, density)
            val bl = (if (isLtr) shape.bottomStart else shape.bottomEnd).toPx(size, density)
            floatArrayOf(
                tl.coerceIn(0f, maxRadius),
                tr.coerceIn(0f, maxRadius),
                br.coerceIn(0f, maxRadius),
                bl.coerceIn(0f, maxRadius),
            )
        }

        else -> floatArrayOf(maxRadius, maxRadius, maxRadius, maxRadius)
    }
}

@Immutable
data class LiquidHighlight(
    val width: Dp = 1.dp,
    val blurRadius: Dp = 0.5.dp,
    @FloatRange(from = 0.0, to = 1.0) val alpha: Float = 1f,
    val style: LiquidHighlightStyle = LiquidHighlightStyle.Default,
) {
    companion object {
        @Stable
        val Default: LiquidHighlight = LiquidHighlight()

        @Stable
        val Ambient: LiquidHighlight = LiquidHighlight(style = LiquidHighlightStyle.Ambient)
    }
}

@Immutable
sealed interface LiquidHighlightStyle {
    val color: Color
    val blendMode: BlendMode

    @Immutable
    data class Plain(
        override val color: Color = Color.White.copy(alpha = 0.38f),
        override val blendMode: BlendMode = BlendMode.Plus,
    ) : LiquidHighlightStyle

    @Immutable
    data class Default(
        override val color: Color = Color.White.copy(alpha = 0.52f),
        override val blendMode: BlendMode = BlendMode.Plus,
        val angle: Float = 45f,
        @FloatRange(from = 0.0) val falloff: Float = 1.1f,
    ) : LiquidHighlightStyle

    @Immutable
    data class Ambient(
        @FloatRange(from = 0.0, to = 1.0) val intensity: Float = 0.42f,
    ) : LiquidHighlightStyle {
        override val color: Color = Color.White.copy(alpha = intensity)
        override val blendMode: BlendMode = DrawScope.DefaultBlendMode
    }

    companion object {
        @Stable
        val Default: Default = Default()

        @Stable
        val Ambient: Ambient = Ambient()

        @Stable
        val Plain: Plain = Plain()
    }
}

@Immutable
data class LiquidInnerShadow(
    val radius: Dp = 16.dp,
    val offset: DpOffset = DpOffset(0.dp, 6.dp),
    val color: Color = Color.Black.copy(alpha = 0.14f),
    @FloatRange(from = 0.0, to = 1.0) val alpha: Float = 1f,
    val blendMode: BlendMode = DrawScope.DefaultBlendMode,
)

@Immutable
data class LiquidShadow(
    val radius: Dp = 14.dp,
    val offset: DpOffset = DpOffset(0.dp, 5.dp),
    val color: Color = Color.Black.copy(alpha = 0.12f),
    @FloatRange(from = 0.0, to = 1.0) val alpha: Float = 1f,
    val blendMode: BlendMode = DrawScope.DefaultBlendMode,
)

internal class LiquidHighlightElement(
    val shapeProvider: LiquidShapeProvider,
    val highlight: () -> LiquidHighlight?,
) : ModifierNodeElement<LiquidHighlightNode>() {

    override fun create(): LiquidHighlightNode = LiquidHighlightNode(shapeProvider, highlight)

    override fun update(node: LiquidHighlightNode) {
        node.shapeProvider = shapeProvider
        node.highlight = highlight
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "liquidHighlight"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LiquidHighlightElement) return false
        return shapeProvider == other.shapeProvider && highlight == other.highlight
    }

    override fun hashCode(): Int = 31 * shapeProvider.hashCode() + highlight.hashCode()
}

internal class LiquidHighlightNode(
    var shapeProvider: LiquidShapeProvider,
    var highlight: () -> LiquidHighlight?,
) : DrawModifierNode, Modifier.Node() {

    override val shouldAutoInvalidate: Boolean = false

    private var highlightLayer: GraphicsLayer? = null
    private val paint = Paint().apply { style = PaintingStyle.Stroke }
    private var clipPath: Path? = null
    private val shaderCache = LiquidRuntimeShaderCache()

    override fun ContentDrawScope.draw() {
        val cfg = highlight()
        drawContent()
        if (cfg == null || cfg.width.value <= 0f || cfg.alpha <= 0.001f) return
        if (size.width < 2f || size.height < 2f) return

        val outline = shapeProvider.shape.createOutline(size, layoutDirection, this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            drawAgslHighlight(cfg, outline)
        } else {
            drawFallbackSpecularRim(cfg, outline)
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun ContentDrawScope.drawAgslHighlight(cfg: LiquidHighlight, outline: Outline) {
        val layer = highlightLayer ?: return
        val safeW = ceil(size.width).toInt() + 2
        val safeH = ceil(size.height).toInt() + 2
        if (safeW <= 2 || safeH <= 2) return

        val path = if (outline is Outline.Rounded) {
            clipPath ?: Path().also { clipPath = it }
        } else {
            null
        }

        val strokePx = ceil(cfg.width.toPx().coerceAtMost(size.minDimension / 2f)) * 2f
        val blurPx = cfg.blurRadius.toPx()
        paint.color = cfg.style.color
        paint.strokeWidth = strokePx
        paint.asFrameworkPaint().maskFilter = if (blurPx > 0f) {
            BlurMaskFilter(blurPx, BlurMaskFilter.Blur.NORMAL)
        } else {
            null
        }

        val shader = when (val style = cfg.style) {
            is LiquidHighlightStyle.Plain -> null
            is LiquidHighlightStyle.Default -> shaderCache.obtain("Default", DEFAULT_HIGHLIGHT_SHADER_AGSL).apply {
                setFloatUniform("size", size.width, size.height)
                setFloatUniform("cornerRadii", extractCornerRadii(shapeProvider.shape, size, layoutDirection, this@drawAgslHighlight))
                setComposeColorUniform("color", style.color.copy(alpha = 1f))
                setFloatUniform("angle", style.angle * (PI / 180f).toFloat())
                setFloatUniform("falloff", style.falloff)
            }

            is LiquidHighlightStyle.Ambient -> shaderCache.obtain("Ambient", AMBIENT_HIGHLIGHT_SHADER_AGSL).apply {
                setFloatUniform("size", size.width, size.height)
                setFloatUniform("cornerRadii", extractCornerRadii(shapeProvider.shape, size, layoutDirection, this@drawAgslHighlight))
                setFloatUniform("angle", 45f * (PI / 180f).toFloat())
                setFloatUniform("falloff", 1f)
            }
        }
        paint.asFrameworkPaint().shader = shader

        layer.alpha = cfg.alpha
        layer.blendMode = cfg.style.blendMode
        layer.record(IntSize(safeW, safeH)) {
            translate(1f, 1f) {
                val canvas = drawContext.canvas
                canvas.save()
                canvas.clipLiquidOutline(outline, path)
                canvas.drawOutline(outline, paint)
                canvas.restore()
            }
        }

        translate(-1f, -1f) {
            drawLayer(layer)
        }
    }

    private fun ContentDrawScope.drawFallbackSpecularRim(cfg: LiquidHighlight, outline: Outline) {
        val rimColor = cfg.style.color
        val topAlpha = (rimColor.alpha * cfg.alpha).coerceIn(0f, 1f)
        val brush = Brush.linearGradient(
            colors = listOf(
                rimColor.copy(alpha = topAlpha),
                rimColor.copy(alpha = topAlpha * 0.22f),
                rimColor.copy(alpha = topAlpha * 0.55f),
            ),
            start = Offset.Zero,
            end = Offset(size.width, size.height),
        )
        drawOutline(
            outline = outline,
            brush = brush,
            style = Stroke(width = cfg.width.toPx().coerceAtLeast(1f)),
        )
    }

    override fun onAttach() {
        highlightLayer = requireGraphicsContext().createGraphicsLayer()
    }

    override fun onDetach() {
        highlightLayer?.let {
            requireGraphicsContext().releaseGraphicsLayer(it)
            highlightLayer = null
        }
        clipPath = null
        shaderCache.clear()
    }
}

internal class LiquidInnerShadowElement(
    val shapeProvider: LiquidShapeProvider,
    val shadow: () -> LiquidInnerShadow?,
) : ModifierNodeElement<LiquidInnerShadowNode>() {

    override fun create(): LiquidInnerShadowNode = LiquidInnerShadowNode(shapeProvider, shadow)

    override fun update(node: LiquidInnerShadowNode) {
        node.shapeProvider = shapeProvider
        node.shadow = shadow
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "liquidInnerShadow"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LiquidInnerShadowElement) return false
        return shapeProvider == other.shapeProvider && shadow == other.shadow
    }

    override fun hashCode(): Int = 31 * shapeProvider.hashCode() + shadow.hashCode()
}

internal class LiquidInnerShadowNode(
    var shapeProvider: LiquidShapeProvider,
    var shadow: () -> LiquidInnerShadow?,
) : DrawModifierNode, Modifier.Node() {

    override val shouldAutoInvalidate: Boolean = false

    private var shadowLayer: GraphicsLayer? = null
    private val paint = Paint()
    private var clipPath: Path? = null
    private var prevRadius = Float.NaN

    override fun ContentDrawScope.draw() {
        drawContent()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val cfg = shadow() ?: return
        if (cfg.alpha <= 0.001f || size.width < 2f || size.height < 2f) return

        val layer = shadowLayer ?: return
        val radiusPx = cfg.radius.toPx()
        val offsetX = cfg.offset.x.toPx()
        val offsetY = cfg.offset.y.toPx()

        val outline = shapeProvider.shape.createOutline(size, layoutDirection, this)
        val path = if (outline is Outline.Rounded) {
            clipPath ?: Path().also { clipPath = it }
        } else {
            null
        }

        paint.color = cfg.color
        layer.alpha = cfg.alpha
        layer.blendMode = cfg.blendMode
        if (prevRadius != radiusPx) {
            layer.renderEffect = if (radiusPx > 0f) {
                BlurEffect(radiusPx, radiusPx, TileMode.Decal)
            } else {
                null
            }
            prevRadius = radiusPx
        }

        val w = ceil(size.width).toInt().coerceAtLeast(1)
        val h = ceil(size.height).toInt().coerceAtLeast(1)
        layer.record(IntSize(w, h)) {
            val canvas = drawContext.canvas
            canvas.save()
            canvas.clipLiquidOutline(outline, path)
            canvas.drawOutline(outline, paint)
            canvas.translate(offsetX, offsetY)
            canvas.drawOutline(outline, ClearMaskPaint)
            canvas.translate(-offsetX, -offsetY)
            canvas.restore()
        }

        val canvas = drawContext.canvas
        canvas.save()
        canvas.clipLiquidOutline(outline, path)
        drawLayer(layer)
        canvas.restore()
    }

    override fun onAttach() {
        shadowLayer = requireGraphicsContext().createGraphicsLayer().apply {
            compositingStrategy = CompositingStrategy.Offscreen
        }
    }

    override fun onDetach() {
        shadowLayer?.let {
            requireGraphicsContext().releaseGraphicsLayer(it)
            shadowLayer = null
        }
        clipPath = null
        prevRadius = Float.NaN
    }
}

internal class LiquidShadowElement(
    val shapeProvider: LiquidShapeProvider,
    val shadow: () -> LiquidShadow?,
) : ModifierNodeElement<LiquidShadowNode>() {

    override fun create(): LiquidShadowNode = LiquidShadowNode(shapeProvider, shadow)

    override fun update(node: LiquidShadowNode) {
        node.shapeProvider = shapeProvider
        node.shadow = shadow
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "liquidShadow"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LiquidShadowElement) return false
        return shapeProvider == other.shapeProvider && shadow == other.shadow
    }

    override fun hashCode(): Int = 31 * shapeProvider.hashCode() + shadow.hashCode()
}

internal class LiquidShadowNode(
    var shapeProvider: LiquidShapeProvider,
    var shadow: () -> LiquidShadow?,
) : DrawModifierNode, Modifier.Node() {

    override val shouldAutoInvalidate: Boolean = false

    private var shadowLayer: GraphicsLayer? = null
    private val paint = Paint()

    override fun ContentDrawScope.draw() {
        val cfg = shadow()
        if (cfg != null && cfg.alpha > 0.001f && size.width >= 2f && size.height >= 2f) {
            val layer = shadowLayer
            if (layer != null) {
                val radiusPx = cfg.radius.toPx()
                val offsetX = cfg.offset.x.toPx()
                val offsetY = cfg.offset.y.toPx()
                val safeW = ceil(size.width + radiusPx * 4f + kotlin.math.abs(offsetX)).toInt().coerceAtLeast(1)
                val safeH = ceil(size.height + radiusPx * 4f + kotlin.math.abs(offsetY)).toInt().coerceAtLeast(1)
                val outline = shapeProvider.shape.createOutline(size, layoutDirection, this)

                paint.color = cfg.color
                paint.asFrameworkPaint().maskFilter = if (radiusPx > 0f) {
                    BlurMaskFilter(radiusPx, BlurMaskFilter.Blur.NORMAL)
                } else {
                    null
                }

                layer.alpha = cfg.alpha
                layer.blendMode = cfg.blendMode
                layer.record(IntSize(safeW, safeH)) {
                    translate(radiusPx * 2f + offsetX, radiusPx * 2f + offsetY) {
                        val canvas = drawContext.canvas
                        canvas.drawOutline(outline, paint)
                        canvas.translate(-offsetX, -offsetY)
                        canvas.drawOutline(outline, ClearMaskPaint)
                        canvas.translate(offsetX, offsetY)
                    }
                }
                translate(-radiusPx * 2f, -radiusPx * 2f) {
                    drawLayer(layer)
                }
            }
        }
        drawContent()
    }

    override fun onAttach() {
        shadowLayer = requireGraphicsContext().createGraphicsLayer().apply {
            compositingStrategy = CompositingStrategy.Offscreen
        }
    }

    override fun onDetach() {
        shadowLayer?.let {
            requireGraphicsContext().releaseGraphicsLayer(it)
            shadowLayer = null
        }
    }
}

private val ClearMaskPaint = Paint().apply {
    blendMode = BlendMode.Clear
}

/**
 * 动态交互液态玻璃透镜光学参数（在绘制阶段实时读取弹簧状态，避免重组开销）：
 * 对应 `CONTROL_LENS_SHADER_AGSL` 的全部物理量。
 */
@Immutable
data class LiquidControlLensSpec(
    val center: Offset,
    val halfSize: Size,
    val cornerRadiusPx: Float,
    val stretchX: Float = 1f,
    val stretchY: Float = 1f,
    val shift: Offset = Offset.Zero,
    val bevelPx: Float,
    val refractPx: Float,
    val magnify: Float = 0f,
    val dispersion: Float = 0.28f,
    val blurCenterPx: Float = 0f,
    val blurEdgePx: Float = 1.6f,
    val surfaceColor: Color,
    val frostCenterColor: Color = Color.White,
    val frostEdgeColor: Color = Color(0xFFE8ECF2),
    val frost: Float = 0f,
    val topReflection: Float = 0.24f,
    val innerShading: Float = 0.11f,
    val rimIntensity: Float = 0.56f,
    val causticStrength: Float = 0.09f,
    val lightDir: Offset = Offset(0.72f, -0.69f),
    val lightMix: Float = 0.25f,
    val touchLightOffset: Offset = Offset.Zero,
    val touchLightRadiusPx: Float = 80f,
    val touchLightIntensity: Float = 0f,
    val shadowSoftnessPx: Float = 18f,
    val shadowOffsetYPx: Float = 7f,
    val shadowOpacity: Float = 0.16f,
)

/**
 * 零布局偏移、零边缘裁切的双层交互透镜绘制修饰符：
 * - 外层保持控件原有测量宽高，内部自动向四周扩展 [overflowDp] 离屏采样空间，使 1.55x 膨胀透镜与双层阴影完整溢出而不被裁切；
 * - API 33+ 运行完整 `CONTROL_LENS_SHADER_AGSL`（曲面法线折射 + RGB 色散 + 放大 + 动态退霜 + 冷暖 Fresnel 边光）；
 * - API 26–32 自动优雅回退至 [onDrawFallbackLens] 矢量胶囊与阴影。
 */
fun Modifier.drawUnclippedControlLens(
    overflowDp: Dp = 20.dp,
    captureContentAsScene: Boolean = false,
    spec: DrawScope.() -> LiquidControlLensSpec,
    onDrawScene: (DrawScope.() -> Unit)? = null,
    onDrawAfterLens: (ContentDrawScope.(LiquidControlLensSpec) -> Unit)? = null,
    onDrawFallbackLens: (DrawScope.(LiquidControlLensSpec) -> Unit)? = null,
): Modifier = this then UnclippedControlLensElement(
    overflowDp = overflowDp,
    captureContentAsScene = captureContentAsScene,
    spec = spec,
    onDrawScene = onDrawScene,
    onDrawAfterLens = onDrawAfterLens,
    onDrawFallbackLens = onDrawFallbackLens,
)

private class UnclippedControlLensElement(
    val overflowDp: Dp,
    val captureContentAsScene: Boolean,
    val spec: DrawScope.() -> LiquidControlLensSpec,
    val onDrawScene: (DrawScope.() -> Unit)?,
    val onDrawAfterLens: (ContentDrawScope.(LiquidControlLensSpec) -> Unit)?,
    val onDrawFallbackLens: (DrawScope.(LiquidControlLensSpec) -> Unit)?,
) : ModifierNodeElement<UnclippedControlLensNode>() {

    override fun create(): UnclippedControlLensNode = UnclippedControlLensNode(
        overflowDp = overflowDp,
        captureContentAsScene = captureContentAsScene,
        spec = spec,
        onDrawScene = onDrawScene,
        onDrawAfterLens = onDrawAfterLens,
        onDrawFallbackLens = onDrawFallbackLens,
    )

    override fun update(node: UnclippedControlLensNode) {
        node.overflowDp = overflowDp
        node.captureContentAsScene = captureContentAsScene
        node.spec = spec
        node.onDrawScene = onDrawScene
        node.onDrawAfterLens = onDrawAfterLens
        node.onDrawFallbackLens = onDrawFallbackLens
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "drawUnclippedControlLens"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is UnclippedControlLensElement) return false
        return overflowDp == other.overflowDp &&
            captureContentAsScene == other.captureContentAsScene &&
            spec == other.spec &&
            onDrawScene == other.onDrawScene &&
            onDrawAfterLens == other.onDrawAfterLens &&
            onDrawFallbackLens == other.onDrawFallbackLens
    }

    override fun hashCode(): Int {
        var result = overflowDp.hashCode()
        result = 31 * result + captureContentAsScene.hashCode()
        result = 31 * result + spec.hashCode()
        result = 31 * result + (onDrawScene?.hashCode() ?: 0)
        result = 31 * result + (onDrawAfterLens?.hashCode() ?: 0)
        result = 31 * result + (onDrawFallbackLens?.hashCode() ?: 0)
        return result
    }
}

private class UnclippedControlLensNode(
    var overflowDp: Dp,
    var captureContentAsScene: Boolean,
    var spec: DrawScope.() -> LiquidControlLensSpec,
    var onDrawScene: (DrawScope.() -> Unit)?,
    var onDrawAfterLens: (ContentDrawScope.(LiquidControlLensSpec) -> Unit)?,
    var onDrawFallbackLens: (DrawScope.(LiquidControlLensSpec) -> Unit)?,
) : DrawModifierNode, Modifier.Node() {

    private var sceneLayer: GraphicsLayer? = null
    private var lensLayer: GraphicsLayer? = null
    private var runtimeShader: Any? = null

    override fun ContentDrawScope.draw() {
        if (size.width < 2f || size.height < 2f) {
            drawContent()
            return
        }
        val currentSpec = spec()
        val sLayer = sceneLayer
        val lLayer = lensLayer
        val shaderObj = runtimeShader

        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            sLayer != null &&
            lLayer != null &&
            shaderObj is RuntimeShader
        ) {
            val outerContentSize = this.size
            val nodeDensity = requireDensity()
            val padInt = ceil(overflowDp.toPx()).toInt().coerceAtLeast(0)
            val padF = padInt.toFloat()
            val paddedW = ceil(outerContentSize.width).toInt() + padInt * 2
            val paddedH = ceil(outerContentSize.height).toInt() + padInt * 2

            recordLiquidLayer(
                layer = sLayer,
                density = nodeDensity,
                size = IntSize(paddedW, paddedH),
            ) {
                translate(padF, padF) {
                    val prevLayerSize = drawContext.size
                    drawContext.size = outerContentSize
                    try {
                        onDrawScene?.invoke(this)
                        if (captureContentAsScene) {
                            this@draw.drawContent()
                        }
                    } finally {
                        drawContext.size = prevLayerSize
                    }
                }
            }

            val surf = currentSpec.surfaceColor
            val fc = currentSpec.frostCenterColor
            val fe = currentSpec.frostEdgeColor
            shaderObj.apply {
                setFloatUniform("uSize", paddedW.toFloat(), paddedH.toFloat())
                setFloatUniform("uCenter", padF + currentSpec.center.x, padF + currentSpec.center.y)
                setFloatUniform(
                    "uHalf",
                    currentSpec.halfSize.width.coerceAtLeast(2f),
                    currentSpec.halfSize.height.coerceAtLeast(2f),
                )
                setFloatUniform(
                    "uStretch",
                    currentSpec.stretchX.coerceIn(0.4f, 2.2f),
                    currentSpec.stretchY.coerceIn(0.4f, 2.2f),
                )
                setFloatUniform("uShift", currentSpec.shift.x, currentSpec.shift.y)
                setFloatUniform("uRadius", currentSpec.cornerRadiusPx.coerceAtLeast(0f))
                setFloatUniform("uBevel", currentSpec.bevelPx.coerceAtLeast(1f))
                setFloatUniform("uRefract", currentSpec.refractPx.coerceAtLeast(0f))
                setFloatUniform("uMag", currentSpec.magnify.coerceIn(-0.4f, 0.8f))
                setFloatUniform("uDisp", currentSpec.dispersion.coerceIn(0f, 2f))
                setFloatUniform("uBlurC", currentSpec.blurCenterPx.coerceAtLeast(0f))
                setFloatUniform("uBlurE", currentSpec.blurEdgePx.coerceAtLeast(0f))
                setFloatUniform("uSurface", surf.red, surf.green, surf.blue)
                setFloatUniform("uFrostCenter", fc.red, fc.green, fc.blue)
                setFloatUniform("uFrostEdge", fe.red, fe.green, fe.blue)
                setFloatUniform("uFrost", currentSpec.frost.coerceIn(0f, 1f))
                setFloatUniform("uTopRefl", currentSpec.topReflection.coerceIn(0f, 1.5f))
                setFloatUniform("uInner", currentSpec.innerShading.coerceIn(0f, 1f))
                setFloatUniform("uRim", currentSpec.rimIntensity.coerceIn(0f, 2f))
                setFloatUniform("uCaustic", currentSpec.causticStrength.coerceIn(0f, 1f))
                setFloatUniform("uLightDir", currentSpec.lightDir.x, currentSpec.lightDir.y)
                setFloatUniform("uLightMix", currentSpec.lightMix.coerceIn(0f, 1f))
                setFloatUniform(
                    "uTouchLight",
                    currentSpec.touchLightOffset.x,
                    currentSpec.touchLightOffset.y,
                    currentSpec.touchLightRadiusPx.coerceAtLeast(1f),
                    currentSpec.touchLightIntensity.coerceIn(0f, 1f),
                )
                setFloatUniform("uDevicePx", density.coerceAtLeast(1f))
                setFloatUniform(
                    "uShadowParams",
                    currentSpec.shadowSoftnessPx.coerceAtLeast(1f),
                    currentSpec.shadowOffsetYPx,
                    currentSpec.shadowOpacity.coerceIn(0f, 0.75f),
                )
            }

            lLayer.renderEffect = android.graphics.RenderEffect
                .createRuntimeShaderEffect(shaderObj, "content")
                .asComposeRenderEffect()
            recordLiquidLayer(
                layer = lLayer,
                density = nodeDensity,
                size = IntSize(paddedW, paddedH),
            ) {
                drawLayer(sLayer)
            }

            translate(-padF, -padF) {
                drawLayer(lLayer)
            }

            if (!captureContentAsScene) {
                drawContent()
            }
            onDrawAfterLens?.invoke(this, currentSpec)
        } else {
            onDrawScene?.invoke(this)
            if (captureContentAsScene) {
                drawContent()
            }
            onDrawFallbackLens?.invoke(this, currentSpec)
            if (!captureContentAsScene) {
                drawContent()
            }
            onDrawAfterLens?.invoke(this, currentSpec)
        }
    }

    override fun onAttach() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val ctx = requireGraphicsContext()
            sceneLayer = ctx.createGraphicsLayer()
            lensLayer = ctx.createGraphicsLayer()
            runtimeShader = runCatching { RuntimeShader(CONTROL_LENS_SHADER_AGSL) }.getOrNull()
        }
    }

    override fun onDetach() {
        val ctx = requireGraphicsContext()
        sceneLayer?.let {
            ctx.releaseGraphicsLayer(it)
            sceneLayer = null
        }
        lensLayer?.let {
            ctx.releaseGraphicsLayer(it)
            lensLayer = null
        }
        runtimeShader = null
    }
}
