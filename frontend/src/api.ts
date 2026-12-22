const TOKEN_STORAGE_KEY = 'flame_auth_token'

let runtimeApiBaseUrl = ''
let runtimeDesktopToken: string | null = null
let authGeneration = 0
const unauthorizedListeners = new Set<() => void>()

export function onUnauthorized(listener: () => void): () => void {
  unauthorizedListeners.add(listener)
  return () => { unauthorizedListeners.delete(listener) }
}

export function setApiRuntime(config: { apiBaseUrl?: string; desktopToken?: string | null }): void {
  if (typeof config.apiBaseUrl === 'string') {
    const next = config.apiBaseUrl.replace(/\/+$/, '')
    if (next !== runtimeApiBaseUrl) authGeneration += 1
    runtimeApiBaseUrl = next
  }
  if ('desktopToken' in config) {
    const next = config.desktopToken ?? null
    if (next !== runtimeDesktopToken) authGeneration += 1
    runtimeDesktopToken = next
  }
}

export function apiUrl(path: string): string {
  if (!runtimeApiBaseUrl) return path
  return `${runtimeApiBaseUrl}${path.startsWith('/') ? path : `/${path}`}`
}

export function getToken(): string | null {
  if (runtimeDesktopToken) return runtimeDesktopToken
  return localStorage.getItem(TOKEN_STORAGE_KEY)
}

export function setToken(token: string | null): void {
  authGeneration += 1
  if (runtimeDesktopToken) return
  if (token) {
    localStorage.setItem(TOKEN_STORAGE_KEY, token)
  } else {
    localStorage.removeItem(TOKEN_STORAGE_KEY)
  }
}

export class ApiError extends Error {
  readonly status: number
  readonly code?: string
  readonly payload?: Record<string, unknown>

  constructor(
    status: number,
    message: string,
    code?: string,
    payload?: Record<string, unknown>,
  ) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.code = code
    this.payload = payload
  }
}

async function readErrorPayload(response: Response): Promise<{
  message: string
  code?: string
  payload?: Record<string, unknown>
}> {
  try {
    const raw = (await response.json()) as unknown
    if (raw && typeof raw === 'object' && !Array.isArray(raw)) {
      const record = raw as Record<string, unknown>
      const code = typeof record.code === 'string' ? record.code : undefined
      if (typeof record.detail === 'string') {
        return { message: record.detail, code, payload: record }
      }
      if (Array.isArray(record.detail)) {
        const joined = record.detail
          .map((item) => (item as { msg?: string }).msg ?? '')
          .filter(Boolean)
          .join('；')
        if (joined) {
          return { message: joined, code, payload: record }
        }
      }
      return { message: `请求失败（HTTP ${response.status}）`, code, payload: record }
    }
  } catch {
    // ignore malformed error bodies
  }
  return { message: `请求失败（HTTP ${response.status}）` }
}

interface RequestOptions {
  signal?: AbortSignal
  /** null leaves the deadline to the server for long-running operations. */
  timeoutMs?: number | null
  acceptNotModified?: boolean
}

const DEFAULT_TIMEOUT_MS = 30_000
const DOWNLOAD_URL_LIFETIME_MS = 15_000

