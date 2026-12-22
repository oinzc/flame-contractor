import {
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  type CSSProperties,
  type KeyboardEvent,
  type PointerEvent,
} from 'react'

import { formatClockHhmm, parseClockHhmm } from '../../lib/workspace.ts'
import { stepSpring, type Spring } from './engine'

/**
 * 24-hour HH:mm Drum Reel Picker using Liquid Glass's DATE_REEL cylinder geometry & physics.
 * Defaults to 1-minute precision (`minuteStep = 1`) and `maxMinutes` clamping so existing arbitrary
 * user schedules (e.g. "08:23" or "23:54") are preserved 100% faithfully without rounding.
 */
export const DATE_REEL = {
  row: 28,
  angle: (21 * Math.PI) / 180,
  radius: 2.32,
  depth: 4,
  fade: 1.55,
  drag: 32,
  friction: 3,
  spring: { omega: 17.5, zeta: 1.04 },
  set: { omega: 12.75, zeta: 1.04 },
  wheel: 48,
  wheelSpring: { omega: 52.5, zeta: 1.18 },
  stagger: 0.06,
}

const SIDE = 4
const NODES = SIDE * 2 + 1
const mod = (a: number, n: number) => ((a % n) + n) % n
const pad2 = (v: number) => String(v).padStart(2, '0')

type ReelKind = 'hour' | 'minute'
type Spec = {
  type: ReelKind
  count: number
  step: number
  label: (v: number) => string
}

type ReelState = {
  spec: Spec
  pos: number
  target: number
  value: number
  motion: 'rest' | 'drag' | 'glide' | 'spring' | 'wheel'
  spring: Spring
  pace: { omega: number; zeta: number }
  rate: number
  wait: number
  commit: boolean
  wheelTarget: number
  wheelIdle: number
  drag: {
    y0: number
    pos0: number
    samples: { t: number; y: number }[]
    moved: number
    pointer: number
  } | null
  drum: HTMLElement[]
  lens: HTMLElement[]
  shown: string[]
}

const valueAt = (spec: Spec, i: number) => mod(i, spec.count) * spec.step
const indexOfValue = (spec: Spec, v: number) => mod(Math.round(v / spec.step), spec.count)

class ClockReelsEngine {
  reels = new Map<ReelKind, ReelState>()
  raf = 0
  last = 0
  reduced = false
  onCommit: (kind: ReelKind, val: number) => void = () => {}

  wake() {
    if (this.raf || typeof window === 'undefined') return
    this.last = performance.now()
    this.raf = requestAnimationFrame(this.frame)
  }

  stop() {
    cancelAnimationFrame(this.raf)
    this.raf = 0
  }

  frame = (now: number) => {
    this.raf = 0
    const dt = Math.min(0.05, Math.max(0, (now - this.last) / 1000))
    this.last = now
    let moving = false
    for (const reel of this.reels.values()) {
      if (this.step(reel, dt)) moving = true
      this.draw(reel)
    }
    if (moving) this.wake()
  }

  settle(
    reel: ReelState,
    target: number,
    { commit = false, wait = 0, pace = DATE_REEL.spring } = {},
  ) {
    reel.target = target
    reel.pace = pace
    reel.commit = false
    reel.wait = wait
    reel.motion = 'spring'
    reel.spring.x = reel.pos
    if (this.reduced) reel.wait = 0
    if (commit) this.commitTarget(reel, target)
    this.wake()
  }

  commitTarget(reel: ReelState, rawTarget: number) {
    const nextVal = valueAt(reel.spec, rawTarget)
    reel.value = nextVal
    this.onCommit(reel.spec.type, nextVal)
  }

