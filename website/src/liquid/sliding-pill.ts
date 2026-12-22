/**
 * Pure TypeScript Liquid Glass Sliding Capsule Lens & Specular Bevel Sheen
 * Upgrades existing segmented tabs and switchers in-place with zero layout shift:
 *  - Damped 2D spring physics (x, y, width, height) + subtle velocity stretch
 *  - Pointer drag-to-scrub across sibling items (matching GlassLens ergonomics)
 *  - Specular cursor-light Fresnel rim tracking + prefers-reduced-motion instant snap
 */

import { connectSlidingLens } from './optics.ts'

export interface SlidingGlassGroupOptions {
  refract?: boolean
  container: HTMLElement | null
  itemSelector: string
  variant?: 'neutral' | 'ember-card' | 'cta'
}

export interface SlidingGlassGroupHandle {
  sync(immediate?: boolean): void
}

interface Spring1D {
  pos: number
  vel: number
  target: number
}

function stepSpring(s: Spring1D, dt: number, stiffness = 420, damping = 32): boolean {
  const disp = s.pos - s.target
  const force = -stiffness * disp - damping * s.vel
  s.vel += force * dt
  s.pos += s.vel * dt
  if (Math.abs(s.pos - s.target) < 0.15 && Math.abs(s.vel) < 1.0) {
    s.pos = s.target
    s.vel = 0
    return false
  }
  return true
}