async function requestResponse<T>(
  path: string,
  read: (response: Response) => Promise<T> | T,
  init: RequestInit & RequestOptions = {},
  errorMessage?: string,
): Promise<T> {
  const { signal, timeoutMs = DEFAULT_TIMEOUT_MS, acceptNotModified = false, ...fetchInit } = init
  const controller = new AbortController()
  const abort = () => controller.abort(signal?.reason)
  if (signal?.aborted) abort()
  else signal?.addEventListener('abort', abort, { once: true })
  const timeout = timeoutMs === null ? undefined : setTimeout(() => {
    controller.abort(new DOMException('请求超时，请检查本机服务后重试。', 'TimeoutError'))
  }, timeoutMs)
  const generation = authGeneration

  try {
    controller.signal.throwIfAborted()
    const token = getToken()
    const headers = new Headers(fetchInit.headers)
    if (token) headers.set('Authorization', `Bearer ${token}`)
    const response = await fetch(apiUrl(path), { ...fetchInit, headers, signal: controller.signal })
    controller.signal.throwIfAborted()
    if (!response.ok && !(acceptNotModified && response.status === 304)) {
      if (response.status === 401 && token && generation === authGeneration && getToken() === token &&
          path !== '/api/auth/login' && path !== '/api/auth/logout') {
        for (const listener of unauthorizedListeners) listener()
      }
      const err = await readErrorPayload(response)
      controller.signal.throwIfAborted()
      throw new ApiError(response.status, errorMessage ?? err.message, err.code, err.payload)
    }
    const result = await read(response)
    controller.signal.throwIfAborted()
    return result
  } catch (err) {
    if (controller.signal.aborted) throw controller.signal.reason
    throw err
  } finally {
    clearTimeout(timeout)
    signal?.removeEventListener('abort', abort)
  }
}

function request<T>(path: string, init: RequestInit & RequestOptions = {}): Promise<T> {
  const headers = new Headers(init.headers)
  if (!headers.has('Content-Type')) headers.set('Content-Type', 'application/json')
  return requestResponse(path, (response) => {
    // 删除接口的 204 无响应体。
    if (response.status === 204) return undefined as T
    return response.json() as Promise<T>
  }, { ...init, headers })
}

function downloadBlob(blob: Blob, filename: string) {
  const url = URL.createObjectURL(blob)
  try {
    const anchor = document.createElement('a')
    anchor.href = url
    anchor.download = filename
    anchor.click()
  } finally {
    setTimeout(() => URL.revokeObjectURL(url), DOWNLOAD_URL_LIFETIME_MS)
  }
}

export function statsUrl(endpoint: 'summary' | 'export.csv', accountId?: string) {
  const path = `/api/stats/${endpoint}`
  return accountId === undefined ? path : `${path}?${new URLSearchParams({ accountId })}`
}

export function normalizeStatsSummary(raw: Record<string, unknown>): import('./types').StatsSummary {
  const windowDays =
    typeof raw.windowDays === 'number'
      ? raw.windowDays
      : typeof raw.window_days === 'number'
        ? raw.window_days
        : 30
  return {
    windowDays,
    daily: Array.isArray(raw.daily) ? (raw.daily as import('./types').StatsDailyRow[]) : [],
    currentSuccessStreak: typeof raw.currentSuccessStreak === 'number' ? raw.currentSuccessStreak : 0,
    bestSuccessStreak: typeof raw.bestSuccessStreak === 'number' ? raw.bestSuccessStreak : 0,
    totalJobs: typeof raw.totalJobs === 'number' ? raw.totalJobs : 0,
    succeededJobs: typeof raw.succeededJobs === 'number' ? raw.succeededJobs : 0,
    cumulativeSuccesses: typeof raw.cumulativeSuccesses === 'number' ? raw.cumulativeSuccesses : null,
    successRate: typeof raw.successRate === 'number' ? raw.successRate : null,
  }
}

