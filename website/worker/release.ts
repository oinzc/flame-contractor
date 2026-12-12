export type DownloadPlatform =
  | 'android'
  | 'windows'
  | 'windows-portable'
  | 'sha256-android'
  | 'sha256-windows'

export interface ReleaseAssetInfo {
  name: string
  size: number | null
  version: string
  tag: string
  sha256: string | null
  r2Url: string | null
  githubUrl: string
  directDownloadUrl: string
  releaseUrl: string
  proxyUrl: `/download/${DownloadPlatform}`
  contentType: string
}

export interface ReleasePayload {
  tag: string
  version: string
  publishedAt: string | null
  releaseUrl: string
  stars: number | null
  source: 'r2' | 'r2-partial' | 'github-api' | 'github-redirect' | 'fallback'
  assets: Record<DownloadPlatform, ReleaseAssetInfo>
}

export interface ReleaseEnv {
  GITHUB_REPO?: string
  GITHUB_TOKEN?: string
  UPDATE_BASE_URL?: string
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

interface R2AndroidManifestRaw {
  schemaVersion?: unknown
  platform?: unknown
  versionName?: unknown
  publishedAt?: unknown
  fileSize?: unknown
  sha256?: unknown
  downloadUrl?: unknown
  releasePageUrl?: unknown
  sha256sumsUrl?: unknown
}

interface R2WindowsAssetRaw {
  filename?: unknown
  fileSize?: unknown
  sha256?: unknown
  downloadUrl?: unknown
  fallbackUrl?: unknown
}

interface R2WindowsManifestRaw {
  schemaVersion?: unknown
  platform?: unknown
  versionName?: unknown
  publishedAt?: unknown
  releasePageUrl?: unknown
  assets?: {
    installer?: R2WindowsAssetRaw
    portable?: R2WindowsAssetRaw
    sha256sums?: R2WindowsAssetRaw
  }
}

export const DEFAULT_REPO = 'oinzc/flame-contractor'
export const BASELINE_TAG = 'v0.11.3'
export const BASELINE_PUBLISHED_AT = '2026-12-12T07:00:00Z'

const CACHE_PREFIX = '/__flame_cache/v3'
const RELEASE_CACHE_TTL_SEC = 900
const R2_CACHE_TTL_SEC = 120
const FALLBACK_CACHE_TTL_SEC = 120
const STALE_TTL_SEC = 600
const STARS_CACHE_TTL_SEC = 3600
const STARS_FAILURE_TTL_SEC = 1800
const UPSTREAM_TIMEOUT_MS = 8000

interface CachedRelease {
  payload: ReleasePayload
  freshUntil: number
}

// Each refresh runs in its triggering request's context. Other requests only read the snapshot.
const inFlightRefresh = new Map<string, CachedRelease>()

const TAG_REGEX = /^v[0-9A-Za-z._-]+$/
const SEMVER_REGEX = /^v?(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-([0-9A-Za-z.-]+))?$/
const REPO_REGEX = /^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/
const SHA256_REGEX = /^[0-9a-fA-F]{64}$/
const SAFE_RANGE_HEADER_REGEX = /^bytes=\d*-\d*(?:,\s*\d*-\d*)*$/
const DOWNLOAD_URL_FILENAME_REGEX =
  /^(FlameContractor-[0-9A-Za-z._-]+\.(?:apk|zip)|Flame\.Contractor_[0-9A-Za-z._-]+\.exe|SHA256SUMS-(?:android|windows)(?:-[0-9A-Za-z._-]+)?\.txt)$/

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

function normalizeVersionName(raw?: unknown): string | null {
  if (typeof raw !== 'string') return null
  const trimmed = raw.trim().replace(/^v/i, '')
  if (!SEMVER_REGEX.test(trimmed) || trimmed.includes('..')) return null
  return trimmed
}

function normalizeSha256(raw?: unknown): string | null {
  if (typeof raw !== 'string') return null
  const trimmed = raw.trim()
  return SHA256_REGEX.test(trimmed) ? trimmed.toLowerCase() : null
}

function normalizeSize(raw?: unknown): number | null {
  return typeof raw === 'number' && Number.isFinite(raw) && raw >= 0 ? raw : null
}

function normalizeUpdateBaseUrl(raw?: string): string | null {
  if (typeof raw !== 'string') return null
  const trimmed = raw.trim().replace(/\/+$/, '')
  if (!trimmed || /[\s"'`|\r\n\0]/.test(trimmed)) return null
  try {
    const parsed = new URL(trimmed)
    if (parsed.protocol !== 'https:' || parsed.search || parsed.hash || parsed.username || parsed.password) {
      return null
    }
    return `${parsed.origin}${parsed.pathname === '/' ? '' : parsed.pathname}`
  } catch {
    return null
  }
}

function stripLeadingV(tag: string): string {
  return tag.startsWith('v') ? tag.slice(1) : tag
}

function buildGithubDownloadUrl(repo: string, tag: string, filename: string): string {
  return `https://github.com/${repo}/releases/download/${tag}/${filename}`
}

function buildGithubReleaseUrl(repo: string, tag: string): string {
  return `https://github.com/${repo}/releases/tag/${tag}`
}

function compareSemver(leftRaw: string, rightRaw: string): number {
  const lm = SEMVER_REGEX.exec(leftRaw.trim())
  const rm = SEMVER_REGEX.exec(rightRaw.trim())
  if (!lm || !rm) return leftRaw.localeCompare(rightRaw)
  for (let i = 1; i <= 3; i += 1) {
    const diff = Number(lm[i]) - Number(rm[i])
    if (diff !== 0) return diff
  }
  const lp = lm[4]
  const rp = rm[4]
  if (!lp && !rp) return 0
  if (!lp) return 1
  if (!rp) return -1
  return lp.localeCompare(rp)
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

export function isAllowedR2DownloadUrl(url: string, updateBaseUrl?: string): boolean {
  const normalizedBase = normalizeUpdateBaseUrl(updateBaseUrl)
  if (!normalizedBase || !url || url.includes('..') || url.includes('?') || url.includes('#')) {
    return false
  }
  let baseParsed: URL
  let parsed: URL
  try {
    baseParsed = new URL(normalizedBase)
    parsed = new URL(url)
  } catch {
    return false
  }
  if (
    parsed.protocol !== 'https:' ||
    parsed.origin !== baseParsed.origin ||
    parsed.search ||
    parsed.hash ||
    parsed.username ||
    parsed.password
  ) {
    return false
  }
  const basePath = baseParsed.pathname === '/' ? '' : baseParsed.pathname.replace(/\/+$/, '')
  if (basePath && !parsed.pathname.startsWith(`${basePath}/`)) {
    return false
  }
  const rel = basePath ? parsed.pathname.slice(basePath.length) : parsed.pathname
  const match = rel.match(/^\/(android|windows)\/releases\/([^/]+)$/)
  if (!match) return false
  const filename = match[2]
  return DOWNLOAD_URL_FILENAME_REGEX.test(filename)
}

function buildAssetInfo(
  platform: DownloadPlatform,
  repo: string,
  tag: string,
  overrides: {
    name?: string
    size?: number | null
    sha256?: string | null
    r2Url?: string | null
    githubUrl?: string
    releaseUrl?: string
  } = {},
): ReleaseAssetInfo {
  const spec = PLATFORM_SPECS[platform]
  const version = stripLeadingV(tag)
  const name = overrides.name || spec.filename(version)
  const fallbackGithubUrl = buildGithubDownloadUrl(repo, tag, spec.filename(version))
  const githubUrl =
    overrides.githubUrl && isAllowedDownloadUrl(overrides.githubUrl, repo)
      ? overrides.githubUrl
      : fallbackGithubUrl
  const r2Url = overrides.r2Url ?? null
  const releaseUrl = overrides.releaseUrl || buildGithubReleaseUrl(repo, tag)
  const proxyUrl: `/download/${DownloadPlatform}` = `/download/${platform}`

  return {
    name,
    size: overrides.size ?? null,
    version,
    tag,
    sha256: overrides.sha256 ?? null,
    r2Url,
    githubUrl,
    directDownloadUrl: r2Url || proxyUrl,
    releaseUrl,
    proxyUrl,
    contentType: spec.contentType,
  }
}

const PLATFORM_GROUPS: ReadonlyArray<ReadonlyArray<DownloadPlatform>> = [
  ['android', 'sha256-android'],
  ['windows', 'windows-portable', 'sha256-windows'],
]

function buildAssetsForTag(
  repo: string,
  tag: string,
  rawAssets?: GitHubReleaseAssetRaw[],
  options: { strictExistingOnly?: boolean; fallbackAssets?: Record<DownloadPlatform, ReleaseAssetInfo> } = {},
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

  const requireVerified =
    options.strictExistingOnly === true || (Array.isArray(rawAssets) && rawAssets.length > 0)
  const out = {} as Record<DownloadPlatform, ReleaseAssetInfo>

  for (const group of PLATFORM_GROUPS) {
    const allMatched = group.every((platform) => byName.has(PLATFORM_SPECS[platform].filename(version)))
    const canFallbackGroup = Boolean(options.fallbackAssets && group.every((p) => options.fallbackAssets?.[p]))

    if (requireVerified && !allMatched && canFallbackGroup) {
      for (const platform of group) {
        out[platform] = options.fallbackAssets![platform]
      }
      continue
    }

    for (const platform of group) {
      const spec = PLATFORM_SPECS[platform]
      const defaultName = spec.filename(version)
      const matched = byName.get(defaultName)

      const candidateUrl =
        matched &&
        typeof matched.browser_download_url === 'string' &&
        isAllowedDownloadUrl(matched.browser_download_url, repo)
          ? matched.browser_download_url
          : buildGithubDownloadUrl(repo, tag, defaultName)

      out[platform] = buildAssetInfo(platform, repo, tag, {
        name: defaultName,
        size: normalizeSize(matched?.size),
        githubUrl: candidateUrl,
        r2Url: null,
      })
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
    releaseUrl: buildGithubReleaseUrl(safeRepo, BASELINE_TAG),
    stars: null,
    source: 'fallback',
    assets: buildAssetsForTag(safeRepo, BASELINE_TAG),
  }
}

function fetchMetadata(
  fetchFn: typeof fetch,
  input: string,
  init: RequestInit,
): Promise<Response> {
  return fetchFn(input, { ...init, signal: AbortSignal.timeout(UPSTREAM_TIMEOUT_MS) })
}

async function fetchDownloadWithHeaderTimeout(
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

interface ParsedPlatformGroup {
  version: string
  tag: string
  publishedAt: string | null
  releaseUrl: string
  assets: Partial<Record<DownloadPlatform, ReleaseAssetInfo>>
}

async function fetchR2AndroidGroup(
  updateBaseUrl: string,
  repo: string,
  fetchFn: typeof fetch,
): Promise<ParsedPlatformGroup | null> {
  try {
    const res = await fetchMetadata(fetchFn, `${updateBaseUrl}/android/latest.json`, {
      headers: { Accept: 'application/json', 'User-Agent': 'flame-contractor-website' },
    })
    if (!res.ok) return null
    const raw = (await res.json()) as R2AndroidManifestRaw
    if (raw.schemaVersion !== 1 || raw.platform !== 'android') return null
    const version = normalizeVersionName(raw.versionName)
    if (!version) return null
    const tag = `v${version}`
    const sha256 = normalizeSha256(raw.sha256)
    const downloadUrl = typeof raw.downloadUrl === 'string' ? raw.downloadUrl.trim() : ''
    const r2Url = isAllowedR2DownloadUrl(downloadUrl, updateBaseUrl) ? downloadUrl : null
    if (!r2Url) return null
    const releaseUrl =
      typeof raw.releasePageUrl === 'string' && raw.releasePageUrl.startsWith(`https://github.com/${repo}/releases/`)
        ? raw.releasePageUrl
        : buildGithubReleaseUrl(repo, tag)
    const publishedAt = typeof raw.publishedAt === 'string' && raw.publishedAt.trim() ? raw.publishedAt.trim() : null

    const shaUrlRaw = typeof raw.sha256sumsUrl === 'string' ? raw.sha256sumsUrl.trim() : ''
    const shaR2Url = isAllowedR2DownloadUrl(shaUrlRaw, updateBaseUrl) ? shaUrlRaw : null

    return {
      version,
      tag,
      publishedAt,
      releaseUrl,
      assets: {
        android: buildAssetInfo('android', repo, tag, {
          size: normalizeSize(raw.fileSize),
          sha256,
          r2Url,
          releaseUrl,
        }),
        'sha256-android': buildAssetInfo('sha256-android', repo, tag, {
          r2Url: shaR2Url,
          releaseUrl,
        }),
      },
    }
  } catch {
    return null
  }
}

async function fetchR2WindowsGroup(
  updateBaseUrl: string,
  repo: string,
  fetchFn: typeof fetch,
): Promise<ParsedPlatformGroup | null> {
  try {
    const res = await fetchMetadata(fetchFn, `${updateBaseUrl}/windows/latest.json`, {
      headers: { Accept: 'application/json', 'User-Agent': 'flame-contractor-website' },
    })
    if (!res.ok) return null
    const raw = (await res.json()) as R2WindowsManifestRaw
    if (raw.schemaVersion !== 1 || raw.platform !== 'windows' || !raw.assets) return null
    const version = normalizeVersionName(raw.versionName)
    if (!version) return null
    const tag = `v${version}`
    const installer = raw.assets.installer
    const portable = raw.assets.portable
    const sums = raw.assets.sha256sums
    if (!installer || !portable) return null

    const instUrl = typeof installer.downloadUrl === 'string' ? installer.downloadUrl.trim() : ''
    const portUrl = typeof portable.downloadUrl === 'string' ? portable.downloadUrl.trim() : ''
    const instR2 = isAllowedR2DownloadUrl(instUrl, updateBaseUrl) ? instUrl : null
    const portR2 = isAllowedR2DownloadUrl(portUrl, updateBaseUrl) ? portUrl : null
    if (!instR2 || !portR2) return null

    const sumsUrl = typeof sums?.downloadUrl === 'string' ? sums.downloadUrl.trim() : ''
    const sumsR2 = isAllowedR2DownloadUrl(sumsUrl, updateBaseUrl) ? sumsUrl : null
    const releaseUrl =
      typeof raw.releasePageUrl === 'string' && raw.releasePageUrl.startsWith(`https://github.com/${repo}/releases/`)
        ? raw.releasePageUrl
        : buildGithubReleaseUrl(repo, tag)
    const publishedAt = typeof raw.publishedAt === 'string' && raw.publishedAt.trim() ? raw.publishedAt.trim() : null

    return {
      version,
      tag,
      publishedAt,
      releaseUrl,
      assets: {
        windows: buildAssetInfo('windows', repo, tag, {
          name: typeof installer.filename === 'string' && installer.filename.trim() ? installer.filename.trim() : undefined,
          size: normalizeSize(installer.fileSize),
          sha256: normalizeSha256(installer.sha256),
          r2Url: instR2,
          githubUrl: typeof installer.fallbackUrl === 'string' ? installer.fallbackUrl.trim() : undefined,
          releaseUrl,
        }),
        'windows-portable': buildAssetInfo('windows-portable', repo, tag, {
          name: typeof portable.filename === 'string' && portable.filename.trim() ? portable.filename.trim() : undefined,
          size: normalizeSize(portable.fileSize),
          sha256: normalizeSha256(portable.sha256),
          r2Url: portR2,
          githubUrl: typeof portable.fallbackUrl === 'string' ? portable.fallbackUrl.trim() : undefined,
          releaseUrl,
        }),
        'sha256-windows': buildAssetInfo('sha256-windows', repo, tag, {
          name: typeof sums?.filename === 'string' && sums.filename.trim() ? sums.filename.trim() : undefined,
          r2Url: sumsR2,
          githubUrl: typeof sums?.fallbackUrl === 'string' ? sums.fallbackUrl.trim() : undefined,
          releaseUrl,
        }),
      },
    }
  } catch {
    return null
  }
}

async function fetchGithubStars(
  repo: string,
  apiHeaders: HeadersInit,
  fetchFn: typeof fetch,
): Promise<number | null> {
  try {
    const repoRes = await fetchMetadata(fetchFn, `https://api.github.com/repos/${repo}`, {
      headers: apiHeaders,
    })
    if (!repoRes.ok) return null
    const repoJson = (await repoRes.json()) as { stargazers_count?: unknown }
    return typeof repoJson.stargazers_count === 'number' && Number.isFinite(repoJson.stargazers_count)
      ? repoJson.stargazers_count
      : null
  } catch {
    return null
  }
}

async function resolveGithubRelease(
  env: ReleaseEnv,
  repo: string,
  fetchFn: typeof fetch,
  fallbackAssets: Record<DownloadPlatform, ReleaseAssetInfo>,
  strictExistingOnly: boolean,
): Promise<ReleasePayload | null> {
  const apiHeaders = buildGithubApiHeaders(env)

  // Tier 1: GitHub REST API (/releases/latest)
  try {
    const releaseRes = await fetchMetadata(fetchFn, `https://api.github.com/repos/${repo}/releases/latest`, {
      headers: apiHeaders,
    })

    if (releaseRes.ok) {
      const releaseJson = (await releaseRes.json()) as GitHubReleaseRaw
      const tag = normalizeTag(releaseJson.tag_name)
      if (tag) {
        const publishedAt = typeof releaseJson.published_at === 'string' ? releaseJson.published_at : null
        const rawAssets = Array.isArray(releaseJson.assets)
          ? (releaseJson.assets as GitHubReleaseAssetRaw[])
          : undefined

        return {
          tag,
          version: stripLeadingV(tag),
          publishedAt,
          releaseUrl: buildGithubReleaseUrl(repo, tag),
          stars: null,
          source: 'github-api',
          assets: buildAssetsForTag(repo, tag, rawAssets, {
            strictExistingOnly,
            fallbackAssets,
          }),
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

  if (strictExistingOnly) {
    return null
  }

  // Tier 2: Rate-limit fallback via HEAD releases/latest 302 Location redirect
  try {
    const headRes = await fetchMetadata(fetchFn, `https://github.com/${repo}/releases/latest`, {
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
        releaseUrl: buildGithubReleaseUrl(repo, tag),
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

  return null
}

function selectHighestVersionMeta(
  candidates: Array<{ version: string; tag: string; publishedAt: string | null; releaseUrl: string }>,
  fallback: ReleasePayload,
): { version: string; tag: string; publishedAt: string | null; releaseUrl: string } {
  if (candidates.length === 0) {
    return {
      version: fallback.version,
      tag: fallback.tag,
      publishedAt: fallback.publishedAt,
      releaseUrl: fallback.releaseUrl,
    }
  }
  let best = candidates[0]
  for (let i = 1; i < candidates.length; i += 1) {
    if (compareSemver(candidates[i].version, best.version) > 0) {
      best = candidates[i]
    }
  }
  return best
}

export async function resolveLatestRelease(
  env: ReleaseEnv,
  fetchFn: typeof fetch = globalThis.fetch,
  loadStars = () => fetchGithubStars(normalizeRepo(env.GITHUB_REPO), buildGithubApiHeaders(env), fetchFn),
): Promise<ReleasePayload> {
  const [payload, stars] = await Promise.all([
    resolveReleaseMetadata(env, fetchFn),
    loadStars(),
  ])
  return { ...payload, stars }
}

async function resolveReleaseMetadata(env: ReleaseEnv, fetchFn: typeof fetch): Promise<ReleasePayload> {
  const repo = normalizeRepo(env.GITHUB_REPO)
  const baseline = buildBaselinePayload(repo)
  const updateBaseUrl = normalizeUpdateBaseUrl(env.UPDATE_BASE_URL)

  if (updateBaseUrl) {
    const [androidGroup, windowsGroup] = await Promise.all([
      fetchR2AndroidGroup(updateBaseUrl, repo, fetchFn),
      fetchR2WindowsGroup(updateBaseUrl, repo, fetchFn),
    ])

    if (androidGroup && windowsGroup) {
      const top = selectHighestVersionMeta([androidGroup, windowsGroup], baseline)
      return {
        tag: top.tag,
        version: top.version,
        publishedAt: top.publishedAt,
        releaseUrl: top.releaseUrl,
        stars: null,
        source: 'r2',
        assets: {
          android: androidGroup.assets.android!,
          'sha256-android': androidGroup.assets['sha256-android']!,
          windows: windowsGroup.assets.windows!,
          'windows-portable': windowsGroup.assets['windows-portable']!,
          'sha256-windows': windowsGroup.assets['sha256-windows']!,
        },
      }
    }

    if (androidGroup || windowsGroup) {
      // One platform succeeded via R2; only backfill missing platform with verified GitHub assets or baseline.
      const githubFallback = await resolveGithubRelease(env, repo, fetchFn, baseline.assets, true)
      const fallbackAssets = githubFallback?.assets ?? baseline.assets
      const mergedAssets: Record<DownloadPlatform, ReleaseAssetInfo> = {
        android: androidGroup?.assets.android ?? fallbackAssets.android,
        'sha256-android': androidGroup?.assets['sha256-android'] ?? fallbackAssets['sha256-android'],
        windows: windowsGroup?.assets.windows ?? fallbackAssets.windows,
        'windows-portable': windowsGroup?.assets['windows-portable'] ?? fallbackAssets['windows-portable'],
        'sha256-windows': windowsGroup?.assets['sha256-windows'] ?? fallbackAssets['sha256-windows'],
      }
      const candidates = [
        androidGroup ?? {
          version: mergedAssets.android.version,
          tag: mergedAssets.android.tag,
          publishedAt: githubFallback?.publishedAt ?? baseline.publishedAt,
          releaseUrl: mergedAssets.android.releaseUrl,
        },
        windowsGroup ?? {
          version: mergedAssets.windows.version,
          tag: mergedAssets.windows.tag,
          publishedAt: githubFallback?.publishedAt ?? baseline.publishedAt,
          releaseUrl: mergedAssets.windows.releaseUrl,
        },
      ]
      const top = selectHighestVersionMeta(candidates, baseline)
      return {
        tag: top.tag,
        version: top.version,
        publishedAt: top.publishedAt,
        releaseUrl: top.releaseUrl,
        stars: null,
        source: 'r2-partial',
        assets: mergedAssets,
      }
    }
  }

  const githubPayload = await resolveGithubRelease(env, repo, fetchFn, baseline.assets, false)
  if (githubPayload) {
    return githubPayload
  }

  // Tier 3: Static baseline fallback
  return baseline
}

function resolveCacheTtl(source: ReleasePayload['source']): number {
  if (source === 'r2' || source === 'r2-partial') return R2_CACHE_TTL_SEC
  if (source === 'fallback') return FALLBACK_CACHE_TTL_SEC
  return RELEASE_CACHE_TTL_SEC
}

async function readCache<T>(cache: CacheLike | undefined, key: string): Promise<T | undefined> {
  try {
    const hit = await cache?.match(key)
    return hit ? await hit.json() as T : undefined
  } catch {
    return undefined
  }
}

async function writeCache(cache: CacheLike | undefined, key: string, data: unknown, ttl: number): Promise<void> {
  try {
    await cache?.put(key, Response.json(data, {
      headers: { 'Cache-Control': `public, max-age=${ttl}` },
    }))
  } catch {
    // Serving release metadata should still work when the edge cache is unavailable.
  }
}

async function getCachedStars(
  key: string,
  env: ReleaseEnv,
  repo: string,
  deps: WorkerDeps,
): Promise<number | null> {
  const nowMs = deps.nowMs ?? Date.now
  const cached = await readCache<{ stars: number | null; freshUntil: number }>(deps.cache, key)
  if (cached && cached.freshUntil > nowMs() && (cached.stars === null || Number.isFinite(cached.stars))) {
    return cached.stars
  }

  const stars = await fetchGithubStars(repo, buildGithubApiHeaders(env), deps.fetchFn ?? globalThis.fetch)
  const ttl = stars === null ? STARS_FAILURE_TTL_SEC : STARS_CACHE_TTL_SEC
  await writeCache(deps.cache, key, { stars, freshUntil: nowMs() + ttl * 1000 }, ttl)
  return stars
}

async function getCachedOrResolveRelease(
  origin: string,
  env: ReleaseEnv,
  ctx: ExecutionContextLike,
  deps: WorkerDeps,
): Promise<CachedRelease & { cacheStatus: 'HIT' | 'STALE' | 'MISS' }> {
  const cache = deps.cache
  const fetchFn = deps.fetchFn ?? globalThis.fetch
  const nowMs = deps.nowMs ?? Date.now
  const repo = normalizeRepo(env.GITHUB_REPO)
  const updateBaseKey = encodeURIComponent(normalizeUpdateBaseUrl(env.UPDATE_BASE_URL) ?? 'github')
  const cacheKey = `${origin}${CACHE_PREFIX}/release/${repo}/${updateBaseKey}`
  const starsKey = `${origin}${CACHE_PREFIX}/stars/${repo}`

  async function refresh(): Promise<CachedRelease> {
    const payload = await resolveLatestRelease(env, fetchFn, () => getCachedStars(starsKey, env, repo, deps))
    const ttl = resolveCacheTtl(payload.source)
    const fresh = { payload, freshUntil: nowMs() + ttl * 1000 }
    await writeCache(cache, cacheKey, fresh, ttl + STALE_TTL_SEC)
    return fresh
  }

  const refreshing = inFlightRefresh.get(cacheKey)
  if (refreshing) return { ...refreshing, cacheStatus: 'STALE' }

  const cached = await readCache<CachedRelease>(cache, cacheKey)
  if (cached?.payload?.assets && typeof cached.payload.tag === 'string' && Number.isFinite(cached.freshUntil)) {
    const now = nowMs()
    if (cached.freshUntil > now) return { ...cached, cacheStatus: 'HIT' }
    if (cached.freshUntil + STALE_TTL_SEC * 1000 > now) {
      if (!inFlightRefresh.has(cacheKey)) {
        inFlightRefresh.set(cacheKey, cached)
        ctx.waitUntil(refresh()
          .catch((err: unknown) => console.warn('release cache refresh failed', err))
          .finally(() => inFlightRefresh.delete(cacheKey)))
      }
      return { ...cached, cacheStatus: 'STALE' }
    }
  }

  return { ...(await refresh()), cacheStatus: 'MISS' }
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
      const { payload, cacheStatus, freshUntil } = await getCachedOrResolveRelease(url.origin, env, ctx, deps)
      const ttl = Math.max(0, Math.ceil((freshUntil - (deps.nowMs ?? Date.now)()) / 1000))
      return new Response(request.method === 'HEAD' ? null : JSON.stringify(payload), {
        status: 200,
        headers: {
          'Content-Type': 'application/json; charset=utf-8',
          'Cache-Control': `public, max-age=${ttl}, stale-while-revalidate=${STALE_TTL_SEC}`,
          'X-Content-Type-Options': 'nosniff',
          'X-Release-Source': payload.source,
          'X-Cache-Status': cacheStatus,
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
      const { payload } = await getCachedOrResolveRelease(url.origin, env, ctx, deps)
      const asset = payload.assets[platform]

      if (!asset) {
        return Response.json({ error: 'Not Found' }, { status: 404 })
      }

      // Preferred fast path: 302 directly to verified immutable R2 object (native HTTP 206 Range + ETag)
      if (asset.r2Url && isAllowedR2DownloadUrl(asset.r2Url, env.UPDATE_BASE_URL)) {
        return new Response(null, {
          status: 302,
          headers: {
            Location: asset.r2Url,
            'Cache-Control': `public, max-age=${R2_CACHE_TTL_SEC}`,
            'X-Content-Type-Options': 'nosniff',
          },
        })
      }

      if (!isAllowedDownloadUrl(asset.githubUrl, repo)) {
        console.error(
          JSON.stringify({
            message: 'blocked disallowed download url',
            platform,
            targetUrl: asset.githubUrl ?? null,
          }),
        )
        return Response.json({ error: 'Forbidden download target' }, { status: 403 })
      }

      const fetchFn = deps.fetchFn ?? globalThis.fetch
      const upstreamHeaders: Record<string, string> = {
        'User-Agent': 'flame-contractor-website',
      }
      const rawRange = request.headers.get('Range')?.trim()
      if (rawRange && SAFE_RANGE_HEADER_REGEX.test(rawRange)) {
        upstreamHeaders.Range = rawRange
        const rawIfRange = request.headers.get('If-Range')?.trim()
        if (rawIfRange && rawIfRange.length <= 256 && !/[\r\n]/.test(rawIfRange)) {
          upstreamHeaders['If-Range'] = rawIfRange
        }
      }

      try {
        const upstream = await fetchDownloadWithHeaderTimeout(fetchFn, asset.githubUrl, {
          method: request.method,
          redirect: 'follow',
          headers: upstreamHeaders,
        })

        if (upstream.status === 416) {
          const rangeHeaders = new Headers()
          rangeHeaders.set('X-Content-Type-Options', 'nosniff')
          rangeHeaders.set('Cache-Control', 'no-store')
          const contentRange = upstream.headers.get('Content-Range')
          if (contentRange) {
            rangeHeaders.set('Content-Range', contentRange)
          }
          return new Response(null, {
            status: 416,
            headers: rangeHeaders,
          })
        }

        if (!upstream.ok && upstream.status !== 206) {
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
              Location: asset.releaseUrl || payload.releaseUrl,
              'Cache-Control': 'no-store',
            },
          })
        }

        const headers = new Headers()
        headers.set('Content-Type', asset.contentType)
        headers.set('Content-Disposition', `attachment; filename="${asset.name}"`)
        headers.set('X-Content-Type-Options', 'nosniff')
        headers.set('Cache-Control', 'public, max-age=3600')
        const passthroughHeaders = [
          'Content-Length',
          'Content-Range',
          'Accept-Ranges',
          'ETag',
          'Last-Modified',
        ] as const
        for (const name of passthroughHeaders) {
          const val = upstream.headers.get(name)
          if (val) {
            headers.set(name, val)
          }
        }

        const statusCode = upstream.status === 206 ? 206 : 200
        return new Response(request.method === 'HEAD' ? null : upstream.body, {
          status: statusCode,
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
            Location: asset.releaseUrl || payload.releaseUrl,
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
