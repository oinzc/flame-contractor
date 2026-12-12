import test from 'node:test'
import assert from 'node:assert/strict'
import {
  BASELINE_TAG,
  handleWebsiteRequest,
  isAllowedDownloadUrl,
  type CacheLike,
  type ExecutionContextLike,
  type ReleaseEnv,
} from '../worker/release.ts'

function createMemoryCache(): { cache: CacheLike; store: Map<string, Response> } {
  const store = new Map<string, Response>()
  const cache: CacheLike = {
    async match(request: RequestInfo | URL) {
      const key = typeof request === 'string' ? request : request instanceof URL ? request.toString() : request.url
      const hit = store.get(key)
      return hit ? hit.clone() : undefined
    },
    async put(request: RequestInfo | URL, response: Response) {
      const key = typeof request === 'string' ? request : request instanceof URL ? request.toString() : request.url
      store.set(key, response.clone())
    },
  }
  return { cache, store }
}

function createCtx(): { ctx: ExecutionContextLike; pending: Promise<unknown>[] } {
  const pending: Promise<unknown>[] = []
  return {
    ctx: {
      waitUntil(p: Promise<unknown>) {
        pending.push(p)
      },
    },
    pending,
  }
}

function deferred<T = void>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>((done) => { resolve = done })
  return { promise, resolve }
}

function createBaseEnv(assetsFetch?: (req: Request) => Promise<Response>): ReleaseEnv {
  return {
    GITHUB_REPO: 'oinzc/flame-contractor',
    ASSETS: {
      fetch: assetsFetch ?? (async () => new Response('<html>static ok</html>', { status: 200 })),
    },
  }
}

test('isAllowedDownloadUrl enforces strict GitHub Release allowlist', () => {
  const base = 'https://github.com/oinzc/flame-contractor/releases/download/v0.9.4'
  assert.equal(isAllowedDownloadUrl(`${base}/FlameContractor-0.9.4-android-universal-release.apk`), true)
  assert.equal(isAllowedDownloadUrl(`${base}/Flame.Contractor_0.9.4_x64-setup.exe`), true)
  assert.equal(isAllowedDownloadUrl(`${base}/FlameContractor-0.9.4-windows-x64-portable.zip`), true)
  assert.equal(isAllowedDownloadUrl(`${base}/SHA256SUMS-android.txt`), true)
  assert.equal(isAllowedDownloadUrl(`${base}/SHA256SUMS-windows.txt`), true)

  // Reject spoofed origins, repos, traversals, queries, and disallowed file types
  assert.equal(isAllowedDownloadUrl('https://evil.example.com/oinzc/flame-contractor/releases/download/v0.9.4/FlameContractor-0.9.4-android-universal-release.apk'), false)
  assert.equal(isAllowedDownloadUrl('https://github.com/other/repo/releases/download/v0.9.4/FlameContractor-0.9.4-android-universal-release.apk'), false)
  assert.equal(isAllowedDownloadUrl(`${base}/../latest/FlameContractor-0.9.4-android-universal-release.apk`), false)
  assert.equal(isAllowedDownloadUrl(`${base}/FlameContractor-0.9.4-android-universal-release.apk?token=1`), false)
  assert.equal(isAllowedDownloadUrl(`${base}/Flame.Contractor_0.9.4_x64.msi`), false)
  assert.equal(isAllowedDownloadUrl(`${base}/payload.html`), false)
  assert.equal(isAllowedDownloadUrl('https://github.com/oinzc/flame-contractor/releases/download/bad$tag/SHA256SUMS-android.txt'), false)
})

