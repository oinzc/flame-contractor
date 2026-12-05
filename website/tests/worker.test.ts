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
  assert.equal(res.headers.get('Cache-Control'), 'public, max-age=900')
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
  assert.equal(store.size, 1)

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
  assert.equal(res.headers.get('Cache-Control'), 'public, max-age=900')
  const data = (await res.json()) as any
  assert.equal(data.tag, 'v0.9.5')
  assert.equal(data.version, '0.9.5')
  assert.equal(data.source, 'github-redirect')
  assert.equal(data.stars, null)
  assert.equal(data.assets.windows.name, 'Flame.Contractor_0.9.5_x64-setup.exe')
  assert.equal(data.assets['windows-portable'].name, 'FlameContractor-0.9.5-windows-x64-portable.zip')
})

test('GET /api/release falls back cleanly to baseline v0.9.10 when upstream is unreachable', async () => {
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
  assert.equal(res.headers.get('Cache-Control'), 'public, max-age=120')
  const data = (await res.json()) as any
  assert.equal(data.tag, BASELINE_TAG)
  assert.equal(data.tag, 'v0.9.10')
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