  step(reel: ReelState, dt: number): boolean {
    if (reel.motion === 'rest' || reel.motion === 'drag') return false
    if (reel.wait > 0) {
      reel.wait -= dt
      return true
    }
    if (this.reduced) {
      if (reel.motion === 'wheel') {
        const delta = reel.wheelTarget - reel.target
        const snapped =
          Math.abs(delta) < 1e-4
            ? Math.round(reel.wheelTarget)
            : delta > 0
              ? reel.target + Math.max(1, Math.round(delta))
              : reel.target + Math.min(-1, Math.round(delta))
        reel.target = snapped
        reel.wheelTarget = snapped
        if (reel.commit) {
          reel.commit = false
          this.commitTarget(reel, snapped)
        }
      }
      reel.pos = reel.target
      return this.rest(reel)
    }
    if (reel.motion === 'glide') {
      const left = (reel.target - reel.pos) * Math.exp(-reel.rate * dt)
      reel.pos = reel.target - left
      reel.spring.v = reel.rate * left
      if (Math.abs(left) < 0.002) {
        reel.pos = reel.target
        return this.rest(reel)
      }
      return true
    }
    if (reel.motion === 'wheel') {
      reel.wheelIdle += dt
      if (reel.wheelIdle > 0.14) {
        const snapped = Math.round(reel.wheelTarget)
        reel.wheelTarget = snapped
        if (reel.commit) {
          reel.commit = false
          this.commitTarget(reel, snapped)
        }
      }
      const moving = stepSpring(reel.spring, reel.wheelTarget, DATE_REEL.wheelSpring, dt)
      reel.pos = reel.spring.x
      if (!moving && reel.wheelIdle > 0.14) {
        reel.target = reel.wheelTarget
        return this.rest(reel)
      }
      return true
    }
    const moving = stepSpring(reel.spring, reel.target, reel.pace, dt)
    reel.pos = reel.spring.x
    return moving || !this.rest(reel)
  }

  rest(reel: ReelState) {
    const { spec } = reel
    reel.motion = 'rest'
    reel.spring.v = 0
    const wrapped = mod(reel.target, spec.count)
    reel.pos += wrapped - reel.target
    reel.target = wrapped
    reel.spring.x = reel.pos
    if (reel.commit) {
      reel.commit = false
      this.commitTarget(reel, reel.target)
    }
    return false
  }

  draw(reel: ReelState) {
    const { row, angle, radius, depth, fade } = DATE_REEL
    const R = radius * row
    const D = depth * R
    const base = Math.round(reel.pos)
    for (let k = -SIDE; k <= SIDE; k++) {
      const i = base + k
      const slot = mod(i, NODES)
      const off = i - reel.pos
      const theta = off * angle
      const text = reel.spec.label(valueAt(reel.spec, i))
      const visible = Math.abs(theta) < Math.PI / 2 - 1e-3
      const cos = Math.cos(theta)
      const p = D / (D + R * (1 - cos))
      const transform = visible
        ? `translate3d(0px, ${(R * Math.sin(theta)).toFixed(2)}px, 0px) scale(${p.toFixed(4)}, ${(p * cos).toFixed(4)})`
        : 'scale(0)'
      const opacity = visible ? Math.pow(cos, fade).toFixed(3) : '0'
      for (const [nodes, isLens] of [
        [reel.drum, false],
        [reel.lens, true],
      ] as const) {
        const node = nodes[slot]
        if (!node) continue
        const cacheIdx = slot + (isLens ? NODES : 0)
        if (reel.shown[cacheIdx] !== text) {
          node.textContent = text
          reel.shown[cacheIdx] = text
        }
        node.style.transform = transform
        node.style.opacity = isLens ? (visible ? '1' : '0') : opacity
      }
    }
  }
}

export interface GlassClockReelProps {
  id?: string
  label: string
  value: string // "HH:mm"
  minuteStep?: 1 | 5
  maxMinutes?: number
  onChange: (hhmm: string) => void
}

