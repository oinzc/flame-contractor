/**
 * Tauri v2 桌面运行时桥接层（零外部依赖，浏览器/Docker 环境自动静默降级）。
 */

export type DesktopDistributionKind = 'installed' | 'portable' | 'unknown'

export interface DesktopBootstrap {
  desktopMode: boolean
  apiBaseUrl: string
  desktopToken: string
  dataDir: string
  version: string
  distributionKind?: DesktopDistributionKind
  updateConfigured?: boolean
}

export interface DesktopUpdateAssetInfo {
  filename: string
  fileSize: number
  sha256: string
  downloadUrl: string
  fallbackUrl: string | null
  signature?: string | null
}

export interface DesktopUpdateReleaseInfo {
  versionName: string
  publishedAt: string | null
  releasePageUrl: string | null
  changelog: string
  recentReleases: Array<{
    versionName: string
    publishedAt: string | null
    changelog: string
  }>
  installer: DesktopUpdateAssetInfo
  portable: DesktopUpdateAssetInfo
}

export interface DesktopUpdateState {
  currentVersion: string
  distributionKind: DesktopDistributionKind
  configured: boolean
  autoCheckEnabled: boolean
  ignoredVersion: string | null
  status:
    | 'idle'
    | 'checking'
    | 'up_to_date'
    | 'update_available'
    | 'downloading'
    | 'verifying'
    | 'ready'
    | 'error'
  lastCheckedAt: string | null
  updateAvailable: boolean
  latestRelease: DesktopUpdateReleaseInfo | null
  downloadedBytes: number
  totalBytes: number
  downloadedFilePath: string | null
  downloadedAssetKind: 'installer' | 'portable' | null
  signatureVerified?: boolean
  canAutoInstall?: boolean
  postUpgradeNoticeVersion?: string | null
  errorMessage: string | null
}

export interface DesktopSafeQuitResult {
  exiting: boolean
  activeTasksCount: number
  message: string | null
}

export type DesktopHostEvent =
  | { type: 'update-state'; payload: DesktopUpdateState }
  | { type: 'quit-blocked'; payload: DesktopSafeQuitResult }
  | { type: 'open-update-drawer'; payload?: Record<string, unknown> }
  | { type: 'backend-reconnected'; payload: { apiBaseUrl: string; desktopToken: string } }

interface TauriInternals {
  invoke?: <T = unknown>(cmd: string, args?: Record<string, unknown>) => Promise<T>
}

function getTauriInvoke(): TauriInternals['invoke'] | null {
  if (typeof window === 'undefined') return null
  const internals = (window as unknown as { __TAURI_INTERNALS__?: TauriInternals })
    .__TAURI_INTERNALS__
  return typeof internals?.invoke === 'function' ? internals.invoke : null
}

export function isTauriDesktop(): boolean {
  return getTauriInvoke() !== null
}

export async function loadDesktopBootstrap(): Promise<DesktopBootstrap | null> {
  const invoke = getTauriInvoke()
  if (!invoke) return null
  return invoke<DesktopBootstrap>('get_desktop_bootstrap')
}

export async function getDesktopAutostart(): Promise<boolean> {
  const invoke = getTauriInvoke()
  if (!invoke) return false
  return Boolean(await invoke<boolean>('get_autostart'))
}

export async function setDesktopAutostart(enabled: boolean): Promise<boolean> {
  const invoke = getTauriInvoke()
  if (!invoke) return false
  return Boolean(await invoke<boolean>('set_autostart', { enabled }))
}

export async function getCloseToTray(): Promise<boolean> {
  const invoke = getTauriInvoke()
  if (!invoke) throw new Error('当前环境不支持托盘设置')
  return invoke<boolean>('get_close_to_tray')
}

export async function setCloseToTray(enabled: boolean): Promise<boolean> {
  const invoke = getTauriInvoke()
  if (!invoke) throw new Error('当前环境不支持托盘设置')
  return invoke<boolean>('set_close_to_tray', { enabled })
}

export async function openDesktopDataDir(): Promise<void> {
  const invoke = getTauriInvoke()
  if (!invoke) return
  await invoke('open_data_dir')
}

function matchesPrefixWithBoundary(url: string, prefix: string): boolean {
  if (!url.startsWith(prefix)) return false
  const next = url[prefix.length]
  return next === undefined || next === '/' || next === '?' || next === '#'
}

/**
 * 与桌面壳 Rust `is_allowed_project_url` 对齐的受控外链白名单检查，避免在桌面端把白名单外地址渲染成无效可点链接。
 */
