// Zero-framework native DOM/TS Liquid Glass sliding lens for segmented tabs.
// Adapted verbatim from GlassLens in bilalgursen/liquid-glass without React dependency.
// MIT — https://github.com/bilalgursen/liquid-glass

import { drawAround } from './dom-snapshot.ts'
import {
  SPRINGS,
  clamp,
  getGlassEngine,
  lerp,
  stepSpring,
  surfaceColorOf,
  type GlassView,
  type Rgb,
  type Spring,
} from './engine.ts'
import { ensureLiquidGlassStyles } from './mount.ts'
import { resolveGlassCapability } from './presets.ts'

export interface GlassLensTabsHandle {
  mode: 'webgl2' | 'css-fallback'
  sync(slide?: boolean): void
  refresh(): void
  destroy(): void
}

const OPTION_UNITS = 80
const OPTICS = (OPTION_UNITS * 1.35) / 120
const TRAVEL_W = 0.12
const TRAVEL_H = 0.35
const HOLD = 100
const GRACE = 80

type Box = { x: number; y: number; w: number; h: number; r: number | null }

function cornerOf(el: Element, w: number, h: number): number {
  const v = getComputedStyle(el).borderTopLeftRadius
  return v.endsWith('%') ? (Math.min(w, h) * parseFloat(v)) / 100 : parseFloat(v) || 0
}

const visibleColor = (c: string) =>
  Boolean(c) && c !== 'transparent' && !/rgba\(.*,\s*0\)$/.test(c) && !/\/\s*0\)$/.test(c)

function paintOptions(
  back: CanvasRenderingContext2D,
  front: CanvasRenderingContext2D,
  root: HTMLElement,
  selectedColor: string,
  through: (own: string) => string,
): void {
  const o = root.getBoundingClientRect()
  let lang: string | undefined
  try {
    lang = Intl.getCanonicalLocales(document.documentElement.lang)[0]
  } catch {
    lang = undefined
  }
  const walk = (el: Element) => {
    if (el instanceof HTMLCanvasElement || el.hasAttribute('data-glass-highlight')) return
    const st = getComputedStyle(el)
    if (st.display === 'none' || st.visibility === 'hidden') return
    const r = el.getBoundingClientRect()
    const x = r.left - o.left
    const y = r.top - o.top
    if (st.display !== 'contents' && r.width > 1 && r.height > 1) {
      const radius = Math.min(parseFloat(st.borderTopLeftRadius) || 0, r.width / 2, r.height / 2)
      if (visibleColor(st.backgroundColor)) {
        back.beginPath()
        back.roundRect(x, y, r.width, r.height, radius)
        back.fillStyle = st.backgroundColor
        back.fill()
      }
      const bw = parseFloat(st.borderTopWidth) || 0
      if (bw > 0 && st.borderTopStyle !== 'none' && visibleColor(st.borderTopColor)) {
        back.beginPath()
        back.roundRect(x + bw / 2, y + bw / 2, r.width - bw, r.height - bw, Math.max(0, radius - bw / 2))
        back.lineWidth = bw
        back.strokeStyle = st.borderTopColor
        back.stroke()
      }
    }
    for (const n of el.childNodes) {
      if (n instanceof Element) {
        walk(n)
      } else if (n.nodeType === Node.TEXT_NODE && n.textContent?.trim()) {
        const range = document.createRange()
        range.selectNodeContents(n)
        const m = range.getBoundingClientRect()
        if (m.width < 1) continue
        const raw = n.textContent.trim()
        const text =
          st.textTransform === 'uppercase'
            ? raw.toLocaleUpperCase(lang)
            : st.textTransform === 'lowercase'
              ? raw.toLocaleLowerCase(lang)
              : raw
        for (const [ctx, color] of [
          [back, through(st.color)],
          [front, selectedColor],
        ] as const) {
          ctx.font = `${st.fontStyle} ${st.fontWeight} ${st.fontSize} ${st.fontFamily}`
          ctx.letterSpacing = st.letterSpacing === 'normal' ? '0px' : st.letterSpacing
          ctx.textAlign = 'left'
          ctx.textBaseline = 'alphabetic'
          const mt = ctx.measureText(text)
          ctx.fillStyle = color
          ctx.fillText(
            text,
            m.left - o.left,
            m.top - o.top + (m.height - mt.fontBoundingBoxAscent - mt.fontBoundingBoxDescent) / 2 + mt.fontBoundingBoxAscent,
          )
        }
      }
    }
  }
  walk(root)
}

