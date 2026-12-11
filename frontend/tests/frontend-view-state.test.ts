import test from 'node:test'
import assert from 'node:assert/strict'
import { observeCardHeight } from '../src/hooks/useViewportPageSize.ts'
import { syncSchedulerDraft } from '../src/lib/schedulerDraft.ts'

const initial = {
  scanInterval: '6',
  graceMinutes: '30',
  alwaysSend: false,
  skipOfficialLitToday: false,
}

test('scheduler polling preserves edited fields and only syncs changed clean fields', () => {
  const current = { server: initial, values: { ...initial, scanInterval: '' } }
  assert.equal(syncSchedulerDraft(current, { ...initial }), current)
  const next = { ...initial, scanInterval: '8', graceMinutes: '45', alwaysSend: true }
  assert.deepEqual(syncSchedulerDraft(current, next), {
    server: next,
    values: { ...next, scanInterval: '' },
  })
})

test('saving syncs normalized values while preserving edits made during the save', () => {
  const submitted = { ...initial, scanInterval: '08', graceMinutes: '15' }
  const current = { server: initial, values: { ...submitted, graceMinutes: '20' } }
  const saved = { ...submitted, scanInterval: '8' }
  assert.deepEqual(syncSchedulerDraft(current, saved, submitted), {
    server: saved,
    values: { ...saved, graceMinutes: '20' },
  })
})

test('card height updates once after a resize burst and cleanup discards pending work', (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] })
  const originalWindow = globalThis.window
  const originalObserver = globalThis.ResizeObserver
  let observerCallback: ResizeObserverCallback
  let disconnected = false
  const frames = new Map<number, FrameRequestCallback>()
  let frameId = 0
  globalThis.window = {
    setTimeout,
    clearTimeout,
    requestAnimationFrame: (callback: FrameRequestCallback) => {
      frames.set(++frameId, callback)
      return frameId
    },
    cancelAnimationFrame: (id: number) => frames.delete(id),
  } as unknown as Window & typeof globalThis
  globalThis.ResizeObserver = class {
    constructor(callback: ResizeObserverCallback) { observerCallback = callback }
    observe() {}
    disconnect() { disconnected = true }
  } as unknown as typeof ResizeObserver
  try {
    const read = () => { throw new Error('contentRect height should avoid a layout read') }
    const card = {
      get clientHeight() { return read() },
      getBoundingClientRect: read,
    } as unknown as HTMLDivElement
    const heights: number[] = []
    const stop = observeCardHeight(card, (height) => heights.push(height))
    const resize = (height: number) =>
      observerCallback([{ contentRect: { height } }] as ResizeObserverEntry[], {} as ResizeObserver)
    const draw = () => {
      const callbacks = [...frames.values()]
      frames.clear()
      callbacks.forEach((callback) => callback(0))
    }
    resize(400)
    draw()
    t.mock.timers.tick(80)
    resize(510)
    resize(512.8)
    draw()
    t.mock.timers.tick(119)
    assert.deepEqual(heights, [])
    t.mock.timers.tick(1)
    assert.deepEqual(heights, [512])
    resize(620)
    draw()
    resize(650)
    stop()
    t.mock.timers.tick(120)
    draw()
    assert.deepEqual(heights, [512])
    assert.equal(disconnected, true)
  } finally {
    globalThis.window = originalWindow
    globalThis.ResizeObserver = originalObserver
  }
})

test('date formatters are reused and keep locale formatting and timezone rollover', async (t) => {
  const calls: Array<Intl.DateTimeFormatOptions | undefined> = []
  const nativeFormatter = Intl.DateTimeFormat
  t.mock.method(Intl, 'DateTimeFormat', function (locales?: string, options?: Intl.DateTimeFormatOptions) {
    calls.push(options)
    return new nativeFormatter(locales, options)
  })
  const { dateInAccountTimezone } = await import('../src/lib/date.ts')
  const { formatDateTime, formatTimeHM } = await import('../src/lib/format.ts')
  const iso = '2026-11-17T19:30:00Z'
  const date = new Date(iso)
  for (let repeat = 0; repeat < 2; repeat += 1) {
    assert.equal(dateInAccountTimezone(date, ''), '2026-11-18')
    assert.equal(dateInAccountTimezone(date, 'Asia/Shanghai'), '2026-11-18')
    assert.equal(dateInAccountTimezone(date, 'America/New_York'), '2026-11-17')
    assert.equal(formatDateTime(iso), date.toLocaleString('zh-CN', { hour12: false }))
    assert.equal(formatTimeHM(iso), date.toLocaleTimeString('zh-CN', { hour12: false }))
  }
  assert.equal(calls.length, 4)
  assert.equal(dateInAccountTimezone(date, 'Invalid/Zone'), '2026-11-17')
})

test('feedback detail transport honors cancellation even if fetch resolves after abort', async () => {
  const { fetchFeedbackThread } = await import('../src/lib/feedback.ts')
  const controller = new AbortController()
  let requestSignal: AbortSignal | null | undefined
  let resolveFetch: (response: Response) => void
  const pending = fetchFeedbackThread(52, {
    endpoint: 'https://feedback.example.com',
    signal: controller.signal,
    fetchImpl: async (_input, options) => {
      requestSignal = options?.signal
      return new Promise<Response>((resolve) => { resolveFetch = resolve })
    },
  })
  controller.abort()
  resolveFetch!(Response.json({ issue: { issueNumber: 52 }, comments: [] }))
  const result = await pending
  assert.equal(requestSignal?.aborted, true)
  assert.equal(result.ok, false)
})