export function GlassClockReel({
  id,
  label,
  value,
  minuteStep = 1,
  maxMinutes = 23 * 60 + 59,
  onChange,
}: GlassClockReelProps) {
  const { hour, minute } = parseClockHhmm(value, '08:30')
  const engine = useMemo(() => new ClockReelsEngine(), [])
  const latestRef = useRef({ hour, minute, maxMinutes, onChange })
  latestRef.current = { hour, minute, maxMinutes, onChange }

  const alignReelsToValues = (targetHour: number, targetMinute: number, stagger = true) => {
    const pairs: [ReelKind, number, number][] = [
      ['hour', targetHour, 0],
      ['minute', targetMinute, stagger ? DATE_REEL.stagger : 0],
    ]
    for (const [kind, val, wait] of pairs) {
      const reel = engine.reels.get(kind)
      if (!reel || reel.motion === 'drag') continue
      const n = reel.spec.count
      const want = indexOfValue(reel.spec, val)
      const activeBase = reel.motion === 'wheel' ? Math.round(reel.wheelTarget) : reel.target
      const current = mod(activeBase, n)
      reel.value = want * reel.spec.step
      reel.commit = false
      if (want === current && reel.motion !== 'wheel') continue
      let d = mod(want - current, n)
      if (d > n / 2) d -= n
      const settledTarget = activeBase + d
      reel.wheelTarget = settledTarget
      engine.settle(reel, settledTarget, { wait, pace: DATE_REEL.set })
    }
  }

  engine.onCommit = (kind, val) => {
    const cur = latestRef.current
    const rawH = kind === 'hour' ? val : (engine.reels.get('hour')?.value ?? cur.hour)
    const rawM = kind === 'minute' ? val : (engine.reels.get('minute')?.value ?? cur.minute)
    const unclamped = rawH * 60 + rawM
    const total = Math.max(0, Math.min(cur.maxMinutes, unclamped))
    const clampedH = Math.floor(total / 60)
    const clampedM = total % 60
    cur.onChange(formatClockHhmm(clampedH, clampedM))
    if (total !== unclamped) {
      alignReelsToValues(clampedH, clampedM, false)
    }
    queueMicrotask(() => {
      const latest = latestRef.current
      alignReelsToValues(latest.hour, latest.minute, false)
    })
  }

  useEffect(() => {
    const media = window.matchMedia('(prefers-reduced-motion: reduce)')
    const sync = () => {
      engine.reduced = media.matches
    }
    sync()
    media.addEventListener('change', sync)
    return () => {
      media.removeEventListener('change', sync)
      engine.stop()
    }
  }, [engine])

  const specs = useMemo(
    () => ({
      hour: {
        type: 'hour' as const,
        count: 24,
        step: 1,
        label: (v: number) => `${pad2(v)} 时`,
      },
      minute: {
        type: 'minute' as const,
        count: Math.floor(60 / minuteStep),
        step: minuteStep,
        label: (v: number) => `${pad2(v)} 分`,
      },
    }),
    [minuteStep],
  )

  useLayoutEffect(() => {
    alignReelsToValues(hour, minute, true)
  }, [engine, hour, minute, maxMinutes])

  const height = Math.round(2 * DATE_REEL.radius * DATE_REEL.row)

  return (
    <div className="lg-reel-card" role="group" aria-labelledby={id ? `${id}-label` : undefined} aria-label={id ? undefined : label}>
      <div className="lg-reel-head">
        <span className="fc-label" id={id ? `${id}-label` : undefined}>
          {label}
        </span>
        <span className="lg-reel-readout fc-mono">{`${pad2(hour)}:${pad2(minute)}`}</span>
      </div>
      <div className="lg-reel-stage" style={{ height }}>
        <div
          aria-hidden="true"
          className="lg-reel-band"
          style={{ top: height / 2 - DATE_REEL.row / 2, height: DATE_REEL.row }}
        />
        <ClockColumn
          id={id ? `${id}-hour` : undefined}
          spec={specs.hour}
          value={hour}
          ariaLabel={`${label}（小时）`}
          engine={engine}
          height={height}
        />
        <span className="lg-reel-colon fc-mono" aria-hidden="true">
          :
        </span>
        <ClockColumn
          id={id ? `${id}-minute` : undefined}
          spec={specs.minute}
          value={minute}
          ariaLabel={`${label}（分钟）`}
          engine={engine}
          height={height}
        />
      </div>
    </div>
  )
}