function ensureActiveHighlight(root: HTMLElement): HTMLElement | null {
  const tabs = [...root.querySelectorAll<HTMLElement>('[role="tab"], [role="radio"]')]
  const activeTab =
    tabs.find((el) => el.getAttribute('aria-selected') === 'true' || el.classList.contains('is-active')) ?? tabs[0]
  if (!activeTab) return null
  for (const tab of tabs) {
    const existing = tab.querySelector<HTMLElement>('[data-glass-highlight]')
    if (tab !== activeTab && existing) existing.remove()
  }
  let hl = activeTab.querySelector<HTMLElement>('[data-glass-highlight]')
  if (!hl) {
    hl = document.createElement('span')
    hl.setAttribute('aria-hidden', 'true')
    hl.setAttribute('data-glass-highlight', '')
    hl.className = 'stage-tab-highlight'
    activeTab.insertBefore(hl, activeTab.firstChild)
  }
  return hl
}

/**
 * 为分段 Tab 栏挂载原版 WebGL2 液态玻璃穿梭透镜。
 * 选中切换时玻璃透镜膨胀并实时折射滑移，无 WebGL2 或减弱动效时优雅回退至平顺 CSS 高亮。
 */
export function mountGlassLensTabs(root: HTMLElement): GlassLensTabsHandle {
  ensureLiquidGlassStyles()
  ensureActiveHighlight(root)

  const reduced = window.matchMedia('(prefers-reduced-motion: reduce)')
  const engine = getGlassEngine()
  const capability = resolveGlassCapability({
    hasWebGL2: engine !== null,
    reducedMotion: reduced.matches,
  })

  if (capability.mode !== 'webgl2' || !engine) {
    return {
      mode: 'css-fallback',
      sync() {
        ensureActiveHighlight(root)
      },
      refresh() {
        ensureActiveHighlight(root)
      },
      destroy() {},
    }
  }

  const canvas = document.createElement('canvas')
  canvas.setAttribute('aria-hidden', 'true')
  canvas.setAttribute('data-glass-lens-canvas', '')
  canvas.style.cssText =
    'position:absolute;z-index:30;max-width:none;pointer-events:none;width:0;height:0;'
  root.insertBefore(canvas, root.firstChild)

  const ctx = canvas.getContext('2d')
  if (!ctx) {
    canvas.remove()
    return {
      mode: 'css-fallback',
      sync() {
        ensureActiveHighlight(root)
      },
      refresh() {
        ensureActiveHighlight(root)
      },
      destroy() {},
    }
  }

  let destroyed = false
  let target: Box | null = null
  let active = false
  let pressed = false
  let finger = -1
  let byKey = false
  let dragX: number | null = null
  let apart = false
  let leaving = false
  let holdTimer = 0
  let graceTimer = 0
  let fade: Animation | null = null
  let color: Rgb = [0.96, 0.96, 0.97]
  let surface: Rgb = [0.06, 0.06, 0.07]
  let selectedColor = '#111215'
  let track: Rgb = [0.1, 0.11, 0.14]
  let wasTraveling = false

  const luminance = (c: readonly number[]) => {
    const [r, g, b] = c.map((v) => (v <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4))
    return 0.2126 * r + 0.7152 * g + 0.0722 * b
  }
  const reads = (css: string) => {
    const c = engine.resolveColor(css)
    const a = luminance([0, 1, 2].map((i) => lerp(track[i], c[i], c[3])))
    const b = luminance(track)
    return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05)
  }
  const through = (own: string) => (reads(selectedColor) >= reads(own) ? selectedColor : own)

  const mx: Spring = { x: 0, v: 0 }
  const my: Spring = { x: 0, v: 0 }
  const mw: Spring = { x: 0, v: 0 }
  const mh: Spring = { x: 0, v: 0 }
  const mr: Spring = { x: 0, v: 0 }
  const press: Spring = { x: 0, v: 0 }
  const bud: Spring = { x: 1, v: 0 }

  const place = (b: Box) => {
    mx.x = b.x
    my.x = b.y
    mw.x = b.w
    mh.x = b.h
    mr.x = b.r ?? Math.min(b.w, b.h) / 2
    mx.v = my.v = mw.v = mh.v = mr.v = 0
  }

  const options = () =>
    [...root.querySelectorAll<HTMLElement>('[role="radio"], [role="tab"]')].map((el) => {
      const a = root.getBoundingClientRect()
      const b = el.getBoundingClientRect()
      return { el, x: b.left - a.left + b.width / 2, y: b.top - a.top + b.height / 2, w: b.width, h: b.height }
    })

  const clampGoal = (
    x: number,
    all: ReturnType<typeof options>,
    near: ReturnType<typeof options>[number],
    r: number | null,
  ): Box => {
    const xs = all.map((o) => o.x)
    return { x: clamp(x, Math.min(...xs), Math.max(...xs)), y: near.y, w: near.w, h: near.h, r }
  }

  const nearest = (x: number, y: number, list = options()) => {
    let best: ReturnType<typeof options>[number] | null = null
    let d = Infinity
    for (const o of list) {
      const dd = Math.abs(o.x - x) + Math.abs(o.y - y) * 4
      if (dd < d) {
        d = dd
        best = o
      }
    }
    return best
  }

  const stop = () => {
    active = false
    press.x = press.v = 0
    apart = leaving = false
    bud.x = 1
    bud.v = 0
    fade?.cancel()
    fade = null
    if (target) place(target)
    delete root.dataset.glassMoving
    delete root.dataset.glassTraveling
    view.dirty = true
    window.setTimeout(() => {
      const el = root.querySelector('[data-glass-highlight]')?.parentElement
      if (!active && el) selectedColor = getComputedStyle(el).color
    }, 320)
  }

  const start = () => {
    if (active || !target) return
    place(target)
    active = true
  }

  const view: GlassView = {
    canvas,
    ctx,
    dirty: false,
    visible: false,
    step: (dt, still) => {
      if (destroyed || !active || !target) return false
      if (still || reduced.matches) {
        stop()
        return false
      }
      let goal: Box = target
      const dragging = dragX !== null
      if (dragging) {
        const all = options()
        const px = dragX ?? mx.x
        const near = nearest(px, my.x, all)
        if (near && all.length) goal = clampGoal(px, all, near, target.r)
      } else if (apart) {
        goal = { x: mx.x, y: my.x, w: mw.x, h: mh.x, r: target.r }
      }
      const spring = dragging ? SPRINGS.drag : SPRINGS.slide
      const a = stepSpring(mx, goal.x, spring, dt)
      const b = stepSpring(my, goal.y, spring, dt)
      const c = stepSpring(mw, goal.w, spring, dt)
      const d = stepSpring(mh, goal.h, spring, dt)
      const f = goal.r !== null && stepSpring(mr, goal.r, spring, dt)
      const traveling = !dragging && Math.hypot(mx.x - goal.x, my.x - goal.y) > target.w * 0.06
      if (wasTraveling && !traveling && !pressed && !apart && !leaving) engine.light(view, { brief: true })
      wasTraveling = traveling
      const open = pressed || traveling || apart
      if (!open || leaving) delete root.dataset.glassTraveling
      else if ('glassMoving' in root.dataset) root.dataset.glassTraveling = ''
      const e = stepSpring(press, open ? 1 : 0, SPRINGS.press, dt)
      const g = stepSpring(bud, leaving ? 0 : 1, SPRINGS.press, dt)
      if (leaving && bud.x < 0.02) {
        stop()
        return false
      }
      const moving = a || b || c || d || e || f || g
      if (!moving && !pressed && !apart && !engine.lit(view)) stop()
      return moving
    },
    lens: () => {
      if (destroyed || !active || !target) return null
      const s = clamp(bud.x, 0, 1.15)
      if (s < 0.02) return null
      const p = clamp(press.x, -0.12, 1.15)
      const pc = clamp(press.x)
      const frost = 1 - pc
      const padX = 16
      const tall = Math.max(target.h, mh.x)
      const padTop = Math.round(tall * 0.3 + 6)
      const padBottom = Math.round(tall * 1.1 + 8)
      const box = root.getBoundingClientRect()
      const unit = (mh.x / OPTION_UNITS) * s
      const swell = 1 + TRAVEL_H * p
      const hx = (mw.x / 2) * (1 + TRAVEL_W * p) * s
      const hy = (mh.x / 2) * swell * s
      const bevel = lerp(OPTION_UNITS * 0.42, 62 * OPTICS, pc)
      const pill = target.r === null
      const radius = pill ? 999 : Math.min(mr.x * swell * s, hx, hy)

      return {
        left: -padX,
        top: -padTop,
        width: root.offsetWidth + 2 * padX,
        height: root.offsetHeight + padTop + padBottom,
        unit,
        cx: padX + mx.x,
        cy: padTop + my.x,
        hx,
        hy,
        radius,
        bodyX: 0,
        bevel: pill ? bevel : Math.min(bevel, (radius / unit) * 1.2),
        band: pill ? undefined : bevel * 0.35,
        shadow: 0.12 * lerp(0.55, 1, pc),
        shadowSoftness: 34 * OPTICS * lerp(0.6, 1, pc),
        shadowOffset: 22 * OPTICS * lerp(0.5, 1, pc),
        strength: pc,
        color,
        surface,
        edgeClear: 0,
        refraction: {
          paint: (back, front) => {
            back.translate(padX, padTop)
            front.translate(padX, padTop)
            paintOptions(back, front, root, selectedColor, through)
          },
          refract: lerp(6, 37, pc) * OPTICS * lerp(0.06, 1, pc),
          magnify: 0.12 * pc,
          dispersion: 0.14 * pc,
          blurCenter: lerp(0.35, 4, frost),
          blurEdge: lerp(2.2, 4, frost),
          frost,
        },
        cursorLight: true,
        pointerLight: true,
        reflection: {
          height: tall,
          paint: (around, reach) => {
            drawAround(
              around,
              document.body,
              {
                left: box.left - padX,
                top: box.top - padTop,
                width: root.offsetWidth + 2 * padX,
                height: root.offsetHeight + padTop + padBottom,
              },
              reach,
              {
                skip: (el) => el === canvas || el.hasAttribute('data-glass-skip'),
                onStale: () => {
                  view.dirty = true
                  engine.wake()
                },
              },
            )
          },
        },
        screenX: box.left + mx.x,
        screenY: box.top + my.x,
      }
    },
    drawn: () => {
      if (!active || 'glassMoving' in root.dataset) return
      root.dataset.glassMoving = ''
      root.dataset.glassTraveling = ''
    },
    lost: () => {
      window.clearTimeout(holdTimer)
      window.clearTimeout(graceTimer)
      pressed = false
      finger = -1
      dragX = null
      stop()
    },
  }

  const measure = (): Box | null => {
    const hl = ensureActiveHighlight(root)
    const el = hl?.parentElement
    if (!hl || !el) return null
    const a = root.getBoundingClientRect()
    const b = el.getBoundingClientRect()
    if (b.width < 2 || b.height < 2) return null
    const c = engine.resolveColor(getComputedStyle(hl).backgroundColor)
    color = [c[0], c[1], c[2]]
    const s = engine.resolveColor(surfaceColorOf(root.parentElement))
    surface = [s[0], s[1], s[2]]
    const t = engine.resolveColor(getComputedStyle(root).backgroundColor)
    track = [lerp(s[0], t[0], t[3]), lerp(s[1], t[1], t[3]), lerp(s[2], t[2], t[3])]
    const st = getComputedStyle(el)
    if (!active) selectedColor = st.color
    let r = cornerOf(hl, b.width, b.height)
    if (st.overflowX !== 'visible' || st.overflowY !== 'visible') r = Math.max(r, cornerOf(el, b.width, b.height))
    return {
      x: b.left - a.left + b.width / 2,
      y: b.top - a.top + b.height / 2,
      w: b.width,
      h: b.height,
      r: r >= Math.min(b.width, b.height) / 2 - 0.5 ? null : r,
    }
  }

  const sync = (slide = true) => {
    if (destroyed) return
    const keepColor = selectedColor
    const old = target
    const next = measure()
    const same =
      Boolean(next) &&
      Boolean(old) &&
      Math.abs(next!.x - old!.x) < 0.5 &&
      Math.abs(next!.y - old!.y) < 0.5 &&
      Math.abs(next!.w - old!.w) < 0.5 &&
      Math.abs(next!.h - old!.h) < 0.5 &&
      next!.r === old!.r
    if (same) return
    if (apart) {
      apart = leaving = false
      window.clearTimeout(graceTimer)
      fade?.cancel()
      fade = null
    }
    if (!slide || byKey || !next || !old || !view.visible || reduced.matches) {
      target = next
      if (active && !pressed) stop()
      return
    }
    selectedColor = keepColor
    start()
    target = next
    engine.wake()
  }

  let downX = 0
  let downY = 0
  let moved = false
  const localX = (e: PointerEvent) => e.clientX - root.getBoundingClientRect().left
  const localY = (e: PointerEvent) => e.clientY - root.getBoundingClientRect().top

  const appear = () => {
    holdTimer = 0
    if (!pressed || active || !target || !view.visible) return
    const all = options()
    if (!all.length) return
    const x = dragX ?? downX
    const near = nearest(x, downY, all)
    if (!near) return
    place(clampGoal(x, all, near, target.r))
    bud.x = bud.v = 0
    press.x = 1
    press.v = 0
    apart = active = true
    dragX = x
    const hl = root.querySelector('[data-glass-highlight]')
    fade =
      hl?.animate([{ opacity: getComputedStyle(hl).opacity }, { opacity: 0 }], {
        duration: 140,
        easing: 'ease-out',
        fill: 'both',
      }) ?? null
    engine.wake()
  }

  const leave = () => {
    graceTimer = 0
    if (!apart || pressed) return
    leaving = true
    fade?.reverse()
    engine.wake()
  }

  const onMove = (e: PointerEvent) => {
    if (e.pointerId !== finger) return
    const x = localX(e)
    if (!moved && Math.abs(x - downX) < 4) return
    moved = true
    dragX = x
    if (holdTimer) {
      window.clearTimeout(holdTimer)
      appear()
    }
    engine.wake()
  }

  const onUp = (e: PointerEvent) => {
    if (e.pointerId !== finger) return
    finger = -1
    window.removeEventListener('pointermove', onMove)
    window.removeEventListener('pointerup', onUp)
    window.removeEventListener('pointercancel', onUp)
    window.clearTimeout(holdTimer)
    holdTimer = 0
    pressed = false
    if (moved && dragX !== null && e.type === 'pointerup') {
      const near = nearest(dragX, my.x)
      if (near && !near.el.querySelector('[data-glass-highlight]')) {
        near.el.click()
      } else {
        apart = false
      }
    }
    if (apart) {
      if (e.type === 'pointercancel') leave()
      else graceTimer = window.setTimeout(leave, GRACE)
    }
    dragX = null
    engine.wake()
  }

  const onDown = (e: PointerEvent) => {
    byKey = false
    if (e.button !== 0 || finger !== -1 || reduced.matches || !target || !view.visible) return
    const option = e.target instanceof Element ? e.target.closest('[role="radio"], [role="tab"]') : null
    if (!option) return
    window.clearTimeout(holdTimer)
    window.clearTimeout(graceTimer)
    if (leaving) stop()
    pressed = true
    finger = e.pointerId
    moved = false
    downX = localX(e)
    downY = localY(e)
    const other =
      !active &&
      !option.querySelector('[data-glass-highlight]') &&
      !option.matches(':disabled, [aria-disabled="true"], [data-disabled]')
    if (other) holdTimer = window.setTimeout(appear, HOLD)
    else start()
    window.addEventListener('pointermove', onMove)
    window.addEventListener('pointerup', onUp)
    window.addEventListener('pointercancel', onUp)
    engine.wake()
  }

  const onKey = () => {
    byKey = true
  }
  const onDragStart = (e: DragEvent) => {
    if (finger !== -1) e.preventDefault()
  }

  root.addEventListener('pointerdown', onDown)
  root.addEventListener('keydown', onKey, { capture: true })
  root.addEventListener('dragstart', onDragStart)
  const prevTouchAction = root.style.touchAction
  root.style.touchAction = 'pan-y'

  const io = new IntersectionObserver(([entry]) => {
    view.visible = entry.isIntersecting
  })
  io.observe(root)

  const ro = new ResizeObserver(() => {
    if (!active) sync(false)
  })
  ro.observe(root)

  sync(false)
  engine.add(view)

  return {
    mode: 'webgl2',
    sync(slide = true) {
      sync(slide)
    },
    refresh() {
      if (destroyed) return
      const next = measure()
      if (next) {
        target = next
        if (!active) place(next)
      }
      view.dirty = true
      engine.wake()
    },
    destroy() {
      if (destroyed) return
      destroyed = true
      engine.remove(view)
      ctx.clearRect(0, 0, canvas.width, canvas.height)
      canvas.remove()
      io.disconnect()
      ro.disconnect()
      root.removeEventListener('pointerdown', onDown)
      root.removeEventListener('keydown', onKey, { capture: true })
      root.removeEventListener('dragstart', onDragStart)
      window.removeEventListener('pointermove', onMove)
      window.removeEventListener('pointerup', onUp)
      window.removeEventListener('pointercancel', onUp)
      window.clearTimeout(holdTimer)
      window.clearTimeout(graceTimer)
      fade?.cancel()
      root.style.touchAction = prevTouchAction
      delete root.dataset.glassMoving
      delete root.dataset.glassTraveling
    },
  }
}
