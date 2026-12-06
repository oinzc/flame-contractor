export const PROJECT_LINKS = {
  repoDisplayPath: 'github.com/oinzc/flame-contractor',
  repoUrl: 'https://github.com/oinzc/flame-contractor',
  releasesUrl: 'https://github.com/oinzc/flame-contractor/releases',
  issuesUrl: 'https://github.com/oinzc/flame-contractor/issues',
  discussionsUrl: 'https://github.com/oinzc/flame-contractor/discussions',
  websiteUrl: 'https://flame.20190415.cloud',
  r2WindowsPrefix: 'https://dl.20190415.cloud/windows/',
} as const

export interface BugReportLinkOptions {
  version?: string | null
  isDesktop?: boolean
}

function matchesPrefixWithBoundary(url: string, prefix: string): boolean {
  if (!url.startsWith(prefix)) return false
  if (url.length === prefix.length) return true
  const nextChar = url[prefix.length]
  return nextChar === '/' || nextChar === '?' || nextChar === '#'
}

export function isAllowedProjectExternalUrl(url: string): boolean {
  const clean = url.trim()
  if (!clean || /[\s"'`|\r\n\0]/.test(clean) || clean.includes('..')) {
    return false
  }
  if (matchesPrefixWithBoundary(clean, PROJECT_LINKS.repoUrl)) {
    return true
  }
  if (matchesPrefixWithBoundary(clean, PROJECT_LINKS.websiteUrl)) {
    return true
  }
  if (clean.startsWith(PROJECT_LINKS.r2WindowsPrefix)) {
    try {
      const parsed = new URL(clean)
      return (
        parsed.protocol === 'https:' &&
        parsed.hostname === 'dl.20190415.cloud' &&
        parsed.pathname.startsWith('/windows/') &&
        !parsed.search &&
        !parsed.hash
      )
    } catch {
      return false
    }
  }
  return false
}

export function formatProjectVersion(raw?: string | null): string {
  const clean = (raw ?? '').trim()
  if (!clean) return 'v0.5.0'
  return clean.startsWith('v') || clean.startsWith('V') ? clean : `v${clean}`
}

export function buildBugReportUrl(options: BugReportLinkOptions = {}): string {
  const params = new URLSearchParams()
  params.set('template', 'bug_report.yml')
  params.set('version', formatProjectVersion(options.version))
  params.set(
    'environment',
    options.isDesktop ? 'Windows 桌面端（安装包）' : 'Docker Compose（推荐）',
  )
  return `${PROJECT_LINKS.repoUrl}/issues/new?${params.toString()}`
}

export function buildFeatureRequestUrl(): string {
  return `${PROJECT_LINKS.repoUrl}/issues/new?template=feature_request.yml`
}
