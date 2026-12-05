export type DownloadPlatform =
  | 'android'
  | 'windows'
  | 'windows-portable'
  | 'sha256-android'
  | 'sha256-windows'

export interface ReleaseAssetInfo {
  name: string
  size: number | null
  githubUrl: string
  proxyUrl: `/download/${DownloadPlatform}`
  contentType: string
}

export interface ReleasePayload {
  tag: string
  version: string
  publishedAt: string | null
  releaseUrl: string
  stars: number | null
  source: 'github-api' | 'github-redirect' | 'fallback'
  assets: Record<DownloadPlatform, ReleaseAssetInfo>
}

export interface ReleaseEnv {
  GITHUB_REPO?: string
  GITHUB_TOKEN?: string
  ASSETS: {
    fetch(input: RequestInfo | URL, init?: RequestInit): Promise<Response>
  }
}

export interface CacheLike {
  match(request: RequestInfo | URL): Promise<Response | undefined>
  put(request: RequestInfo | URL, response: Response): Promise<void>
}

export interface ExecutionContextLike {
  waitUntil(promise: Promise<unknown>): void
}

export interface WorkerDeps {
  cache?: CacheLike
  fetchFn?: typeof fetch
  nowMs?: () => number
}

interface GitHubReleaseAssetRaw {
  name?: unknown
  size?: unknown
  browser_download_url?: unknown
}

interface GitHubReleaseRaw {
  tag_name?: unknown
  published_at?: unknown
  html_url?: unknown
  assets?: unknown
}

export const DEFAULT_REPO = 'oinzc/flame-contractor'
export const BASELINE_TAG = 'v0.9.10'
export const BASELINE_PUBLISHED_AT = '2026-12-05T11:20:00Z'

const RELEASE_CACHE_KEY = 'https://internal.flame.cache/v1/release'
const RELEASE_CACHE_TTL_SEC = 900
const FALLBACK_CACHE_TTL_SEC = 120
const UPSTREAM_TIMEOUT_MS = 8000

const TAG_REGEX = /^v[0-9A-Za-z._-]+$/
const REPO_REGEX = /^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/
const DOWNLOAD_URL_FILENAME_REGEX =
  /^(FlameContractor-[0-9A-Za-z._-]+\.(?:apk|zip)|Flame\.Contractor_[0-9A-Za-z._-]+\.exe|SHA256SUMS-(?:android|windows)\.txt)$/

const PLATFORM_SPECS: Record<
  DownloadPlatform,
  { filename: (version: string) => string; contentType: string }
> = {
  android: {
    filename: (version) => `FlameContractor-${version}-android-universal-release.apk`,
    contentType: 'application/vnd.android.package-archive',
  },
  windows: {
    filename: (version) => `Flame.Contractor_${version}_x64-setup.exe`,
    contentType: 'application/vnd.microsoft.portable-executable',
  },
  'windows-portable': {
    filename: (version) => `FlameContractor-${version}-windows-x64-portable.zip`,
    contentType: 'application/zip',
  },
  'sha256-android': {
    filename: () => 'SHA256SUMS-android.txt',
    contentType: 'text/plain; charset=utf-8',
  },
  'sha256-windows': {
    filename: () => 'SHA256SUMS-windows.txt',
    contentType: 'text/plain; charset=utf-8',
  },
}

function normalizeRepo(raw?: string): string {
  const candidate = raw?.trim() || DEFAULT_REPO
  return REPO_REGEX.test(candidate) ? candidate : DEFAULT_REPO
}

function normalizeTag(raw?: unknown): string | null {
  if (typeof raw !== 'string') return null
  const trimmed = raw.trim()
  if (!TAG_REGEX.test(trimmed) || trimmed.includes('..')) return null
  return trimmed
}

function stripLeadingV(tag: string): string {
  return tag.startsWith('v') ? tag.slice(1) : tag
}

function buildGithubDownloadUrl(repo: string, tag: string, filename: string): string {
  return `https://github.com/${repo}/releases/download/${tag}/${filename}`
}

