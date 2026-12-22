'use client'

import { useCallback, useEffect, useRef, useState } from 'react'

import type { GlassViewHandle, GlassViewSpec, GlassViewStats } from './runtime'

/**
 * Registers a canvas with the shared glass renderer. The spec is read fresh every
 * frame, so callers keep animation state in refs and simply return a new spec.
 */
export function useGlassCanvas(spec: GlassViewSpec) {
  const canvasRef = useRef<HTMLCanvasElement>(null)
  const [ready, setReady] = useState(false)
  const specRef = useRef<GlassViewSpec>({
    ...spec,
    onReadyChange: (next) => {
      setReady(next)
      spec.onReadyChange?.(next)
    },
  })
  specRef.current = {
    ...spec,
    onReadyChange: (next) => {
      setReady(next)
      spec.onReadyChange?.(next)
    },
  }
  const handle = useRef<GlassViewHandle | null>(null)

  useEffect(() => {
    const canvas = canvasRef.current
    if (!canvas) return
    let disposed = false
    // The renderer loads lazily: it is the control's own chunk, fetched when one is on the page.
    import('./runtime')
      .then(({ getGlassRuntime }) => getGlassRuntime())
      .then((runtime) => runtime.createView(canvas, () => specRef.current))
      .then((view) => {
        if (disposed) {
          view.dispose()
        } else {
          handle.current = view
        }
      })
      .catch((error) => {
        if (!disposed) setReady(false)
        console.warn('Liquid glass renderer unavailable', error)
      })
    return () => {
      disposed = true
      setReady(false)
      handle.current?.dispose()
      handle.current = null
    }
  }, [])

  // Any React render (new props, theme, size) repaints once.
  useEffect(() => {
    handle.current?.invalidate()
  })

  const invalidate = useCallback(() => handle.current?.invalidate(), [])
  /** Running totals of GPU passes for this canvas (zero until the renderer is up). */
  const stats = useCallback((): GlassViewStats => handle.current?.stats() ?? { renders: 0, ms: 0 }, [])
  return { canvasRef, invalidate, stats, ready }
}
