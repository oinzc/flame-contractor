export type DownloadPlatform =
  | 'android'
  | 'windows'
  | 'windows-portable'
  | 'sha256-android'
  | 'sha256-windows'

export interface ReleaseAsset {
  name: string
  size: number | null
  version?: string
  tag?: string
  sha256?: string | null
  r2Url?: string | null
  githubUrl: string
  directDownloadUrl?: string
  releaseUrl?: string
  proxyUrl: `/download/${DownloadPlatform}`
  contentType?: string
}

export interface ReleaseData {
  tag: string
  version: string
  publishedAt: string | null
  releaseUrl: string
  stars: number | null
  source: 'r2' | 'r2-partial' | 'github-api' | 'github-redirect' | 'fallback'
  assets: Record<DownloadPlatform, ReleaseAsset>
}

export const DEFAULT_RELEASE: ReleaseData = {
  tag: 'v0.11.1',
  version: '0.11.1',
  publishedAt: '2026-12-08T01:00:00Z',
  releaseUrl: 'https://github.com/oinzc/flame-contractor/releases/tag/v0.11.1',
  stars: null,
  source: 'fallback',
  assets: {
    android: {
      name: 'FlameContractor-0.11.1-android-universal-release.apk',
      size: null,
      githubUrl:
        'https://github.com/oinzc/flame-contractor/releases/download/v0.11.1/FlameContractor-0.11.1-android-universal-release.apk',
      proxyUrl: '/download/android',
    },
    windows: {
      name: 'Flame.Contractor_0.11.1_x64-setup.exe',
      size: null,
      githubUrl:
        'https://github.com/oinzc/flame-contractor/releases/download/v0.11.1/Flame.Contractor_0.11.1_x64-setup.exe',
      proxyUrl: '/download/windows',
    },
    'windows-portable': {
      name: 'FlameContractor-0.11.1-windows-x64-portable.zip',
      size: null,
      githubUrl:
        'https://github.com/oinzc/flame-contractor/releases/download/v0.11.1/FlameContractor-0.11.1-windows-x64-portable.zip',
      proxyUrl: '/download/windows-portable',
    },
    'sha256-android': {
      name: 'SHA256SUMS-android.txt',
      size: null,
      githubUrl:
        'https://github.com/oinzc/flame-contractor/releases/download/v0.11.1/SHA256SUMS-android.txt',
      proxyUrl: '/download/sha256-android',
    },
    'sha256-windows': {
      name: 'SHA256SUMS-windows.txt',
      size: null,
      githubUrl:
        'https://github.com/oinzc/flame-contractor/releases/download/v0.11.1/SHA256SUMS-windows.txt',
      proxyUrl: '/download/sha256-windows',
    },
  },
}

export function formatByteSize(bytes: number | null | undefined): string {
  if (typeof bytes !== 'number' || !Number.isFinite(bytes) || bytes <= 0) return ''
  const mb = bytes / (1024 * 1024)
  if (mb >= 1) return `${mb.toFixed(1)} MB`
  const kb = bytes / 1024
  return `${Math.max(1, Math.round(kb))} KB`
}

export function isValidReleasePayload(raw: unknown): raw is ReleaseData {
  if (!raw || typeof raw !== 'object') return false
  const candidate = raw as Partial<ReleaseData>
  return (
    typeof candidate.tag === 'string' &&
    typeof candidate.version === 'string' &&
    typeof candidate.releaseUrl === 'string' &&
    Boolean(candidate.assets?.android?.proxyUrl) &&
    Boolean(candidate.assets?.windows?.proxyUrl) &&
    Boolean(candidate.assets?.['windows-portable']?.proxyUrl)
  )
}

export async function fetchLatestRelease(fetchFn: typeof fetch = globalThis.fetch): Promise<ReleaseData> {
  try {
    const res = await fetchFn('/api/release', {
      headers: { Accept: 'application/json' },
    })
    if (!res.ok) return DEFAULT_RELEASE
    const json = (await res.json()) as unknown
    return isValidReleasePayload(json) ? json : DEFAULT_RELEASE
  } catch {
    return DEFAULT_RELEASE
  }
}

export function applyReleaseToDom(release: ReleaseData): void {
  const versionEls = [
    document.getElementById('nav-version'),
    document.getElementById('hero-version-tag'),
    document.getElementById('dl-version-text'),
  ]
  for (const el of versionEls) {
    if (el) el.textContent = release.tag
  }

  const androidTag = release.assets.android?.tag || release.tag
  const androidBtnLabel = document.getElementById('dl-android-btn-label')
  if (androidBtnLabel) {
    androidBtnLabel.textContent = `国内直连下载 APK（${androidTag}）`
  }

  const starsEl = document.getElementById('hero-stars')
  if (starsEl) {
    if (typeof release.stars === 'number' && release.stars > 0) {
      starsEl.textContent = `★ ${release.stars}`
      starsEl.hidden = false
    } else {
      starsEl.hidden = true
    }
  }

  document.querySelectorAll<HTMLElement>('[data-asset-name]').forEach((el) => {
    const key = el.getAttribute('data-asset-name') as DownloadPlatform | null
    if (key && release.assets[key]) {
      el.textContent = release.assets[key].name
    }
  })

  document.querySelectorAll<HTMLElement>('[data-asset-size]').forEach((el) => {
    const key = el.getAttribute('data-asset-size') as DownloadPlatform | null
    if (!key || !release.assets[key]) return
    const label = formatByteSize(release.assets[key].size)
    if (label) {
      el.textContent = label
      el.hidden = false
    } else {
      el.hidden = true
    }
  })

  document.querySelectorAll<HTMLAnchorElement>('[data-release-link]').forEach((a) => {
    const targetPlatform = a.getAttribute('data-release-link') as DownloadPlatform | null
    const platformReleaseUrl =
      targetPlatform && release.assets[targetPlatform]?.releaseUrl
        ? release.assets[targetPlatform].releaseUrl
        : null
    a.href = platformReleaseUrl || release.releaseUrl
  })

  const shaAndroid = document.getElementById('sha-android-link') as HTMLAnchorElement | null
  if (shaAndroid && release.assets['sha256-android']) {
    shaAndroid.href = release.assets['sha256-android'].directDownloadUrl || release.assets['sha256-android'].proxyUrl
  }
  const shaWindows = document.getElementById('sha-windows-link') as HTMLAnchorElement | null
  if (shaWindows && release.assets['sha256-windows']) {
    shaWindows.href = release.assets['sha256-windows'].directDownloadUrl || release.assets['sha256-windows'].proxyUrl
  }
}