export function isAllowedDownloadUrl(url: string, repo: string = DEFAULT_REPO): boolean {
  const safeRepo = normalizeRepo(repo)
  if (!url || url.includes('..') || url.includes('?') || url.includes('#')) {
    return false
  }
  let parsed: URL
  try {
    parsed = new URL(url)
  } catch {
    return false
  }
  if (parsed.protocol !== 'https:' || parsed.hostname !== 'github.com') {
    return false
  }
  if (parsed.search || parsed.hash) {
    return false
  }

  const expectedPrefix = `/${safeRepo}/releases/download/`
  if (!parsed.pathname.startsWith(expectedPrefix)) {
    return false
  }
  const rest = parsed.pathname.slice(expectedPrefix.length)
  const parts = rest.split('/')
  if (parts.length !== 2) {
    return false
  }
  const [tag, filename] = parts
  if (!TAG_REGEX.test(tag) || tag.includes('..')) {
    return false
  }
  return DOWNLOAD_URL_FILENAME_REGEX.test(filename)
}

function buildAssetsForTag(
  repo: string,
  tag: string,
  rawAssets?: GitHubReleaseAssetRaw[],
): Record<DownloadPlatform, ReleaseAssetInfo> {
  const version = stripLeadingV(tag)
  const byName = new Map<string, GitHubReleaseAssetRaw>()
  if (Array.isArray(rawAssets)) {
    for (const item of rawAssets) {
      if (item && typeof item.name === 'string') {
        byName.set(item.name, item)
      }
    }
  }

  const out = {} as Record<DownloadPlatform, ReleaseAssetInfo>
  const platforms = Object.keys(PLATFORM_SPECS) as DownloadPlatform[]

  for (const platform of platforms) {
    const spec = PLATFORM_SPECS[platform]
    const defaultName = spec.filename(version)
    const matched = byName.get(defaultName)
    const candidateUrl =
      matched &&
      typeof matched.browser_download_url === 'string' &&
      isAllowedDownloadUrl(matched.browser_download_url, repo)
        ? matched.browser_download_url
        : buildGithubDownloadUrl(repo, tag, defaultName)

    const size =
      matched && typeof matched.size === 'number' && Number.isFinite(matched.size) && matched.size >= 0
        ? matched.size
        : null

    out[platform] = {
      name: defaultName,
      size,
      githubUrl: candidateUrl,
      proxyUrl: `/download/${platform}`,
      contentType: spec.contentType,
    }
  }

  return out
}

export function buildBaselinePayload(repo: string = DEFAULT_REPO): ReleasePayload {
  const safeRepo = normalizeRepo(repo)
  return {
    tag: BASELINE_TAG,
    version: stripLeadingV(BASELINE_TAG),
    publishedAt: BASELINE_PUBLISHED_AT,
    releaseUrl: `https://github.com/${safeRepo}/releases/tag/${BASELINE_TAG}`,
    stars: null,
    source: 'fallback',
    assets: buildAssetsForTag(safeRepo, BASELINE_TAG),
  }
}

async function fetchWithTimeout(
  fetchFn: typeof fetch,
  input: string,
  init: RequestInit = {},
): Promise<Response> {
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), UPSTREAM_TIMEOUT_MS)
  try {
    return await fetchFn(input, {
      ...init,
      signal: controller.signal,
    })
  } finally {
    clearTimeout(timer)
  }
}

function buildGithubApiHeaders(env: ReleaseEnv): HeadersInit {
  const headers: Record<string, string> = {
    Accept: 'application/vnd.github+json',
    'User-Agent': 'flame-contractor-website',
    'X-GitHub-Api-Version': '2022-11-28',
  }
  if (env.GITHUB_TOKEN && env.GITHUB_TOKEN.trim()) {
    headers.Authorization = `Bearer ${env.GITHUB_TOKEN.trim()}`
  }
  return headers
}

