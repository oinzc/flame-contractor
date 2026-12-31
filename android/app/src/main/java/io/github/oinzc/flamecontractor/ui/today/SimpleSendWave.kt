package io.github.oinzc.flamecontractor.ui.today

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.toSize
import io.github.oinzc.flamecontractor.ui.components.rememberReducedMotion
import io.github.oinzc.flamecontractor.ui.theme.FlameThemeTokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

internal val LocalSendWave = staticCompositionLocalOf<SendWave?> { null }

@Composable
internal fun rememberSendWave(): SendWave? {
    if (rememberReducedMotion()) return null
    val scope = rememberCoroutineScope()
    val dark = FlameThemeTokens.isDark
    val accelerated = LocalView.current.isHardwareAccelerated
    return remember(scope, dark, accelerated) { SendWave(scope, dark, accelerated) }
}

// 只接收有效手势的视觉反馈。动画不等待、不触发业务回调，也不把提交当作成功。
internal class SendWave(
    private val scope: CoroutineScope,
    val dark: Boolean,
    accelerated: Boolean,
) {
    val clock = Animatable(1f)
    var screen = Offset.Zero
    var readout = Rect.Zero
    var end = Offset.Unspecified
    var origin = Offset.Zero
        private set
    private val lens = if (accelerated && Build.VERSION.SDK_INT >= 33) createWaveLens() else null

    fun release() {
        if (end == Offset.Unspecified) return
        origin = end - screen
        scope.launch {
            clock.snapTo(0f)
            clock.animateTo(1f, tween(1860, easing = LinearEasing))
        }
    }

    fun radius(size: Size, t: Float): Float {
        val farthest = hypot(maxOf(origin.x, size.width - origin.x), maxOf(origin.y, size.height - origin.y))
        val left = 1f - ((t - 0.20f) / 0.80f).coerceIn(0f, 1f)
        val sweep = 1f - left * (0.5f + 0.5f * left)
        return size.minDimension * 0.065f + (farthest + size.minDimension * 0.2f) * sweep
    }

    val hasLens get() = lens != null

    fun effect(size: Size, scale: Float): RenderEffect? {
        val t = clock.value
        if (t <= 0f || t >= 1f || size.isEmpty()) return null
        if (lens != null) return lens.render(this, size, scale, t)
        // Android 12 可用系统模糊。更早的系统只绘制扩散波纹。
        val blur = scale * 2.5f * (1f - kotlin.math.abs(t - 0.32f) / 0.30f)
        return if (Build.VERSION.SDK_INT >= 31 && blur > 0.1f) BlurEffect(blur, blur, TileMode.Clamp) else null
    }
}

internal fun Modifier.sendWaveOrigin(wave: SendWave?, ltr: Boolean): Modifier =
    if (wave == null) this else onGloballyPositioned {
        val radius = it.size.height / 2f
        wave.end = it.positionInRoot() + Offset(if (ltr) it.size.width - radius else radius, radius)
    }

internal fun Modifier.sendWaveReadout(wave: SendWave?): Modifier =
    if (wave == null) this else onGloballyPositioned {
        wave.readout = Rect(it.positionInRoot(), it.size.toSize())
    }

internal fun Modifier.sendWaveSurface(wave: SendWave?): Modifier {
    if (wave == null) return this
    return onGloballyPositioned { wave.screen = it.positionInRoot() }
        .drawWithContent {
            drawContent()
            val t = wave.clock.value
            if (t <= 0f || t >= 1f) return@drawWithContent
            val r = wave.radius(size, t)
            val strength = (t / 0.2f).coerceAtMost(1f) * ((1f - t) / 0.45f).coerceAtMost(1f)
            val tint = if (wave.dark) Color(0xFFA2DFFF) else Color(0xFF6983C5)
            if (!wave.hasLens) {
                val outer = r + 24f * density
                drawCircle(
                    brush = Brush.radialGradient(
                        0f to Color.Transparent,
                        ((r - 32f * density) / outer).coerceAtLeast(0.01f) to Color.Transparent,
                        r / outer to tint.copy(alpha = 0.26f * strength),
                        1f to Color.Transparent,
                        center = wave.origin, radius = outer,
                    ),
                    radius = outer, center = wave.origin,
                )
            }
            // 稀疏的微光从滑块边缘散开；位置确定，不在每帧生成随机数。
            val spark = if (wave.dark) Color.White else Color(0xFF5472A4)
            repeat(72) { i ->
                val angle = i * 2.39996f
                val drift = (i * 43 % 71) / 71f
                val point = wave.origin + Offset(cos(angle), sin(angle)) * (r * (1f - drift * t))
                if (point.x in 0f..size.width && point.y in 0f..size.height) {
                    drawCircle(spark, (0.4f + drift * 0.55f) * density, point, strength * (1f - t) * 0.66f)
                }
            }
        }
        .graphicsLayer { renderEffect = wave.effect(size, density) }
}

