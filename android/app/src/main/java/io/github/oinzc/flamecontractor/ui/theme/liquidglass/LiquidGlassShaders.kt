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
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

private const val ROUNDED_RECT_SDF_AGSL = """
float radiusAt(float2 centeredCoord, float4 radii) {
    if (centeredCoord.x >= 0.0) {
        if (centeredCoord.y <= 0.0) return radii.y;
        else return radii.z;
    } else {
        if (centeredCoord.y <= 0.0) return radii.x;
        else return radii.w;
    }
}

float sdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    float outside = length(max(cornerCoord, 0.0)) - radius;
    float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
    return outside + inside;
}

float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {
        float2 clamped = max(cornerCoord, 0.0);
        float len = length(clamped);
        return len > 0.0001 ? sign(coord) * (clamped / len) : float2(0.0, 1.0);
    } else {
        float gradX = step(cornerCoord.y, cornerCoord.x);
        return sign(coord) * float2(gradX, 1.0 - gradX);
    }
}"""

internal const val ROUNDED_RECT_REFRACTION_SHADER_AGSL = """
uniform shader content;

uniform float2 size;
uniform float2 offset;
uniform float4 cornerRadii;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float depthEffect;

$ROUNDED_RECT_SDF_AGSL

float circleMap(float x) {
    return 1.0 - sqrt(max(0.0, 1.0 - x * x));
}

half4 main(float2 coord) {
    float2 halfSize = max(size * 0.5, float2(1.0));
    float2 centeredCoord = (coord + offset) - halfSize;
    float radius = radiusAt(centeredCoord, cornerRadii);

    float sd = sdRoundedRect(centeredCoord, halfSize, radius);
    if (-sd >= refractionHeight) {
        return content.eval(coord);
    }
    sd = min(sd, 0.0);

    float d = circleMap(clamp(1.0 - -sd / max(refractionHeight, 0.001), 0.0, 1.0)) * refractionAmount;
    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 centerDir = length(centeredCoord) > 0.0001 ? normalize(centeredCoord) : float2(0.0, 0.0);
    float2 rawGrad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius) + depthEffect * centerDir;
    float2 grad = length(rawGrad) > 0.0001 ? normalize(rawGrad) : float2(0.0, 1.0);

    float2 refractedCoord = coord + d * grad;
    return content.eval(refractedCoord);
}"""

internal const val ROUNDED_RECT_REFRACTION_DISPERSION_SHADER_AGSL = """
uniform shader content;

uniform float2 size;
uniform float2 offset;
uniform float4 cornerRadii;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float depthEffect;
uniform float chromaticAberration;

$ROUNDED_RECT_SDF_AGSL

float circleMap(float x) {
    return 1.0 - sqrt(max(0.0, 1.0 - x * x));
}

half4 main(float2 coord) {
    float2 halfSize = max(size * 0.5, float2(1.0));
    float2 centeredCoord = (coord + offset) - halfSize;
    float radius = radiusAt(centeredCoord, cornerRadii);

    float sd = sdRoundedRect(centeredCoord, halfSize, radius);
    if (-sd >= refractionHeight) {
        return content.eval(coord);
    }
    sd = min(sd, 0.0);

    float d = circleMap(clamp(1.0 - -sd / max(refractionHeight, 0.001), 0.0, 1.0)) * refractionAmount;
    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 centerDir = length(centeredCoord) > 0.0001 ? normalize(centeredCoord) : float2(0.0, 0.0);
    float2 rawGrad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius) + depthEffect * centerDir;
    float2 grad = length(rawGrad) > 0.0001 ? normalize(rawGrad) : float2(0.0, 1.0);

    float2 refractedCoord = coord + d * grad;
    float dispersionIntensity = chromaticAberration * ((centeredCoord.x * centeredCoord.y) / max(halfSize.x * halfSize.y, 1.0));
    float2 dispersedCoord = d * grad * dispersionIntensity;

    half4 color = half4(0.0);

    half4 red = content.eval(refractedCoord + dispersedCoord);
    color.r += red.r / 3.5;
    color.a += red.a / 7.0;

    half4 orange = content.eval(refractedCoord + dispersedCoord * (2.0 / 3.0));
    color.r += orange.r / 3.5;
    color.g += orange.g / 7.0;
    color.a += orange.a / 7.0;

    half4 yellow = content.eval(refractedCoord + dispersedCoord * (1.0 / 3.0));
    color.r += yellow.r / 3.5;
    color.g += yellow.g / 3.5;
    color.a += yellow.a / 7.0;

    half4 green = content.eval(refractedCoord);
    color.g += green.g / 3.5;
    color.a += green.a / 7.0;

    half4 cyan = content.eval(refractedCoord - dispersedCoord * (1.0 / 3.0));
    color.g += cyan.g / 3.5;
    color.b += cyan.b / 3.0;
    color.a += cyan.a / 7.0;

    half4 blue = content.eval(refractedCoord - dispersedCoord * (2.0 / 3.0));
    color.b += blue.b / 3.0;
    color.a += blue.a / 7.0;

    half4 purple = content.eval(refractedCoord - dispersedCoord);
    color.r += purple.r / 7.0;
    color.b += purple.b / 3.0;
    color.a += purple.a / 7.0;

    return color;
}"""

