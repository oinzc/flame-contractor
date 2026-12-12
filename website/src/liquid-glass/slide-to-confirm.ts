// Zero-framework native DOM/TS Liquid Glass Slide-to-Confirm.
// Adapted from GlassSlideToConfirm in bilalgursen/liquid-glass without React dependency.
// MIT — https://github.com/bilalgursen/liquid-glass

import { drawAround, drawDom } from './dom-snapshot.ts'
import {
  SPRINGS,
  clamp,
  getGlassEngine,
  lerp,
  mixRgb,
  smooth,
  stepSpring,
  surfaceColorOf,
  type GlassView,
  type Rgb,
  type Spring,
} from './engine.ts'
import { ensureLiquidGlassStyles } from './mount.ts'

export type GlassSlideState = 'idle' | 'pending' | 'success'

export interface GlassSlideToConfirmOptions {
  label: string
  pendingLabel?: string
  successLabel?: string
  threshold?: number
  hint?: boolean
  shimmer?: boolean
  fill?: boolean
  mirror?: boolean
  onConfirm: () => unknown
  onProgress?: (progress: number) => void
}

export interface GlassSlideHandle {
  mode: 'webgl2' | 'css-fallback'
  slider: HTMLElement
  getState(): GlassSlideState
  confirmProgrammatically(): void
  reset(): void
  destroy(): void
}

const OPTION_UNITS = 80
const FLICK = { speed: 0.55, from: 0.45, window: 80 }
const OPTICS = (OPTION_UNITS * 1.35) / 120
const SWELL = 0.12
const STRETCH_W = 0.2
const STRETCH_H = 0.12
const TAIL = { omega: 17, zeta: 0.8 }
const NECK_SLOPE = 0.2
const NECK_PINCH = 0.74
const BULGE = 0.043
const BULGE_REACH = 1.35
const BULGE_SPEED = 0.8
const MEMBRANE = { omega: 24, zeta: 0.32 }
const RUBBER_TRACK = 0.78
const OVERFLOW = 16
const WALL_GIVE = 0.75
const SQUASH_RATE = 1.15
const SQUASH = 0.2
const SQUASH_TALL = 0.6
const FILL_BULGE = 0.8
const FILL_SHOWN = 6
const REST = 'inset(8px 0 round 999px)'
const HOLD_SECONDS = 0.75
const HINT_EVERY = 3800
const SHIMMER = { seconds: 2.2, spread: 2.8, reach: 75 }
const SPIN_AT = 0.6
const SPIN = { omega: 18, zeta: 1 }
const DISSOLVE = { omega: 40, zeta: 1 }
const MORPH = { omega: 20, zeta: 1 }
const POP = 0.12
const POP_KICK_X = 29
const POP_KICK_Y = 18.7
const DRAWN = 0.99
const DRAW = { omega: 13.4, zeta: 1 }
const HOME = { omega: 22, zeta: 0.75 }

const CHEVRON = [9.5, 5.5, 16, 12, 9.5, 18.5]
const CHECK = [4.5, 12.75, 10.5, 18.75, 19.5, 5.25]

function markPath(k: number): string {
  const p = CHEVRON.map((from, i) => Number(lerp(from, CHECK[i], k).toFixed(2)))
  return `M${p[0]} ${p[1]}L${p[2]} ${p[3]}L${p[4]} ${p[5]}`
}