test('GET /api/release parses GitHub REST API and populates all 5 allowlisted assets', async () => {
  const { cache, store } = createMemoryCache()
  const { ctx, pending } = createCtx()
  let calls = 0

  const fetchFn: typeof fetch = async (input) => {
    calls += 1
    const url = typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url
    if (url.endsWith('/releases/latest')) {
      return Response.json({
        tag_name: 'v0.9.6',
        published_at: '2026-12-01T10:00:00Z',
        html_url: 'https://github.com/oinzc/flame-contractor/releases/tag/v0.9.6',
        assets: [
          {
            name: 'FlameContractor-0.9.6-android-universal-release.apk',
            size: 15100000,
            browser_download_url: 'https://github.com/oinzc/flame-contractor/releases/download/v0.9.6/FlameContractor-0.9.6-android-universal-release.apk',
          },
          {
            name: 'Flame.Contractor_0.9.6_x64-setup.exe',
            size: 46900000,
            browser_download_url: 'https://github.com/oinzc/flame-contractor/releases/download/v0.9.6/Flame.Contractor_0.9.6_x64-setup.exe',
          },
          {
            name: 'FlameContractor-0.9.6-windows-x64-portable.zip',
            size: 63400000,
            browser_download_url: 'https://github.com/oinzc/flame-contractor/releases/download/v0.9.6/FlameContractor-0.9.6-windows-x64-portable.zip',
          },
          {
            name: 'SHA256SUMS-android.txt',
            size: 118,
            browser_download_url: 'https://github.com/oinzc/flame-contractor/releases/download/v0.9.6/SHA256SUMS-android.txt',
          },
          {
            name: 'SHA256SUMS-windows.txt',
            size: 216,
            browser_download_url: 'https://github.com/oinzc/flame-contractor/releases/download/v0.9.6/SHA256SUMS-windows.txt',
          },
        ],
      })
    }
    return Response.json({ stargazers_count: 42 })
  }

  const res = await handleWebsiteRequest(new Request('https://flame.20190415.cloud/api/release'), createBaseEnv(), ctx, {
    cache,
    fetchFn,
  })
  await Promise.all(pending)

  assert.equal(res.status, 200)
  assert.equal(res.headers.get('Cache-Control'), 'public, max-age=900, stale-while-revalidate=600')
  const data = (await res.json()) as any
  assert.equal(data.tag, 'v0.9.6')
  assert.equal(data.version, '0.9.6')
  assert.equal(data.stars, 42)
  assert.equal(data.source, 'github-api')
  assert.equal(data.assets.android.size, 15100000)
  assert.equal(data.assets.android.proxyUrl, '/download/android')
  assert.equal(data.assets['windows-portable'].proxyUrl, '/download/windows-portable')
  assert.equal(data.assets['sha256-android'].proxyUrl, '/download/sha256-android')
  assert.equal(data.assets['sha256-windows'].proxyUrl, '/download/sha256-windows')
  assert.equal(store.size, 2)
  assert.deepEqual(
    [...store.values()].map((entry) => entry.headers.get('Cache-Control')).sort(),
    ['public, max-age=1500', 'public, max-age=3600'],
  )

  // Second request hits edge cache without calling upstream fetchFn again
  const callsBeforeCacheHit = calls
  const cachedRes = await handleWebsiteRequest(new Request('https://flame.20190415.cloud/api/release'), createBaseEnv(), ctx, {
    cache,
    fetchFn,
  })
  assert.equal(calls, callsBeforeCacheHit)
  const cachedData = (await cachedRes.json()) as any
  assert.equal(cachedData.tag, 'v0.9.6')
})

test('GET /api/release falls back to HEAD releases/latest redirect on GitHub 403/429 rate limit', async () => {
  const { cache } = createMemoryCache()
  const { ctx, pending } = createCtx()

  const fetchFn: typeof fetch = async (input) => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url
    if (url.startsWith('https://api.github.com/')) {
      return new Response('rate limit exceeded', { status: 403 })
    }
    if (url === 'https://github.com/oinzc/flame-contractor/releases/latest') {
      return new Response(null, {
        status: 302,
        headers: {
          Location: 'https://github.com/oinzc/flame-contractor/releases/tag/v0.9.5',
        },
      })
    }
    throw new Error(`unexpected fetch url: ${url}`)
  }

  const res = await handleWebsiteRequest(new Request('https://flame.20190415.cloud/api/release'), createBaseEnv(), ctx, {
    cache,
    fetchFn,
  })
  await Promise.all(pending)

  assert.equal(res.status, 200)
  assert.equal(res.headers.get('Cache-Control'), 'public, max-age=900, stale-while-revalidate=600')
  const data = (await res.json()) as any
  assert.equal(data.tag, 'v0.9.5')
  assert.equal(data.version, '0.9.5')
  assert.equal(data.source, 'github-redirect')
  assert.equal(data.stars, null)
  assert.equal(data.assets.windows.name, 'Flame.Contractor_0.9.5_x64-setup.exe')
  assert.equal(data.assets['windows-portable'].name, 'FlameContractor-0.9.5-windows-x64-portable.zip')
})