internal const val DEFAULT_HIGHLIGHT_SHADER_AGSL = """
uniform float2 size;
uniform float4 cornerRadii;
layout(color) uniform half4 color;
uniform float angle;
uniform float falloff;

$ROUNDED_RECT_SDF_AGSL

half4 main(float2 coord) {
    float2 halfSize = max(size * 0.5, float2(1.0));
    float2 centeredCoord = coord - halfSize;
    float radius = radiusAt(centeredCoord, cornerRadii);

    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 grad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
    float2 normal = float2(cos(angle), sin(angle));
    float d = dot(grad, normal);
    float intensity = pow(abs(d), falloff);
    return color * intensity;
}"""

internal const val AMBIENT_HIGHLIGHT_SHADER_AGSL = """
uniform float2 size;
uniform float4 cornerRadii;
uniform float angle;
uniform float falloff;

$ROUNDED_RECT_SDF_AGSL

half4 main(float2 coord) {
    float2 halfSize = max(size * 0.5, float2(1.0));
    float2 centeredCoord = coord - halfSize;
    float radius = radiusAt(centeredCoord, cornerRadii);

    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 grad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
    float2 normal = float2(cos(angle), sin(angle));
    float d = dot(grad, normal);
    float intensity = pow(abs(d), falloff);
    float t = step(0.0, d);
    return half4(t, t, t, 1.0) * intensity;
}"""

internal const val INTERACTIVE_GLOW_SHADER_AGSL = """
uniform float2 size;
layout(color) uniform half4 color;
uniform float radius;
uniform float2 position;

half4 main(float2 coord) {
    float dist = distance(coord, position);
    float intensity = smoothstep(radius, radius * 0.45, dist);
    return color * intensity;
}"""

/**
 * 1:1 移植自 WebGL2 原型 (controls/glass/runtime.ts) 的统一交互透镜 AGSL 着色器：
 * - 支持动态 SDF 半宽高膨胀（如开关 1.55x 溢出轨道、分段胶囊 1.12x * 1.35x 膨胀）；
 * - 曲面高度场 h -> 中心放大 uMag + 边缘法线折射 uRefract + RGB 三通道色散 uDisp；
 * - 动态退霜 uFrost（静止磨砂 0.94 -> 按压/滑行清透 0.0）+ 顶部反射 + 内暗部 + 冷暖 Fresnel 边光 + 底部焦散 + 触控光晕 + 双层投影。
 */
