import { useLayoutEffect, useRef } from 'react'

// Each committed drawer mount owns its signal, including StrictMode effect replays.
export function useDrawerLifetime() {
  const lifetime = useRef<AbortSignal | null>(null)
  useLayoutEffect(() => {
    const controller = new AbortController()
    lifetime.current = controller.signal
    return () => controller.abort()
  }, [])
  return lifetime
}