export function attachSlidingGlassPill({
  container,
  itemSelector,
  variant = 'neutral',
  refract = false,
}: SlidingGlassGroupOptions): SlidingGlassGroupHandle | null {
  if (!container) return null

  container.classList.add('lg-pill-host')
  container.dataset.lgVariant = variant

  const lens = document.createElement('span')
  lens.className = `lg-pill-lens lg-pill-lens--${variant}`
  lens.setAttribute('aria-hidden', 'true')
  container.prepend(lens)

  const reduceMotion = window.matchMedia('(prefers-reduced-motion: reduce)')

  const sx: Spring1D = { pos: 0, vel: 0, target: 0 }
  const sy: Spring1D = { pos: 0, vel: 0, target: 0 }
  const sw: Spring1D = { pos: 0, vel: 0, target: 0 }
  const sh: Spring1D = { pos: 0, vel: 0, target: 0 }

  let initialized = false
  let rafId = 0
  let lastTs: number | null = null
  const paint = refract ? connectSlidingLens(container) : undefined
  let finger: { id: number; x: number; y: number } | null = null
  let dragging = false
  let keyboard = false

  function getItems(): HTMLElement[] {
    return [...container!.querySelectorAll<HTMLElement>(itemSelector)]
  }

  function getActiveItem(): HTMLElement | null {
    const items = getItems()
    return items.find((el) => el.classList.contains('is-active')) ?? items[0] ?? null
  }

  function applyTransform(stretchX = 1, stretchY = 1): void {
    // Size the resting box only when the target changes. Moving the lens then
    // needs a single compositor transform, including between unequal tabs.
    const x = sx.pos + (sw.pos - sw.target) / 2
    const y = sy.pos + (sh.pos - sh.target) / 2
    const scaleX = (sw.pos / sw.target) * stretchX
    const scaleY = (sh.pos / sh.target) * stretchY
    lens.style.transform = 'translate3d(' + x + 'px, ' + y + 'px, 0) scale(' + scaleX + ', ' + scaleY + ')'
  }

  function drawLens(): void {
    if (!paint) return
    if (reduceMotion.matches || (!dragging && !rafId)) {
      paint(null)
      return
    }
    paint({
      x: sx.pos + sw.pos / 2, y: sy.pos + sh.pos / 2,
      w: sw.pos * 1.055, h: sh.pos * 1.18,
    })
  }

  function tick(now: number): void {
    rafId = 0
    const dt = lastTs === null ? 1 / 60 : Math.min(0.032, Math.max(0.001, (now - lastTs) / 1000))
    lastTs = now

    if (reduceMotion.matches) {
      sync(true)
      return
    }
    const movingX = stepSpring(sx, dt)
    const movingY = stepSpring(sy, dt)
    const movingW = stepSpring(sw, dt, 460, 36)
    const movingH = stepSpring(sh, dt, 460, 36)

    const speedX = Math.min(1, Math.abs(sx.vel) / 1400)
    const speedY = Math.min(1, Math.abs(sy.vel) / 1400)
    const stretchX = 1 + speedX * 0.032 - speedY * 0.014
    const stretchY = 1 + speedY * 0.028 - speedX * 0.014
    applyTransform(stretchX, stretchY)

    if (movingX || movingY || movingW || movingH) {
      rafId = window.requestAnimationFrame(tick)
    } else {
      lastTs = null
      applyTransform(1, 1)
    }
    drawLens()
  }

  function sync(immediate = false): void {
    if (!container) return
    const active = getActiveItem()
    if (!active) {
      lens.style.opacity = '0'
      return
    }
    const hostRect = container.getBoundingClientRect()
    const itemRect = active.getBoundingClientRect()
    if (hostRect.width < 2 || itemRect.width < 2 || itemRect.height < 2) {
      initialized = false
      return
    }

    const tx = itemRect.left - hostRect.left - container.clientLeft
    const ty = itemRect.top - hostRect.top - container.clientTop
    const tw = itemRect.width
    const th = itemRect.height

    lens.style.opacity = '1'
    const radius = getComputedStyle(active).borderRadius
    if (radius) lens.style.borderRadius = radius

    sx.target = tx
    sy.target = ty
    if (sw.target !== tw) lens.style.width = tw + 'px'
    if (sh.target !== th) lens.style.height = th + 'px'
    sw.target = tw
    sh.target = th

    if (!initialized || immediate || keyboard || reduceMotion.matches) {
      if (rafId) {
        window.cancelAnimationFrame(rafId)
        rafId = 0
      }
      sx.pos = tx
      sy.pos = ty
      sw.pos = tw
      sh.pos = th
      sx.vel = sy.vel = sw.vel = sh.vel = 0
      initialized = true
      applyTransform(1, 1)
      drawLens()
      return
    }

    if (!rafId) {
      lastTs = null
      rafId = window.requestAnimationFrame(tick)
    }
  }

  // Dragging previews the choice. Commit once on release, never during a
  // scroll, on cancellation, or on an unrelated pointer's release.
  const hit = (event: PointerEvent) => {
    const el = document.elementFromPoint(event.clientX, event.clientY)?.closest<HTMLElement>(itemSelector)
    return el && container.contains(el) && !el.matches(':disabled') ? el : null
  }
  container.addEventListener('keydown', () => { keyboard = true })
  container.addEventListener('pointerdown', (event) => {
    keyboard = false
    if (finger || !event.isPrimary || event.button !== 0 || !hit(event)) return
    finger = { id: event.pointerId, x: event.clientX, y: event.clientY }
    lens.classList.add('is-pressed')
  })
  container.addEventListener('pointermove', (event) => {
    if (event.pointerType === 'mouse' && !reduceMotion.matches) {
      const rect = lens.getBoundingClientRect()
      if (!rect.width || !rect.height) return
      lens.style.setProperty('--lg-mx', ((event.clientX - rect.left) * 100 / rect.width) + '%')
      lens.style.setProperty('--lg-my', ((event.clientY - rect.top) * 100 / rect.height) + '%')
    }
    if (!finger || finger.id !== event.pointerId || !initialized) return
    if (!dragging && Math.hypot(event.clientX - finger.x, event.clientY - finger.y) < 6) return
    if (!dragging) {
      dragging = true
      container.setPointerCapture(event.pointerId)
      if (rafId) window.cancelAnimationFrame(rafId)
      rafId = 0
      lastTs = null
      sx.vel = sy.vel = sw.vel = sh.vel = 0
    }
    if (reduceMotion.matches) return
    const bounds = container.getBoundingClientRect()
    const vertical = getComputedStyle(container).flexDirection === 'column'
    const target = hit(event)?.getBoundingClientRect()
    const left = bounds.left + container.clientLeft
    const top = bounds.top + container.clientTop
    if (!vertical) sx.pos = Math.max(0, Math.min(container.clientWidth - sw.pos, event.clientX - left - sw.pos / 2))
    if (vertical || (target && target.height < container.clientHeight * 0.6)) {
      sy.pos = Math.max(0, Math.min(container.clientHeight - sh.pos, event.clientY - top - sh.pos / 2))
    }
    applyTransform()
    drawLens()
  }, { passive: true })

  function finish(event?: PointerEvent) {
    if (!finger || (event && event.pointerId !== finger.id)) return
    const commit = dragging && event?.type === 'pointerup' ? hit(event) : null
    finger = null
    const moved = dragging
    dragging = false
    lens.classList.remove('is-pressed')
    if (!moved) return
    if (commit && commit !== getActiveItem()) commit.click()
    else sync()
  }
  window.addEventListener('pointerup', finish)
  window.addEventListener('pointercancel', finish)
  window.addEventListener('blur', () => finish())
  container.addEventListener('lostpointercapture', finish)
  reduceMotion.addEventListener('change', () => sync(true))

  if (window.ResizeObserver) {
    new ResizeObserver(() => sync(true)).observe(container)
  } else {
    window.addEventListener('resize', () => sync(true), { passive: true })
  }

  if (document.fonts?.ready) {
    void document.fonts.ready.then(() => sync(true))
  }

  sync(true)
  return { sync }
}

/**
 * Attaches subtle pointer-reactive Liquid Glass specular rim sheen to hero/CTA surfaces
 * without modifying dimensions or DOM structure.
 */
export function attachLiquidSpecularSheen(selector: string): void {
  document.querySelectorAll<HTMLElement>(selector).forEach((el) => {
    el.classList.add('lg-specular-surface')
    el.addEventListener(
      'pointermove',
      (e) => {
        const r = el.getBoundingClientRect()
        if (r.width < 1 || r.height < 1) return
        const x = ((e.clientX - r.left) / r.width) * 100
        const y = ((e.clientY - r.top) / r.height) * 100
        el.style.setProperty('--lg-sx', `${x.toFixed(1)}%`)
        el.style.setProperty('--lg-sy', `${y.toFixed(1)}%`)
      },
      { passive: true },
    )
  })
}
