import { clamp, getGlassEngine, smooth, stepSpring, surfaceColorOf, type GlassLens, type GlassView, type Rgb } from './engine.ts'
import { drawDom } from './dom-snapshot.ts'

type Box = { x: number; y: number; w: number; h: number }

// A single engine already drives the theme sweep. Keep DOM controls in charge
// of their semantics and hit testing, including on devices without WebGL2.
function surface(host: HTMLElement, above: boolean) {
  const engine = getGlassEngine()
  if (!engine) return
  const canvas = document.createElement('canvas')
  const ctx = canvas.getContext('2d')
  if (!ctx) return
  canvas.className = 'lg-optics'
  canvas.setAttribute('aria-hidden', 'true')
  canvas.style.zIndex = above ? '2' : '-1'
  host.prepend(canvas)
  const rgb = (css: string): Rgb => {
    const [r, g, b] = engine.resolveColor(css)
    return [r, g, b]
  }
  let base: Rgb = [0, 0, 0]
  let color: Rgb = [1, 1, 1]
  function readColors() {
    base = rgb(surfaceColorOf(host.parentElement))
    color = rgb(getComputedStyle(host).getPropertyValue(above ? '--surface-card' : '--cta-bg').trim())
  }
  const view: GlassView = {
    canvas, ctx, visible: true, dirty: true, button: !above,
    step: () => false, lens: () => null,
    drawn: () => { host.classList.add('lg-drawn') },
    lost: () => { host.classList.remove('lg-drawn') },
  }
  function frame({ x, y, w, h }: Box): GlassLens {
    const box = host.getBoundingClientRect()
    const pad = 18
    return {
      left: -pad - host.clientLeft, top: -pad - host.clientTop,
      width: host.offsetWidth + 2 * pad, height: host.offsetHeight + 2 * pad,
      unit: h / 120, cx: pad + x, cy: pad + y, hx: w / 2, hy: h / 2, radius: 999,
      bodyX: 0, bevel: 48, shadow: 0.085, shadowSoftness: 23, shadowOffset: 12,
      strength: 1, color, surface: base, edgeClear: 0.2, cursorLight: true,
      screenX: box.left + x, screenY: box.top + y,
    }
  }
  const refresh = () => {
    readColors()
    view.dirty = true
    engine.wake()
  }
  refresh()
  new MutationObserver(refresh).observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] })
  new ResizeObserver(refresh).observe(host)
  new IntersectionObserver(([entry]) => {
    view.visible = entry.isIntersecting
    if (view.visible) refresh()
  }).observe(host)
  engine.add(view)
  return { engine, view, frame }
}

export function connectDownloadButton(host: HTMLElement | null) {
  if (!host) return
  const glass = surface(host, false)
  if (!glass) return
  const { view, engine, frame } = glass
  const spring = { x: 1, v: 0 }
  let finger: number | null = null
  const release = (event?: PointerEvent) => {
    if (finger === null || (event && event.pointerId !== finger)) return
    finger = null
    engine.wake()
  }
  host.addEventListener('pointerdown', (event) => {
    if (!event.isPrimary || event.button !== 0 || matchMedia('(prefers-reduced-motion: reduce)').matches) return
    finger = event.pointerId
    // Even a tap released between frames gives the drop an inward impulse.
    spring.v = -24 * spring.x
    engine.wake()
  })
  window.addEventListener('pointerup', release)
  window.addEventListener('pointercancel', release)
  window.addEventListener('blur', () => release())
  view.step = (dt, still) => {
    if (still) {
      spring.x = 1
      spring.v = 0
      return false
    }
    const pressed = finger !== null
    return stepSpring(spring, pressed ? 0 : 1, { omega: pressed ? 38 : 26, zeta: pressed ? 0.9 : 0.72 }, dt)
  }
  view.lens = () => {
    const w = host.offsetWidth
    const h = host.offsetHeight
    if (!w || !h) return null
    const t = clamp(spring.x)
    const gap = (h + 7) * t
    const lens = frame({ x: w / 2, y: h / 2, w, h })
    lens.bodyX = -gap / 2
    lens.hx -= gap / 2
    if (t > 0.001) {
      const bridge = h * 0.34 * smooth(0, 0.15, t) * (1 - smooth(0.8, 1, t))
      lens.droplet = { x: (w - h) / 2, r: h / 2, k: Math.min(bridge, 2 * (Math.hypot(h, gap) - h)) }
    }
    return lens
  }
}

export function connectSlidingLens(host: HTMLElement) {
  const glass = surface(host, true)
  if (!glass) return
  const { view, engine, frame } = glass
  let current: Box | null = null
  view.lens = () => {
    if (!current) return null
    const lens = frame(current)
    lens.radius = Math.min(13, lens.hy)
    lens.bevel = Math.min(44, lens.radius / lens.unit)
    lens.refraction = {
      paint(back) {
        const rect = host.getBoundingClientRect()
        drawDom(back, host, {
          origin: { left: rect.left + lens.left + host.clientLeft, top: rect.top + lens.top + host.clientTop },
          skip: (el) => el === view.canvas || el.classList.contains('lg-pill-lens'),
        })
      },
      refract: 22, magnify: 0.12, dispersion: 0.12, blurCenter: 0.2, blurEdge: 1.6, frost: 0.025,
    }
    return lens
  }
  return (box: Box | null) => {
    current = box
    // A hidden lens may still have the dimensions of a larger viewport.
    // Remove it from layout until the next drag so it cannot widen the page.
    view.canvas.hidden = !box
    if (!box) {
      host.classList.remove('lg-drawn')
      return
    }
    view.dirty = true
    engine.wake()
  }
}
