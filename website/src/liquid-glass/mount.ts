// Zero-framework native DOM/TS Liquid Glass mount layer.
// Adapted from GlassLayer in bilalgursen/liquid-glass without React dependency.
// MIT — https://github.com/bilalgursen/liquid-glass

import { drawAround, drawDom } from './dom-snapshot.ts'
import {
  DESIGN_HEIGHT,
  PULL,
  SPRINGS,
  TEMPO_CSS,
  clamp,
  cohesionSoftness,
  getGlassEngine,
  lerp,
  mixRgb,
  rgbCss,
  stepSpring,
  surfaceColorOf,
  type GlassView,
  type Rgb,
  type Spring,
} from './engine.ts'
import {
  parseHostGlassOptions,
  resolveGlassCapability,
  type GlassMaterial,
  type GlassOpticsConfig,
} from './presets.ts'

export interface GlassSurfaceOptions {
  material?: GlassMaterial
  tint?: number
  blur?: number
  backdrop?: string
  live?: boolean
  except?: string
  trigger?: string
  disabled?: boolean
  swell?: boolean
  pull?: boolean
  restHeight?: number
  optics?: GlassOpticsConfig
}

export interface GlassSurfaceHandle {
  mode: 'webgl2' | 'css-fallback'
  host: HTMLElement
  refresh(): void
  pulse(holdSeconds?: number): void
  destroy(): void
}

export interface GlassRegistry {
  mode: 'webgl2' | 'css-fallback'
  handles: GlassSurfaceHandle[]
  refreshAll(): void
  destroyAll(): void
}

const PRESS_SCALE = 1.075
const HOVER_SCALE = 1.035
const HOVER_GROW = 0.075
const MAX_GROW_PX = 6
const PULSE_DEFAULT = 0.16
const PULSE_KICK = { x: 24, y: 20 }
const SETTLE = { after: 120, apart: 50 }

let settleFrom = 0
let movedAt = 0

function whenSettled(hold: (timer: number) => void, take: () => void): void {
  const settle = () => {
    const wait = Math.max(settleFrom, movedAt + SETTLE.after) - performance.now()
    if (wait > 0) {
      hold(window.setTimeout(settle, wait))
      return
    }
    settleFrom = performance.now() + SETTLE.apart
    hold(0)
    take()
  }
  hold(window.setTimeout(settle, SETTLE.after))
}

const GLASS_STYLE_ID = 'flame-liquid-glass-styles'

export const NATIVE_GLASS_CSS = `
${TEMPO_CSS}
:where([data-glass-host]) {
  position: relative;
  isolation: isolate;
  -webkit-tap-highlight-color: transparent;
}
[data-glass-host][data-glass-ready] {
  background: transparent !important;
  border-color: transparent !important;
  box-shadow: none !important;
  -webkit-backdrop-filter: none !important;
  backdrop-filter: none !important;
}
[data-glass-host] > [data-glass-canvas] {
  position: absolute;
  z-index: -1;
  max-width: none;
  pointer-events: none;
  width: 0;
  height: 0;
}
@keyframes glass-spin {
  to { transform: rotate(1turn); }
}
[data-glass-spin] {
  animation: glass-spin 0.8s linear infinite;
}
@keyframes glass-breathe {
  50% { opacity: 0.35; }
}
@media (prefers-reduced-motion: reduce) {
  [data-glass-spin] {
    animation: glass-breathe 1.6s ease-in-out infinite;
  }
}
`

export function ensureLiquidGlassStyles(): void {
  if (typeof document === 'undefined') return
  if (document.getElementById(GLASS_STYLE_ID)) return
  const style = document.createElement('style')
  style.id = GLASS_STYLE_ID
  style.textContent = NATIVE_GLASS_CSS
  document.head.appendChild(style)
}

/**
 * 为任意 DOM 元素挂载原版 WebGL2 液态玻璃表面层。
 * 无 WebGL2、上下文丢失或 prefers-reduced-motion 自动优雅保持 CSS 回退样式。
 */