export function isAllowedDesktopProjectUrl(rawUrl: string): boolean {
  const trimmed = rawUrl.trim()
  if (!trimmed || trimmed.includes('..')) return false
  for (let i = 0; i < trimmed.length; i += 1) {
    const code = trimmed.charCodeAt(i)
    if (code <= 0x20 || code === 0x7f) return false
    const ch = trimmed[i]
    if (ch === '"' || ch === "'" || ch === '`' || ch === '|') return false
  }
  if (matchesPrefixWithBoundary(trimmed, 'https://github.com/oinzc/flame-contractor')) {
    return true
  }
  if (matchesPrefixWithBoundary(trimmed, 'https://flame.20190415.cloud')) {
    return true
  }
  try {
    const parsed = new URL(trimmed)
    if (
      parsed.protocol === 'https:' &&
      parsed.hostname === 'dl.20190415.cloud' &&
      !parsed.port &&
      parsed.pathname.startsWith('/windows/') &&
      !parsed.search &&
      !parsed.hash &&
      !parsed.username &&
      !parsed.password
    ) {
      return true
    }
  } catch {
    return false
  }
  return false
}

/**
 * 桌面端通过系统默认浏览器打开项目外链；普通浏览器模式返回 false 以沿用原生 <a> 跳转。
 */
export async function openDesktopExternalUrl(url: string): Promise<boolean> {
  const invoke = getTauriInvoke()
  if (!invoke) return false
  await invoke('open_external_url', { url })
  return true
}

export async function getDesktopUpdateState(): Promise<DesktopUpdateState | null> {
  const invoke = getTauriInvoke()
  if (!invoke) return null
  return invoke<DesktopUpdateState>('get_desktop_update_state')
}

export async function checkDesktopUpdates(manual: boolean): Promise<DesktopUpdateState | null> {
  const invoke = getTauriInvoke()
  if (!invoke) return null
  return invoke<DesktopUpdateState>('check_desktop_updates', { manual })
}

export async function setDesktopUpdateSettings(params: {
  autoCheck?: boolean
  ignoredVersion?: string | null
  clearIgnoredVersion?: boolean
}): Promise<DesktopUpdateState | null> {
  const invoke = getTauriInvoke()
  if (!invoke) return null
  return invoke<DesktopUpdateState>('set_desktop_update_settings', {
    autoCheck: params.autoCheck ?? null,
    ignoredVersion: params.ignoredVersion ?? null,
    clearIgnoredVersion: Boolean(params.clearIgnoredVersion),
  })
}

export async function downloadDesktopUpdate(
  assetKind?: 'installer' | 'portable',
): Promise<DesktopUpdateState | null> {
  const invoke = getTauriInvoke()
  if (!invoke) return null
  return invoke<DesktopUpdateState>('download_desktop_update', {
    assetKind: assetKind ?? null,
  })
}

export async function cancelDesktopUpdateDownload(): Promise<DesktopUpdateState | null> {
  const invoke = getTauriInvoke()
  if (!invoke) return null
  return invoke<DesktopUpdateState>('cancel_desktop_update_download')
}

export async function revealDownloadedUpdate(): Promise<void> {
  const invoke = getTauriInvoke()
  if (!invoke) return
  await invoke('reveal_downloaded_update')
}

export async function safeQuitDesktop(force = false): Promise<DesktopSafeQuitResult | null> {
  const invoke = getTauriInvoke()
  if (!invoke) return null
  return invoke<DesktopSafeQuitResult>('safe_quit_desktop', { force })
}

export async function installDesktopUpdateNow(
  force = false,
): Promise<DesktopSafeQuitResult | null> {
  const invoke = getTauriInvoke()
  if (!invoke) return null
  return invoke<DesktopSafeQuitResult>('install_desktop_update_now', { force })
}

export async function dismissDesktopPostUpgradeNotice(): Promise<DesktopUpdateState | null> {
  const invoke = getTauriInvoke()
  if (!invoke) return null
  return invoke<DesktopUpdateState>('dismiss_desktop_post_upgrade_notice')
}

export function subscribeDesktopEvents(handler: (event: DesktopHostEvent) => void): () => void {
  if (typeof window === 'undefined') return () => {}
  const listener = (raw: Event) => {
    const detail = (raw as CustomEvent<DesktopHostEvent | undefined>).detail
    if (!detail || typeof detail !== 'object' || typeof detail.type !== 'string') return
    handler(detail)
  }
  window.addEventListener('flame:desktop-event', listener)
  return () => {
    window.removeEventListener('flame:desktop-event', listener)
  }
}