function buildSlideDom(root: HTMLElement, options: GlassSlideToConfirmOptions): void {
  const { label, shimmer = true } = options
  root.setAttribute('role', 'slider')
  root.setAttribute('tabindex', '0')
  root.setAttribute('aria-label', label)
  root.setAttribute('aria-valuemin', '0')
  root.setAttribute('aria-valuemax', '100')
  root.setAttribute('aria-valuenow', '0')
  root.setAttribute('aria-busy', 'false')
  root.setAttribute('data-glass-host', '')
  root.setAttribute('data-glass-slider', '')
  root.setAttribute('data-state', 'idle')
  root.classList.add('glass-slide')

  const bandWidth = Math.max(88, Math.round(2 * SHIMMER.spread * Math.max(label.length, 6) * 2.1))
  const maskStyle = `linear-gradient(90deg,#0000,#000,#0000) center / ${bandWidth}px 100% no-repeat`

  root.innerHTML = ''

  const canvas = document.createElement('canvas')
  canvas.setAttribute('aria-hidden', 'true')
  canvas.className = 'glass-slide-canvas'
  canvas.style.cssText = 'position:absolute;z-index:30;max-width:none;pointer-events:none;width:0;height:0;'
  root.appendChild(canvas)

  const track = document.createElement('span')
  track.setAttribute('aria-hidden', 'true')
  track.dataset.glassSlide = 'track'
  track.className = 'glass-slide-track'

  const bed = document.createElement('span')
  bed.dataset.glassSlide = 'bed'
  bed.className = 'glass-slide-bed'
  bed.style.clipPath = REST
  track.appendChild(bed)

  const done = document.createElement('span')
  done.dataset.glassSlide = 'done'
  done.className = 'glass-slide-done'
  track.appendChild(done)

  const status = document.createElement('span')
  status.dataset.glassSlide = 'status'
  status.className = 'glass-slide-status'
  const statusSpan = document.createElement('span')
  statusSpan.dataset.glassSlide = 'status-text'
  status.appendChild(statusSpan)
  track.appendChild(status)
  root.appendChild(track)

  const labelEl = document.createElement('span')
  labelEl.setAttribute('aria-hidden', 'true')
  labelEl.dataset.glassSlide = 'label'
  labelEl.className = 'glass-slide-label'
  if (shimmer) {
    const shimmerWrap = document.createElement('span')
    shimmerWrap.className = 'glass-slide-shimmer-wrap'
    const dim = document.createElement('span')
    dim.className = 'glass-slide-label-dim'
    dim.textContent = label
    shimmerWrap.appendChild(dim)

    const band = document.createElement('span')
    band.dataset.glassSlide = 'band'
    band.className = 'glass-slide-label-band'
    band.style.mask = maskStyle
    band.style.webkitMask = maskStyle

    const lit = document.createElement('span')
    lit.className = 'glass-slide-label-lit'
    lit.textContent = label
    band.appendChild(lit)

    shimmerWrap.appendChild(band)
    labelEl.appendChild(shimmerWrap)
  } else {
    labelEl.textContent = label
  }
  root.appendChild(labelEl)

  const fillEl = document.createElement('span')
  fillEl.setAttribute('aria-hidden', 'true')
  fillEl.dataset.glassSlide = 'fill'
  fillEl.className = 'glass-slide-fill'
  fillEl.style.clipPath = REST

  const copyEl = document.createElement('span')
  copyEl.dataset.glassSlide = 'copy'
  copyEl.className = 'glass-slide-copy'
  copyEl.textContent = label
  fillEl.appendChild(copyEl)
  root.appendChild(fillEl)

  const thumb = document.createElement('span')
  thumb.setAttribute('aria-hidden', 'true')
  thumb.dataset.glassSlide = 'thumb'
  thumb.className = 'glass-slide-thumb'

  const disc = document.createElement('span')
  disc.dataset.glassSlide = 'disc'
  disc.className = 'glass-slide-disc'
  thumb.appendChild(disc)

  const mark = document.createElement('span')
  mark.dataset.glassSlide = 'mark'
  mark.className = 'glass-slide-mark'
  mark.innerHTML = `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.25" stroke-linecap="round" stroke-linejoin="round"><path data-glass-slide="ink" d="${markPath(0)}" /></svg>`
  thumb.appendChild(mark)

  const spinner = document.createElement('span')
  spinner.dataset.glassSlide = 'spinner'
  spinner.className = 'glass-slide-stacked'
  spinner.innerHTML =
    '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round" data-glass-spin=""><path d="M21 12a9 9 0 1 1-6.22-8.56" /></svg>'
  thumb.appendChild(spinner)

  const check = document.createElement('span')
  check.dataset.glassSlide = 'check'
  check.className = 'glass-slide-stacked glass-slide-check'
  check.innerHTML = `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.35" stroke-linecap="round" stroke-linejoin="round"><path d="${markPath(1)}" /></svg>`
  thumb.appendChild(check)

  root.appendChild(thumb)

  const srStatus = document.createElement('span')
  srStatus.setAttribute('role', 'status')
  srStatus.className = 'sr-only'
  srStatus.dataset.glassSlide = 'sr-status'
  root.appendChild(srStatus)
}

/**
 * 挂载原版 WebGL2 液态玻璃右滑胶囊（兼容 pullPage 的 aria-valuenow 读取与无 WebGL2 优雅回退）。
 */
