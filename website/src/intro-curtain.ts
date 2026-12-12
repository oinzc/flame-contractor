// Flame Contractor Website — Fullscreen Liquid Glass Intro Curtain & Flame Wave Sweep
// Driven by MIT-licensed pullPage / sweepPage / GlassSlideToConfirm from bilalgursen/liquid-glass

import {
  FLAME_SWEEP_COLORS,
  SWEEP,
  markIntroSeen,
  mountGlassSlideToConfirm,
  pullPage,
  resolveIntroGlobalKeyAction,
  resolveIntroSweepConfig,
  shouldAutoShowIntro,
  sweepFrom,
  sweepPage,
  type GlassSlideHandle,
} from './liquid-glass/index.ts'

export interface IntroCurtainOptions {
  onShow?: () => void
  onReveal?: () => void
}

export interface IntroCurtainHandle {
  isOpen(): boolean
  open(replay?: boolean): void
  skip(): void
  destroy(): void
}

interface DustParticle {
  x: number
  y: number
  r: number
  vx: number
  vy: number
  alpha: number
  phase: number
  speed: number
  warmth: number
}

function createDustCanvas(canvas: HTMLCanvasElement | null) {
  if (!canvas) {
    return {
      start() {},
      stop() {},
      setEnergy(_v: number) {},
      destroy() {},
    }
  }
  const ctx = canvas.getContext('2d')
  if (!ctx) {
    return {
      start() {},
      stop() {},
      setEnergy(_v: number) {},
      destroy() {},
    }
  }

  const reduced = window.matchMedia('(prefers-reduced-motion: reduce)')
  let width = 1
  let height = 1
  let dpr = 1
  let rafId = 0
  let running = false
  let lastTs = 0
  let clock = 0
  let energy = 0
  let targetEnergy = 0

  const count = 44
  const particles: DustParticle[] = Array.from({ length: count }, (_, i) => {
    const seed = (i + 1) * 97.31
    const hash = (n: number) => {
      const s = Math.sin(n * 127.1) * 43758.5453
      return s - Math.floor(s)
    }
    return {
      x: hash(seed + 1),
      y: hash(seed + 2),
      r: 0.75 + hash(seed + 3) * 1.45,
      vx: (hash(seed + 4) - 0.5) * 0.008,
      vy: -(0.005 + hash(seed + 5) * 0.011),
      alpha: 0.14 + hash(seed + 6) * 0.34,
      phase: hash(seed + 7) * Math.PI * 2,
      speed: 0.55 + hash(seed + 8) * 1.1,
      warmth: hash(seed + 9),
    }
  })

  const resize = () => {
    const rect = canvas.getBoundingClientRect()
    width = Math.max(1, Math.round(rect.width || window.innerWidth))
    height = Math.max(1, Math.round(rect.height || window.innerHeight))
    dpr = Math.min(window.devicePixelRatio || 1, 2)
    canvas.width = Math.round(width * dpr)
    canvas.height = Math.round(height * dpr)
  }

  const draw = (dt: number) => {
    clock += dt
    energy += (targetEnergy - energy) * Math.min(1, dt * 8)

    ctx.setTransform(dpr, 0, 0, dpr, 0, 0)
    ctx.clearRect(0, 0, width, height)

    // 极克制的中心微暖底层光晕（随滑块蓄力微微提亮）
    const glowRadius = Math.max(width, height) * (0.42 + energy * 0.12)
    const grad = ctx.createRadialGradient(
      width * 0.5,
      height * 0.54,
      0,
      width * 0.5,
      height * 0.54,
      glowRadius,
    )
    grad.addColorStop(0, `rgba(255, 114, 42, ${(0.075 + energy * 0.085).toFixed(3)})`)
    grad.addColorStop(0.45, `rgba(255, 168, 76, ${(0.025 + energy * 0.035).toFixed(3)})`)
    grad.addColorStop(0.78, `rgba(124, 92, 255, ${(0.012 + energy * 0.024).toFixed(3)})`)
    grad.addColorStop(1, 'rgba(7, 8, 10, 0)')
    ctx.fillStyle = grad
    ctx.fillRect(0, 0, width, height)

    const boost = 1 + energy * 2.2
    for (const p of particles) {
      if (!reduced.matches) {
        p.x += p.vx * dt * boost
        p.y += p.vy * dt * boost
        if (p.y < -0.04) {
          p.y = 1.04
          p.x = (p.x + 0.37) % 1
        }
        if (p.x < -0.04) p.x = 1.04
        if (p.x > 1.04) p.x = -0.04
      }

      const px = p.x * width
      const py = p.y * height
      const twinkle = 0.58 + 0.42 * Math.sin(clock * p.speed + p.phase)
      const a = Math.min(0.85, p.alpha * twinkle * (1 + energy * 0.45))

      let color: string
      if (p.warmth > 0.72) {
        color = `rgba(255, 140, 42, ${a.toFixed(3)})`
      } else if (p.warmth > 0.45) {
        color = `rgba(255, 206, 138, ${(a * 0.92).toFixed(3)})`
      } else if (p.warmth > 0.18) {
        color = `rgba(244, 245, 248, ${(a * 0.72).toFixed(3)})`
      } else {
        color = `rgba(148, 132, 255, ${(a * 0.65).toFixed(3)})`
      }

      ctx.beginPath()
      ctx.arc(px, py, p.r, 0, Math.PI * 2)
      ctx.fillStyle = color
      ctx.fill()
    }
  }

  const tick = (now: number) => {
    rafId = 0
    if (!running || document.hidden) return
    const dt = lastTs ? Math.min((now - lastTs) / 1000, 0.05) : 0.016
    lastTs = now
    draw(dt)
    if (!reduced.matches) {
      rafId = window.requestAnimationFrame(tick)
    }
  }

  const onResize = () => {
    if (!running) return
    resize()
    draw(0)
  }

  window.addEventListener('resize', onResize, { passive: true })

  return {
    start() {
      if (running) return
      running = true
      lastTs = 0
      resize()
      draw(0)
      if (!reduced.matches && !rafId) {
        rafId = window.requestAnimationFrame(tick)
      }
    },
    stop() {
      running = false
      if (rafId) {
        window.cancelAnimationFrame(rafId)
        rafId = 0
      }
    },
    setEnergy(v: number) {
      targetEnergy = Math.max(0, Math.min(1, v))
    },
    destroy() {
      this.stop()
      window.removeEventListener('resize', onResize)
    },
  }
}

