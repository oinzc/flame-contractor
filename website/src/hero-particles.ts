/**
 * Flame Contractor — Official Flame Emblem Digitile Particle Matrix
 * Renders Flame Contractor's official monochrome flame silhouette as pinned micro-square
 * particles behind the Hero copy, with localized pointer ripple + scatter and click wave pulses
 * synchronized over the WebGL optical water surface.
 */

export interface HeroParticlesHandle {
  pointCount: number
  setTheme(isLight: boolean): void
  pulse(clientX: number, clientY: number): void
  pause(): void
  resume(): void
}

interface FlamePoint {
  x: number
  y: number
  angleA: number
  angleB: number
  freqA: number
  freqB: number
  phaseA: number
  phaseB: number
  coreProximity: number
}

interface ClickRing {
  x: number
  y: number
  bornAt: number
}

interface TransformState {
  isCompact: boolean
  silhouetteSize: number
  pointStep: number
  centerX: number
  centerY: number
  groupScale: number
  scaleY: number
  rotation: number
}

const FLAME_PATH_D =
  'M56,29 C57.5,38 73,45 73,59 C73,69.5 64.5,78 54,78 C43.5,78 35,69.5 35,59 C35,51.5 38,45.5 41.8,41.5 C41.4,46.2 43.5,49.5 46.2,49.8 C44.5,42.5 48.5,34.5 56,29 Z M54.5,51.5 C55.8,56.2 61.5,59.2 61.5,64.5 C61.5,68.9 58.1,72.5 54,72.5 C49.9,72.5 46.5,68.9 46.5,64.5 C46.5,60.8 48.9,58.2 50.8,56.5 C50.8,58.7 51.9,59.8 53,59.8 C52.3,56.8 53.1,53.8 54.5,51.5 Z'

const SAMPLE_SIZE = 64

function hash(n: number): number {
  const s = Math.sin(n * 127.1) * 43758.5453
  return s - Math.floor(s)
}

function clamp(v: number, lo: number, hi: number): number {
  return Math.min(hi, Math.max(lo, v))
}

function mix(a: number, b: number, t: number): number {
  return a + (b - a) * t
}

function sampleFlamePoints(): FlamePoint[] {
  const sampleCanvas = document.createElement('canvas')
  sampleCanvas.width = SAMPLE_SIZE
  sampleCanvas.height = SAMPLE_SIZE
  const sampleCtx = sampleCanvas.getContext('2d', { willReadFrequently: true })
  if (!sampleCtx) return []

  sampleCtx.clearRect(0, 0, SAMPLE_SIZE, SAMPLE_SIZE)
  const scale = 56 / 49
  sampleCtx.save()
  sampleCtx.translate(32, 32)
  sampleCtx.scale(scale, scale)
  sampleCtx.translate(-54, -53.5)
  sampleCtx.fillStyle = '#ffffff'
  sampleCtx.fill(new Path2D(FLAME_PATH_D), 'evenodd')
  sampleCtx.restore()

  const data = sampleCtx.getImageData(0, 0, SAMPLE_SIZE, SAMPLE_SIZE).data
  const alphaGrid = new Uint8Array(SAMPLE_SIZE * SAMPLE_SIZE)
  for (let i = 0; i < SAMPLE_SIZE * SAMPLE_SIZE; i += 1) {
    alphaGrid[i] = data[i * 4 + 3]
  }

  const points: FlamePoint[] = []
  for (let y = 0; y < SAMPLE_SIZE; y += 1) {
    for (let x = 0; x < SAMPLE_SIZE; x += 1) {
      if (alphaGrid[y * SAMPLE_SIZE + x] <= 110) continue

      let neighbors = 0
      for (let oy = -2; oy <= 2; oy += 1) {
        for (let ox = -2; ox <= 2; ox += 1) {
          if (!ox && !oy) continue
          const nx = x + ox
          const ny = y + oy
          if (
            nx >= 0 &&
            ny >= 0 &&
            nx < SAMPLE_SIZE &&
            ny < SAMPLE_SIZE &&
            alphaGrid[ny * SAMPLE_SIZE + nx] > 110
          ) {
            neighbors += 1
          }
        }
      }
      if (!neighbors) continue

      const seed = y * SAMPLE_SIZE + x + 1
      const dxCore = (x - 32) / 28
      const dyCore = (y - 38) / 28
      const coreProximity = clamp(1 - Math.hypot(dxCore, dyCore), 0, 1)

      points.push({
        x,
        y,
        angleA: hash(seed + 23) * Math.PI * 2,
        angleB: hash(seed + 211) * Math.PI * 2,
        freqA: 4.8 + hash(seed + 67) * 3.2,
        freqB: 5.6 + hash(seed + 307) * 2.6,
        phaseA: hash(seed + 101) * Math.PI * 2,
        phaseB: hash(seed + 401) * Math.PI * 2,
        coreProximity,
      })
    }
  }
  return points
}