test('release cache serves stale while one isolate refresh runs and reuses the independent Stars entry', { timeout: 2000 }, async () => {
  const { cache } = createMemoryCache()
  const env = createBaseEnv()
  const req = new Request('https://flame.20190415.cloud/api/release')
  let now = 1_000
  let tag = 'v0.11.2'
  let releaseCalls = 0
  let starsCalls = 0
  const gate = deferred()
  const fetchFn: typeof fetch = async (input) => {
    if (String(input).endsWith('/releases/latest')) {
      releaseCalls += 1
      if (releaseCalls === 2) await gate.promise
      return Response.json({ tag_name: tag })
    }
    starsCalls += 1
    return Response.json({ stargazers_count: 64 })
  }
  const deps = { cache, fetchFn, nowMs: () => now }
  const initial = createCtx()
  assert.equal((await (await handleWebsiteRequest(req, env, initial.ctx, deps)).json() as { tag: string }).tag, tag)
  await Promise.all(initial.pending)

  const freshAt90Seconds = await handleWebsiteRequest(req, env, initial.ctx, { ...deps, nowMs: () => now + 90_000 })
  assert.equal(freshAt90Seconds.headers.get('Cache-Control'), 'public, max-age=810, stale-while-revalidate=600')
  now += 901_000
  tag = 'v0.11.3'
  const first = createCtx()
  const second = createCtx()
  try {
    const results = await Promise.all([
      handleWebsiteRequest(req, env, first.ctx, deps),
      handleWebsiteRequest(req, env, second.ctx, deps),
    ])
    for (const res of results) {
      assert.equal(res.headers.get('X-Cache-Status'), 'STALE')
      assert.equal(res.headers.get('Cache-Control'), 'public, max-age=0, stale-while-revalidate=600')
      assert.equal((await res.json() as { tag: string }).tag, 'v0.11.2')
    }
    assert.equal(releaseCalls, 2)
    assert.equal(first.pending.length + second.pending.length, 1)
  } finally {
    gate.resolve()
  }
  await Promise.all([...first.pending, ...second.pending])

  const refreshed = await handleWebsiteRequest(req, env, initial.ctx, deps)
  const next = await refreshed.json() as { tag: string; stars: number }
  assert.equal(refreshed.headers.get('X-Cache-Status'), 'HIT')
  assert.equal(next.tag, tag)
  assert.equal(next.stars, 64)
  assert.equal(starsCalls, 1)

  // A cooled-down edge entry and its Stars entry may both expire after a quiet period.
  now += 3600_000
  const expired = await handleWebsiteRequest(req, env, initial.ctx, deps)
  assert.equal(expired.headers.get('X-Cache-Status'), 'MISS')
  assert.equal(releaseCalls, 3)
  assert.equal(starsCalls, 2)
})

test('download header timeout redirects a stalled GitHub request and leaves a live response stream alone', { timeout: 2000 }, async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] })
  const { cache } = createMemoryCache()
  const env = createBaseEnv()
  const ctx = createCtx().ctx
  const req = new Request('https://flame.20190415.cloud/download/windows')
  const waiting = deferred()
  let signal: AbortSignal | undefined
  const deps = {
    cache,
    fetchFn: (async (input, init) => {
      if (String(input).endsWith('/releases/latest')) return Response.json({ tag_name: 'v0.11.2' })
      if (String(input).startsWith('https://api.github.com/')) return Response.json({ stargazers_count: 42 })
      signal = init?.signal ?? undefined
      waiting.resolve()
      return new Promise<Response>((_resolve, reject) => {
        signal?.addEventListener('abort', () => reject(signal?.reason), { once: true })
      })
    }) satisfies typeof fetch,
  }

  const stalled = handleWebsiteRequest(req, env, ctx, deps)
  await waiting.promise
  assert.ok(signal)
  t.mock.timers.tick(8000)
  const redirected = await stalled
  assert.equal(redirected.status, 302)
  assert.equal(redirected.headers.get('Location'), 'https://github.com/oinzc/flame-contractor/releases/tag/v0.11.2')

  const body = deferred<string>()
  const streaming = await handleWebsiteRequest(req, env, ctx, {
    ...deps,
    fetchFn: async (input, init) => {
      if (!String(input).includes('/releases/download/')) return deps.fetchFn(input, init)
      signal = init?.signal ?? undefined
      return new Response(new ReadableStream<Uint8Array>({
        async start(controller) {
          controller.enqueue(new TextEncoder().encode(await body.promise))
          controller.close()
        },
      }))
    },
  })
  assert.equal(streaming.status, 200)
  assert.ok(signal)
  t.mock.timers.tick(8000)
  assert.equal(signal.aborted, false)
  body.resolve('stream bytes')
  assert.equal(await streaming.text(), 'stream bytes')
})