export function mountGlassSlideToConfirm(
  root: HTMLElement,
  options: GlassSlideToConfirmOptions,
): GlassSlideHandle {
  ensureLiquidGlassStyles()
  buildSlideDom(root, options)

  const canvas = root.querySelector<HTMLCanvasElement>('.glass-slide-canvas')!
  const ctx = canvas.getContext('2d')!
  const part = <T extends HTMLElement = HTMLElement>(name: string) =>
    root.querySelector<T>(`[data-glass-slide="${name}"]`)!

  const track = part('track')
  const bed = part('bed')
  const label = part('label')
  const fill = part('fill')
  const copy = part('copy')
  const status = part('status')
  const statusTextEl = part('status-text')
  const srStatus = part('sr-status')
  const thumb = part('thumb')
  const disc = part('disc')
  const done = part('done')
  const mark = part('mark')
  const spinner = part('spinner')
  const check = part('check')
  const ink = mark.querySelector<SVGPathElement>('[data-glass-slide="ink"]')
  const checkPath = check.querySelector<SVGPathElement>('path')

  const reduced = window.matchMedia('(prefers-reduced-motion: reduce)')
  let engine = reduced.matches ? null : getGlassEngine()
  const registeredEngine = engine

  const threshold = options.threshold ?? 0.86
  const showFill = options.fill ?? false
  const hint = options.hint ?? true
  const shimmers = options.shimmer ?? true
  const mirror = options.mirror ?? true

  let state: GlassSlideState = 'idle'
  let destroyed = false
  let W = 0
  let h = 0
  let d = 0
  let pad = 0
  let travel = 1
  let color: Rgb = [1, 1, 1]
  let fillColor: Rgb = [1, 0.44, 0.14]
  let surface: Rgb = [0.028, 0.031, 0.039]

  let input: 'none' | 'drag' | 'hold' | 'keys' = 'none'
  let locked = false
  let arrived = false
  let reopening = false
  let dragGoal = 0
  let grab = 0
  let finger = -1
  let trail: { x: number; t: number }[] = []
  let hold = 0
  let keyValue = 0
  let nudged = false
  let lensOn = false
  let valueNow = '0'

  const x: Spring = { x: 0, v: 0 }
  const tail: Spring = { x: 0, v: 0 }
  let stretchX = 1
  let stretchY = 1
  let shown = 0
  const swell: Spring = { x: 0, v: 0 }
  let margin = 8
  let rim = 8
  let shaped = false
  let fillVeil = ''
  let homing = false
  let bulged = false
  const press: Spring = { x: 0, v: 0 }
  const collapse: Spring = { x: 0, v: 0 }
  const spin: Spring = { x: 0, v: 0 }
  const dissolve: Spring = { x: 0, v: 0 }
  const morph: Spring = { x: 0, v: 0 }
  const swap: Spring = { x: 0, v: 0 }
  const popX: Spring = { x: 0, v: 0 }
  const popY: Spring = { x: 0, v: 0 }
  let greeted = false
  let marks = ''
  let faded = false
  let shimmering = false
  let bands: Animation[] = []

  const setState = (next: GlassSlideState) => {
    state = next
    root.dataset.state = next
    root.setAttribute('aria-busy', String(next === 'pending'))
    if (next === 'idle') root.removeAttribute('aria-disabled')
    else root.setAttribute('aria-disabled', 'true')
    const txt =
      next === 'pending'
        ? (options.pendingLabel ?? '开启中…')
        : next === 'success'
          ? (options.successLabel ?? '已开启')
          : ''
    if (txt) {
      statusTextEl.textContent = txt
      srStatus.textContent = txt
      root.setAttribute('aria-valuetext', txt)
    } else {
      root.removeAttribute('aria-valuetext')
    }
    syncShimmer()
    wake()
  }

  const syncShimmer = () => {
    const band = root.querySelector<HTMLElement>('[data-glass-slide="band"]')
    const lit = band?.firstElementChild as HTMLElement | null
    const on = Boolean(band && lit && shimmers && view.visible && !faded && !reduced.matches)
    if (on === shimmering) return
    shimmering = on
    bands.forEach((one) => one.cancel())
    bands = []
    if (!on || !band || !lit) return
    const to = `translateX(${SHIMMER.reach}%)`
    const from = `translateX(${-SHIMMER.reach}%)`
    const timing = { duration: SHIMMER.seconds * 1000, iterations: Infinity }
    bands = [band.animate({ transform: [from, to] }, timing), lit.animate({ transform: [to, from] }, timing)]
  }

  let scratch: HTMLCanvasElement | null = null
  let litPicture: HTMLCanvasElement | null = null
  let litKey = ''
  const forgetLit = () => {
    litKey = ''
  }

  const paintBand = (back: CanvasRenderingContext2D, origin: DOMRect) => {
    const band = shimmering ? root.querySelector<HTMLElement>('[data-glass-slide="band"]') : null
    const lit = band?.firstElementChild as HTMLElement | null
    if (!band || !lit) return
    const at = lit.getBoundingClientRect()
    const lane = band.getBoundingClientRect()
    const wide = Math.ceil(at.width)
    const tall = Math.ceil(at.height)
    const pen = (scratch ??= document.createElement('canvas')).getContext('2d')
    const inkCtx = (litPicture ??= document.createElement('canvas')).getContext('2d')
    if (!pen || !inkCtx || !wide || !tall) return
    const dpr = Math.min(2, window.devicePixelRatio || 1)
    scratch.width = Math.ceil(wide * dpr)
    scratch.height = Math.ceil(tall * dpr)
    const look = getComputedStyle(lit)
    const key = `${wide}|${tall}|${dpr}|${lit.textContent}|${look.color}|${look.font}|${look.letterSpacing}`
    if (key !== litKey) {
      litKey = key
      litPicture.width = scratch.width
      litPicture.height = scratch.height
      inkCtx.setTransform(dpr, 0, 0, dpr, 0, 0)
      drawDom(inkCtx, lit, { origin: at })
    }
    pen.drawImage(litPicture, 0, 0)
    pen.setTransform(dpr, 0, 0, dpr, 0, 0)
    const mid = lane.left + lane.width / 2 - at.left
    const half = SHIMMER.spread * (lit.textContent ?? '').length * 2.1
    const light = pen.createLinearGradient(mid - half, 0, mid + half, 0)
    light.addColorStop(0, 'rgba(0,0,0,0)')
    light.addColorStop(0.5, '#000')
    light.addColorStop(1, 'rgba(0,0,0,0)')
    pen.globalCompositeOperation = 'destination-in'
    pen.fillStyle = light
    pen.fillRect(0, 0, wide, tall)
    back.save()
    if (fillVeil !== 'hidden') {
      const ahead = fill.getBoundingClientRect().right - origin.left
      back.beginPath()
      back.rect(ahead, -1e4, 2e4, 2e4)
      back.clip()
    }
    back.globalAlpha = Number(label.style.opacity || 1)
    back.drawImage(scratch, at.left - origin.left, at.top - origin.top, wide, tall)
    back.restore()
  }

  const measure = () => {
    W = root.offsetWidth
    h = root.offsetHeight
    d = thumb.offsetWidth
    pad = (h - d) / 2
    travel = Math.max(1, W - h)
    margin = Math.max(0, -bed.offsetTop)
    rim = Math.max(0, pad - fill.offsetTop)
    root.style.setProperty('--glass-slide-ink', getComputedStyle(fill).color)
    copy.style.width = `${Math.max(1, W - h)}px`
    if (arrived && input === 'none') x.x = tail.x = travel
    if (engine) {
      const c = engine.resolveColor(getComputedStyle(disc).backgroundColor)
      color = [c[0], c[1], c[2]]
      const f = engine.resolveColor(getComputedStyle(done).backgroundColor)
      fillColor = [f[0], f[1], f[2]]
      const pageColor = engine.resolveColor(surfaceColorOf(root.parentElement))
      surface = [pageColor[0], pageColor[1], pageColor[2]]
    }
  }

  const write = () => {
    const p = clamp(x.x / travel)
    const c = clamp(collapse.x)
    const off = c * travel
    const r = d / 2
    const push = input === 'drag' ? 0 : Math.max(0, -x.x)
    const squash = Math.min(SQUASH, (SQUASH_RATE * push) / Math.max(1, d))
    const at = Math.max(x.x, -(pad + r * squash))
    shown = at
    const back = Math.min(0, shown + r * squash)
    const tailAt = Math.max(0, tail.x - off - back)
    const headAt = Math.max(0, shown - off - back)
    const gap = headAt - tailAt
    const shift = 12 * p
    const speed = clamp(Math.abs(x.v) / Math.max(1, 22 * d))
    const lead = Math.min(OVERFLOW, WALL_GIVE * Math.min(pad, Math.max(0, -at)))
    const stretch = Math.min(OVERFLOW, RUBBER_TRACK * Math.max(0, at - travel))
    stretchX = (1 + STRETCH_W * speed) * (1 - squash) * (1 + POP * popX.x)
    stretchY = (1 - STRETCH_H * speed) * (1 + SQUASH_TALL * squash) * (1 + POP * popY.x)
    disc.style.scale =
      Math.abs(stretchX - 1) > 0.004 || Math.abs(stretchY - 1) > 0.004
        ? `${stretchX.toFixed(3)} ${stretchY.toFixed(3)}`
        : ''
    const fade = String(Number(((1 - 0.7 * p) * (1 - smooth(0, 1 / 3, c))).toFixed(3)))
    const amp = Math.max(0, swell.x) * BULGE * h * (1 + BULGE_SPEED * speed)
    const reach = (BULGE_REACH * d) / 2

    thumb.style.translate = `${shown.toFixed(2)}px`
    track.style.left = `${(off - lead).toFixed(2)}px`
    track.style.right = `${(-stretch).toFixed(2)}px`
    fill.style.translate = `${(off + back).toFixed(2)}px`
    fill.style.width = `${(Math.max(tailAt, headAt) + d).toFixed(2)}px`

    const lift = amp * FILL_BULGE
    if (gap > 0.5 || lift > 0.02) {
      const a = tailAt + r
      const b = headAt + r
      const rise = (pos: number) => lift * Math.exp(-(((pos - b) / Math.max(1, reach)) ** 2))
      const steps = Math.max(1, Math.round((a - r) / 6))
      let upper = ''
      let lower = ''
      for (let i = 0; i <= steps; i++) {
        const pos = r + ((a - r) * i) / steps
        const up = rise(pos)
        upper += `L${pos.toFixed(1)} ${(rim - up).toFixed(2)}`
        lower = `L${pos.toFixed(1)} ${(rim + d + up).toFixed(2)}${lower}`
      }
      let end = a
      let over = ''
      let under = ''
      if (gap > 0.5) {
        const waist = Math.min(NECK_SLOPE * gap, NECK_PINCH * r)
        const mid = (a + gap / 2).toFixed(1)
        const top = (rim + waist).toFixed(2)
        const low = (rim + d - waist).toFixed(2)
        over = `C${mid} ${top} ${mid} ${top} ${b.toFixed(1)} ${(rim - rise(b)).toFixed(2)}`
        under = `C${mid} ${low} ${mid} ${low} ${a.toFixed(1)} ${(rim + d + rise(a)).toFixed(2)}`
        end = b
      }
      const first = rise(r)
      const last = rise(end)
      const cap = (by: number) => `A${r} ${(r + by).toFixed(2)} 0 0 1 `
      fill.style.clipPath = `path('M${r} ${(rim - first).toFixed(2)}${upper}${over}${cap(last)}${end.toFixed(1)} ${(rim + d + last).toFixed(2)}${under}${lower}${cap(first)}${r} ${(rim - first).toFixed(2)}Z')`
      shaped = true
    } else if (shaped) {
      fill.style.clipPath = REST
      shaped = false
    }

    const out = Math.max(tailAt, headAt) - 0.5
    const show = showFill ? lerp(lensOn ? clamp(press.x) : 0, 1, clamp(out / FILL_SHOWN)) : 0
    const veil = show < 0.01 ? 'hidden' : show > 0.99 ? '' : String(Number(show.toFixed(3)))
    if (veil !== fillVeil) {
      fillVeil = veil
      fill.style.visibility = veil === 'hidden' ? 'hidden' : ''
      fill.style.opacity = veil === 'hidden' ? '' : veil
    }

    const width = W - off + lead + stretch
    if (amp > 0.02 && width - h > 1) {
      const R = h / 2
      const centre = pad + shown + d / 2 - off + lead
      const rise = (pos: number) => amp * Math.exp(-(((pos - centre) / Math.max(1, reach)) ** 2))
      const steps = Math.max(2, Math.round((width - h) / 6))
      let upper = ''
      let lower = ''
      for (let i = 0; i <= steps; i++) {
        const pos = R + ((width - h) * i) / steps
        const up = rise(pos)
        upper += `L${pos.toFixed(1)} ${(margin - up).toFixed(2)}`
        lower = `L${pos.toFixed(1)} ${(margin + h + up).toFixed(2)}${lower}`
      }
      const startRise = rise(R)
      const endRise = rise(width - R)
      const cap = (by: number) => `A${R} ${(R + by).toFixed(2)} 0 0 1 `
      bed.style.clipPath = `path('M${R} ${(margin - startRise).toFixed(2)}${upper}${cap(endRise)}${(width - R).toFixed(1)} ${(margin + h + endRise).toFixed(2)}${lower}${cap(startRise)}${R} ${(margin - startRise).toFixed(2)}Z')`
      bulged = true
    } else if (bulged) {
      bed.style.clipPath = REST
      bulged = false
    }

    label.style.translate = `${shift.toFixed(2)}px`
    label.style.opacity = fade
    faded = Number(fade) < 0.01
    copy.style.translate = `${(shift - off - back).toFixed(2)}px`
    copy.style.opacity = fade
    status.style.opacity = String(Number(smooth(0.5, 1, c).toFixed(3)))

    const s = Number(clamp(spin.x).toFixed(3))
    const u = Number(clamp(dissolve.x).toFixed(3))
    const k = Number(clamp(morph.x).toFixed(3))
    const v = Number(clamp(swap.x).toFixed(3))
    const next = `${s} ${u} ${k} ${v} ${lensOn}`
    if (next !== marks) {
      marks = next
      done.style.opacity = lensOn ? '0' : String(Number(Math.sqrt(u).toFixed(3)))
      bed.style.opacity = u > 0 ? String(Number((1 - u).toFixed(3))) : ''
      disc.style.opacity = u > 0 && !lensOn ? String(Number((1 - u).toFixed(3))) : ''
      mark.style.opacity = String(Number(((1 - s) * (1 - v)).toFixed(3)))
      spinner.style.opacity = String(s)
      check.style.opacity = String(Number(((1 - s) * v).toFixed(3)))
      if (ink && checkPath) {
        const pathD = markPath(k)
        ink.setAttribute('d', pathD)
        checkPath.setAttribute('d', pathD)
      }
    }

    const nowVal = String(Math.round(p * 100))
    if (nowVal !== valueNow) {
      valueNow = nowVal
      root.setAttribute('aria-valuenow', nowVal)
      options.onProgress?.(p)
    }
  }

  const stopLens = () => {
    if (!lensOn) return
    lensOn = false
    press.x = press.v = 0
    delete root.dataset.glassMoving
    delete root.dataset.glassTraveling
    view.dirty = true
  }

  const startLens = () => {
    if (lensOn || !engine || !view.visible || reduced.matches) return
    measure()
    lensOn = true
  }

  const runConfirm = async () => {
    setState('pending')
    try {
      await options.onConfirm()
      if (!destroyed) setState('success')
    } catch {
      if (!destroyed) {
        arrived = false
        reopening = true
        input = 'none'
        setState('idle')
      }
    }
  }

  const commit = () => {
    locked = true
    input = 'none'
    root.style.cursor = ''
  }

  let early: DOMRect | null = null
  let active = false
  const tick = (dt: number, still: boolean) => {
    if (destroyed) return false
    early = active && lensOn ? root.getBoundingClientRect() : null
    active = step(dt, still)
    return active
  }

  const step = (dt: number, still: boolean) => {
    let goal = locked ? travel : 0
    if (input === 'drag') {
      goal = dragGoal < 0 ? (pad * dragGoal) / (d / 2 - dragGoal) : Math.min(dragGoal, travel)
    } else if (input === 'keys') {
      goal = keyValue * travel
    } else if (input === 'hold') {
      hold = still ? 1 : Math.min(1, hold + dt / HOLD_SECONDS)
      goal = hold * travel
      if (hold >= 1) commit()
    }

    let moving = false
    if (still) {
      x.x = tail.x = goal
      x.v = tail.v = swell.x = swell.v = 0
      stopLens()
    } else {
      const following = input === 'drag' || input === 'hold'
      if (input !== 'none') homing = false
      const a = stepSpring(x, goal, following ? SPRINGS.drag : homing ? HOME : SPRINGS.slide, dt)
      if (!a) homing = false
      const open = lensOn && (following || Math.abs(x.x - goal) > d * 0.06)
      const b = lensOn && stepSpring(press, open ? 1 : 0, SPRINGS.press, dt)
      if (lensOn) {
        const landing = locked && input === 'none' && !showFill && press.x > 0.5
        if (!open && !landing) delete root.dataset.glassTraveling
        else if ('glassMoving' in root.dataset) root.dataset.glassTraveling = ''
      }
      const c = stepSpring(tail, x.x, TAIL, dt)
      const e = stepSpring(swell, following ? 1 : 0, MEMBRANE, dt)
      moving = a || b || c || e
    }

    if (locked && !arrived && !reopening && Math.abs(x.x - travel) <= Math.max(6, d * 0.06)) {
      arrived = true
      nudged = true
      void runConfirm()
    }

    const collapseTarget = arrived ? 1 : 0
    let closing = false
    if (still) {
      collapse.x = collapseTarget
      collapse.v = 0
    } else {
      closing = stepSpring(collapse, collapseTarget, DRAW, dt)
    }

    let freed = false
    if (reopening && collapse.x <= 0.09) {
      reopening = locked = false
      freed = homing = true
    }

    const confirmed = state === 'success' && input === 'none' && collapse.x > DRAWN
    if (confirmed && !greeted && !still) {
      popX.v += POP_KICK_X
      popY.v += POP_KICK_Y
      engine?.light(view, { on: disc, press: true, brief: true })
    }
    greeted = confirmed

    const spinGoal = state === 'pending' && collapse.x > SPIN_AT ? 1 : 0
    const dissolveGoal = confirmed || (state !== 'success' && dissolve.x > 0.5 && collapse.x > 0.75) ? 1 : 0
    const morphGoal = confirmed ? 1 : 0

    let marking = false
    if (still) {
      spin.x = spinGoal
      dissolve.x = swap.x = dissolveGoal
      morph.x = morphGoal
      popX.x = popY.x = 0
      spin.v = dissolve.v = morph.v = swap.v = popX.v = popY.v = 0
    } else {
      const a = stepSpring(spin, spinGoal, spinGoal ? SPIN : DISSOLVE, dt)
      const b = stepSpring(dissolve, dissolveGoal, DISSOLVE, dt)
      const c = stepSpring(morph, morphGoal, MORPH, dt)
      const e = stepSpring(swap, dissolveGoal, DISSOLVE, dt)
      const f = stepSpring(popX, 0, SPRINGS.hoverX, dt)
      const g = stepSpring(popY, 0, SPRINGS.hoverY, dt)
      marking = a || b || c || e || f || g
    }

    write()
    syncShimmer()
    const glinting = shimmering && lensOn && press.x > 0.05
    return moving || closing || marking || freed || glinting || (input === 'hold' && !still)
  }

  let raf = 0
  let last = 0
  const loop = (now: number) => {
    raf = 0
    if (destroyed) return
    const dt = last ? Math.min((now - last) / 1000, 1 / 30) : 1 / 60
    last = now
    if (tick(dt, reduced.matches)) raf = window.requestAnimationFrame(loop)
    else last = 0
  }

  const wake = () => {
    if (destroyed) return
    if (engine) engine.wake()
    else if (!raf) raf = window.requestAnimationFrame(loop)
  }

  const view: GlassView = {
    canvas,
    ctx,
    dirty: false,
    visible: false,
    step: tick,
    lens: (refresh) => {
      if (!lensOn || !engine || destroyed) return null
      if (refresh) {
        measure()
        forgetLit()
      }
      if (W < 4 || h < 4 || d < 4) return null
      const p = clamp(press.x, -0.12, 1.15)
      const pc = clamp(press.x)
      const frost = 1 - pc
      const spill = state !== 'idle' ? 72 : 0
      const padX = Math.round(d * 0.75 + 12) + OVERFLOW + spill
      const padTop = Math.round(d * 0.3 + 6) + spill
      const padBottom = Math.round(d * 1.1 + 8) + spill
      const box = early ?? root.getBoundingClientRect()
      early = null
      const cx = pad + shown + d / 2
      const gl = engine
      return {
        left: -padX,
        top: -padTop,
        width: W + 2 * padX,
        height: h + padTop + padBottom,
        unit: d / OPTION_UNITS,
        cx: padX + cx,
        cy: padTop + h / 2,
        hx: (d / 2) * (1 + SWELL * p) * stretchX,
        hy: (d / 2) * (1 + SWELL * p) * stretchY,
        radius: 999,
        bodyX: 0,
        bevel: lerp(OPTION_UNITS * 0.42, 62 * OPTICS, pc),
        shadow: 0.12 * lerp(0.55, 1, pc),
        shadowSoftness: 34 * OPTICS * lerp(0.6, 1, pc),
        shadowOffset: 22 * OPTICS * lerp(0.5, 1, pc),
        strength: 1,
        color: mixRgb(color, fillColor, clamp(dissolve.x)),
        surface,
        edgeClear: 0,
        refraction: {
          paint: (back) => {
            back.translate(padX, padTop)
            drawDom(back, root, {
              origin: box,
              skip: (el) => el === canvas || el === thumb || (el as HTMLElement).dataset.glassSlide === 'band',
              onStale: () => {
                view.dirty = true
                gl.wake()
              },
            })
            paintBand(back, box)
          },
          refract: lerp(6, 37, pc) * OPTICS * lerp(0.06, 1, pc),
          magnify: 0.12 * pc,
          dispersion: 0.14 * pc,
          blurCenter: lerp(0.35, 4, frost),
          blurEdge: lerp(2.2, 4, frost),
          frost,
          part: true,
        },
        cursorLight: true,
        pointerLight: true,
        reflection: mirror
          ? {
              height: d,
              paint: (around, reach) => {
                drawAround(
                  around,
                  document.body,
                  {
                    left: box.left - padX,
                    top: box.top - padTop,
                    width: W + 2 * padX,
                    height: h + padTop + padBottom,
                  },
                  reach,
                  {
                    skip: (el) => el === canvas || el === thumb || el.hasAttribute('data-glass-skip'),
                    onStale: () => {
                      view.dirty = true
                      gl.wake()
                    },
                  },
                )
              },
            }
          : undefined,
        screenX: box.left + cx,
        screenY: box.top + h / 2,
      }
    },
    drawn: () => {
      if (!lensOn || 'glassMoving' in root.dataset) return
      root.dataset.glassMoving = ''
      if (input !== 'none' || press.x > 0.05) root.dataset.glassTraveling = ''
    },
    lost: () => {
      engine = null
      stopLens()
      wake()
    },
  }

  const usable = () => !locked && state === 'idle'
  const localX = (e: PointerEvent) => e.clientX - root.getBoundingClientRect().left

  const onMove = (e: PointerEvent) => {
    if (input !== 'drag' || e.pointerId !== finger) return
    dragGoal = localX(e) - grab
    const t = e.timeStamp
    trail.push({ x: dragGoal, t })
    while (trail.length > 2 && t - trail[0].t > FLICK.window) trail.shift()
    if (dragGoal >= travel) commit()
    wake()
  }

  const onUp = (e: PointerEvent) => {
    if (input !== 'drag' || e.pointerId !== finger) return
    finger = -1
    root.style.cursor = ''
    const way = clamp(dragGoal, 0, travel) / travel
    const first = trail[0]
    const speed =
      first && e.timeStamp - first.t > 0 && e.timeStamp - first.t <= FLICK.window * 2
        ? (dragGoal - first.x) / (e.timeStamp - first.t)
        : 0
    trail = []
    if (e.type === 'pointerup' && (way >= threshold || (way >= FLICK.from && speed >= FLICK.speed))) {
      commit()
    } else {
      input = 'none'
    }
    wake()
  }

  const onDown = (e: PointerEvent) => {
    if (e.button !== 0 || input === 'drag' || !usable()) return
    const at = localX(e)
    const left = pad + x.x
    if (at < left - 14 || at > left + d + 14) return
    nudged = true
    input = 'drag'
    finger = e.pointerId
    grab = at - x.x
    dragGoal = x.x
    trail = [{ x: x.x, t: e.timeStamp }]
    try {
      root.setPointerCapture(e.pointerId)
    } catch {
      // ignore synthetic pointer
    }
    root.style.cursor = 'grabbing'
    startLens()
    wake()
  }

  const onKeyDown = (e: KeyboardEvent) => {
    if (!usable()) return
    const k = e.key
    const stepVal =
      k === 'ArrowRight' || k === 'ArrowUp'
        ? 0.15
        : k === 'ArrowLeft' || k === 'ArrowDown'
          ? -0.15
          : k === 'PageUp'
            ? 0.25
            : k === 'PageDown'
              ? -0.25
              : 0
    const holds = k === ' ' || k === 'Enter'
    if (!stepVal && !holds && k !== 'Home' && k !== 'End') return
    e.preventDefault()
    if (input === 'drag' || ((holds || k === 'End') && e.repeat)) return
    nudged = true
    if (holds) {
      input = 'hold'
      hold = clamp(x.x / travel)
    } else {
      const nextVal = k === 'Home' ? 0 : k === 'End' ? 1 : clamp((input === 'keys' ? keyValue : 0) + stepVal)
      if (nextVal >= 0.999 && e.repeat) return
      keyValue = nextVal
      input = 'keys'
      if (keyValue >= 0.999) commit()
      else if (keyValue <= 0.001) input = 'none'
    }
    startLens()
    wake()
  }

  const letGo = () => {
    if (input !== 'hold' && input !== 'keys') return
    input = 'none'
    wake()
  }

  const onKeyUp = (e: KeyboardEvent) => {
    if (input === 'hold' && (e.key === ' ' || e.key === 'Enter')) letGo()
  }

  root.addEventListener('pointerdown', onDown)
  root.addEventListener('pointermove', onMove)
  root.addEventListener('pointerup', onUp)
  root.addEventListener('pointercancel', onUp)
  root.addEventListener('keydown', onKeyDown)
  root.addEventListener('keyup', onKeyUp)
  root.addEventListener('blur', letGo)

  const io = new IntersectionObserver(([entry]) => {
    view.visible = entry.isIntersecting
    if (view.visible) {
      measure()
      startLens()
      view.dirty = true
      wake()
    }
    syncShimmer()
  })
  io.observe(root)

  const ro = new ResizeObserver(() => {
    measure()
    write()
    if (lensOn) view.dirty = true
    wake()
  })
  ro.observe(root)

  document.fonts?.addEventListener('loadingdone', forgetLit)

  const nudgeTimer = window.setInterval(() => {
    if (nudged || !hint || !usable() || input !== 'none' || !view.visible || reduced.matches || document.hidden) return
    x.v = 7.5 * d
    wake()
  }, HINT_EVERY)

  measure()
  write()
  engine?.add(view)

  return {
    mode: engine ? 'webgl2' : 'css-fallback',
    slider: root,
    getState() {
      return state
    },
    confirmProgrammatically() {
      if (!usable()) return
      nudged = true
      startLens()
      commit()
      wake()
    },
    reset() {
      if (destroyed) return
      locked = false
      arrived = false
      reopening = false
      input = 'none'
      dragGoal = 0
      hold = 0
      keyValue = 0
      nudged = false
      greeted = false
      x.x = x.v = 0
      tail.x = tail.v = 0
      swell.x = swell.v = 0
      press.x = press.v = 0
      collapse.x = collapse.v = 0
      spin.x = spin.v = 0
      dissolve.x = dissolve.v = 0
      morph.x = morph.v = 0
      swap.x = swap.v = 0
      popX.x = popX.v = 0
      popY.x = popY.v = 0
      marks = ''
      valueNow = ''
      delete root.dataset.glassTraveling
      setState('idle')
      measure()
      write()
      startLens()
      view.dirty = true
      wake()
    },
    destroy() {
      if (destroyed) return
      destroyed = true
      ;(engine ?? registeredEngine)?.remove(view)
      window.cancelAnimationFrame(raf)
      window.clearInterval(nudgeTimer)
      bands.forEach((one) => one.cancel())
      ctx.clearRect(0, 0, canvas.width, canvas.height)
      io.disconnect()
      ro.disconnect()
      document.fonts?.removeEventListener('loadingdone', forgetLit)
      root.removeEventListener('pointerdown', onDown)
      root.removeEventListener('pointermove', onMove)
      root.removeEventListener('pointerup', onUp)
      root.removeEventListener('pointercancel', onUp)
      root.removeEventListener('keydown', onKeyDown)
      root.removeEventListener('keyup', onKeyUp)
      root.removeEventListener('blur', letGo)
      root.style.cursor = ''
      delete root.dataset.glassMoving
      delete root.dataset.glassTraveling
      root.style.removeProperty('--glass-slide-ink')
    },
  }
}