export interface HeroParticlesOptions {
  startPaused?: boolean
}

export function initHeroParticles(options: HeroParticlesOptions = {}): HeroParticlesHandle | null {
  const hero = document.querySelector<HTMLElement>('.hero')
  const canvas = document.getElementById('hero-particles') as HTMLCanvasElement | null
  if (!hero || !canvas) return null

  const ctx = canvas.getContext('2d')
  if (!ctx) return null

  const points = sampleFlamePoints()
  const compact = window.matchMedia('(max-width: 960px)')
  const reduceMotion = window.matchMedia('(prefers-reduced-motion: reduce)')

  let width = 1
  let height = 1
  let dpr = 1
  let visible = true
  let paused = Boolean(options.startPaused)
  let heroPageX = 0
  let heroPageY = 0
  let rafId = 0
  let sceneTime = 0
  let lastTs = 0
  let targetTheme = document.documentElement.dataset.theme === 'light' ? 1 : 0
  let currentTheme = targetTheme
  const idleLayer = document.createElement('canvas')
  const idleCtx = idleLayer.getContext('2d')
  let idleSpan = 0
  let idleTheme = -1
  let idleCompact = false

  const pointer = { x: 0, y: 0, active: false }
  let pointerStrength = 0
  const clickRings: ClickRing[] = []

  function getTransformState(time: number): TransformState {
    const scroll = clamp((window.scrollY - heroPageY) / Math.max(1, height * 0.65), 0, 1)
    const isCompact = compact.matches
    const silhouetteSize = isCompact
      ? Math.min(340, width * 0.84, height * 0.44)
      : Math.min(640, width * 0.46, height * 0.86)
    const pointStep = silhouetteSize / SAMPLE_SIZE
    const floatY = Math.sin(time * 0.42) * (isCompact ? 3 : 6)
    const centerX = width * (isCompact ? 0.56 : 0.30)
    const centerY = height * (isCompact ? 0.23 : 0.48) + floatY + scroll * (isCompact ? 14 : 22)
    const groupScale = 0.97 * (1 - 0.32 * scroll)
    const rotation = 0.025 * Math.sin(time * 0.26)
    const scaleY = groupScale * (1 + Math.sin(time * 0.08) * 0.02)

    return {
      isCompact,
      silhouetteSize,
      pointStep,
      centerX,
      centerY,
      groupScale,
      scaleY,
      rotation,
    }
  }

  function clientToLocal(clientX: number, clientY: number, state: TransformState): { localX: number; localY: number } {
    const px = clientX + window.scrollX - heroPageX
    const py = clientY + window.scrollY - heroPageY
    const dx = px - state.centerX
    const dy = py - state.centerY
    const cosR = Math.cos(-state.rotation)
    const sinR = Math.sin(-state.rotation)
    const rx = dx * cosR - dy * sinR
    const ry = dx * sinR + dy * cosR
    return {
      localX: rx / Math.max(0.001, state.groupScale),
      localY: ry / Math.max(0.001, state.scaleY),
    }
  }

  function pointColor(point: FlamePoint, baseAlpha: number, energy: number): string {
    const darkR = mix(214, 245, point.coreProximity * 0.22)
    const darkG = 222
    const darkB = mix(236, 202, point.coreProximity * 0.22)

    const lightR = mix(56, 218, point.coreProximity * 0.48)
    const lightG = mix(74, 92, point.coreProximity * 0.48)
    const lightB = mix(108, 24, point.coreProximity * 0.48)

    const baseR = mix(darkR, lightR, currentTheme)
    const baseG = mix(darkG, lightG, currentTheme)
    const baseB = mix(darkB, lightB, currentTheme)

    const hotR = mix(251, 234, currentTheme)
    const hotG = mix(168, 88, currentTheme)
    const hotB = mix(92, 12, currentTheme)

    const r = Math.round(mix(baseR, hotR, energy))
    const g = Math.round(mix(baseG, hotG, energy))
    const b = Math.round(mix(baseB, hotB, energy))

    const maxAlpha = mix(0.64, 0.66, currentTheme)
    const alphaBoost = mix(0.42, 0.40, currentTheme)
    const alpha = Math.min(maxAlpha, baseAlpha + energy * alphaBoost)

    return `rgba(${r}, ${g}, ${b}, ${alpha.toFixed(3)})`
  }

  function renderFrame(): void {
    if (!ctx) return
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0)
    ctx.clearRect(0, 0, width, height)
    if (!points.length) return

    const t = reduceMotion.matches ? 0 : sceneTime
    const state = getTransformState(t)
    const { isCompact, silhouetteSize, pointStep, centerX, centerY, groupScale, scaleY, rotation } = state
    const pointSize = Math.max(1.5, pointStep * 0.30)
    const halfGrid = SAMPLE_SIZE / 2
    const mouseRadius = silhouetteSize * 0.22

    const dxPtr = pointer.x - centerX
    const dyPtr = pointer.y - centerY
    const cosR = Math.cos(-rotation)
    const sinR = Math.sin(-rotation)
    const mouseX = (dxPtr * cosR - dyPtr * sinR) / Math.max(0.001, groupScale)
    const mouseY = (dxPtr * sinR + dyPtr * cosR) / Math.max(0.001, scaleY)

    for (let i = clickRings.length - 1; i >= 0; i -= 1) {
      if (sceneTime - clickRings[i].bornAt > 1.6) {
        clickRings.splice(i, 1)
      }
    }

    ctx.save()
    ctx.translate(centerX, centerY)
    ctx.rotate(rotation)
    ctx.scale(groupScale, scaleY)

    const darkBaseAlpha = isCompact ? 0.14 : 0.19
    const lightBaseAlpha = isCompact ? 0.17 : 0.23
    const baseAlpha = mix(darkBaseAlpha, lightBaseAlpha, currentTheme)
    const interactive = !reduceMotion.matches && pointerStrength > 0.01
    const hasRings = !reduceMotion.matches && clickRings.length > 0
    if (idleCtx && !interactive && !hasRings && Math.abs(currentTheme - targetTheme) < 0.000001) {
      // Composite the local dot grid with the original drift, rotation and scroll transform.
      const span = silhouetteSize + pointSize + 2
      const pixels = Math.max(1, Math.ceil(span * dpr * 2))
      if (idleLayer.width !== pixels || idleSpan !== span || idleTheme !== targetTheme || idleCompact !== isCompact) {
        idleLayer.width = pixels
        idleLayer.height = pixels
        idleSpan = span
        idleTheme = targetTheme
        idleCompact = isCompact
        const scale = pixels / span
        idleCtx.setTransform(scale, 0, 0, scale, pixels / 2, pixels / 2)
        for (const point of points) {
          idleCtx.fillStyle = pointColor(point, baseAlpha, 0)
          idleCtx.fillRect(
            (point.x - halfGrid) * pointStep - pointSize / 2,
            (point.y - halfGrid) * pointStep - pointSize / 2,
            pointSize,
            pointSize,
          )
        }
      }
      ctx.drawImage(idleLayer, -span / 2, -span / 2, span, span)
      ctx.restore()
      return
    }

    if (interactive) {
      const glow = ctx.createRadialGradient(mouseX, mouseY, 0, mouseX, mouseY, mouseRadius)
      if (currentTheme < 0.5) {
        glow.addColorStop(0, `rgba(251, 184, 128, ${(0.14 * pointerStrength).toFixed(3)})`)
        glow.addColorStop(0.38, `rgba(214, 224, 240, ${(0.065 * pointerStrength).toFixed(3)})`)
        glow.addColorStop(1, 'rgba(97, 124, 160, 0)')
      } else {
        glow.addColorStop(0, `rgba(234, 88, 12, ${(0.14 * pointerStrength).toFixed(3)})`)
        glow.addColorStop(0.42, `rgba(251, 146, 60, ${(0.065 * pointerStrength).toFixed(3)})`)
        glow.addColorStop(1, 'rgba(234, 88, 12, 0)')
      }
      ctx.fillStyle = glow
      ctx.beginPath()
      ctx.arc(mouseX, mouseY, mouseRadius, 0, Math.PI * 2)
      ctx.fill()
    }

    const ringSpeed = silhouetteSize * 0.58
    const ringSigma = Math.max(1, pointStep * 3.6)

    for (let i = 0; i < points.length; i += 1) {
      const point = points[i]
      const targetX = (point.x - halfGrid) * pointStep
      const targetY = (point.y - halfGrid) * pointStep
      let x = targetX
      let y = targetY

      let mouseInfluence = 0
      if (interactive) {
        const mouseDx = targetX - mouseX
        const mouseDy = targetY - mouseY
        const mouseDistance = Math.hypot(mouseDx, mouseDy)
        if (mouseDistance < mouseRadius && mouseDistance > 0.1) {
          const f = 1 - mouseDistance / mouseRadius
          mouseInfluence = f * f * (3 - 2 * f)
          const wave = Math.sin((mouseDistance / pointStep) * 1.35 - t * 10.5)
          const direction = Math.atan2(mouseDy, mouseDx)
          const randomPulseA = Math.sin(t * point.freqA + point.phaseA)
          const randomPulseB = Math.cos(t * point.freqB + point.phaseB)
          const randomForce = mouseInfluence * pointerStrength * pointStep * 2.85
          const rippleForce = mouseInfluence * pointerStrength * pointStep * wave * 0.65

          x += Math.cos(point.angleA) * randomPulseA * randomForce
          y += Math.sin(point.angleA) * randomPulseA * randomForce
          x += Math.cos(point.angleB) * randomPulseB * randomForce * 0.42
          y += Math.sin(point.angleB) * randomPulseB * randomForce * 0.42
          x += Math.cos(direction) * rippleForce
          y += Math.sin(direction) * rippleForce
        }
      }

      let ringEnergy = 0
      if (hasRings) {
        for (let rIdx = 0; rIdx < clickRings.length; rIdx += 1) {
          const ring = clickRings[rIdx]
          const age = sceneTime - ring.bornAt
          if (age < 0 || age > 1.6) continue
          const rx = targetX - ring.x
          const ry = targetY - ring.y
          const dist = Math.hypot(rx, ry)
          const radius = age * ringSpeed
          const delta = dist - radius
          const band = Math.exp(-(delta * delta) / (2 * ringSigma * ringSigma))
          const fade = 1 - age / 1.6
          const strength = band * fade * fade
          if (strength > 0.01 && dist > 0.1) {
            const push = strength * pointStep * 2.1
            x += (rx / dist) * push
            y += (ry / dist) * push
            ringEnergy = Math.max(ringEnergy, strength)
          }
        }
      }

      const energy = clamp(mouseInfluence * pointerStrength + ringEnergy, 0, 1)

      ctx.fillStyle = pointColor(point, baseAlpha, energy)
      ctx.fillRect(x - pointSize / 2, y - pointSize / 2, pointSize, pointSize)
    }

    ctx.restore()
  }

  function resize(): void {
    if (!hero || !canvas) return
    const rect = hero.getBoundingClientRect()
    heroPageX = rect.left + window.scrollX
    heroPageY = rect.top + window.scrollY
    width = Math.max(1, Math.round(rect.width))
    height = Math.max(1, Math.round(rect.height))
    dpr = Math.min(window.devicePixelRatio || 1, 2)
    const cw = Math.max(1, Math.round(width * dpr))
    const ch = Math.max(1, Math.round(height * dpr))
    if (canvas.width !== cw || canvas.height !== ch) {
      canvas.width = cw
      canvas.height = ch
    }
    renderFrame()
  }

  function tick(now: number): void {
    rafId = 0
    if (paused || !visible || document.hidden || reduceMotion.matches) return

    const dt = lastTs ? Math.min((now - lastTs) / 1000, 0.05) : 0.016
    lastTs = now
    sceneTime += dt

    currentTheme += (targetTheme - currentTheme) * Math.min(1, dt * 8)
    const ptrTarget = pointer.active ? 1 : 0
    const ptrEaseRate = ptrTarget > pointerStrength ? 0.26 : 0.12
    pointerStrength += (ptrTarget - pointerStrength) * Math.min(1, ptrEaseRate * (dt * 60))

    renderFrame()
    rafId = window.requestAnimationFrame(tick)
  }

  function start(): void {
    if (paused) return
    if (reduceMotion.matches) {
      currentTheme = targetTheme
      renderFrame()
      return
    }
    if (!rafId && visible && !document.hidden) {
      lastTs = 0
      rafId = window.requestAnimationFrame(tick)
    }
  }

  function stop(): void {
    if (rafId) {
      window.cancelAnimationFrame(rafId)
      rafId = 0
    }
  }

  function addClickRing(clientX: number, clientY: number): void {
    if (paused || reduceMotion.matches) return
    const state = getTransformState(sceneTime)
    const pos = clientToLocal(clientX, clientY, state)
    clickRings.push({ x: pos.localX, y: pos.localY, bornAt: sceneTime })
    if (clickRings.length > 4) clickRings.shift()
    start()
  }

  hero.addEventListener(
    'pointermove',
    (e) => {
      if (paused || reduceMotion.matches) return
      pointer.x = e.clientX + window.scrollX - heroPageX
      pointer.y = e.clientY + window.scrollY - heroPageY
      pointer.active = true
      start()
    },
    { passive: true },
  )

  hero.addEventListener(
    'pointerdown',
    (e) => {
      if (paused || reduceMotion.matches) return
      if (e.target instanceof Element && e.target.closest('button, a, input, textarea')) return
      pointer.x = e.clientX + window.scrollX - heroPageX
      pointer.y = e.clientY + window.scrollY - heroPageY
      pointer.active = true
      addClickRing(e.clientX, e.clientY)
    },
    { passive: true },
  )

  hero.addEventListener(
    'pointerleave',
    () => {
      pointer.active = false
    },
    { passive: true },
  )

  document.addEventListener('visibilitychange', () => {
    if (document.hidden) stop()
    else start()
  })

  if (reduceMotion.addEventListener) {
    reduceMotion.addEventListener('change', () => {
      if (reduceMotion.matches) {
        stop()
        currentTheme = targetTheme
        renderFrame()
      } else {
        start()
      }
    })
  }

  if (window.ResizeObserver) {
    new ResizeObserver(resize).observe(hero)
  }
  window.addEventListener('resize', resize, { passive: true })

  if (window.IntersectionObserver) {
    new IntersectionObserver(
      (entries) => {
        visible = entries[0] ? entries[0].isIntersecting : true
        if (visible) start()
        else stop()
      },
      { threshold: 0.02 },
    ).observe(hero)
  }

  resize()
  if (!paused) start()

  return {
    pointCount: points.length,
    pause() {
      paused = true
      pointer.active = false
      stop()
    },
    resume() {
      if (!paused) return
      paused = false
      resize()
      start()
    },
    setTheme(isLight: boolean) {
      targetTheme = isLight ? 1 : 0
      if (reduceMotion.matches) {
        currentTheme = targetTheme
        renderFrame()
      } else {
        start()
      }
    },
    pulse(clientX: number, clientY: number) {
      addClickRing(clientX, clientY)
    },
  }
}
