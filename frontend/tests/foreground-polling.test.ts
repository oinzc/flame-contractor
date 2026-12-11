import assert from 'node:assert/strict'
import test from 'node:test'
import { api } from '../src/api.ts'
import { pollRetryDelay, startForegroundPolling } from '../src/lib/foregroundPolling.ts'

test('poll retries back off exponentially and never exceed the cap', () => {
  assert.deepEqual([1, 2, 3, 4, 5, 200].map((failures) => pollRetryDelay(1200, failures)),
    [1200, 2400, 4800, 9600, 19200, 30_000])
})

test('foreground polling pauses hidden, continues when navigator.onLine is false for loopback, wakes on online, and stops after a terminal result', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] })
  const page = Object.assign(new EventTarget(), { hidden: true })
  const browser = Object.assign(new EventTarget(), { setTimeout, clearTimeout })
  const network = { onLine: false }
  const properties = ['document', 'window', 'navigator'] as const
  for (const [index, value] of [page, browser, network].entries()) {
    const key = properties[index]
    const previous = Object.getOwnPropertyDescriptor(globalThis, key)
    Object.defineProperty(globalThis, key, { configurable: true, value })
    t.after(() => {
      if (previous) Object.defineProperty(globalThis, key, previous)
      else Reflect.deleteProperty(globalThis, key)
    })
  }

  const signals: AbortSignal[] = []
  let failOnce = false
  const stop = startForegroundPolling(async (signal) => {
    signals.push(signal)
    if (signals.length === 1) {
      await new Promise<void>((resolve) => signal.addEventListener('abort', () => resolve()))
      return true
    }
    if (signals.length === 2 && !failOnce) {
      failOnce = true
      throw new Error('transient')
    }
    return false
  }, { intervalMs: 800, retryBaseMs: 5_000 })
  t.after(stop)

  t.mock.timers.tick(1000)
  assert.equal(signals.length, 0)
  // Even with navigator.onLine === false, becoming visible must poll local loopback backend.
  page.hidden = false
  page.dispatchEvent(new Event('visibilitychange'))
  t.mock.timers.tick(1)
  assert.equal(signals.length, 1)

  // Hiding the page pauses polling and aborts the in-flight request.
  page.hidden = true
  page.dispatchEvent(new Event('visibilitychange'))
  assert.equal(signals[0].aborted, true)
  t.mock.timers.tick(1000)
  assert.equal(signals.length, 1)
  await Promise.resolve()
  await Promise.resolve()

  // Returning visible triggers attempt #2 which fails and backs off for 5000ms.
  page.hidden = false
  page.dispatchEvent(new Event('visibilitychange'))
  t.mock.timers.tick(1)
  await Promise.resolve()
  await Promise.resolve()
  assert.equal(signals.length, 2)

  // Firing 'online' immediately wakes from backoff instead of waiting 5000ms.
  network.onLine = true
  browser.dispatchEvent(new Event('online'))
  t.mock.timers.tick(1)
  await Promise.resolve()
  await Promise.resolve()
  assert.equal(signals.length, 3)
  t.mock.timers.tick(10_000)
  assert.equal(signals.length, 3)
})

test('qrImageSnapshot supports conditional If-None-Match 304 and refreshes when ETag changes', async (t) => {
  const originalFetch = globalThis.fetch
  const previousStorage = Object.getOwnPropertyDescriptor(globalThis, 'localStorage')
  Object.defineProperty(globalThis, 'localStorage', {
    configurable: true,
    value: { getItem: () => null, setItem: () => {}, removeItem: () => {} },
  })
  const seenHeaders: Array<string | null> = []
  let call = 0
  globalThis.fetch = (async (_input, init) => {
    call += 1
    const headers = new Headers(init?.headers)
    seenHeaders.push(headers.get('If-None-Match'))
    if (call === 1) {
      return new Response(new Uint8Array([1, 2, 3]), {
        status: 200,
        headers: { 'Content-Type': 'image/png', ETag: '"qr-v1"' },
      })
    }
    if (call === 2) {
      return new Response(null, { status: 304 })
    }
    return new Response(new Uint8Array([4, 5, 6, 7]), {
      status: 200,
      headers: { 'Content-Type': 'image/png', ETag: '"qr-v2"' },
    })
  }) as typeof fetch
  t.after(() => {
    globalThis.fetch = originalFetch
    if (previousStorage) Object.defineProperty(globalThis, 'localStorage', previousStorage)
    else Reflect.deleteProperty(globalThis, 'localStorage')
  })

  const first = await api.qrImageSnapshot('acc-1', { ifNoneMatch: null })
  assert.ok(first)
  assert.equal(first.etag, '"qr-v1"')
  assert.equal(first.blob.size, 3)

  const unchanged = await api.qrImageSnapshot('acc-1', { ifNoneMatch: first.etag })
  assert.equal(unchanged, null)

  const rotated = await api.qrImageSnapshot('acc-1', { ifNoneMatch: first.etag })
  assert.ok(rotated)
  assert.equal(rotated.etag, '"qr-v2"')
  assert.equal(rotated.blob.size, 4)
  assert.deepEqual(seenHeaders, [null, '"qr-v1"', '"qr-v1"'])
})
