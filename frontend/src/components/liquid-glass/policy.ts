// Pure policy, navigation, toast queue, and slide-confirm state helpers for Liquid Glass UI.
// Kept framework- and DOM-free so unit tests run directly in Node.

export const FLAME_SWEEP_COLORS = ['#ff5a1f', '#ff8c2a', '#ffc46b', '#7c5cff'] as const

export type GlassRenderMode = 'webgl' | 'css-fallback' | 'disabled'

export interface GlassCapabilityInput {
  webgl2Supported: boolean
  reducedMotion: boolean
  disabled?: boolean
}

export function resolveGlassRenderMode({
  webgl2Supported,
  reducedMotion,
  disabled = false,
}: GlassCapabilityInput): GlassRenderMode {
  if (disabled) return 'disabled'
  if (!webgl2Supported || reducedMotion) return 'css-fallback'
  return 'webgl'
}

export interface LoginSweepCapabilityInput {
  webgl2Supported: boolean
  reducedMotion: boolean
  supportsViewTransitions: boolean
  documentHidden: boolean
  hasSourceElement: boolean
}

export function canTriggerLoginSweep({
  webgl2Supported,
  reducedMotion,
  supportsViewTransitions,
  documentHidden,
  hasSourceElement,
}: LoginSweepCapabilityInput): boolean {
  return (
    hasSourceElement &&
    webgl2Supported &&
    !reducedMotion &&
    supportsViewTransitions &&
    !documentHidden
  )
}

export interface TabOptionDescriptor<K extends string = string> {
  key: K
  disabled?: boolean
}

export function resolveNextTabValue<K extends string>(
  options: readonly TabOptionDescriptor<K>[],
  currentValue: K | null,
  key: string,
  orientation: 'horizontal' | 'vertical' = 'horizontal',
): K | null {
  const enabled = options.filter((item) => !item.disabled)
  if (enabled.length === 0) return null

  if (key === 'Home') return enabled[0].key
  if (key === 'End') return enabled[enabled.length - 1].key

  const nextKeys = orientation === 'vertical' ? ['ArrowDown'] : ['ArrowRight']
  const prevKeys = orientation === 'vertical' ? ['ArrowUp'] : ['ArrowLeft']

  let delta = 0
  if (nextKeys.includes(key)) delta = 1
  else if (prevKeys.includes(key)) delta = -1
  else return null

  const currentIdx = enabled.findIndex((item) => item.key === currentValue)
  if (currentIdx < 0) {
    return delta > 0 ? enabled[0].key : enabled[enabled.length - 1].key
  }
  const nextIdx = (currentIdx + delta + enabled.length) % enabled.length
  return enabled[nextIdx].key
}

export interface SlideReleaseInput {
  progress: number
  threshold?: number
  velocityPxPerMs?: number
  flickFrom?: number
  flickSpeed?: number
  eventType: 'pointerup' | 'pointercancel'
}

export function evaluateSlideRelease({
  progress,
  threshold = 0.9,
  velocityPxPerMs = 0,
  flickFrom = 0.5,
  flickSpeed = 0.6,
  eventType,
}: SlideReleaseInput): 'confirm' | 'spring-back' {
  if (eventType !== 'pointerup') return 'spring-back'
  const clamped = Math.min(1, Math.max(0, progress))
  if (clamped >= threshold) return 'confirm'
  if (clamped >= flickFrom && velocityPxPerMs >= flickSpeed) return 'confirm'
  return 'spring-back'
}

export type SlideKeyActionResult =
  | { mode: 'ignore'; nextProgress: number }
  | { mode: 'hold'; nextProgress: number }
  | { mode: 'keys'; nextProgress: number }
  | { mode: 'confirm'; nextProgress: 1 }
  | { mode: 'reset'; nextProgress: 0 }

