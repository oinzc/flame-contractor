// Flame Contractor Website — Liquid Glass Presets, Session Policy & Capability Degradation
// Built on MIT-licensed core from https://github.com/bilalgursen/liquid-glass

export const INTRO_SESSION_KEY = 'flame_site_intro_seen_v1'

/**
 * 品牌定制炽焰光波四色板（从波尾到波前：炽焰暖橙 → 灼热暖橙 → 琥珀金 → 柔和冷紫边缘色散）
 */
export const FLAME_SWEEP_COLORS = ['#ff5a1f', '#ff8c2a', '#ffc46b', '#7c5cff'] as const

export type FlameSweepPalette = typeof FLAME_SWEEP_COLORS

export type GlassMaterial = 'clear' | 'tinted'

export type GlassPresetName = 'header' | 'cta-primary' | 'cta-secondary' | 'pill'

export interface StorageLike {
  getItem(key: string): string | null
  setItem(key: string, value: string): void
  removeItem?(key: string): void
}

export interface IntroPolicyInput {
  storage?: Pick<StorageLike, 'getItem'> | null
  reducedMotion: boolean
  search?: string
}

export interface GlassCapabilityInput {
  hasWebGL2: boolean
  reducedMotion: boolean
  disabled?: boolean
}

export interface GlassCapability {
  mode: 'webgl2' | 'css-fallback'
  animate: boolean
  allowSweep: boolean
}

export interface GlassOpticsConfig {
  tintColor?: string
  borderColor?: string
  borderAlpha?: number
  borderWidth?: number
  outlineColor?: string
  outlineAlpha?: number
  outlineWidth?: number
  frostMix?: number
  frostEdge?: number
  saturation?: number
  clearBlur?: number
  clearBlurEdge?: number
  refraction?: number
  bendMode?: 'edge' | 'radial' | 'bezel'
  bendDepth?: number
  bendCurve?: number
  dispersion?: number
  magnify?: number
  zoom?: number
  rimShine?: number
  light?: number
  rim?: number
  rimWidth?: number
  bevel?: number
  fresnel?: number
  inner?: number
  reflection?: number
  caustic?: number
  mirror?: number
  cursorLight?: boolean
  shadow?: number
  shadowSoftness?: number
  shadowOffset?: number
  shadowFlush?: boolean
  dark?: {
    tint?: number
    tintColor?: string
    borderColor?: string
    borderAlpha?: number
    outlineColor?: string
    outlineAlpha?: number
  }
}

export interface GlassHostConfig {
  material: GlassMaterial
  tint: number
  blur: number
  swell: boolean
  pull: boolean
  live: boolean
  optics?: GlassOpticsConfig
}

export const GLASS_SURFACE_PRESETS: Record<GlassPresetName, GlassHostConfig> = {
  header: {
    material: 'clear',
    tint: 0.76,
    blur: 16,
    swell: false,
    pull: false,
    live: false,
    optics: {
      tintColor: 'rgba(255, 255, 255, 0.98)',
      borderColor: 'rgba(17, 24, 39, 0.1)',
      borderAlpha: 0.85,
      borderWidth: 1,
      refraction: 0.82,
      dispersion: 0.15,
      saturation: 1.16,
      light: 0.85,
      inner: 0.45,
      shadow: 0.42,
      shadowSoftness: 1.2,
      shadowOffset: 0.72,
      shadowFlush: true,
      dark: {
        tint: 0.68,
        tintColor: 'rgba(15, 17, 22, 0.94)',
        borderColor: 'rgba(255, 255, 255, 0.22)',
        borderAlpha: 0.85,
      },
    },
  },
  'cta-primary': {
    material: 'tinted',
    tint: 0.6,
    blur: 0,
    swell: true,
    pull: true,
    live: false,
    optics: {
      light: 1.05,
      rim: 1.12,
      dispersion: 0.15,
      shadow: 0.86,
      shadowSoftness: 1.05,
      shadowOffset: 0.85,
    },
  },
  'cta-secondary': {
    material: 'clear',
    tint: 0.72,
    blur: 12,
    swell: true,
    pull: true,
    live: false,
    optics: {
      tintColor: 'rgba(255, 255, 255, 0.96)',
      borderColor: 'rgba(17, 24, 39, 0.12)',
      borderAlpha: 0.9,
      borderWidth: 1,
      refraction: 0.88,
      dispersion: 0.14,
      saturation: 1.14,
      light: 0.86,
      inner: 0.48,
      shadow: 0.36,
      dark: {
        tint: 0.56,
        tintColor: 'rgba(22, 25, 33, 0.9)',
        borderColor: 'rgba(255, 255, 255, 0.24)',
        borderAlpha: 0.85,
      },
    },
  },
  pill: {
    material: 'clear',
    tint: 0.5,
    blur: 10,
    swell: true,
    pull: false,
    live: false,
    optics: {
      tintColor: 'rgba(255, 255, 255, 0.85)',
      borderColor: 'rgba(17, 24, 39, 0.12)',
      borderAlpha: 0.85,
      refraction: 0.8,
      dispersion: 0.12,
      shadow: 0.45,
      dark: {
        tint: 0.52,
        tintColor: 'rgba(24, 27, 36, 0.88)',
        borderColor: 'rgba(255, 255, 255, 0.18)',
        borderAlpha: 0.8,
      },
    },
  },
}

