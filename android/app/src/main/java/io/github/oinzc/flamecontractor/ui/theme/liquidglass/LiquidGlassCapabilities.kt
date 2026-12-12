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

import android.os.Build
import androidx.compose.runtime.staticCompositionLocalOf
import kotlin.math.tanh

/**
 * Android 液态玻璃硬件能力分层：
 * - [FULL_AGSL_REFRACTION]：Android 13+ (API 33+)，完整启用 GraphicsLayer 实时背景捕获 + AGSL RuntimeShader 透镜折射/色散/定向高光；
 * - [BLUR_RENDER_EFFECT]：Android 12–12L (API 31–32)，启用硬件 RenderEffect 模糊/鲜艳度/内阴影 + 梯度镜面描边；
 * - [FROSTED_FALLBACK]：Android 8–11 (API 26–30)，优雅降级为高对比半透明毛玻璃 + 1px 顶部镜面高光，零崩溃。
 */
enum class LiquidGlassTier {
    FULL_AGSL_REFRACTION,
    BLUR_RENDER_EFFECT,
    FROSTED_FALLBACK,
}

fun resolveLiquidGlassTier(sdkInt: Int = Build.VERSION.SDK_INT): LiquidGlassTier = when {
    sdkInt >= Build.VERSION_CODES.TIRAMISU -> LiquidGlassTier.FULL_AGSL_REFRACTION
    sdkInt >= Build.VERSION_CODES.S -> LiquidGlassTier.BLUR_RENDER_EFFECT
    else -> LiquidGlassTier.FROSTED_FALLBACK
}

fun isLiquidRenderEffectSupported(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
    sdkInt >= Build.VERSION_CODES.S

fun isLiquidRuntimeShaderSupported(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
    sdkInt >= Build.VERSION_CODES.TIRAMISU

/**
 * 仅在设备支持硬件 RenderEffect（API 31+）且至少有一个液态玻璃消费者挂载时录制共享背景层，
 * 避免 API 26–30 降级设备或当前屏幕无玻璃元素时产生冗余的二次子树录制开销。
 */
internal fun shouldRecordLiquidBackdrop(
    renderEffectSupported: Boolean,
    activeConsumerCount: Int,
): Boolean = renderEffectSupported && activeConsumerCount > 0

/**
 * 向上下文树共享当前可折射背景层；未显式提供时（如独立弹窗或单测环境），组件自动回退到环境画布背景。
 */
val LocalLiquidGlassBackdrop = staticCompositionLocalOf<LiquidBackdrop?> { null }

/**
 * 果冻按压形变与减弱动效（prefers-reduced-motion）纯数学换算，便于 JVM 单测直接验证。
 */
object LiquidGlassMotionMath {

    fun resolvePressScale(
        pressProgress: Float,
        maxScaleBoost: Float,
        reducedMotion: Boolean,
    ): Float {
        if (reducedMotion) return 1f
        val clamped = pressProgress.coerceIn(0f, 1.25f)
        val safeBoost = maxScaleBoost.coerceIn(0f, 0.14f)
        return 1f + safeBoost * clamped
    }

    fun resolveDampedDragTranslation(
        rawDeltaPx: Float,
        maxTravelPx: Float,
        initialDerivative: Float = 0.05f,
        reducedMotion: Boolean = false,
    ): Float {
        if (reducedMotion || maxTravelPx <= 0f || !rawDeltaPx.isFinite()) return 0f
        return (maxTravelPx * tanh((initialDerivative * rawDeltaPx / maxTravelPx).toDouble())).toFloat()
    }
}