function ClockColumn({
  id,
  spec,
  value,
  ariaLabel,
  engine,
  height,
}: {
  id?: string
  spec: Spec
  value: number
  ariaLabel: string
  engine: ClockReelsEngine
  height: number
}) {
  const hostRef = useRef<HTMLDivElement>(null)
  const drumRef = useRef<HTMLSpanElement>(null)
  const lensRef = useRef<HTMLSpanElement>(null)
  const digitBuf = useRef<{ text: string; at: number }>({ text: '', at: 0 })
  const latestValueRef = useRef(value)
  latestValueRef.current = value

  useLayoutEffect(() => {
    const at = indexOfValue(spec, value)
    let reel = engine.reels.get(spec.type)
    if (!reel) {
      reel = {
        spec,
        pos: at,
        target: at,
        value: at * spec.step,
        motion: 'rest',
        spring: { x: at, v: 0 },
        pace: DATE_REEL.spring,
        rate: DATE_REEL.friction,
        wait: 0,
        commit: false,
        wheelTarget: at,
        wheelIdle: 0,
        drag: null,
        drum: [],
        lens: [],
        shown: [],
      }
      engine.reels.set(spec.type, reel)
    } else if (reel.spec !== spec) {
      reel.spec = spec
      reel.pos = reel.target = reel.spring.x = at
    }
    reel.drum = Array.from(drumRef.current?.children ?? []) as HTMLElement[]
    reel.lens = Array.from(lensRef.current?.children ?? []) as HTMLElement[]
    reel.shown = []
    engine.draw(reel)
  }, [engine, spec, value])

  useEffect(() => () => void engine.reels.delete(spec.type), [engine, spec.type])

  useEffect(() => {
    const node = hostRef.current
    if (!node) return
    const onWheel = (e: WheelEvent) => {
      const reel = engine.reels.get(spec.type)
      if (!reel) return
      e.preventDefault()
      const dy =
        e.deltaMode === 1
          ? e.deltaY * 16
          : e.deltaMode === 2
            ? e.deltaY * node.clientHeight
            : e.deltaY
      if (reel.motion !== 'wheel') {
        reel.wheelTarget = reel.motion === 'rest' ? reel.target : reel.pos
        reel.spring.x = reel.pos
      }
      reel.motion = 'wheel'
      reel.commit = true
      reel.wait = 0
      reel.wheelIdle = 0
      reel.wheelTarget += dy / DATE_REEL.wheel
      if (!engine.reduced) {
        engine.commitTarget(reel, Math.round(reel.wheelTarget))
      }
      engine.wake()
    }
    node.addEventListener('wheel', onWheel, { passive: false })
    return () => node.removeEventListener('wheel', onWheel)
  }, [engine, spec.type])

  const onPointerDown = (e: PointerEvent<HTMLDivElement>) => {
    const reel = engine.reels.get(spec.type)
    if (!reel || e.button !== 0) return
    e.preventDefault()
    e.currentTarget.focus({ preventScroll: true })
    e.currentTarget.setPointerCapture(e.pointerId)
    reel.motion = 'drag'
    reel.wait = 0
    reel.drag = {
      y0: e.clientY,
      pos0: reel.pos,
      samples: [{ t: performance.now(), y: e.clientY }],
      moved: 0,
      pointer: e.pointerId,
    }
  }

  const onPointerMove = (e: PointerEvent<HTMLDivElement>) => {
    const reel = engine.reels.get(spec.type)
    const drag = reel?.drag
    if (!reel || !drag || drag.pointer !== e.pointerId) return
    drag.moved = Math.max(drag.moved, Math.abs(e.clientY - drag.y0))
    drag.samples.push({ t: performance.now(), y: e.clientY })
    if (drag.samples.length > 8) drag.samples.shift()
    reel.pos = drag.pos0 - (e.clientY - drag.y0) / DATE_REEL.drag
    engine.draw(reel)
  }

  const onPointerUp = (e: PointerEvent<HTMLDivElement>) => {
    const reel = engine.reels.get(spec.type)
    const drag = reel?.drag
    if (!reel || !drag || drag.pointer !== e.pointerId) return
    reel.drag = null
    if (e.type !== 'pointerup') {
      const cur = indexOfValue(spec, latestValueRef.current)
      reel.value = cur * spec.step
      const base = mod(Math.round(reel.pos), spec.count)
      let d = mod(cur - base, spec.count)
      if (d > spec.count / 2) d -= spec.count
      engine.settle(reel, Math.round(reel.pos) + d, { commit: false })
      return
    }
    if (drag.moved < 4) {
      const box = e.currentTarget.getBoundingClientRect()
      const R = DATE_REEL.radius * DATE_REEL.row
      const y = Math.max(-1, Math.min(1, (e.clientY - (box.top + box.height / 2)) / R))
      const rows = Math.asin(y) / DATE_REEL.angle
      engine.settle(reel, Math.round(reel.pos + rows), { commit: true })
      return
    }
    const now = performance.now()
    const recent = drag.samples.filter((s) => now - s.t < 60)
    const first = recent[0]
    const end = recent[recent.length - 1]
    const span = first && end ? (end.t - first.t) / 1000 : 0
    const v = span > 0.004 ? -((end.y - first.y) / DATE_REEL.drag) / span : 0
    reel.spring.v = v
    if (Math.abs(v) > 0.5) {
      const target = Math.round(reel.pos + v / DATE_REEL.friction)
      const rate = v / (target - reel.pos)
      if (rate > 1 && rate < 8) {
        reel.target = target
        reel.rate = rate
        reel.motion = 'glide'
        reel.commit = false
        reel.wait = 0
        engine.commitTarget(reel, target)
        engine.wake()
        return
      }
      engine.settle(reel, target, { commit: true })
      reel.spring.v = v
      return
    }
    engine.settle(reel, Math.round(reel.pos), { commit: true })
  }

  const onKeyDown = (e: KeyboardEvent<HTMLDivElement>) => {
    const reel = engine.reels.get(spec.type)
    if (!reel) return
    const deltaMap: Record<string, number> = {
      ArrowUp: -1,
      ArrowDown: 1,
      PageUp: -4,
      PageDown: 4,
    }
    if (e.key in deltaMap) {
      e.preventDefault()
      engine.settle(reel, Math.round(reel.target + deltaMap[e.key]), {
        commit: true,
        pace: DATE_REEL.spring,
      })
      return
    }
    if (/^\d$/.test(e.key)) {
      e.preventDefault()
      const now = performance.now()
      const merged =
        now - digitBuf.current.at < 750 && digitBuf.current.text.length < 2
          ? digitBuf.current.text + e.key
          : e.key
      digitBuf.current = { text: merged, at: now }
      const maxVal = spec.type === 'hour' ? 23 : 59
      const parsed = Math.min(maxVal, Number(merged))
      const want = indexOfValue(spec, parsed)
      const cur = mod(reel.target, spec.count)
      let d = mod(want - cur, spec.count)
      if (d > spec.count / 2) d -= spec.count
      engine.settle(reel, reel.target + d, { commit: true, pace: DATE_REEL.spring })
    }
  }

  const itemStyle: CSSProperties = {
    height: DATE_REEL.row,
    marginTop: -DATE_REEL.row / 2,
    lineHeight: `${DATE_REEL.row}px`,
    opacity: 0,
  }

  return (
    <div
      id={id}
      ref={hostRef}
      role="spinbutton"
      tabIndex={0}
      aria-label={ariaLabel}
      aria-valuemin={0}
      aria-valuemax={spec.type === 'hour' ? 23 : 59}
      aria-valuenow={value}
      aria-valuetext={spec.label(value)}
      onPointerDown={onPointerDown}
      onPointerMove={onPointerMove}
      onPointerUp={onPointerUp}
      onPointerCancel={onPointerUp}
      onKeyDown={onKeyDown}
      className="lg-reel-col fc-mono"
      style={{ height }}
    >
      <span ref={drumRef} aria-hidden="true" className="lg-reel-drum">
        {Array.from({ length: NODES }, (_, i) => (
          <span key={i} className="lg-reel-item" style={itemStyle} />
        ))}
      </span>
      <span
        ref={lensRef}
        aria-hidden="true"
        className="lg-reel-window"
        style={{ top: height / 2 - DATE_REEL.row / 2, height: DATE_REEL.row }}
      >
        {Array.from({ length: NODES }, (_, i) => (
          <span
            key={i}
            className="lg-reel-item"
            style={{ ...itemStyle, top: DATE_REEL.row / 2 }}
          />
        ))}
      </span>
    </div>
  )
}
