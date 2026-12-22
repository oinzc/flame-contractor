const MAX_RETRY_DELAY_MS = 30_000

export function pollRetryDelay(baseMs: number, failures: number): number {
  return Math.min(MAX_RETRY_DELAY_MS, baseMs * 2 ** Math.max(0, failures - 1))
}

export function startForegroundPolling(
  poll: (signal: AbortSignal) => Promise<boolean>,
  options: {
    intervalMs: number
    retryBaseMs?: number
    onError?: (error: unknown) => boolean | void
  },
): () => void {
  let timer: number | undefined
  let inFlight: AbortController | null = null
  let failures = 0
  let stopped = false
  const canPoll = () => !stopped && !document.hidden

  function clearTimer() {
    if (timer !== undefined) window.clearTimeout(timer)
    timer = undefined
  }

  function schedule(delay: number) {
    if (!canPoll() || inFlight || timer !== undefined) return
    timer = window.setTimeout(() => {
      timer = undefined
      void run()
    }, delay)
  }

  function onVisibilityChange() {
    if (canPoll()) schedule(0)
    else {
      clearTimer()
      inFlight?.abort()
    }
  }

  function onOnline() {
    if (!canPoll()) return
    clearTimer()
    schedule(0)
  }

  function stop() {
    if (stopped) return
    stopped = true
    clearTimer()
    inFlight?.abort()
    document.removeEventListener('visibilitychange', onVisibilityChange)
    window.removeEventListener('online', onOnline)
  }

  async function run() {
    if (!canPoll()) return
    const controller = new AbortController()
    inFlight = controller
    let delay = options.intervalMs
    try {
      const keepPolling = await poll(controller.signal)
      if (!controller.signal.aborted) {
        if (!keepPolling) stop()
        failures = 0
      }
    } catch (error) {
      if (!controller.signal.aborted) {
        if (options.onError?.(error) === false) stop()
        failures += 1
        delay = pollRetryDelay(options.retryBaseMs ?? options.intervalMs, failures)
      }
    } finally {
      inFlight = null
      schedule(controller.signal.aborted ? 0 : delay)
    }
  }

  document.addEventListener('visibilitychange', onVisibilityChange)
  window.addEventListener('online', onOnline)
  schedule(0)
  return stop
}