export function mountGlassSurface(
  host: HTMLElement,
  options: GlassSurfaceOptions = {},
): GlassSurfaceHandle {
  ensureLiquidGlassStyles()

  const reduced = window.matchMedia('(prefers-reduced-motion: reduce)')
  const engine = options.disabled ? null : getGlassEngine()
  const capability = resolveGlassCapability({
    hasWebGL2: engine !== null,
    reducedMotion: reduced.matches,
    disabled: options.disabled,
  })

  if (capability.mode !== 'webgl2' || !engine) {
    return {
      mode: 'css-fallback',
      host,
      refresh() {},
      pulse() {},
      destroy() {},
    }
  }

  const material = options.material ?? 'clear'
  const clear = material === 'clear'
  const swell = options.swell ?? true
  const pull = (options.pull ?? true) && swell
  const live = options.live ?? false
  const tint = options.tint ?? 0.56
  const blur = options.blur ?? 0
  const optics = options.optics

  const canvas = document.createElement('canvas')
  canvas.setAttribute('aria-hidden', 'true')
  canvas.setAttribute('data-glass-canvas', '')
  host.insertBefore(canvas, host.firstChild)

  const ctx = canvas.getContext('2d')
  if (!ctx) {
    canvas.remove()
    return {
      mode: 'css-fallback',
      host,
      refresh() {},
      pulse() {},
      destroy() {},
    }
  }

  let destroyed = false
  let w = 0
  let h = 0
  let corner: number | null = null
  let corners: [number, number, number, number] | null = null
  let surface: Rgb = [1, 1, 1]
  let color: [Rgb, Rgb] = [
    [1, 1, 1],
    [1, 1, 1],
  ]
  let border: [Rgb, Rgb] | null = null
  let borderAlpha = 1
  let outline: { color: Rgb; alpha: number } | null = null
  let darkGlass = false
  let colorT = 1
  let unpaintable = false
  let sampled = false
  let pressed = false
  let hovered = false
  let ready = false
  let settle = 0
  let unstretched = ''
  let unstretchedAt = ''

  const page = {
    canvas: document.createElement('canvas'),
    ctx: null as CanvasRenderingContext2D | null,
    key: '',
    at: 0,
    stale: true,
    fill: '',
    size: '',
    lx: 0,
    ly: 0,
    sx: 0,
    sy: 0,
    pinned: [] as Element[],
    painted: [] as Element[],
    pins: [] as { left: number; top: number; right: number; bottom: number }[],
    rigid: false,
    read: '',
    scrolled: false,
    timer: 0,
    near: undefined as Element[] | undefined,
  }

  const press: Spring = { x: 0, v: 0 }
  const growX: Spring = { x: 0, v: 0 }
  const growY: Spring = { x: 0, v: 0 }
  const scale: Spring = { x: 1, v: 0 }

  const maxScale = () => 1 + (2 * MAX_GROW_PX) / Math.max(w, 1)

  const view: GlassView = {
    canvas,
    ctx,
    dirty: true,
    visible: false,
    button: swell,
    pull,
    grow: 1,
    step: (dt, still) => {
      if (destroyed) return false
      if (still || reduced.matches) {
        press.x = growX.x = growY.x = press.v = growX.v = growY.v = 0
        settle = 0
        scale.x = 1
        view.grow = 1
        if (colorT !== 1) view.dirty = true
        colorT = 1
        return false
      }
      const greeting = settle > 0
      settle = Math.max(0, settle - dt)
      const hov = hovered || greeting ? 1 : 0
      const down = pressed || (swell && view.held === true) || greeting
      const target = down ? Math.min(PRESS_SCALE, maxScale()) : hov ? Math.min(HOVER_SCALE, maxScale()) : 1
      const a = stepSpring(press, down ? 1 : 0, SPRINGS.press, dt)
      const b = stepSpring(growX, hov, SPRINGS.hoverX, dt)
      const c = stepSpring(growY, hov, SPRINGS.hoverY, dt)
      const d = stepSpring(scale, target, SPRINGS.press, dt)
      view.grow = scale.x
      const fading = 1 - colorT > 0.004
      colorT = fading ? colorT + (1 - colorT) * Math.min(1, dt * 14) : 1
      return a || b || c || d || greeting || fading || (clear && live && view.visible)
    },
    lens: (refresh) => {
      if (destroyed || reduced.matches) return null
      if (refresh) {
        w = host.offsetWidth
        h = host.offsetHeight
        const style = getComputedStyle(host)
        const pxOf = (rounding: string) =>
          rounding.endsWith('%') ? (Math.min(w, h) * parseFloat(rounding)) / 100 : parseFloat(rounding) || 0
        const px = pxOf(style.borderTopLeftRadius)
        corner = px >= Math.min(w, h) / 2 - 0.5 ? null : px
        const four: [number, number, number, number] = [
          px,
          pxOf(style.borderTopRightRadius),
          pxOf(style.borderBottomRightRadius),
          pxOf(style.borderBottomLeftRadius),
        ]
        corners = corner !== null && four.some((r) => Math.abs(r - px) > 0.01) ? four : null

        const s = engine.resolveColor(surfaceColorOf(host.parentElement))
        surface = [s[0], s[1], s[2]]

        if (clear) {
          const o = optics
          const luminance = 0.2126 * surface[0] + 0.7152 * surface[1] + 0.0722 * surface[2]
          const isDarkPage = document.documentElement.dataset.theme === 'dark' || luminance <= 0.5
          const custom =
            getComputedStyle(host).getPropertyValue('--glass-tint').trim() ||
            (isDarkPage ? (o?.dark?.tintColor ?? o?.tintColor ?? '') : (o?.tintColor ?? ''))
          const t = custom ? engine.resolveColor(custom) : null
          const tc: Rgb = t ? [t[0], t[1], t[2]] : isDarkPage ? [0.07, 0.08, 0.1] : [0.99, 0.98, 0.97]
          const tone = 0.2126 * tc[0] + 0.7152 * tc[1] + 0.0722 * tc[2] > 0.5 ? 'light' : 'dark'
          if (host.dataset.glassTone !== tone) host.dataset.glassTone = tone
          darkGlass = tone === 'dark'
          color = [tc, tc]
          const line = darkGlass ? { ...o, ...o?.dark } : o
          const bc = line?.borderColor && (line.borderAlpha ?? 0) > 0 ? engine.resolveColor(line.borderColor) : null
          border = bc ? [[bc[0], bc[1], bc[2]], [bc[0], bc[1], bc[2]]] : null
          borderAlpha = bc ? clamp((line?.borderAlpha ?? 0) * bc[3]) : 1
          const oc = (line?.outlineAlpha ?? 0) > 0 ? engine.resolveColor(line?.outlineColor || '#000000') : null
          outline = oc ? { color: [oc[0], oc[1], oc[2]], alpha: clamp((line?.outlineAlpha ?? 0) * oc[3]) } : null
          colorT = 1
          sampled = true
          unpaintable = false
        } else {
          const had = 'glassReady' in host.dataset
          const transition = host.style.transition
          host.style.transition = 'none'
          if (had) delete host.dataset.glassReady
          const st = getComputedStyle(host)
          const fill = engine.resolveColor(st.backgroundColor)
          const bw = st.borderTopStyle === 'solid' ? parseFloat(st.borderTopWidth) || 0 : 0
          const bc = engine.resolveColor(st.borderTopColor)
          const cannot = st.backgroundImage !== 'none' || (st.borderTopStyle !== 'solid' && st.borderTopStyle !== 'none')
          if (had) {
            host.dataset.glassReady = ''
            void getComputedStyle(host).backgroundColor
          }
          host.style.transition = transition
          const next = mixRgb(surface, [fill[0], fill[1], fill[2]], fill[3])
          const nextBorder: Rgb | null =
            bw > 0 && bc[3] > 0.02 ? mixRgb(next, [bc[0], bc[1], bc[2]], bc[3]) : null
          unpaintable = cannot || (fill[3] < 0.02 && !nextBorder)
          const now = sampled ? mixRgb(color[0], color[1], colorT) : next
          const nowBorder = sampled && border ? mixRgb(border[0], border[1], colorT) : (nextBorder ?? next)
          const changed =
            sampled &&
            (now.some((v, i) => Math.abs(v - next[i]) > 0.004) || Boolean(border) !== Boolean(nextBorder))
          color = [now, next]
          border = nextBorder ? [nowBorder, nextBorder] : null
          colorT = changed ? 0 : 1
          sampled = true
          if (changed) engine.wake()
        }
      }

      if (w < 2 || h < 2) return null
      if (unpaintable) {
        if (ready) {
          ready = false
          delete host.dataset.glassReady
        }
        return null
      }

      const p = clamp(press.x, -0.12, 1.15)
      const s = Math.max(0.5, scale.x)
      const k = lerp(1, Math.min(PRESS_SCALE, maxScale()), p) / s
      const grow = (h * HOVER_GROW) / s
      const sh = Math.max(1, options.restHeight ?? h)
      const hy = (h / 2) * k + grow * growY.x
      const reach = (w / 2) * k + grow * growX.x
      const px = view.pulled?.sx ?? 1
      const py = view.pulled?.sy ?? 1
      const most = px === 1 && py === 1 ? 0 : Math.max(w, h) <= PULL.smallUntil ? PULL.smallStretchMax : PULL.stretchMax
      const melt = swell ? Math.ceil(cohesionSoftness(h) / 4) + 3 : 0
      const o = optics
      const cast = (o?.shadow ?? 1) > 0
      const softly = (swell ? 34 : 34 * 0.6) * Math.max(0.05, o?.shadowSoftness ?? 1) * 1.5
      const below = ((swell ? 22 : 22 * 0.5) * Math.max(0, o?.shadowOffset ?? 1) * 1.6 + softly) / DESIGN_HEIGHT
      const beside = cast && (o?.shadowSoftness ?? 1) > 1 ? Math.ceil((sh * softly) / DESIGN_HEIGHT) + 8 : 0
      const bevelWidth =
        o?.bendMode !== 'bezel'
          ? 0
          : o.bendDepth === undefined
            ? Math.min(0.3 * Math.min(w, h), 36)
            : (clamp(o.bendDepth) * Math.min(w, h)) / 2
      const bezel =
        bevelWidth > 0
          ? {
              depth: bevelWidth,
              bend: (o?.refraction ?? 2) * 0.5 * bevelWidth,
              zoom: o?.zoom,
              split: 0.2 * Math.max(0, o?.dispersion ?? 0.6),
              shine: o?.rimShine,
            }
          : undefined
      const outward = bezel && bezel.bend < 0 ? Math.ceil(-bezel.bend) + 2 : 0
      const besideFor = (stretch: number) => Math.max(8, Math.ceil(reach * (1 + stretch) - w / 2 + 2), melt, beside, outward)
      const aboveFor = (stretch: number) => Math.max(10, Math.ceil(hy * (1 + stretch) - h / 2 + 2), melt, Math.ceil(beside / 3), outward)
      const padX = besideFor(most)
      const padTop = aboveFor(most)
      const padBottom = Math.max(
        !cast ? padTop : Math.round(sh * Math.max(0.8, below + 0.08) + 4) + (beside ? 8 : 0),
        outward,
      )
      const pullRoom = most ? { x: padX - besideFor(0), top: padTop - aboveFor(0) } : undefined

      const origin = `${padX + w / 2}px ${padTop + h / 2}px`
      const undo = px === 1 && py === 1 ? '' : `${(1 / px).toFixed(6)} ${(1 / py).toFixed(6)}`
      if (undo !== unstretched || (undo && origin !== unstretchedAt)) {
        canvas.style.transformOrigin = unstretchedAt = origin
        canvas.style.scale = unstretched = undo
      }

      const rect = host.getBoundingClientRect()
      const pc = clamp(press.x)
      const unit = sh / DESIGN_HEIGHT
      const bevel = lerp(DESIGN_HEIGHT * 0.42, 62, pc)
      const radius = corner === null ? 999 : corner * (hy / (h / 2))
      const each = corners ? (corners.map((r) => r * (hy / (h / 2))) as [number, number, number, number]) : undefined
      const strength = Math.max(clamp(o?.light ?? 1, 0, 3), 1e-4)

      return {
        left: -padX - host.clientLeft,
        top: -padTop - host.clientTop,
        width: w + 2 * padX,
        height: h + padTop + padBottom,
        room: pullRoom,
        unit,
        cx: padX + w / 2,
        cy: padTop + h / 2,
        hx: ((w / 2) * k + grow * growX.x) * px,
        hy: hy * py,
        radius,
        corners: each,
        bodyX: 0,
        bevel: (corner === null ? bevel : Math.min(bevel, (radius / unit) * 1.2)) * Math.max(0.05, o?.bevel ?? 1),
        band: corner === null ? undefined : bevel * 0.35 * Math.max(0.05, o?.bendDepth ?? 1),
        shadow: (0.12 * lerp(0.55, 1, pc) * Math.max(0, o?.shadow ?? 1)) / strength,
        shadowSoftness: 34 * lerp(0.6, 1, pc) * Math.max(0.05, o?.shadowSoftness ?? 1),
        shadowOffset: 22 * lerp(0.5, 1, pc) * Math.max(0, o?.shadowOffset ?? 1),
        shadowFlush: o?.shadowFlush,
        strength,
        tune: o && {
          rim: o.rim,
          rimWidth: o.rimWidth,
          fresnel: o.fresnel,
          inner: o.inner,
          reflection: o.reflection,
          caustic: o.caustic,
          mirror: o.mirror,
          bendCurve: o.bendCurve,
          bendDepth: o.bendDepth,
          saturation: o.saturation,
          frostEdge: o.frostEdge,
        },
        color: mixRgb(color[0], color[1], colorT),
        border: border ? mixRgb(border[0], border[1], colorT) : undefined,
        borderAlpha: clear ? borderAlpha : undefined,
        borderWidth: clear ? o?.borderWidth : undefined,
        outline: clear && outline ? { ...outline, width: Math.max(0, o?.outlineWidth ?? 1) } : undefined,
        surface,
        edgeClear: 0.2,
        cursorLight: o?.cursorLight ?? true,
        pointerLight: true,
        reflection: !clear
          ? undefined
          : {
              height: sh,
              live,
              paint: (around, reachPx) => {
                const r = host.getBoundingClientRect()
                const box = {
                  left: r.left + (r.width - w) / 2 - padX,
                  top: r.top + (r.height - h) / 2 - padTop,
                  width: w + 2 * padX,
                  height: h + padTop + padBottom,
                }
                drawAround(around, (options.backdrop ? host.closest(options.backdrop) : null) ?? document.body, box, reachPx, {
                  skip: (el) =>
                    el === host ||
                    el.hasAttribute('data-glass-skip') ||
                    (Boolean(options.except) && el.matches(options.except!)),
                  onStale: dirty,
                })
              },
            },
        refraction: clear
          ? {
              paint: (back) => {
                back.translate(padX, padTop)
                const fill = rgbCss(surface)
                const recoloured = fill !== page.fill
                page.fill = fill
                back.fillStyle = fill
                back.fillRect(-padX, -padTop, w + 2 * padX, h + padTop + padBottom)
                const root = (options.backdrop ? host.closest(options.backdrop) : null) ?? document.body
                const r = host.getBoundingClientRect()
                const lx = r.left + (r.width - w) / 2
                const ly = r.top + (r.height - h) / 2
                const targetCanvas = back.canvas
                const key = `${targetCanvas.width}:${targetCanvas.height}:${Math.round(lx * 2)}:${Math.round(ly * 2)}:${Math.round(window.scrollX)}:${Math.round(window.scrollY)}`
                const now = performance.now()
                if (!page.ctx) page.ctx = page.canvas.getContext('2d')
                const region = { left: lx - padX, top: ly - padTop, right: lx + w + padX, bottom: ly + h + padBottom }
                const dx = lx - page.lx + window.scrollX - page.sx
                const dy = ly - page.ly + window.scrollY - page.sy
                const touching = page.pinned.filter((el) => {
                  const b = el.getBoundingClientRect()
                  return (
                    b.width > 0 &&
                    b.height > 0 &&
                    b.right > region.left &&
                    b.left < region.right &&
                    b.bottom > region.top &&
                    b.top < region.bottom
                  )
                })
                const still =
                  window.scrollX === page.sx && window.scrollY === page.sy
                    ? touching.every((el) => page.painted.includes(el))
                    : page.rigid &&
                      !touching.length &&
                      !page.pins.some(
                        (b) => b.right > dx - padX && b.left < dx + w + padX && b.bottom > dy - padTop && b.top < dy + h + padBottom,
                      )
                const rides = !live && still && page.size === `${targetCanvas.width}:${targetCanvas.height}` && Math.abs(dx) < 0.05 && Math.abs(dy) < 0.05
                const at = back.getTransform()
                const moved = key !== page.key
                const byScroll = page.scrolled
                page.scrolled = false
                if (page.near !== view.near) {
                  page.near = view.near
                  page.stale = true
                }
                const aged = now - page.at > (live ? 16 : 120)
                const carried = rides && byScroll
                const again = Boolean(page.ctx) && (page.stale || (moved && !rides) || (aged && !carried))
                window.clearTimeout(page.timer)
                page.timer = 0
                if (page.ctx && again) {
                  page.stale = false
                  page.key = key
                  page.at = now
                  page.size = `${targetCanvas.width}:${targetCanvas.height}`
                  page.lx = lx
                  page.ly = ly
                  page.sx = window.scrollX
                  page.sy = window.scrollY
                  if (page.canvas.width !== targetCanvas.width || page.canvas.height !== targetCanvas.height) {
                    page.canvas.width = targetCanvas.width
                    page.canvas.height = targetCanvas.height
                  }
                  const pc2 = page.ctx
                  pc2.setTransform(1, 0, 0, 1, 0, 0)
                  pc2.clearRect(0, 0, page.canvas.width, page.canvas.height)
                  pc2.setTransform(at.a, at.b, at.c, at.d, at.e, at.f)
                  const found = { pinned: [] as Element[], touched: false, loose: false }
                  drawDom(pc2, root, {
                    origin: { left: lx, top: ly },
                    region,
                    pinnedIn: region,
                    skip: (el) =>
                      el === host ||
                      el.hasAttribute('data-glass-skip') ||
                      Boolean(view.near?.includes(el)) ||
                      (Boolean(options.except) && el.matches(options.except!)),
                    onStale: () => {
                      page.stale = true
                      view.dirty = true
                      engine.wake()
                    },
                    found,
                  })
                  page.pinned = found.pinned
                  page.rigid = !found.loose
                  page.painted = []
                  page.pins = []
                  for (const el of found.touched ? found.pinned : []) {
                    const b = el.getBoundingClientRect()
                    if (
                      !(
                        b.width > 0 &&
                        b.height > 0 &&
                        b.right > region.left &&
                        b.left < region.right &&
                        b.bottom > region.top &&
                        b.top < region.bottom
                      )
                    ) {
                      continue
                    }
                    page.painted.push(el)
                    page.pins.push({ left: b.left - lx, top: b.top - ly, right: b.right - lx, bottom: b.bottom - ly })
                  }
                }
                back.save()
                back.setTransform(1, 0, 0, 1, 0, 0)
                back.drawImage(page.canvas, 0, 0)
                back.restore()
                if (carried && aged && !again) {
                  whenSettled(
                    (timer) => (page.timer = timer),
                    () => {
                      page.stale = true
                      view.repaint = true
                      engine.wake()
                    },
                  )
                }
                const read = `${targetCanvas.width}:${targetCanvas.height}`
                const shifted = read !== page.read
                page.read = read
                if (shifted) movedAt = now
                return again || recoloured || shifted
              },
              refract: lerp(44, 37, pc) * Math.max(0, o?.refraction ?? 1),
              magnify: Math.max(0, o?.magnify ?? 0),
              dispersion: Math.max(0, o?.dispersion ?? 0.12),
              blurCenter: Math.max(0, o?.clearBlur ?? 0.35),
              blurEdge: Math.max(0, o?.clearBlurEdge ?? 2.2),
              frost: clamp(darkGlass ? (o?.dark?.tint ?? tint) : tint),
              blur,
              blurMix: o?.frostMix,
              radial: o?.bendMode === 'radial' ? 0.065 * Math.max(0, o?.refraction ?? 1) : undefined,
              bezel,
            }
          : undefined,
        screenX: rect.left + rect.width / 2,
        screenY: rect.top + rect.height / 2,
        scale: rect.width / Math.max(w * px, 1e-3),
      }
    },
    drawn: () => {
      if (ready || destroyed) return
      ready = true
      host.dataset.glassReady = ''
    },
    lost: () => {
      ready = false
      delete host.dataset.glassReady
      view.grow = 1
    },
  }

  const isDisabled = () => host.matches(":disabled, [aria-disabled='true']")
  const dirty = () => {
    if (destroyed) return
    page.stale = true
    view.dirty = true
    engine.wake()
  }

  const onDown = () => {
    if (!swell || isDisabled()) return
    pressed = true
    engine.wake()
  }
  const onUp = () => {
    pressed = false
    engine.wake()
  }
  const onEnter = (e: PointerEvent) => {
    if (!swell || e.pointerType !== 'mouse' || isDisabled()) return
    hovered = true
    dirty()
  }
  const onLeave = () => {
    pressed = false
    hovered = false
    dirty()
  }

  const target: HTMLElement = (options.trigger ? host.closest<HTMLElement>(options.trigger) : null) ?? host
  if (target !== host) view.pressArea = target
  target.addEventListener('pointerdown', onDown)
  target.addEventListener('pointerup', onUp)
  target.addEventListener('pointercancel', onUp)
  target.addEventListener('pointerenter', onEnter)
  target.addEventListener('pointerleave', onLeave)

  const io = new IntersectionObserver(([entry]) => {
    view.visible = entry.isIntersecting
    dirty()
  })
  io.observe(host)

  const ro = new ResizeObserver(dirty)
  ro.observe(host)
  host.addEventListener('glass-measure', dirty)

  const mo = new MutationObserver(dirty)
  mo.observe(host, {
    childList: false,
    attributes: true,
    attributeFilter: ['class', 'disabled', 'aria-pressed', 'aria-checked', 'aria-selected', 'aria-expanded', 'data-state'],
  })

  const onScroll = (e: Event) => {
    const box = e.target instanceof Element ? e.target : null
    if (!box) page.scrolled = true
    else if (box.contains(host)) page.stale = true
    else {
      const a = box.getBoundingClientRect()
      const b = canvas.getBoundingClientRect()
      if (!(a.right > b.left && a.left < b.right && a.bottom > b.top && a.top < b.bottom)) return
    }
    view.repaint = true
    engine.wake()
  }
  if (clear) window.addEventListener('scroll', onScroll, { passive: true, capture: true })

  const onReducedChange = () => {
    if (reduced.matches) {
      ready = false
      delete host.dataset.glassReady
      ctx.clearRect(0, 0, canvas.width, canvas.height)
    } else {
      dirty()
    }
  }
  reduced.addEventListener?.('change', onReducedChange)

  engine.add(view)

  return {
    mode: 'webgl2',
    host,
    refresh() {
      dirty()
    },
    pulse(holdSeconds = PULSE_DEFAULT) {
      if (destroyed || !swell || isDisabled() || reduced.matches) return
      if (hovered) {
        growX.v += PULSE_KICK.x
        growY.v += PULSE_KICK.y
      }
      settle = Math.max(0, holdSeconds)
      engine.light(view)
      dirty()
    },
    destroy() {
      if (destroyed) return
      destroyed = true
      engine.remove(view)
      window.clearTimeout(page.timer)
      ctx.clearRect(0, 0, canvas.width, canvas.height)
      canvas.remove()
      io.disconnect()
      ro.disconnect()
      mo.disconnect()
      host.removeEventListener('glass-measure', dirty)
      window.removeEventListener('scroll', onScroll, { capture: true })
      reduced.removeEventListener?.('change', onReducedChange)
      target.removeEventListener('pointerdown', onDown)
      target.removeEventListener('pointerup', onUp)
      target.removeEventListener('pointercancel', onUp)
      target.removeEventListener('pointerenter', onEnter)
      target.removeEventListener('pointerleave', onLeave)
      delete host.dataset.glassReady
      delete host.dataset.glassTone
    },
  }
}

/**
 * 批量扫描并挂载容器内的 [data-glass-host] 元素（跳过由专用透镜/滑块组件管理的宿主）。
 */
export function mountAllGlassHosts(root: ParentNode = document): GlassRegistry {
  ensureLiquidGlassStyles()
  const hosts = [...root.querySelectorAll<HTMLElement>('[data-glass-host]')].filter(
    (el) => !el.hasAttribute('data-glass-lens-host') && !el.hasAttribute('data-glass-slider'),
  )
  const handles = hosts.map((host) => {
    const parsed = parseHostGlassOptions(host.dataset)
    return mountGlassSurface(host, {
      ...parsed,
      backdrop: host.dataset.glassBackdrop,
      except: host.dataset.glassExcept,
      trigger: host.dataset.glassTrigger,
    })
  })
  const hasWebGL = handles.some((h) => h.mode === 'webgl2')
  return {
    mode: hasWebGL ? 'webgl2' : 'css-fallback',
    handles,
    refreshAll() {
      for (const h of handles) h.refresh()
    },
    destroyAll() {
      for (const h of handles) h.destroy()
    },
  }
}