test('GET /api/release falls back cleanly to baseline v0.11.3 when upstream is unreachable', async () => {
  const { cache } = createMemoryCache()
  const { ctx, pending } = createCtx()

  const fetchFn: typeof fetch = async () => {
    throw new Error('network timeout')
  }

  const res = await handleWebsiteRequest(new Request('https://flame.20190415.cloud/api/release'), createBaseEnv(), ctx, {
    cache,
    fetchFn,
  })
  await Promise.all(pending)

  assert.equal(res.status, 200)
  assert.equal(res.headers.get('Cache-Control'), 'public, max-age=120, stale-while-revalidate=600')
  const data = (await res.json()) as any
  assert.equal(data.tag, BASELINE_TAG)
  assert.equal(data.tag, 'v0.11.3')
  assert.equal(data.source, 'fallback')
  assert.equal(isAllowedDownloadUrl(data.assets.android.githubUrl), true)
})

test('GET and HEAD /download/:platform stream allowlisted asset, ignore query params, and enforce security headers', async () => {
  const { cache } = createMemoryCache()
  const { ctx, pending } = createCtx()
  const requestedUrls: string[] = []

  const fetchFn: typeof fetch = async (input) => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url
    requestedUrls.push(url)
    if (url.endsWith('/releases/latest')) {
      return Response.json({ tag_name: 'v0.9.4', published_at: '2026-11-28T16:42:08Z', assets: [] })
    }
    if (url.startsWith('https://api.github.com/repos/')) {
      return Response.json({ stargazers_count: 10 })
    }
    return new Response('APK_BINARY_BYTES', {
      status: 200,
      headers: {
        'Content-Length': '16',
        'Content-Type': 'application/octet-stream',
      },
    })
  }

  // Inject malicious query param to confirm SSRF protection ignores it
  const getRes = await handleWebsiteRequest(
    new Request('https://flame.20190415.cloud/download/android?url=https://evil.com/x.apk'),
    createBaseEnv(),
    ctx,
    { cache, fetchFn },
  )
  await Promise.all(pending)

  assert.equal(getRes.status, 200)
  assert.equal(
    getRes.headers.get('Content-Disposition'),
    'attachment; filename="FlameContractor-0.9.4-android-universal-release.apk"',
  )
  assert.equal(getRes.headers.get('X-Content-Type-Options'), 'nosniff')
  assert.equal(getRes.headers.get('Content-Type'), 'application/vnd.android.package-archive')
  assert.equal(getRes.headers.get('Content-Length'), '16')
  assert.equal(await getRes.text(), 'APK_BINARY_BYTES')
  assert.ok(!requestedUrls.some((u) => u.includes('evil.com')))

  const headRes = await handleWebsiteRequest(
    new Request('https://flame.20190415.cloud/download/windows-portable', { method: 'HEAD' }),
    createBaseEnv(),
    ctx,
    { cache, fetchFn },
  )
  assert.equal(headRes.status, 200)
  assert.equal(headRes.body, null)
  assert.equal(
    headRes.headers.get('Content-Disposition'),
    'attachment; filename="FlameContractor-0.9.4-windows-x64-portable.zip"',
  )
  assert.equal(headRes.headers.get('Content-Type'), 'application/zip')
})

test('download route blocks unknown platforms, disallowed methods, and redirects gracefully on upstream failure', async () => {
  const { cache } = createMemoryCache()
  const { ctx } = createCtx()
  let upstreamCalled = false

  const fetchFn: typeof fetch = async (input) => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url
    if (url.startsWith('https://github.com/')) {
      upstreamCalled = true
      return new Response('bad gateway', { status: 502 })
    }
    return new Response('rate limit', { status: 403 })
  }

  const badRes = await handleWebsiteRequest(
    new Request('https://flame.20190415.cloud/download/evil'),
    createBaseEnv(),
    ctx,
    { cache, fetchFn },
  )
  assert.equal(badRes.status, 404)
  assert.equal(upstreamCalled, false)

  const traversalRes = await handleWebsiteRequest(
    new Request('https://flame.20190415.cloud/download/..%2Ffoo'),
    createBaseEnv(),
    ctx,
    { cache, fetchFn },
  )
  assert.equal(traversalRes.status, 404)

  const postRes = await handleWebsiteRequest(
    new Request('https://flame.20190415.cloud/download/android', { method: 'POST' }),
    createBaseEnv(),
    ctx,
    { cache, fetchFn },
  )
  assert.equal(postRes.status, 405)

  const fallbackRedirectRes = await handleWebsiteRequest(
    new Request('https://flame.20190415.cloud/download/sha256-android'),
    createBaseEnv(),
    ctx,
    { cache, fetchFn },
  )
  assert.equal(fallbackRedirectRes.status, 302)
  assert.equal(
    fallbackRedirectRes.headers.get('Location'),
    `https://github.com/oinzc/flame-contractor/releases/tag/${BASELINE_TAG}`,
  )
  assert.equal(fallbackRedirectRes.headers.get('Cache-Control'), 'no-store')
})