export async function resolveLatestRelease(
  env: ReleaseEnv,
  fetchFn: typeof fetch = globalThis.fetch,
): Promise<ReleasePayload> {
  const repo = normalizeRepo(env.GITHUB_REPO)
  const apiHeaders = buildGithubApiHeaders(env)

  // Tier 1: GitHub REST API (/releases/latest + /repos/:repo)
  try {
    const [releaseRes, repoRes] = await Promise.all([
      fetchWithTimeout(fetchFn, `https://api.github.com/repos/${repo}/releases/latest`, {
        headers: apiHeaders,
      }),
      fetchWithTimeout(fetchFn, `https://api.github.com/repos/${repo}`, {
        headers: apiHeaders,
      }).catch(() => null),
    ])

    if (releaseRes.ok) {
      const releaseJson = (await releaseRes.json()) as GitHubReleaseRaw
      const tag = normalizeTag(releaseJson.tag_name)
      if (tag) {
        let stars: number | null = null
        if (repoRes && repoRes.ok) {
          try {
            const repoJson = (await repoRes.json()) as { stargazers_count?: unknown }
            if (typeof repoJson.stargazers_count === 'number' && Number.isFinite(repoJson.stargazers_count)) {
              stars = repoJson.stargazers_count
            }
          } catch {
            stars = null
          }
        }

        const publishedAt = typeof releaseJson.published_at === 'string' ? releaseJson.published_at : null
        const rawAssets = Array.isArray(releaseJson.assets)
          ? (releaseJson.assets as GitHubReleaseAssetRaw[])
          : undefined

        return {
          tag,
          version: stripLeadingV(tag),
          publishedAt,
          releaseUrl: `https://github.com/${repo}/releases/tag/${tag}`,
          stars,
          source: 'github-api',
          assets: buildAssetsForTag(repo, tag, rawAssets),
        }
      }
    }
  } catch (err) {
    console.warn(
      JSON.stringify({
        message: 'github api release lookup failed',
        error: err instanceof Error ? err.message : String(err),
      }),
    )
  }

  // Tier 2: Rate-limit fallback via HEAD releases/latest 302 Location redirect
  try {
    const headRes = await fetchWithTimeout(fetchFn, `https://github.com/${repo}/releases/latest`, {
      method: 'HEAD',
      redirect: 'manual',
      headers: {
        'User-Agent': 'flame-contractor-website',
      },
    })
    const location = headRes.headers.get('Location') || ''
    const match = location.match(/\/releases\/tag\/(v[0-9A-Za-z._-]+)$/)
    const tag = normalizeTag(match?.[1])
    if (tag) {
      return {
        tag,
        version: stripLeadingV(tag),
        publishedAt: null,
        releaseUrl: `https://github.com/${repo}/releases/tag/${tag}`,
        stars: null,
        source: 'github-redirect',
        assets: buildAssetsForTag(repo, tag),
      }
    }
  } catch (err) {
    console.warn(
      JSON.stringify({
        message: 'github redirect fallback failed',
        error: err instanceof Error ? err.message : String(err),
      }),
    )
  }

  // Tier 3: Static baseline fallback
  return buildBaselinePayload(repo)
}

async function getCachedOrResolveRelease(
  env: ReleaseEnv,
  ctx: ExecutionContextLike,
  deps: WorkerDeps,
): Promise<{ payload: ReleasePayload; cacheHit: boolean }> {
  const cache = deps.cache
  const fetchFn = deps.fetchFn ?? globalThis.fetch
  const cacheKey = new Request(RELEASE_CACHE_KEY, { method: 'GET' })

  if (cache) {
    const hit = await cache.match(cacheKey)
    if (hit) {
      try {
        const parsed = (await hit.json()) as ReleasePayload
        if (parsed && typeof parsed.tag === 'string' && parsed.assets) {
          return { payload: parsed, cacheHit: true }
        }
      } catch {
        // Ignore malformed cache item and re-resolve
      }
    }
  }

  const payload = await resolveLatestRelease(env, fetchFn)
  const ttl = payload.source === 'fallback' ? FALLBACK_CACHE_TTL_SEC : RELEASE_CACHE_TTL_SEC

  if (cache) {
    const cacheable = new Response(JSON.stringify(payload), {
      status: 200,
      headers: {
        'Content-Type': 'application/json; charset=utf-8',
        'Cache-Control': `public, max-age=${ttl}`,
      },
    })
    ctx.waitUntil(cache.put(cacheKey, cacheable))
  }

  return { payload, cacheHit: false }
}