function getSafeSessionStorage(): Storage | null {
  try {
    return window.sessionStorage
  } catch {
    return null
  }
}

export function initIntroCurtain(options: IntroCurtainOptions = {}): IntroCurtainHandle {
  const curtain = document.getElementById('intro-curtain') as HTMLElement | null
  const slideHost = document.getElementById('intro-slide-host') as HTMLElement | null
  const skipBtn = document.getElementById('intro-skip') as HTMLButtonElement | null
  const dustCanvas = document.getElementById('intro-dust') as HTMLCanvasElement | null

  if (!curtain || !slideHost) {
    delete document.documentElement.dataset.introActive
    return {
      isOpen: () => false,
      open() {},
      skip() {},
      destroy() {},
    }
  }

  const reduced = window.matchMedia('(prefers-reduced-motion: reduce)')
  const dust = createDustCanvas(dustCanvas)

  let isOpen = false
  let closing = false
  let slideHandle: GlassSlideHandle | null = null
  let stopPull: (() => void) | null = null
  let fadeTimer = 0
  let sweepGuardTimer = 0
  let destroyed = false

  const clearPull = () => {
    if (stopPull) {
      stopPull()
      stopPull = null
    }
  }

  const clearSweepGuard = () => {
    window.clearTimeout(sweepGuardTimer)
    sweepGuardTimer = 0
  }

  const finishReveal = () => {
    if (destroyed) return
    window.clearTimeout(fadeTimer)
    clearPull()
    dust.stop()
    dust.setEnergy(0)
    isOpen = false
    closing = false
    curtain.classList.remove('is-fading', 'is-animating')
    curtain.hidden = true
    delete document.documentElement.dataset.introActive
    document.body.style.overflow = ''
    options.onReveal?.()
  }

  const triggerSweepOrFade = (trigger: 'slide' | 'skip', anchorEl: Element | null) => {
    if (closing || !isOpen) return
    closing = true
    clearSweepGuard()
    markIntroSeen(getSafeSessionStorage())

    const cfg = resolveIntroSweepConfig(trigger)
    const fallbackFade = () => {
      if (reduced.matches) {
        finishReveal()
        return
      }
      curtain.classList.add('is-fading')
      fadeTimer = window.setTimeout(finishReveal, 220)
    }

    if (anchorEl && !reduced.matches) {
      const workWait = trigger === 'slide' ? Math.min(cfg.tune.gather, SWEEP.gather) : 0
      const work = workWait > 0 ? new Promise<void>((r) => window.setTimeout(r, workWait)) : Promise.resolve()
      let started = false
      try {
        started = sweepPage({
          ...sweepFrom(anchorEl, cfg.from),
          under: null,
          colors: [...FLAME_SWEEP_COLORS],
          tune: cfg.tune,
          work,
          change: () => {
            finishReveal()
          },
        })
      } catch {
        started = false
      }
      if (started) {
        // 防御性保护：若浏览器窗口被遮挡/切后台导致 rAF 暂停，超时后主动释放 ViewTransition，避免阻塞主页点击
        const maxGuardMs =
          trigger === 'skip'
            ? 450
            : Math.round(cfg.tune.gather + cfg.tune.snap + cfg.tune.beat + (cfg.tune.wave.travel + 0.85) * 1000)
        sweepGuardTimer = window.setTimeout(() => {
          if (destroyed) return
          if (isOpen) finishReveal()
          if (trigger === 'skip') {
            window.setTimeout(() => {
              if (!destroyed && document.documentElement.hasAttribute('data-sweep')) {
                window.dispatchEvent(new Event('wheel'))
              }
            }, Math.round(cfg.tune.wave.travel * 1000 + 250))
          } else if (document.documentElement.hasAttribute('data-sweep')) {
            window.dispatchEvent(new Event('wheel'))
          }
        }, maxGuardMs)
        return
      }
    }

    if (trigger === 'slide' && !reduced.matches) {
      fadeTimer = window.setTimeout(fallbackFade, 260)
    } else {
      fallbackFade()
    }
  }

  const ensureSlideMounted = () => {
    if (slideHandle) return slideHandle
    slideHandle = mountGlassSlideToConfirm(slideHost, {
      label: '右滑开启探索',
      pendingLabel: '点燃中',
      successLabel: '已开启',
      threshold: 0.84,
      hint: true,
      shimmer: true,
      fill: false,
      mirror: true,
      onProgress: (p) => {
        dust.setEnergy(p)
      },
      onConfirm: () => {
        triggerSweepOrFade('slide', slideHost)
        return new Promise<void>((resolve) => window.setTimeout(resolve, 180))
      },
    })
    return slideHandle
  }

  const open = (replay = false) => {
    if (destroyed) return
    window.clearTimeout(fadeTimer)
    closing = false
    isOpen = true

    if (replay) {
      try {
        window.scrollTo({ top: 0, behavior: 'instant' as ScrollBehavior })
      } catch {
        window.scrollTo(0, 0)
      }
    }

    document.documentElement.dataset.introActive = 'true'
    document.body.style.overflow = 'hidden'
    curtain.classList.remove('is-fading', 'is-animating')
    curtain.hidden = false
    options.onShow?.()

    const handle = ensureSlideMounted()
    handle.reset()
    clearPull()
    if (!reduced.matches) {
      stopPull = pullPage(handle.slider, 'center')
    }

    // 强制重排以重新播放模糊到清晰分段入场动效
    void curtain.offsetWidth
    curtain.classList.add('is-animating')
    dust.start()
  }

  const skip = () => {
    if (!isOpen || closing) return
    triggerSweepOrFade('skip', skipBtn ?? slideHost)
  }

  const onSkipClick = () => {
    skip()
  }

  const onKeyDown = (e: KeyboardEvent) => {
    const target = e.target as HTMLElement | null
    const action = resolveIntroGlobalKeyAction({
      key: e.key,
      repeat: e.repeat,
      isOpen,
      closing,
      targetIsSkip: target === skipBtn,
      targetInsideSlide: Boolean(target && slideHost.contains(target)),
    })
    if (action === 'skip') {
      e.preventDefault()
      skip()
      return
    }
    if (action === 'confirm') {
      e.preventDefault()
      const handle = ensureSlideMounted()
      handle.confirmProgrammatically()
    }
  }

  skipBtn?.addEventListener('click', onSkipClick)
  document.addEventListener('keydown', onKeyDown)

  // 根据 sessionStorage、prefers-reduced-motion 与 URL 参数决定是否自动显示开场幕布
  const shouldOpen = shouldAutoShowIntro({
    storage: getSafeSessionStorage(),
    reducedMotion: reduced.matches,
    search: window.location.search,
  })

  if (shouldOpen) {
    open(false)
  } else {
    delete document.documentElement.dataset.introActive
    curtain.hidden = true
  }

  return {
    isOpen: () => isOpen,
    open,
    skip,
    destroy() {
      destroyed = true
      window.clearTimeout(fadeTimer)
      clearSweepGuard()
      clearPull()
      dust.destroy()
      slideHandle?.destroy()
      slideHandle = null
      skipBtn?.removeEventListener('click', onSkipClick)
      document.removeEventListener('keydown', onKeyDown)
      delete document.documentElement.dataset.introActive
      document.body.style.overflow = ''
    },
  }
}