internal const val CONTROL_LENS_SHADER_AGSL = """
uniform shader content;

uniform float2 uSize;
uniform float2 uCenter;
uniform float2 uHalf;
uniform float2 uStretch;
uniform float2 uShift;
uniform float uRadius;
uniform float uBevel;
uniform float uRefract;
uniform float uMag;
uniform float uDisp;
uniform float uBlurC;
uniform float uBlurE;
uniform float3 uSurface;
uniform float3 uFrostCenter;
uniform float3 uFrostEdge;
uniform float uFrost;
uniform float uTopRefl;
uniform float uInner;
uniform float uRim;
uniform float uCaustic;
uniform float2 uLightDir;
uniform float uLightMix;
uniform float4 uTouchLight;
uniform float uDevicePx;
uniform float3 uShadowParams;

float lensBoxSdf(float2 p, float2 halfExt, float rad) {
    float2 q = abs(p) - halfExt + float2(rad);
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - rad;
}

float lensBevelHeight(float sd, float bevel) {
    float t = clamp(-sd / max(bevel, 0.5), 0.0, 1.0);
    float shaped = 1.0 - pow(max(1.0 - pow(max(t, 0.0), 0.7142857), 0.0), 2.0);
    return sqrt(max(shaped, 0.0));
}

float3 sampleBackdropAt(float2 pt, float spread, float2 maxPt, float3 surfaceCol) {
    float2 c0 = clamp(pt, float2(0.5), maxPt);
    half4 t0 = content.eval(c0);
    float3 rgb0 = float3(t0.rgb) + (1.0 - float(t0.a)) * surfaceCol;
    if (spread < 0.4) {
        return rgb0;
    }
    half4 tx1 = content.eval(clamp(pt + float2(spread, 0.0), float2(0.5), maxPt));
    half4 tx2 = content.eval(clamp(pt - float2(spread, 0.0), float2(0.5), maxPt));
    half4 ty1 = content.eval(clamp(pt + float2(0.0, spread), float2(0.5), maxPt));
    half4 ty2 = content.eval(clamp(pt - float2(0.0, spread), float2(0.5), maxPt));
    float3 rx1 = float3(tx1.rgb) + (1.0 - float(tx1.a)) * surfaceCol;
    float3 rx2 = float3(tx2.rgb) + (1.0 - float(tx2.a)) * surfaceCol;
    float3 ry1 = float3(ty1.rgb) + (1.0 - float(ty1.a)) * surfaceCol;
    float3 ry2 = float3(ty2.rgb) + (1.0 - float(ty2.a)) * surfaceCol;
    return rgb0 * 0.36 + (rx1 + rx2 + ry1 + ry2) * 0.16;
}

half4 main(float2 coord) {
    float2 safeSize = max(uSize, float2(2.0));
    float2 maxPt = safeSize - float2(0.5);
    half4 base = content.eval(clamp(coord, float2(0.5), maxPt));

    float2 safeStretch = max(uStretch, float2(0.15));
    float2 safeHalf = max(uHalf, float2(2.0));
    float rad = clamp(uRadius, 0.0, min(safeHalf.x, safeHalf.y));
    float bevel = max(uBevel, 1.0);

    float2 local = (coord - uCenter) / safeStretch;
    float dist = lensBoxSdf(local, safeHalf, rad);

    float aa = 0.85;
    float mask = smoothstep(aa, -aa, dist);

    // Tight + ambient drop shadow outside the lens
    float shSoft = max(uShadowParams.x, 1.0);
    float shOff = uShadowParams.y;
    float shOp = clamp(uShadowParams.z, 0.0, 0.75);
    float dNear = lensBoxSdf(local - float2(0.0, shOff), safeHalf, rad);
    float dFar = lensBoxSdf(local - float2(0.0, shOff * 1.6), safeHalf, rad);
    float yBias = smoothstep(-0.1, 0.9, local.y / safeHalf.y) * 0.92 + 0.08;
    float borderFade = smoothstep(0.0, 12.0, min(min(coord.x, coord.y), min(safeSize.x - coord.x, safeSize.y - coord.y)));
    float rawShadow = ((1.0 - smoothstep(-4.0, shSoft, dNear)) * shOp +
        (1.0 - smoothstep(-8.0, shSoft * 1.5, dFar)) * shOp) *
        yBias * smoothstep(-3.0, 10.0, dist) * borderFade;
    float keep = pow(max(1.0 - clamp(rawShadow, 0.0, 0.82), 0.0), 0.45454545);
    float4 outsideCol = float4(float3(base.rgb) * keep, float(base.a) + (1.0 - float(base.a)) * (1.0 - keep));

    if (mask <= 0.0005) {
        return half4(outsideCol);
    }

    // Curved bevel height & 3D normal
    float h = lensBevelHeight(dist, bevel);
    float stepPx = max(uDevicePx * 0.9, 1.0);
    float hx = lensBevelHeight(lensBoxSdf(local + float2(stepPx, 0.0), safeHalf, rad), bevel);
    float hy = lensBevelHeight(lensBoxSdf(local + float2(0.0, stepPx), safeHalf, rad), bevel);
    float3 normal = normalize(float3(-((hx - h) / stepPx) * 28.0, -((hy - h) / stepPx) * 28.0, 1.0));
    float depth = clamp(1.0 - h, 0.0, 1.0);
    float edge = smoothstep(bevel * 0.42, 0.0, -dist);

    float dxSdf = lensBoxSdf(local + float2(stepPx, 0.0), safeHalf, rad) - dist;
    float dySdf = lensBoxSdf(local + float2(0.0, stepPx), safeHalf, rad) - dist;
    float2 sdfSlope = float2(dxSdf, dySdf);
    float slopeLen2 = dot(sdfSlope, sdfSlope);
    float2 sdfDir = slopeLen2 > 0.000001 ? sdfSlope * inversesqrt(slopeLen2) : float2(0.0, 0.0);

    // Center magnification + curved bevel refraction + RGB chromatic dispersion
    float edgeCurve = pow(max(edge, 0.0), 1.55);
    float2 refr = -sdfDir * (uRefract * edgeCurve);
    float2 origin = uCenter + uShift;
    float2 magnified = local / (1.0 + uMag * h);
    float disp = uDisp * 0.38;
    float spread = max(mix(uBlurC, uBlurE, pow(max(edge, 0.0), 1.3)), 0.0);

    float2 atR = origin + magnified + refr * (1.0 + disp);
    float2 atG = origin + magnified + refr;
    float2 atB = origin + magnified + refr * (1.0 - disp);

    float rCh = sampleBackdropAt(atR, spread, maxPt, uSurface).r;
    float gCh = sampleBackdropAt(atG, spread, maxPt, uSurface).g;
    float bCh = sampleBackdropAt(atB, spread, maxPt, uSurface).b;
    float3 glass = float3(rCh, gCh, bCh);

    // Top studio reflection
    float nx = clamp(local.x / safeHalf.x, -1.0, 1.0);
    float topMask = smoothstep(0.75, -0.05, local.y / safeHalf.y) * (nx * -0.12 + 1.0);
    float3 reflAtten = clamp(float3(1.0) - float3(1.0, 1.0, 0.74) * ((topMask * uTopRefl * 0.55) + 0.015), float3(0.0), float3(1.0));
    glass = glass * pow(reflAtten, float3(0.45454545));

    // Dynamic frost transition (resting frosted -> pressed/travelling crystal clear)
    float frostAmt = clamp(uFrost, 0.0, 1.0);
    float3 frostTone = mix(uFrostCenter, uFrostEdge, pow(max(depth, 0.0), 1.6));
    glass = mix(glass, frostTone, frostAmt);

    // Inner dark bevel shading (gives transparent glass unmistakable 3D volume on light & dark surfaces)
    float up = clamp(-sdfDir.y, 0.0, 1.0);
    float left = clamp(-sdfDir.x, 0.0, 1.0);
    float right = clamp(sdfDir.x, 0.0, 1.0);
    float down = clamp(sdfDir.y, 0.0, 1.0);

    float shade1 = clamp(1.0 - smoothstep(bevel * -0.22, bevel * -0.025, dist) * (up + left * 0.6 + right * 0.3 + down * 0.15) * uInner * 2.1, 0.0, 1.0);
    float shade2 = clamp(1.0 - smoothstep(bevel * -0.72, bevel * -0.13, dist) * left * uInner * 1.85, 0.0, 1.0);
    float bandMid = (dist + bevel * 0.44) / max(bevel * 0.26, 0.5);
    float shade3 = clamp(1.0 - exp(-(bandMid * bandMid)) * (right * 0.9 + up * 0.5 + left * 0.4 + down * 0.3) * uInner * 1.4, 0.0, 1.0);
    glass = glass * pow(max(shade1, 0.0), 0.45454545) * pow(max(shade2, 0.0), 0.45454545) * pow(max(shade3, 0.0), 0.45454545);

    // Fresnel specular rim (warm amber + cool cyan bounce)
    float lightCos = dot(sdfDir, uLightDir);
    float facing = clamp(lightCos, 0.0, 1.0);
    float away = clamp(-lightCos, 0.0, 1.0);
    float lean = clamp(uLightMix, 0.0, 1.0) * 0.4;
    float3 rimCol = mix(
        float3(1.0),
        mix(float3(0.82, 0.90, 1.08), float3(1.20, 0.95, 0.78), smoothstep(0.1, -0.5, nx)),
        down * 0.6
    );
    rimCol = mix(rimCol, float3(0.16, 0.62, 1.20), mix(left, away, lean) * 0.78);
    float rimW = max(uDevicePx * 1.15, 1.0);
    float rimBand = smoothstep(rimW * 1.7, 0.0, abs(dist + rimW * 1.65));
    float studioDir = right * right * exp(-pow(abs(local.y / max(safeHalf.y * 0.85, 1.0)), 2.0)) * 0.9 +
        down * down * 0.24 + left * left * 0.55 + up * up * 0.42;
    float dynDir = facing * facing * 0.9 + away * away * 0.55;
    float fresnel = pow(clamp(1.0 - normal.z, 0.0, 1.0), 5.0) * mix(right, facing, lean) * 0.035;
    glass += rimCol * (rimBand * mix(studioDir, dynDir, lean) * uRim + fresnel);

    // Warm bottom caustic
    glass += float3(1.0, 0.92, 0.84) * (smoothstep(0.70, 0.98, depth) * down * uCaustic);

    // Interactive finger light
    if (uTouchLight.w > 0.001) {
        float touchFade = max(1.0 - length((coord - uCenter) - uTouchLight.xy) / max(uTouchLight.z, 1.0), 0.0);
        glass = mix(glass, float3(1.0), clamp(uTouchLight.w * touchFade, 0.0, 0.65));
    }

    float4 insideCol = float4(clamp(glass, float3(0.0), float3(1.0)), 1.0);
    float4 outCol = mix(outsideCol, insideCol, mask);
    return half4(clamp(outCol, float4(0.0), float4(1.0)));
}"""