/**
 * 解析查询参数里的 ?intro=1 / ?intro=0 覆盖指令。
 */
export function parseIntroQueryOverride(search?: string): 'force' | 'skip' | null {
  if (!search) return null
  try {
    const params = new URLSearchParams(search.startsWith('?') ? search : `?${search}`)
    const value = params.get('intro')
    if (value === '1' || value === 'true' || value === 'force') return 'force'
    if (value === '0' || value === 'false' || value === 'skip') return 'skip'
  } catch {
    return null
  }
  return null
}

/**
 * 决定首屏是否自动弹出全屏液态玻璃开场幕布：
 * 1. prefers-reduced-motion: reduce 强制跳过（零阻塞，尊重无障碍偏好）；
 * 2. 查询参数 ?intro=0 跳过，?intro=1 强制展示（仍受 reducedMotion 保护）；
 * 3. 每个浏览器会话仅自动展示一次（依赖 sessionStorage）。
 */
export function shouldAutoShowIntro({ storage, reducedMotion, search }: IntroPolicyInput): boolean {
  if (reducedMotion) return false
  const override = parseIntroQueryOverride(search)
  if (override === 'skip') return false
  if (override === 'force') return true
  if (!storage) return true
  try {
    return storage.getItem(INTRO_SESSION_KEY) !== '1'
  } catch {
    return true
  }
}

export function markIntroSeen(storage?: Pick<StorageLike, 'setItem'> | null): void {
  if (!storage) return
  try {
    storage.setItem(INTRO_SESSION_KEY, '1')
  } catch {
    // 忽略隐私浏览或存储配额异常
  }
}

export function clearIntroSeen(storage?: Pick<StorageLike, 'removeItem'> | null): void {
  if (!storage?.removeItem) return
  try {
    storage.removeItem(INTRO_SESSION_KEY)
  } catch {
    // 忽略存储异常
  }
}

/**
 * 判定当前环境液态玻璃渲染能力与降级策略。
 */
export function resolveGlassCapability({
  hasWebGL2,
  reducedMotion,
  disabled = false,
}: GlassCapabilityInput): GlassCapability {
  if (disabled || !hasWebGL2 || reducedMotion) {
    return {
      mode: 'css-fallback',
      animate: !reducedMotion && !disabled,
      allowSweep: false,
    }
  }
  return {
    mode: 'webgl2',
    animate: true,
    allowSweep: true,
  }
}

/**
 * 返回炽焰光波扫屏转场参数（右滑完成蓄力后爆发 / 跳过按钮瞬时轻快揭开）。
 */