test('non-API paths delegate cleanly to static ASSETS binding', async () => {
  const { cache } = createMemoryCache()
  const { ctx } = createCtx()
  let assetHitUrl = ''

  const env = createBaseEnv(async (req) => {
    assetHitUrl = req.url
    return new Response('<h1>ok</h1>', { status: 200 })
  })

  const res = await handleWebsiteRequest(new Request('https://flame.20190415.cloud/'), env, ctx, { cache })
  assert.equal(res.status, 200)
  assert.equal(assetHitUrl, 'https://flame.20190415.cloud/')
})

test('GET /api/release loads Stars alongside R2 manifests and keeps platform versions isolated when Windows lags Android', { timeout: 2000 }, async () => {
  const { cache } = createMemoryCache()
  const { ctx, pending } = createCtx()
  const env: ReleaseEnv = {
    ...createBaseEnv(),
    UPDATE_BASE_URL: 'https://dl.20190415.cloud',
  }

  const androidSha = 'a'.repeat(64)
  const winInstallerSha = 'b'.repeat(64)
  const winPortableSha = 'c'.repeat(64)
  const androidStarted = deferred()
  const windowsStarted = deferred()
  const starsStarted = deferred()

  const fetchFn: typeof fetch = async (input) => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url
    if (url === 'https://dl.20190415.cloud/android/latest.json') {
      androidStarted.resolve()
      await starsStarted.promise
      return Response.json({
        schemaVersion: 1,
        platform: 'android',
        versionName: '0.9.11',
        versionCode: 911,
        minVersionCode: 0,
        publishedAt: '2026-12-06T08:00:00Z',
        fileSize: 15500000,
        sha256: androidSha,
        downloadUrl: 'https://dl.20190415.cloud/android/releases/FlameContractor-0.9.11-android-universal-release.apk',
        releasePageUrl: 'https://github.com/oinzc/flame-contractor/releases/tag/v0.9.11',
        changelog: 'Android 更新',
      })
    }
    if (url === 'https://dl.20190415.cloud/windows/latest.json') {
      windowsStarted.resolve()
      await starsStarted.promise
      return Response.json({
        schemaVersion: 1,
        platform: 'windows',
        versionName: '0.9.10',
        publishedAt: '2026-12-05T11:54:00Z',
        releasePageUrl: 'https://github.com/oinzc/flame-contractor/releases/tag/v0.9.10',
        changelog: 'Windows 上一稳版',
        assets: {
          installer: {
            filename: 'Flame.Contractor_0.9.10_x64-setup.exe',
            fileSize: 48000000,
            sha256: winInstallerSha,
            downloadUrl: 'https://dl.20190415.cloud/windows/releases/Flame.Contractor_0.9.10_x64-setup.exe',
            fallbackUrl: 'https://github.com/oinzc/flame-contractor/releases/download/v0.9.10/Flame.Contractor_0.9.10_x64-setup.exe',
          },
          portable: {
            filename: 'FlameContractor-0.9.10-windows-x64-portable.zip',
            fileSize: 64000000,
            sha256: winPortableSha,
            downloadUrl: 'https://dl.20190415.cloud/windows/releases/FlameContractor-0.9.10-windows-x64-portable.zip',
            fallbackUrl: 'https://github.com/oinzc/flame-contractor/releases/download/v0.9.10/FlameContractor-0.9.10-windows-x64-portable.zip',
          },
          sha256sums: {
            filename: 'SHA256SUMS-windows.txt',
            downloadUrl: 'https://dl.20190415.cloud/windows/releases/SHA256SUMS-windows-0.9.10.txt',
            fallbackUrl: 'https://github.com/oinzc/flame-contractor/releases/download/v0.9.10/SHA256SUMS-windows.txt',
          },
        },
      })
    }
    if (url === 'https://api.github.com/repos/oinzc/flame-contractor') {
      starsStarted.resolve()
      await Promise.all([androidStarted.promise, windowsStarted.promise])
      return Response.json({ stargazers_count: 88 })
    }
    throw new Error(`unexpected fetch url: ${url}`)
  }

  const res = await handleWebsiteRequest(new Request('https://flame.20190415.cloud/api/release'), env, ctx, {
    cache,
    fetchFn,
  })
  await Promise.all(pending)

  assert.equal(res.status, 200)
  assert.equal(res.headers.get('Cache-Control'), 'public, max-age=120, stale-while-revalidate=600')
  const data = (await res.json()) as any
  assert.equal(data.source, 'r2')
  assert.equal(data.tag, 'v0.9.11')
  assert.equal(data.version, '0.9.11')
  assert.equal(data.stars, 88)

  assert.equal(data.assets.android.version, '0.9.11')
  assert.equal(data.assets.android.tag, 'v0.9.11')
  assert.equal(data.assets.android.sha256, androidSha)
  assert.equal(
    data.assets.android.r2Url,
    'https://dl.20190415.cloud/android/releases/FlameContractor-0.9.11-android-universal-release.apk',
  )
  assert.equal(data.assets.android.directDownloadUrl, data.assets.android.r2Url)

  // Windows lags at 0.9.10: buttons, R2 direct URL, GitHub fallback, and SHA256SUMS must stay pinned to 0.9.10
  assert.equal(data.assets.windows.version, '0.9.10')
  assert.equal(data.assets.windows.tag, 'v0.9.10')
  assert.equal(data.assets.windows.name, 'Flame.Contractor_0.9.10_x64-setup.exe')
  assert.equal(data.assets.windows.sha256, winInstallerSha)
  assert.equal(
    data.assets.windows.r2Url,
    'https://dl.20190415.cloud/windows/releases/Flame.Contractor_0.9.10_x64-setup.exe',
  )
  assert.equal(data.assets['windows-portable'].version, '0.9.10')
  assert.equal(data.assets['windows-portable'].sha256, winPortableSha)
  assert.equal(data.assets['sha256-windows'].version, '0.9.10')
  assert.equal(
    data.assets['sha256-windows'].r2Url,
    'https://dl.20190415.cloud/windows/releases/SHA256SUMS-windows-0.9.10.txt',
  )
})