function isSupportedPlatform(value: string): value is DownloadPlatform {
  return Object.prototype.hasOwnProperty.call(PLATFORM_SPECS, value)
}

export async function handleWebsiteRequest(
  request: Request,
  env: ReleaseEnv,
  ctx: ExecutionContextLike,
  deps: WorkerDeps = {},
): Promise<Response> {
  try {
    const url = new URL(request.url)

    if (url.pathname === '/api/release') {
      if (request.method !== 'GET' && request.method !== 'HEAD') {
        return Response.json({ error: 'Method Not Allowed' }, { status: 405 })
      }
      const { payload, cacheHit } = await getCachedOrResolveRelease(env, ctx, deps)
      const ttl = payload.source === 'fallback' ? FALLBACK_CACHE_TTL_SEC : RELEASE_CACHE_TTL_SEC
      return new Response(request.method === 'HEAD' ? null : JSON.stringify(payload), {
        status: 200,
        headers: {
          'Content-Type': 'application/json; charset=utf-8',
          'Cache-Control': `public, max-age=${ttl}`,
          'X-Release-Source': payload.source,
          'X-Cache-Status': cacheHit ? 'HIT' : 'MISS',
        },
      })
    }

    if (url.pathname.startsWith('/download/')) {
      if (request.method !== 'GET' && request.method !== 'HEAD') {
        return Response.json({ error: 'Method Not Allowed' }, { status: 405 })
      }
      const platform = url.pathname.slice('/download/'.length)
      if (!platform || platform.includes('/') || !isSupportedPlatform(platform)) {
        return Response.json({ error: 'Not Found' }, { status: 404 })
      }

      const repo = normalizeRepo(env.GITHUB_REPO)
      const { payload } = await getCachedOrResolveRelease(env, ctx, deps)
      const asset = payload.assets[platform]

      if (!asset || !isAllowedDownloadUrl(asset.githubUrl, repo)) {
        console.error(
          JSON.stringify({
            message: 'blocked disallowed download url',
            platform,
            targetUrl: asset?.githubUrl ?? null,
          }),
        )
        return Response.json({ error: 'Forbidden download target' }, { status: 403 })
      }

      const fetchFn = deps.fetchFn ?? globalThis.fetch
      try {
        const upstream = await fetchFn(asset.githubUrl, {
          method: request.method,
          redirect: 'follow',
          headers: {
            'User-Agent': 'flame-contractor-website',
          },
        })

        if (!upstream.ok) {
          console.warn(
            JSON.stringify({
              message: 'upstream download failed, redirecting to release page',
              platform,
              status: upstream.status,
            }),
          )
          return new Response(null, {
            status: 302,
            headers: {
              Location: payload.releaseUrl,
              'Cache-Control': 'no-store',
            },
          })
        }

        const headers = new Headers()
        headers.set('Content-Type', asset.contentType)
        headers.set('Content-Disposition', `attachment; filename="${asset.name}"`)
        headers.set('X-Content-Type-Options', 'nosniff')
        headers.set('Cache-Control', 'public, max-age=3600')
        const len = upstream.headers.get('Content-Length')
        if (len) {
          headers.set('Content-Length', len)
        }
        const etag = upstream.headers.get('ETag')
        if (etag) {
          headers.set('ETag', etag)
        }

        return new Response(request.method === 'HEAD' ? null : upstream.body, {
          status: 200,
          headers,
        })
      } catch (err) {
        console.error(
          JSON.stringify({
            message: 'download proxy exception, redirecting to release page',
            platform,
            error: err instanceof Error ? err.message : String(err),
          }),
        )
        return new Response(null, {
          status: 302,
          headers: {
            Location: payload.releaseUrl,
            'Cache-Control': 'no-store',
          },
        })
      }
    }

    return await env.ASSETS.fetch(request)
  } catch (err) {
    console.error(
      JSON.stringify({
        message: 'unhandled worker error',
        error: err instanceof Error ? err.message : String(err),
      }),
    )
    return Response.json({ error: 'Internal Server Error' }, { status: 500 })
  }
}