export function resolveIntroSweepConfig(trigger: 'slide' | 'skip') {
  if (trigger === 'skip') {
    return {
      from: 'center' as const,
      colors: FLAME_SWEEP_COLORS,
      tune: {
        gather: 0,
        snap: 0,
        beat: 0,
        edge: 24,
        tones: 0.22,
        linger: 0.25,
        sink: 0,
        wave: {
          anticipation: 0,
          travel: 0.72,
          linger: -0.1,
          rimFade: 0.42,
          hairlineLinger: 0.1,
          hairlineFade: 0.35,
          particleLife: 0.62,
          strength: 0.82,
          rimStrength: 0.64,
          aberration: 0.65,
        },
      },
    }
  }
  return {
    from: 'center' as const,
    colors: FLAME_SWEEP_COLORS,
    tune: {
      gather: 240,
      snap: 200,
      beat: 150,
      edge: 30,
      tones: 0.25,
      linger: 0.35,
      sink: 1,
      wave: {
        anticipation: 0.08,
        travel: 1.15,
        linger: -0.15,
        rimFade: 0.72,
        hairlineLinger: 0.18,
        hairlineFade: 0.65,
        particleLife: 1.05,
        strength: 0.92,
        rimStrength: 0.78,
        aberration: 0.72,
      },
    },
  }
}

function parseBoolAttr(value: string | undefined, fallback: boolean): boolean {
  if (value === undefined) return fallback
  if (value === '' || value === 'true' || value === '1') return true
  if (value === 'false' || value === '0') return false
  return fallback
}

function parseNumAttr(value: string | undefined, fallback: number): number {
  if (value === undefined || value === '') return fallback
  const n = Number(value)
  return Number.isFinite(n) ? n : fallback
}

/**
 * 解析 data-glass-* 宿主属性并叠加预设配置。
 */
export function parseHostGlassOptions(dataset: Record<string, string | undefined>): GlassHostConfig {
  const presetName = dataset.glassPreset as GlassPresetName | undefined
  const base: GlassHostConfig =
    presetName && presetName in GLASS_SURFACE_PRESETS
      ? {
          ...GLASS_SURFACE_PRESETS[presetName],
          optics: GLASS_SURFACE_PRESETS[presetName].optics
            ? {
                ...GLASS_SURFACE_PRESETS[presetName].optics,
                dark: GLASS_SURFACE_PRESETS[presetName].optics?.dark
                  ? { ...GLASS_SURFACE_PRESETS[presetName].optics?.dark }
                  : undefined,
              }
            : undefined,
        }
      : {
          material: 'clear',
          tint: 0.56,
          blur: 10,
          swell: true,
          pull: false,
          live: false,
        }

  const material: GlassMaterial =
    dataset.glassMaterial === 'tinted'
      ? 'tinted'
      : dataset.glassMaterial === 'clear'
        ? 'clear'
        : base.material

  return {
    material,
    tint: parseNumAttr(dataset.glassTint, base.tint),
    blur: parseNumAttr(dataset.glassBlur, base.blur),
    swell: parseBoolAttr(dataset.glassSwell, base.swell),
    pull: parseBoolAttr(dataset.glassPull, base.pull),
    live: parseBoolAttr(dataset.glassLive, base.live),
    optics: base.optics,
  }
}

export interface IntroGlobalKeyInput {
  key: string
  repeat: boolean
  isOpen: boolean
  closing: boolean
  targetIsSkip: boolean
  targetInsideSlide: boolean
}

export type IntroGlobalKeyAction = 'ignore' | 'skip' | 'confirm'

/**
 * 官网开场幕布全局键盘快捷键判定：统一拦截按键连发（repeat），
 * 防止按住 Enter 点击「重播开场」后在同一次按键持续期间瞬间误确认关闭开场。
 */
export function resolveIntroGlobalKeyAction(input: IntroGlobalKeyInput): IntroGlobalKeyAction {
  if (!input.isOpen || input.closing || input.repeat) return 'ignore'
  if (input.key === 'Escape') return 'skip'
  if (input.key === 'Enter') {
    if (input.targetIsSkip || input.targetInsideSlide) return 'ignore'
    return 'confirm'
  }
  return 'ignore'
}