/**
 * 对应 WebGL2 中心光波的 Android 主题切换效果。
 * - 采样切换前冻结的旧主题整屏快照 `oldScreen`；
 * - 波前内侧露出实时新主题，旧主题只做高斯折射，避免文字出现彩边。
 */
internal const val THEME_SHOCKWAVE_SHADER_AGSL = """
uniform shader oldScreen;

uniform float2 uSize;
uniform float2 uOrigin;
uniform float uFrontRadius;
uniform float uBandWidth;
uniform float uAmplitude;
uniform float uFade;
uniform float uGather;

half4 main(float2 coord) {
    float2 safeSize = max(uSize, float2(2.0));
    float2 maxPt = safeSize - float2(0.5);
    float2 raw = coord - uOrigin;
    float r = length(raw);
    float2 dir = r > 0.001 ? raw / r : float2(0.0, 1.0);

    float d = r - uFrontRadius;
    float bandW = max(uBandWidth, 12.0);
    float tailReach = bandW * 1.45;
    float leadReach = bandW * 0.95;

    // Completely inside the revealed new-theme circle
    if (d < -tailReach) {
        return half4(0.0);
    }

    // Completely ahead of the approaching shockwave: untouched old theme
    if (d > leadReach) {
        half4 untouched = oldScreen.eval(clamp(coord, float2(0.5), maxPt));
        return half4(float3(untouched.rgb), 1.0);
    }

    float u = d / (bandW * (d > 0.0 ? 0.82 : 1.32));
    float lift = exp(-(u * u));
    // The center sweep samples RGB together. Ease back to the unwarped
    // image before the fast path above to avoid a seam across text.
    float falloff = 1.0 - smoothstep(leadReach * 0.56, leadReach, d);
    float2 s = coord - dir * (uAmplitude * lift * falloff);
    float3 refractedOld = float3(oldScreen.eval(clamp(s, float2(0.5), maxPt)).rgb);

    float coverZone = bandW * 0.36;
    float cover = mix(1.0, smoothstep(-coverZone, coverZone, d), uGather);

    // Molten amber -> sunrise ivory caustic wave band (#9A3412 -> #EA580C -> #FB923C -> #FFEDD5)
    float crest = exp(-pow(abs(d) / max(bandW * 0.16, 2.0), 2.0));
    float trail = d <= 0.0
        ? pow(clamp(1.0 - (-d / tailReach), 0.0, 1.0), 2.1)
        : pow(clamp(1.0 - (d / (bandW * 0.52)), 0.0, 1.0), 2.6);
    float glow = clamp((trail * 0.58 + crest * 0.72) * uFade, 0.0, 0.92);

    float3 amberDeep = float3(0.604, 0.204, 0.071);
    float3 amberCore = float3(0.918, 0.345, 0.047);
    float3 amberBright = float3(0.984, 0.573, 0.235);
    float3 ivoryCrest = float3(1.0, 0.929, 0.835);
    float3 waveRgb = mix(amberDeep, amberCore, clamp(trail * 1.3, 0.0, 1.0));
    waveRgb = mix(waveRgb, amberBright, clamp(lift * 1.1, 0.0, 1.0));
    waveRgb = mix(waveRgb, ivoryCrest, crest);

    // Premultiplied composition over the live new theme underneath
    float oldAlpha = cover * (1.0 - glow);
    float3 mixedRgb = refractedOld * oldAlpha + waveRgb * glow;
    return half4(half3(mixedRgb), half(oldAlpha + glow));
}"""

internal class LiquidRuntimeShaderCache {
    private val cache = HashMap<String, Any>(4)

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun obtain(key: String, agslSource: String): RuntimeShader {
        val existing = cache[key]
        if (existing is RuntimeShader) return existing
        return RuntimeShader(agslSource).also { cache[key] = it }
    }

    fun clear() {
        cache.clear()
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun RuntimeShader.setComposeColorUniform(name: String, color: Color) {
    setColorUniform(name, color.toArgb())
}