test('GET /download/android redirects 302 to immutable R2 URL when r2Url is allowlisted', async () => {
  const { cache } = createMemoryCache()
  const { ctx, pending } = createCtx()
  const env: ReleaseEnv = {
    ...createBaseEnv(),
    UPDATE_BASE_URL: 'https://dl.20190415.cloud',
  }

  const fetchFn: typeof fetch = async (input) => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url
    if (url === 'https://dl.20190415.cloud/android/latest.json') {
      return Response.json({
        schemaVersion: 1,
        platform: 'android',
        versionName: '0.9.11',
        versionCode: 911,
        minVersionCode: 0,
        publishedAt: '2026-12-06T08:00:00Z',
        fileSize: 15500000,
        sha256: 'a'.repeat(64),
        downloadUrl: 'https://dl.20190415.cloud/android/releases/FlameContractor-0.9.11-android-universal-release.apk',
        releasePageUrl: 'https://github.com/oinzc/flame-contractor/releases/tag/v0.9.11',
      })
    }
    if (url === 'https://dl.20190415.cloud/windows/latest.json') {
      return new Response('not found', { status: 404 })
    }
    return new Response('rate limited', { status: 403 })
  }

  const res = await handleWebsiteRequest(
    new Request('https://flame.20190415.cloud/download/android'),
    env,
    ctx,
    { cache, fetchFn },
  )
  await Promise.all(pending)

  assert.equal(res.status, 302)
  assert.equal(
    res.headers.get('Location'),
    'https://dl.20190415.cloud/android/releases/FlameContractor-0.9.11-android-universal-release.apk',
  )
  assert.equal(res.headers.get('Cache-Control'), 'public, max-age=120')
})