export const api = {
  health: () => request<import('./types').Health>('/health'),
  authSetupStatus: () => request<import('./types').AuthSetupRead>('/api/auth/setup'),
  authInitialize: (input: { username: string; password: string; displayName?: string }) =>
    request<import('./types').AuthRead>('/api/auth/register', {
      method: 'POST',
      body: JSON.stringify(input),
    }),
  authLogin: (input: { username: string; password: string }) =>
    request<import('./types').AuthRead>('/api/auth/login', {
      method: 'POST',
      body: JSON.stringify(input),
    }),
  authMe: (options?: RequestOptions) => request<import('./types').User>('/api/auth/me', options),
  authUpdateMe: (input: { displayName?: string | null; email?: string | null }) =>
    request<import('./types').User>('/api/auth/me', {
      method: 'PATCH',
      body: JSON.stringify(input),
    }),
  authChangePassword: (input: { currentPassword: string; newPassword: string }) =>
    request<{ message: string }>('/api/auth/me/password', {
      method: 'POST',
      body: JSON.stringify(input),
    }),
  authLogout: () => request<void>('/api/auth/logout', { method: 'POST' }),
  authSessions: () => request<import('./types').AuthSessionRead[]>('/api/auth/sessions'),
  authRevokeSession: (id: string) =>
    request<void>(`/api/auth/sessions/${id}`, { method: 'DELETE' }),
  authRecoverPassword: (input: { username: string }) =>
    request<{ message: string }>('/api/auth/password-recovery', {
      method: 'POST',
      body: JSON.stringify(input),
    }),
  authListUsers: () => request<import('./types').User[]>('/api/auth/users'),
  authAdminCreateUser: (input: {
    username: string
    password: string
    displayName?: string
    email?: string
    isSuperuser?: boolean
  }) =>
    request<import('./types').User>('/api/auth/users', {
      method: 'POST',
      body: JSON.stringify(input),
    }),
  authAdminUpdateUser: (id: string, input: { password?: string; isSuperuser?: boolean }) =>
    request<import('./types').User>(`/api/auth/users/${id}`, {
      method: 'PATCH',
      body: JSON.stringify(input),
    }),
  dashboard: () => request<import('./types').DashboardSummary>('/api/dashboard'),
  accounts: (options?: RequestOptions) => request<import('./types').Account[]>('/api/accounts', options),
  createAccount: (input: import('./types').AccountCreateInput) =>
    request<import('./types').Account>('/api/accounts', {
      method: 'POST',
      body: JSON.stringify(input),
    }),
  patchAccount: (
    id: string,
    patch: { enabled?: boolean; displayName?: string; sendWindowStart?: string; sendWindowEnd?: string; sendTimeHhmm?: string | null },
  ) =>
    request<import('./types').Account>(`/api/accounts/${id}`, {
      method: 'PATCH',
      body: JSON.stringify(patch),
    }),
  deleteAccount: (id: string) =>
    request<void>(`/api/accounts/${id}`, { method: 'DELETE' }),
  targets: (options?: RequestOptions) => request<import('./types').ContractTarget[]>('/api/targets', options),
  createTarget: (input: import('./types').TargetCreateInput) =>
    request<import('./types').ContractTarget>('/api/targets', {
      method: 'POST',
      body: JSON.stringify(input),
    }),
  patchTarget: (
    id: string,
    patch: { enabled?: boolean; templateId?: string | null; sendTimeHhmm?: string | null },
  ) =>
    request<import('./types').ContractTarget>(`/api/targets/${id}`, {
      method: 'PATCH',
      body: JSON.stringify(patch),
    }),
  deleteTarget: (id: string) =>
    request<void>(`/api/targets/${id}`, { method: 'DELETE' }),
  createTargetsBatch: (input: {
    accountId: string
    templateId?: string
    items: {
      nickname: string
      platformUserId?: string | null
      platformHandle?: string | null
      platformConversationId?: string | null
      conversationType?: 'user' | 'group' | null
      identityStatus?: 'bound' | 'ambiguous' | 'not_observed'
      conversationStatus?: 'bound' | 'ambiguous' | 'not_observed'
      streakDays?: number
      sparkDays?: number | null
      sparkKind?: string | null
      sparkLabel?: string | null
    }[]
  }) =>
    request<import('./types').TargetBatchResult>('/api/targets/batch', {
      method: 'POST',
      body: JSON.stringify(input),
    }),
  scanChats: (accountId: string) =>
    request<{
      overall: 'ok' | 'auth_expired' | 'error'
      detail: string | null
      entries: import('./types').ScanChatEntry[]
    }>(`/api/accounts/${accountId}/scan-chats`, { method: 'POST', timeoutMs: null }),
  startScanChats: (accountId: string) =>
    request<import('./types').ScanProgress>(`/api/accounts/${accountId}/scan-chats/start`, {
      method: 'POST',
    }),
  scanChatsProgress: (accountId: string, taskId: string, options?: RequestOptions) =>
    request<import('./types').ScanProgress>(
      `/api/accounts/${accountId}/scan-chats/progress?taskId=${encodeURIComponent(taskId)}`,
      options,
    ),
  cancelScanChats: (accountId: string, taskId: string) =>
    request<import('./types').ScanProgress>(
      `/api/accounts/${accountId}/scan-chats/cancel?taskId=${encodeURIComponent(taskId)}`,
      { method: 'POST' },
    ),
  latestScanChats: (accountId: string, options?: RequestOptions) =>
    request<import('./types').ScanProgress | null>(`/api/accounts/${accountId}/scan-chats/latest`, options),
  scanChatsHistory: (accountId: string, limit = 10, options?: RequestOptions) =>
    request<import('./types').ScanHistoryItem[]>(
      `/api/accounts/${accountId}/scan-chats/history?limit=${encodeURIComponent(limit)}`,
      options,
    ),
  startIdentityHydration: (accountId: string, targetIds: string[]) =>
    request<import('./types').IdentityHydrationProgress>(
      `/api/accounts/${accountId}/identity-hydration/start`,
      {
        method: 'POST',
        body: JSON.stringify({ targetIds }),
      },
    ),
  identityHydrationProgress: (accountId: string, taskId: string, options?: RequestOptions) =>
    request<import('./types').IdentityHydrationProgress>(
      `/api/accounts/${accountId}/identity-hydration/progress?taskId=${encodeURIComponent(taskId)}`,
      options,
    ),
  cancelIdentityHydration: (accountId: string, taskId: string) =>
    request<import('./types').IdentityHydrationProgress>(
      `/api/accounts/${accountId}/identity-hydration/cancel?taskId=${encodeURIComponent(taskId)}`,
      { method: 'POST' },
    ),
  latestIdentityHydration: (accountId: string, options?: RequestOptions) =>
    request<import('./types').IdentityHydrationProgress | null>(
      `/api/accounts/${accountId}/identity-hydration/latest`,
      options,
    ),
  sendPreview: (id: string, options?: RequestOptions) =>
    request<import('./types').SendPreviewRead>(`/api/accounts/${id}/send/preview`, options),
  sendProgress: (id: string, options?: RequestOptions) =>
    request<import('./types').SendProgress>(`/api/accounts/${id}/send/progress`, options),
  sendNow: (id: string, options: { force?: boolean } = {}) =>
    request<import('./types').SendRead>(
      `/api/accounts/${id}/send${options.force ? '?force=true' : ''}`,
      { method: 'POST', timeoutMs: null },
    ),
  sendTarget: (
    accountId: string,
    targetId: string,
    body: import('./types').SendTargetInput,
  ) =>
    request<import('./types').SendRead>(
      `/api/accounts/${accountId}/targets/${targetId}/send`,
      { method: 'POST', timeoutMs: null, body: JSON.stringify(body) },
    ),
  templates: (options?: RequestOptions) => request<import('./types').MessageTemplate[]>('/api/templates', options),
  createTemplate: (input: import('./types').TemplateCreateInput) =>
    request<import('./types').MessageTemplate>('/api/templates', {
      method: 'POST',
      body: JSON.stringify(input),
    }),
  patchTemplate: (
    id: string,
    patch: {
      name?: string
      content?: string
      imagePath?: string
      stickerName?: string
      stickerCategory?: string
      enabled?: boolean
      poolItems?: { content: string; weekdayMask: number; enabled?: boolean }[]
    },
  ) =>
    request<import('./types').MessageTemplate>(`/api/templates/${id}`, {
      method: 'PATCH',
      body: JSON.stringify(patch),
    }),
  deleteTemplate: (id: string, options: { force?: boolean } = {}) =>
    request<void>(`/api/templates/${id}${options.force ? '?force=true' : ''}`, {
      method: 'DELETE',
    }),
  deleteJob: (id: string) => request<void>(`/api/jobs/${id}`, { method: 'DELETE' }),
  cleanupJobs: (input: import('./types').JobsCleanupInput, options?: RequestOptions) =>
    request<import('./types').JobsCleanupResult>('/api/jobs/cleanup', {
      method: 'POST',
      body: JSON.stringify(input),
      ...options,
    }),
  confirmJobSent: (id: string) =>
    request<import('./types').SendJob>(`/api/jobs/${id}/confirm-sent`, { method: 'POST' }),
  releaseJob: (id: string) =>
    request<import('./types').SendJob>(`/api/jobs/${id}/release`, { method: 'POST' }),
  jobDetail: (id: string) =>
    request<import('./types').SendJobDetail>(`/api/jobs/${id}`),
  jobAttemptScreenshot: async (jobId: string, attemptNo: number): Promise<Blob> => {
    return requestResponse(
      `/api/jobs/${jobId}/attempts/${attemptNo}/screenshot`,
      (response) => response.blob(),
    )
  },
  listJobs: (
    params: { limit?: number; offset?: number; accountId?: string; status?: string },
    options?: RequestOptions,
  ) => {
    const query = new URLSearchParams()
    if (params.limit != null) query.set('limit', String(params.limit))
    if (params.offset != null) query.set('offset', String(params.offset))
    if (params.accountId) query.set('accountId', params.accountId)
    if (params.status) query.set('status', params.status)
    const qs = query.toString()
    return request<import('./types').JobsPageData>(`/api/jobs${qs ? `?${qs}` : ''}`, options)
  },
  startLogin: (id: string) =>
    request<import('./types').LoginStatus>(`/api/accounts/${id}/login`, {
      method: 'POST', timeoutMs: null,
    }),
  loginStatus: (id: string, options?: RequestOptions) =>
    request<import('./types').LoginStatus>(`/api/accounts/${id}/login`, options),
  cancelLogin: (id: string) =>
    request<import('./types').LoginStatus>(`/api/accounts/${id}/login/cancel`, {
      method: 'POST',
    }),
  dryRun: (id: string) =>
    request<import('./types').DryRunRead>(`/api/accounts/${id}/dry-run`, {
      method: 'POST', timeoutMs: null,
    }),
  probeSelectors: (id: string) =>
    request<import('./types').SelectorProbeRead>(`/api/accounts/${id}/probe-selectors`, {
      method: 'POST', timeoutMs: null,
    }),
  selectorsBundle: () =>
    request<import('./types').SelectorBundleRead>('/api/selectors'),
  saveSelectorOverrides: (overrides: Record<string, import('./types').SelectorValue>) =>
    request<import('./types').SelectorBundleRead>('/api/selectors', {
      method: 'PUT',
      body: JSON.stringify({ overrides }),
    }),
  clearSelectorOverrides: () =>
    request<import('./types').SelectorBundleRead>('/api/selectors/override', {
      method: 'DELETE',
    }),
  schedulerStatus: (options?: RequestOptions) =>
    request<import('./types').SchedulerStatus>('/api/scheduler', options),
  schedulerUpdateSettings: (patch: import('./types').SchedulerSettingsPatch) =>
    request<import('./types').SchedulerStatus>('/api/scheduler/settings', {
      method: 'PATCH',
      body: JSON.stringify(patch),
    }),
  schedulerPause: () =>
    request<import('./types').SchedulerStatus>('/api/scheduler/pause', {
      method: 'POST',
    }),
  schedulerResume: () =>
    request<import('./types').SchedulerStatus>('/api/scheduler/resume', {
      method: 'POST',
    }),
  schedulerTestNotification: () =>
    request<import('./types').NotificationTestResult>('/api/scheduler/test-notification', {
      method: 'POST', timeoutMs: null,
    }),
  statsSummary: (accountId?: string, options?: RequestOptions) =>
    request<Record<string, unknown>>(statsUrl('summary', accountId), options).then(normalizeStatsSummary),
  downloadStatsCsv: async (accountId?: string) => {
    const blob = await requestResponse(statsUrl('export.csv', accountId), (response) => response.blob(),
      { timeoutMs: null }, '统计 CSV 导出失败')
    downloadBlob(blob, `flame-jobs-${new Date().toISOString().slice(0, 10)}.csv`)
  },
  startQrLogin: (id: string) =>
    request<import('./types').LoginStatus>(`/api/accounts/${id}/login/qr`, {
      method: 'POST', timeoutMs: null,
    }),
  qrLoginStatus: (id: string, options?: RequestOptions) =>
    request<import('./types').LoginStatus>(`/api/accounts/${id}/login/qr`, options),
  loginVerificationOptions: (id: string, options?: RequestOptions) =>
    request<import('./types').LoginVerificationOptions>(
      `/api/accounts/${id}/login/verify/options`,
      options,
    ),
  selectVerificationOption: (id: string, option: string) =>
    request<import('./types').LoginVerificationAction>(
      `/api/accounts/${id}/login/verify/select`,
      { method: 'POST', body: JSON.stringify({ option }) },
    ),
  submitVerificationCode: (id: string, code: string) =>
    request<import('./types').LoginVerificationAction>(
      `/api/accounts/${id}/login/verify/code`,
      { method: 'POST', body: JSON.stringify({ code }) },
    ),
  resendVerificationCode: (id: string) =>
    request<import('./types').LoginVerificationAction>(
      `/api/accounts/${id}/login/verify/resend`,
      { method: 'POST' },
    ),
  /** 二维码截图端点需要 Authorization 头，`<img src>` 无法携带，必须走 fetch + blob */
  qrImage: (id: string, options?: RequestOptions) =>
    requestResponse(`/api/accounts/${id}/login/qr/image`, (response) => response.blob(),
      options, '二维码截图获取失败'),
  /** 条件拉取二维码截图：携带 If-None-Match 时 304 返回 null，内容刷新时返回最新 blob 与 etag */
  qrImageSnapshot: (id: string, options?: RequestOptions & { ifNoneMatch?: string | null }) => {
    const { ifNoneMatch, ...requestOptions } = options ?? {}
    const headers = ifNoneMatch ? { 'If-None-Match': ifNoneMatch } : undefined
    return requestResponse<{ blob: Blob; etag: string | null } | null>(
      `/api/accounts/${id}/login/qr/image`,
      async (response) => {
        if (response.status === 304) return null
        return { blob: await response.blob(), etag: response.headers.get('etag') }
      },
      { ...requestOptions, headers, acceptNotModified: true },
      '二维码截图获取失败',
    )
  },
  downloadBackup: async () => {
    const blob = await requestResponse('/api/backup', (response) => response.blob(), { timeoutMs: null })
    downloadBlob(blob, `flame-backup-${new Date().toISOString().slice(0, 10)}.json`)
  },
  downloadBackupArchive: async () => {
    const blob = await requestResponse('/api/backup/archive', (response) => response.blob(), { timeoutMs: null })
    downloadBlob(blob, `flame-backup-${new Date().toISOString().slice(0, 10)}.zip`)
  },
  importBackupArchive: (file: File) =>
    request<import('./types').BackupImportResult>('/api/backup/import-archive', {
      method: 'POST',
      headers: {
        'Content-Type': file.name.toLowerCase().endsWith('.json') ? 'application/json' : 'application/octet-stream',
      },
      body: file,
      timeoutMs: null,
    }),
  systemUpdate: (options?: RequestOptions) => request<import('./types').SystemUpdateSnapshot>('/api/system/update', options),
  systemUpdateCheck: () =>
    request<import('./types').SystemUpdateSnapshot>('/api/system/update/check', {
      method: 'POST', timeoutMs: null,
    }),
  systemUpdatePatchSettings: (payload: {
    autoCheckEnabled?: boolean
    ignoredVersion?: string | null
    barkNotifyOnUpdateEnabled?: boolean
  }) =>
    request<import('./types').SystemUpdateSnapshot>('/api/system/update/settings', {
      method: 'PATCH',
      body: JSON.stringify(payload),
    }),
}
