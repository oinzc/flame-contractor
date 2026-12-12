'use client'
// MIT — https://github.com/bilalgursen/liquid-glass (lean floating GlassToast without @ui-sdk / Tailwind)

import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from 'react'
import { createPortal } from 'react-dom'
import { CheckIcon, CloseIcon } from '../ui/Icons.tsx'
import { GlassLayer, type GlassOptics } from './glass-layer.tsx'
import {
  DEFAULT_TOAST_DURATION_MS,
  reduceToastQueue,
  type GlassToastAction,
  type GlassToastRecord,
  type GlassToastTone,
} from './policy.ts'

export interface PushToastOptions {
  id?: string
  dedupeKey?: string
  tone?: GlassToastTone
  message: string
  detail?: string
  durationMs?: number
  dismissible?: boolean
  action?: GlassToastAction
  onDismiss?: () => void
}

export interface GlassToastController {
  push: (options: PushToastOptions) => string
  dismiss: (id: string) => void
  dismissByKey: (dedupeKey: string) => void
  clear: () => void
}

const NOOP_CONTROLLER: GlassToastController = {
  push: () => '',
  dismiss: () => {},
  dismissByKey: () => {},
  clear: () => {},
}

const GlassToastContext = createContext<GlassToastController>(NOOP_CONTROLLER)

export function useGlassToast(): GlassToastController {
  return useContext(GlassToastContext)
}

const TOAST_OPTICS: GlassOptics = {
  borderColor: '#111111',
  borderAlpha: 0.1,
  refraction: 0.85,
  rim: 0.9,
  shadow: 0.72,
  shadowOffset: 0.65,
  dark: {
    tint: 0.84,
    tintColor: '#171a20',
    borderColor: '#ffffff',
    borderAlpha: 0.16,
  },
}

interface GlassToastCapsuleProps {
  toast: GlassToastRecord
  onDismiss: (id: string) => void
}

function GlassToastCapsule({ toast, onDismiss }: GlassToastCapsuleProps) {
  const [paused, setPaused] = useState(false)
  const [closing, setClosing] = useState(false)
  const closeTimerRef = useRef<number | null>(null)

  const handleClose = useCallback(() => {
    if (closing) return
    setClosing(true)
    const reduced =
      typeof window !== 'undefined' &&
      typeof window.matchMedia === 'function' &&
      window.matchMedia('(prefers-reduced-motion: reduce)').matches
    if (reduced) {
      toast.onDismiss?.()
      onDismiss(toast.id)
      return
    }
    closeTimerRef.current = window.setTimeout(() => {
      toast.onDismiss?.()
      onDismiss(toast.id)
    }, 170)
  }, [closing, onDismiss, toast])

  useEffect(() => {
    return () => {
      if (closeTimerRef.current !== null) {
        window.clearTimeout(closeTimerRef.current)
      }
    }
  }, [])

  useEffect(() => {
    if (paused || closing || toast.durationMs <= 0) return undefined
    const timer = window.setTimeout(handleClose, toast.durationMs)
    return () => window.clearTimeout(timer)
  }, [closing, handleClose, paused, toast.durationMs])

  const liveRole = toast.tone === 'error' || toast.tone === 'warn' ? 'alert' : 'status'

  return (
    <div
      role={liveRole}
      data-glass-host=""
      data-toast-tone={toast.tone}
      className={`fc-glass-toast is-tone-${toast.tone}${closing ? ' is-closing' : ''}`}
      onMouseEnter={() => setPaused(true)}
      onMouseLeave={() => setPaused(false)}
      onFocusCapture={() => setPaused(true)}
      onBlurCapture={() => setPaused(false)}
    >
      <GlassLayer
        material="clear"
        tint={0.74}
        blur={14}
        swell={false}
        pull={false}
        optics={TOAST_OPTICS}
      />
      <span className={`fc-glass-toast-indicator is-tone-${toast.tone}`} aria-hidden="true">
        {toast.tone === 'ok' ? (
          <CheckIcon width={13} height={13} />
        ) : (
          <span className="fc-glass-toast-dot" />
        )}
      </span>
      <div className="fc-glass-toast-body">
        <span className="fc-glass-toast-msg">{toast.message}</span>
        {toast.detail && <span className="fc-glass-toast-detail">{toast.detail}</span>}
      </div>
      {toast.action && (
        <button
          type="button"
          className="fc-glass-toast-action"
          onClick={() => {
            toast.action?.onClick()
          }}
        >
          {toast.action.label}
        </button>
      )}
      {toast.dismissible && (
        <button
          type="button"
          className="fc-glass-toast-close"
          aria-label="关闭提示"
          onClick={handleClose}
        >
          <CloseIcon width={13} height={13} />
        </button>
      )}
    </div>
  )
}

export interface GlassToastHostProps {
  toasts: readonly GlassToastRecord[]
  onDismiss: (id: string) => void
}

export function GlassToastHost({ toasts, onDismiss }: GlassToastHostProps) {
  if (toasts.length === 0 || typeof document === 'undefined') return null
  return createPortal(
    <div className="fc-glass-toast-region" aria-live="polite" aria-relevant="additions text">
      {toasts.map((item) => (
        <GlassToastCapsule key={item.id} toast={item} onDismiss={onDismiss} />
      ))}
    </div>,
    document.body,
  )
}

export function GlassToastProvider({ children }: { children: ReactNode }) {
  const [toasts, setToasts] = useState<GlassToastRecord[]>([])
  const seqRef = useRef(0)

  const dismiss = useCallback((id: string) => {
    setToasts((prev) => reduceToastQueue(prev, { type: 'dismiss', id }))
  }, [])

  const dismissByKey = useCallback((dedupeKey: string) => {
    setToasts((prev) => reduceToastQueue(prev, { type: 'dismissByKey', dedupeKey }))
  }, [])

  const clear = useCallback(() => {
    setToasts((prev) => reduceToastQueue(prev, { type: 'clear' }))
  }, [])

  const push = useCallback((options: PushToastOptions) => {
    seqRef.current += 1
    const id = options.id ?? `fc-toast-${Date.now()}-${seqRef.current}`
    const record: GlassToastRecord = {
      id,
      dedupeKey: options.dedupeKey,
      tone: options.tone ?? 'info',
      message: options.message,
      detail: options.detail,
      durationMs: options.durationMs ?? DEFAULT_TOAST_DURATION_MS,
      dismissible: options.dismissible ?? true,
      action: options.action,
      onDismiss: options.onDismiss,
    }
    setToasts((prev) => reduceToastQueue(prev, { type: 'push', toast: record }))
    return id
  }, [])

  const controller = useMemo<GlassToastController>(
    () => ({ push, dismiss, dismissByKey, clear }),
    [clear, dismiss, dismissByKey, push],
  )

  return (
    <GlassToastContext.Provider value={controller}>
      {children}
      <GlassToastHost toasts={toasts} onDismiss={dismiss} />
    </GlassToastContext.Provider>
  )
}

export default GlassToastProvider