test('GET /download/windows falls back to GitHub proxy and preserves HTTP 206 Range headers when R2 unavailable', async () => {
  const { cache } = createMemoryCache()
  const { ctx, pending } = createCtx()
  let forwardedRange: string | null = null

  const fetchFn: typeof fetch = async (input, init) => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url
    if (url.endsWith('/releases/latest')) {
      return Response.json({
        tag_name: 'v0.9.10',
        published_at: '2026-12-05T11:54:00Z',
        assets: [
          {
            name: 'Flame.Contractor_0.9.10_x64-setup.exe',
            size: 100,
            browser_download_url: 'https://github.com/oinzc/flame-contractor/releases/download/v0.9.10/Flame.Contractor_0.9.10_x64-setup.exe',
          },
        ],
      })
    }
    if (url.startsWith('https://api.github.com/repos/')) {
      return Response.json({ stargazers_count: 15 })
    }
    const reqHeaders = new Headers(init?.headers)
    forwardedRange = reqHeaders.get('Range')
    return new Response('PARTIAL', {
      status: 206,
      headers: {
        'Content-Length': '7',
        'Content-Range': 'bytes 0-6/100',
        'Accept-Ranges': 'bytes',
        ETag: '"win-etag"',
      },
    })
  }

  const res = await handleWebsiteRequest(
    new Request('https://flame.20190415.cloud/download/windows', {
      headers: { Range: 'bytes=0-6' },
    }),
    createBaseEnv(),
    ctx,
    { cache, fetchFn },
  )
  await Promise.all(pending)

  assert.equal(forwardedRange, 'bytes=0-6')
  assert.equal(res.status, 206)
  assert.equal(res.headers.get('Content-Range'), 'bytes 0-6/100')
  assert.equal(res.headers.get('Accept-Ranges'), 'bytes')
  assert.equal(res.headers.get('Content-Length'), '7')
  assert.equal(await res.text(), 'PARTIAL')
})

test('GET /api/release falls back to GitHub only for verified assets without fabricating 404 filenames when R2 fails for one platform', async () => {
  const { cache } = createMemoryCache()
  const { ctx, pending } = createCtx()
  const env: ReleaseEnv = {
    ...createBaseEnv(),
    UPDATE_BASE_URL: 'https://dl.20190415.cloud',
  }

  const fetchFn: typeof fetch = async (input) => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url
    if (url === 'https://dl.20190415.cloud/android/latest.json') {
      return Response.json({
        schemaVersion: 1,
        platform: 'android',
        versionName: '0.9.11',
        versionCode: 911,
        minVersionCode: 0,
        publishedAt: '2026-12-06T08:00:00Z',
        fileSize: 15500000,
        sha256: 'd'.repeat(64),
        downloadUrl: 'https://dl.20190415.cloud/android/releases/FlameContractor-0.9.11-android-universal-release.apk',
        releasePageUrl: 'https://github.com/oinzc/flame-contractor/releases/tag/v0.9.11',
      })
    }
    if (url === 'https://dl.20190415.cloud/windows/latest.json') {
      return new Response('unavailable', { status: 503 })
    }
    if (url.endsWith('/releases/latest')) {
      // Latest GitHub release is v0.9.11, but Windows assets are NOT uploaded yet!
      return Response.json({
        tag_name: 'v0.9.11',
        published_at: '2026-12-06T08:00:00Z',
        assets: [
          {
            name: 'FlameContractor-0.9.11-android-universal-release.apk',
            size: 15500000,
            browser_download_url: 'https://github.com/oinzc/flame-contractor/releases/download/v0.9.11/FlameContractor-0.9.11-android-universal-release.apk',
          },
        ],
      })
    }
    return Response.json({ stargazers_count: 50 })
  }

  const res = await handleWebsiteRequest(new Request('https://flame.20190415.cloud/api/release'), env, ctx, {
    cache,
    fetchFn,
  })
  await Promise.all(pending)

  assert.equal(res.status, 200)
  const data = (await res.json()) as any
  assert.equal(data.source, 'r2-partial')
  assert.equal(data.assets.android.version, '0.9.11')
  // Windows asset did not exist in GitHub v0.9.11 assets[], so must NOT fabricate v0.9.11 exe; falls back to verified baseline v0.9.10
  assert.equal(data.assets.windows.tag, BASELINE_TAG)
  assert.equal(data.assets.windows.name, `Flame.Contractor_${BASELINE_TAG.slice(1)}_x64-setup.exe`)
  assert.equal(data.assets['windows-portable'].tag, BASELINE_TAG)
})