export function evaluateSlideKeyAction(
  key: string,
  currentProgress: number,
  repeat = false,
): SlideKeyActionResult {
  const clamped = Math.min(1, Math.max(0, currentProgress))
  if (key === ' ' || key === 'Enter') {
    if (repeat) return { mode: 'ignore', nextProgress: clamped }
    return { mode: 'hold', nextProgress: clamped }
  }
  if (key === 'Home') {
    return { mode: 'reset', nextProgress: 0 }
  }
  if (key === 'End') {
    if (repeat) return { mode: 'ignore', nextProgress: clamped }
    return { mode: 'confirm', nextProgress: 1 }
  }
  const step =
    key === 'ArrowRight' || key === 'ArrowUp'
      ? 0.1
      : key === 'ArrowLeft' || key === 'ArrowDown'
        ? -0.1
        : key === 'PageUp'
          ? 0.25
          : key === 'PageDown'
            ? -0.25
            : 0
  if (step === 0) return { mode: 'ignore', nextProgress: clamped }
  const next = Math.min(1, Math.max(0, Number((clamped + step).toFixed(4))))
  if (next >= 0.999) {
    if (repeat) return { mode: 'ignore', nextProgress: clamped }
    return { mode: 'confirm', nextProgress: 1 }
  }
  if (next <= 0.001) return { mode: 'reset', nextProgress: 0 }
  return { mode: 'keys', nextProgress: next }
}

export type SlideMachinePhase = 'idle' | 'pending' | 'success'

export interface SlideMachineState {
  phase: SlideMachinePhase
  failed: boolean
  locked: boolean
}

export type SlideMachineAction =
  | { type: 'commit' }
  | { type: 'resolve' }
  | { type: 'reject' }
  | { type: 'reset' }

export const INITIAL_SLIDE_MACHINE_STATE: SlideMachineState = {
  phase: 'idle',
  failed: false,
  locked: false,
}

export function reduceSlideConfirmState(
  state: SlideMachineState,
  action: SlideMachineAction,
): SlideMachineState {
  switch (action.type) {
    case 'commit':
      if (state.phase !== 'idle') return state
      return { phase: 'pending', failed: false, locked: true }
    case 'resolve':
      if (state.phase !== 'pending') return state
      return { phase: 'success', failed: false, locked: true }
    case 'reject':
      if (state.phase !== 'pending') return state
      return { phase: 'idle', failed: true, locked: false }
    case 'reset':
      return { phase: 'idle', failed: false, locked: false }
  }
}

export type GlassToastTone = 'ok' | 'info' | 'warn' | 'error'

export interface GlassToastAction {
  label: string
  onClick: () => void
}

export interface GlassToastRecord {
  id: string
  dedupeKey?: string
  tone: GlassToastTone
  message: string
  detail?: string
  durationMs: number
  dismissible: boolean
  action?: GlassToastAction
  onDismiss?: () => void
}

export const DEFAULT_TOAST_DURATION_MS = 4500
export const MAX_VISIBLE_TOASTS = 3

export type ToastQueueAction =
  | { type: 'push'; toast: GlassToastRecord }
  | { type: 'dismiss'; id: string }
  | { type: 'dismissByKey'; dedupeKey: string }
  | { type: 'clear' }

export function reduceToastQueue(
  queue: readonly GlassToastRecord[],
  action: ToastQueueAction,
  maxVisible = MAX_VISIBLE_TOASTS,
): GlassToastRecord[] {
  switch (action.type) {
    case 'push': {
      const filtered = queue.filter((item) => {
        if (item.id === action.toast.id) return false
        if (action.toast.dedupeKey && item.dedupeKey === action.toast.dedupeKey) return false
        return true
      })
      const next = [...filtered, action.toast]
      return next.length > maxVisible ? next.slice(next.length - maxVisible) : next
    }
    case 'dismiss':
      return queue.filter((item) => item.id !== action.id)
    case 'dismissByKey':
      return queue.filter((item) => item.dedupeKey !== action.dedupeKey)
    case 'clear':
      return []
  }
}