private fun interface WaveLens {
    fun render(wave: SendWave, size: Size, scale: Float, t: Float): RenderEffect
}

@RequiresApi(33)
private fun createWaveLens(): WaveLens? {
    val shader = try {
        RuntimeShader(SEND_WAVE_SHADER)
    } catch (_: IllegalArgumentException) {
        return null
    }
    return WaveLens { wave, size, scale, t ->
        val bounds = wave.readout.translate(-wave.screen)
        shader.setFloatUniform("viewport", size.width, size.height)
        shader.setFloatUniform("source", wave.origin.x, wave.origin.y)
        shader.setFloatUniform("counter", bounds.left, bounds.top, bounds.right, bounds.bottom)
        shader.setFloatUniform("motion", t, wave.radius(size, t), scale, if (wave.dark) 1f else 0f)
        android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "page").asComposeRenderEffect()
    }
}

// 直接折射当前帧。短暂内收、波峰扩散、焦点随波恢复；数字区保留原坐标。
private const val SEND_WAVE_SHADER = """
uniform shader page;
uniform float2 viewport;
uniform float2 source;
uniform float4 counter;
uniform float4 motion;

half4 main(float2 xy) {
    float t = motion.x;
    float dp = motion.z;
    float dark = motion.w;
    float2 v = xy - source;
    float dist = max(length(v), 1.0);
    float2 dir = v / dist;
    float band = clamp(min(viewport.x, viewport.y) * 0.16, 44.0 * dp, 92.0 * dp);
    float d = (dist - motion.y) / band;
    float gather = smoothstep(0.0, 0.20, t) * (1.0 - smoothstep(0.20, 0.44, t));
    if (gather < 0.001 && abs(d) > 3.4) return page.eval(xy);
    float wave = smoothstep(0.15, 0.26, t) * (1.0 - smoothstep(0.65, 0.99, t));
    float crest = exp(-d*d*2.6) * wave;
    float wake = exp(-d*d*0.47) * wave;
    float2 gap = max(max(counter.xy - xy, xy - counter.zw), float2(0.0));
    float movable = smoothstep(0.0, band, length(gap));
    float pull = gather * dist * 0.047 * exp(-dist / (band * 6.0));
    float bend = (crest * 0.24 + wake * 0.09 * sin(5.2*d)) * band;
    float haze = gather * 0.38 * smoothstep(0.3, 1.9, dist / band) + wake * 0.55 + crest * 0.45;
    float blur = haze * dp * 3.6 * movable;
    // Keep the full blur kernel inside the page, including at the edges.
    float2 inset = float2(0.5 + blur);
    float2 sampleAt = clamp(xy + dir * (pull - bend) * movable, inset, viewport - inset);
    half4 col = page.eval(sampleAt);
    if (blur > 0.35) {
        float2 a = float2(0.67, 0.24) * blur;
        float2 b = float2(-a.y, a.x);
        half4 nearTap = page.eval(sampleAt + a) + page.eval(sampleAt - a)
                      + page.eval(sampleAt + b) + page.eval(sampleAt - b);
        half4 farTap = page.eval(sampleAt + a + b) + page.eval(sampleAt - a - b)
                     + page.eval(sampleAt + a - b) + page.eval(sampleAt - a + b);
        col = col * 0.20 + nearTap * 0.13 + farTap * 0.07;
    }
    float3 prism = mix(float3(0.49,0.28,1.0), float3(0.04,0.85,1.0), smoothstep(-1.0,0.1,dir.x));
    float rim = exp(-d*d*115.0) * wave;
    float tail = exp(-(d+0.42)*(d+0.42)*70.0) * wave;
    float energy = (crest * 0.20 + wake * 0.068 + rim * 0.19 + tail * 0.05) * mix(0.30, 1.0, movable);
    col.rgb = mix(col.rgb, half3(prism), energy * mix(0.62, 0.95, dark));
    col.rgb = mix(col.rgb, half3(1.0), rim * mix(0.54, 0.25, dark) * mix(0.15, 1.0, movable));
    return col;
}
"""