test('GET /api/release keeps Windows installer, portable, and SHA256SUMS atomically on one tag when GitHub upload is partial', async () => {
  const { cache } = createMemoryCache()
  const { ctx, pending } = createCtx()
  const env: ReleaseEnv = {
    ...createBaseEnv(),
    UPDATE_BASE_URL: 'https://dl.20190415.cloud',
  }

  const fetchFn: typeof fetch = async (input) => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url
    if (url === 'https://dl.20190415.cloud/android/latest.json') {
      return Response.json({
        schemaVersion: 1,
        platform: 'android',
        versionName: '0.9.11',
        versionCode: 911,
        minVersionCode: 0,
        publishedAt: '2026-12-06T08:00:00Z',
        fileSize: 15500000,
        sha256: 'e'.repeat(64),
        downloadUrl: 'https://dl.20190415.cloud/android/releases/FlameContractor-0.9.11-android-universal-release.apk',
        sha256sumsUrl: 'https://dl.20190415.cloud/android/releases/SHA256SUMS-android-0.9.11.txt',
        releasePageUrl: 'https://github.com/oinzc/flame-contractor/releases/tag/v0.9.11',
      })
    }
    if (url === 'https://dl.20190415.cloud/windows/latest.json') {
      return new Response('unavailable', { status: 503 })
    }
    if (url.endsWith('/releases/latest')) {
      // Partial upload: v0.9.11 installer exists, but portable & SHA256SUMS-windows.txt are NOT uploaded yet
      return Response.json({
        tag_name: 'v0.9.11',
        published_at: '2026-12-06T08:00:00Z',
        assets: [
          {
            name: 'Flame.Contractor_0.9.11_x64-setup.exe',
            size: 50000000,
            browser_download_url: 'https://github.com/oinzc/flame-contractor/releases/download/v0.9.11/Flame.Contractor_0.9.11_x64-setup.exe',
          },
        ],
      })
    }
    return Response.json({ stargazers_count: 50 })
  }

  const res = await handleWebsiteRequest(new Request('https://flame.20190415.cloud/api/release'), env, ctx, {
    cache,
    fetchFn,
  })
  await Promise.all(pending)

  const data = (await res.json()) as any
  // All 3 Windows assets must stay atomically on BASELINE_TAG rather than pairing v0.9.11 exe with v0.9.10 SHA256SUMS
  assert.equal(data.assets.windows.tag, BASELINE_TAG)
  assert.equal(data.assets['windows-portable'].tag, BASELINE_TAG)
  assert.equal(data.assets['sha256-windows'].tag, BASELINE_TAG)
  // Android SHA256SUMS uses R2 URL when manifest provides sha256sumsUrl
  assert.equal(
    data.assets['sha256-android'].r2Url,
    'https://dl.20190415.cloud/android/releases/SHA256SUMS-android-0.9.11.txt',
  )
})

test('GET /download/windows forwards If-Range and passes through 416 Content-Range on unsatisfiable range', async () => {
  const { cache } = createMemoryCache()
  const { ctx, pending } = createCtx()
  let forwardedIfRange: string | null = null

  const fetchFn: typeof fetch = async (input, init) => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url
    if (url.endsWith('/releases/latest')) {
      return Response.json({
        tag_name: 'v0.9.10',
        published_at: '2026-12-05T11:54:00Z',
        assets: [
          {
            name: 'Flame.Contractor_0.9.10_x64-setup.exe',
            size: 100,
            browser_download_url: 'https://github.com/oinzc/flame-contractor/releases/download/v0.9.10/Flame.Contractor_0.9.10_x64-setup.exe',
          },
          {
            name: 'FlameContractor-0.9.10-windows-x64-portable.zip',
            size: 200,
            browser_download_url: 'https://github.com/oinzc/flame-contractor/releases/download/v0.9.10/FlameContractor-0.9.10-windows-x64-portable.zip',
          },
          {
            name: 'SHA256SUMS-windows.txt',
            size: 120,
            browser_download_url: 'https://github.com/oinzc/flame-contractor/releases/download/v0.9.10/SHA256SUMS-windows.txt',
          },
        ],
      })
    }
    if (url.startsWith('https://api.github.com/repos/')) {
      return Response.json({ stargazers_count: 15 })
    }
    const reqHeaders = new Headers(init?.headers)
    forwardedIfRange = reqHeaders.get('If-Range')
    return new Response(null, {
      status: 416,
      headers: { 'Content-Range': 'bytes */100' },
    })
  }

  const res = await handleWebsiteRequest(
    new Request('https://flame.20190415.cloud/download/windows', {
      headers: { Range: 'bytes=500-600', 'If-Range': '"old-etag"' },
    }),
    createBaseEnv(),
    ctx,
    { cache, fetchFn },
  )
  await Promise.all(pending)

  assert.equal(forwardedIfRange, '"old-etag"')
  assert.equal(res.status, 416)
  assert.equal(res.headers.get('Content-Range'), 'bytes */100')
})
