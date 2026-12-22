import { stripMarkdownForPreview } from './feedbackMarkdown.ts'

export type FeedbackKind = 'bug' | 'feature' | 'question'
export type FeedbackAuthorRole = 'user' | 'maintainer' | 'community'

export interface FeedbackImagePayload {
  name: string
  mimeType: 'image/jpeg' | 'image/png' | 'image/webp'
  dataBase64: string
  decodedBytes?: number
  previewUrl?: string
}

export interface FeedbackSubmission {
  kind: FeedbackKind
  title: string
  content: string
  client: 'web'
  version: string
  environment: string
  includeEnv: boolean
  website: string
  images: Array<Pick<FeedbackImagePayload, 'name' | 'mimeType' | 'dataBase64'>>
}

export interface FeedbackResponse {
  ok: boolean
  issueNumber?: number
  issueUrl?: string
  threadToken?: string | null
  createdAt?: string | null
  imageCount?: number
  message?: string
  error?: string
}

export interface FeedbackCommentItem {
  id: number
  authorRole: FeedbackAuthorRole
  authorLabel: string
  bodyText: string
  images: string[]
  createdAt: string
}

export interface FeedbackIssueDetail {
  issueNumber: number
  issueUrl: string | null
  title: string
  kind: FeedbackKind
  state: string
  locked: boolean
  canReply: boolean
  bodyText: string
  images: string[]
  hasDiagnosticLog: boolean
  createdAt: string
  updatedAt: string
}

export interface FeedbackThreadDetail {
  issue: FeedbackIssueDetail
  comments: FeedbackCommentItem[]
}

export interface FeedbackSyncSummary {
  issueNumber: number
  title: string
  state: string
  locked: boolean
  commentCount: number
  latestCommentId: number | null
  latestCommentAt: string | null
  latestCommentRole: FeedbackAuthorRole | null
  latestCommentPreview: string | null
  latestOtherCommentId: number | null
  latestOtherCommentAt: string | null
  latestOtherCommentRole: FeedbackAuthorRole | null
  latestOtherCommentPreview: string | null
}

export interface LocalFeedbackThread {
  issueNumber: number
  threadToken: string | null
  title: string
  kind: FeedbackKind
  issueUrl: string | null
  state: string
  locked: boolean
  createdAt: string
  updatedAt: string
  lastSyncedAtEpochMs: number
  commentCount: number
  lastSeenOtherCommentId: number
  latestOtherCommentId: number
  latestOtherCommentRole: FeedbackAuthorRole | null
  latestOtherCommentPreview: string | null
  latestOtherCommentAt: string | null
}

export interface StorageLike {
  getItem(key: string): string | null
  setItem(key: string, value: string): void
}

export const DEFAULT_FEEDBACK_ENDPOINT = 'https://feedback.20190415.cloud/v1/feedback'
export const WEBSITE_FEEDBACK_THREADS_KEY = 'flame_website_feedback_threads_v1'
export const FEEDBACK_SYNC_THROTTLE_MS = 30 * 60 * 1000
export const MAX_LOCAL_THREADS = 50
export const MAX_SYNC_ITEMS = 20

export const FEEDBACK_LIMITS = {
  minContentLen: 5,
  minReplyLen: 2,
  maxContentLen: 2000,
  maxTitleLen: 100,
  maxImages: 3,
  maxImageBytes: 800 * 1024,
  maxEdgePx: 1600,
} as const

const SUPPORTED_IMAGE_MIME = new Set(['image/jpeg', 'image/png', 'image/webp'])

export function isSafeHttpUrl(url: string | null | undefined): url is string {
  if (!url) return false
  try {
    const parsed = new URL(url)
    return parsed.protocol === 'https:' || parsed.protocol === 'http:'
  } catch {
    return false
  }
}

export function resolveFeedbackEndpoint(): string {
  const fromEnv = (import.meta as { env?: Record<string, string | undefined> }).env?.VITE_FEEDBACK_ENDPOINT
  const trimmed = fromEnv?.trim()
  return trimmed && /^https?:\/\//i.test(trimmed) ? trimmed : DEFAULT_FEEDBACK_ENDPOINT
}

export function resolveFeedbackBaseUrl(endpoint: string = DEFAULT_FEEDBACK_ENDPOINT): string {
  const clean = endpoint.trim().replace(/\/+$/, '')
  return clean.replace(/\/v1\/feedback$/i, '')
}

export function validateFeedbackInput(input: {
  kind: FeedbackKind
  title: string
  content: string
  imageCount: number
}): string | null {
  if (!['bug', 'feature', 'question'].includes(input.kind)) {
    return '请选择有效的反馈类型。'
  }
  const titleLen = input.title.trim().length
  if (titleLen > FEEDBACK_LIMITS.maxTitleLen) {
    return `简短标题不能超过 ${FEEDBACK_LIMITS.maxTitleLen} 字。`
  }
  const contentLen = input.content.trim().length
  if (contentLen < FEEDBACK_LIMITS.minContentLen) {
    return `详细描述至少需要 ${FEEDBACK_LIMITS.minContentLen} 个字，当前还差 ${FEEDBACK_LIMITS.minContentLen - contentLen} 字。`
  }
  if (contentLen > FEEDBACK_LIMITS.maxContentLen) {
    return `详细描述不能超过 ${FEEDBACK_LIMITS.maxContentLen} 字。`
  }
  if (input.imageCount > FEEDBACK_LIMITS.maxImages) {
    return `最多上传 ${FEEDBACK_LIMITS.maxImages} 张截图。`
  }
  return null
}

export function validateReplyInput(content: string, imageCount: number): string | null {
  const len = content.trim().length
  if (len < FEEDBACK_LIMITS.minReplyLen) {
    return `回复内容至少需要 ${FEEDBACK_LIMITS.minReplyLen} 个字。`
  }
  if (len > FEEDBACK_LIMITS.maxContentLen) {
    return `回复内容不能超过 ${FEEDBACK_LIMITS.maxContentLen} 字。`
  }
  if (imageCount > FEEDBACK_LIMITS.maxImages) {
    return `单次回复最多上传 ${FEEDBACK_LIMITS.maxImages} 张截图。`
  }
  return null
}

export function parseIssueNumberInput(raw: string): number | null {
  const trimmed = raw.trim()
  if (!trimmed) return null
  const direct = trimmed.match(/^#?([1-9]\d{0,7})$/)
  if (direct) {
    return Number.parseInt(direct[1], 10)
  }
  const urlMatch = trimmed.match(/\/issues\/([1-9]\d{0,7})(?:[/?#].*)?$/i)
  if (urlMatch) {
    return Number.parseInt(urlMatch[1], 10)
  }
  return null
}

export function buildWebEnvironmentSummary(versionTag: string): string {
  if (typeof window === 'undefined' || typeof navigator === 'undefined') {
    return `surface: website, release: ${versionTag}`
  }
  const theme = document.documentElement.dataset.theme || 'dark'
  const viewport = `${window.innerWidth}x${window.innerHeight}`
  const lang = navigator.language || 'zh-CN'
  const ua = (navigator.userAgent || '').slice(0, 140)
  return `surface: website (${window.location.hostname}), release: ${versionTag}, theme: ${theme}, viewport: ${viewport}, lang: ${lang}, ua: ${ua}`
}

function estimateBase64Bytes(base64: string): number {
  const clean = base64.replace(/^data:[^;]+;base64,/, '')
  const padding = clean.endsWith('==') ? 2 : clean.endsWith('=') ? 1 : 0
  return Math.floor((clean.length * 3) / 4) - padding
}

function loadImageElement(src: string): Promise<HTMLImageElement> {
  return new Promise((resolve, reject) => {
    const img = new Image()
    img.onload = () => resolve(img)
    img.onerror = () => reject(new Error('无法读取该图片文件，请换一张 JPG / PNG / WebP 截图。'))
    img.src = src
  })
}

export async function prepareFeedbackImage(file: File): Promise<FeedbackImagePayload> {
  if (!SUPPORTED_IMAGE_MIME.has(file.type)) {
    throw new Error(`「${file.name}」格式不受支持，仅允许 JPG / PNG / WebP 截图。`)
  }

  const objectUrl = URL.createObjectURL(file)
  try {
    const img = await loadImageElement(objectUrl)
    const maxEdge = FEEDBACK_LIMITS.maxEdgePx
    const scale = Math.min(1, maxEdge / Math.max(1, img.naturalWidth, img.naturalHeight))
    const width = Math.max(1, Math.round(img.naturalWidth * scale))
    const height = Math.max(1, Math.round(img.naturalHeight * scale))

    const canvas = document.createElement('canvas')
    canvas.width = width
    canvas.height = height
    const ctx = canvas.getContext('2d')
    if (!ctx) {
      throw new Error('浏览器当前不支持图片预处理。')
    }
    ctx.drawImage(img, 0, 0, width, height)

    let outputMime: 'image/jpeg' | 'image/webp' =
      file.type === 'image/png' || file.type === 'image/webp' ? 'image/webp' : 'image/jpeg'

    const qualities = [0.88, 0.76, 0.62, 0.48]
    for (const quality of qualities) {
      let dataUrl = canvas.toDataURL(outputMime, quality)
      if (outputMime === 'image/webp' && !dataUrl.startsWith('data:image/webp;base64,')) {
        // Older Safari silently returns PNG for an unsupported encoder.
        outputMime = 'image/jpeg'
        dataUrl = canvas.toDataURL(outputMime, quality)
      }
      const decodedBytes = estimateBase64Bytes(dataUrl)
      if (decodedBytes <= FEEDBACK_LIMITS.maxImageBytes && dataUrl.startsWith(`data:${outputMime};base64,`)) {
        const cleanName = file.name.replace(/\.[^.]+$/, '') || 'screenshot'
        const ext = outputMime === 'image/webp' ? 'webp' : 'jpg'
        return {
          name: `${cleanName}.${ext}`,
          mimeType: outputMime,
          dataBase64: dataUrl,
          decodedBytes,
          previewUrl: dataUrl,
        }
      }
    }

    throw new Error(`「${file.name}」压缩后仍超过 800 KB，请裁剪后再上传。`)
  } finally {
    URL.revokeObjectURL(objectUrl)
  }
}

function resolveStorage(storage?: StorageLike | null): StorageLike | null {
  if (storage !== undefined) return storage
  try {
    if (typeof globalThis !== 'undefined' && 'localStorage' in globalThis && globalThis.localStorage) {
      return globalThis.localStorage
    }
  } catch {
    // ignore storage restriction
  }
  return null
}

function normalizeKind(raw: unknown): FeedbackKind {
  return raw === 'feature' || raw === 'question' ? raw : 'bug'
}

function normalizeRole(raw: unknown): FeedbackAuthorRole | null {
  return raw === 'user' || raw === 'maintainer' || raw === 'community' ? raw : null
}

function normalizeLocalThread(raw: unknown): LocalFeedbackThread | null {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null
  const obj = raw as Record<string, unknown>
  const issueNumber = Number(obj.issueNumber)
  if (!Number.isInteger(issueNumber) || issueNumber <= 0) return null
  return {
    issueNumber,
    threadToken: typeof obj.threadToken === 'string' && obj.threadToken.trim() ? obj.threadToken.trim() : null,
    title: typeof obj.title === 'string' && obj.title.trim() ? obj.title.trim() : `反馈 #${issueNumber}`,
    kind: normalizeKind(obj.kind),
    issueUrl: typeof obj.issueUrl === 'string' && isSafeHttpUrl(obj.issueUrl) ? obj.issueUrl : null,
    state: typeof obj.state === 'string' && obj.state.trim() ? obj.state.trim() : 'open',
    locked: Boolean(obj.locked),
    createdAt: typeof obj.createdAt === 'string' ? obj.createdAt : '',
    updatedAt: typeof obj.updatedAt === 'string' ? obj.updatedAt : '',
    lastSyncedAtEpochMs:
      typeof obj.lastSyncedAtEpochMs === 'number' && Number.isFinite(obj.lastSyncedAtEpochMs)
        ? obj.lastSyncedAtEpochMs
        : 0,
    commentCount:
      typeof obj.commentCount === 'number' && Number.isFinite(obj.commentCount) && obj.commentCount >= 0
        ? Math.floor(obj.commentCount)
        : 0,
    lastSeenOtherCommentId:
      typeof obj.lastSeenOtherCommentId === 'number' && Number.isFinite(obj.lastSeenOtherCommentId)
        ? Math.max(0, Math.floor(obj.lastSeenOtherCommentId))
        : 0,
    latestOtherCommentId:
      typeof obj.latestOtherCommentId === 'number' && Number.isFinite(obj.latestOtherCommentId)
        ? Math.max(0, Math.floor(obj.latestOtherCommentId))
        : 0,
    latestOtherCommentRole: normalizeRole(obj.latestOtherCommentRole),
    latestOtherCommentPreview:
      typeof obj.latestOtherCommentPreview === 'string' ? obj.latestOtherCommentPreview : null,
    latestOtherCommentAt: typeof obj.latestOtherCommentAt === 'string' ? obj.latestOtherCommentAt : null,
  }
}

export function sortLocalThreads(threads: LocalFeedbackThread[]): LocalFeedbackThread[] {
  return [...threads].sort((a, b) => {
    const aUnread = hasUnreadReplies(a) ? 1 : 0
    const bUnread = hasUnreadReplies(b) ? 1 : 0
    if (aUnread !== bUnread) return bUnread - aUnread
    const aTime = Date.parse(a.latestOtherCommentAt || a.updatedAt || a.createdAt || '') || 0
    const bTime = Date.parse(b.latestOtherCommentAt || b.updatedAt || b.createdAt || '') || 0
    if (aTime !== bTime) return bTime - aTime
    return b.issueNumber - a.issueNumber
  })
}

export function hasUnreadReplies(thread: Pick<LocalFeedbackThread, 'latestOtherCommentId' | 'lastSeenOtherCommentId'>): boolean {
  return thread.latestOtherCommentId > thread.lastSeenOtherCommentId
}

export function getUnreadThreadCount(threads: ReadonlyArray<LocalFeedbackThread>): number {
  let count = 0
  for (const t of threads) {
    if (hasUnreadReplies(t)) count += 1
  }
  return count
}

export function loadLocalThreads(storage?: StorageLike | null): LocalFeedbackThread[] {
  const s = resolveStorage(storage)
  if (!s) return []
  try {
    const raw = s.getItem(WEBSITE_FEEDBACK_THREADS_KEY)
    if (!raw) return []
    const parsed = JSON.parse(raw) as unknown
    if (!Array.isArray(parsed)) return []
    const byNum = new Map<number, LocalFeedbackThread>()
    for (const item of parsed) {
      const normalized = normalizeLocalThread(item)
      if (normalized) byNum.set(normalized.issueNumber, normalized)
    }
    return sortLocalThreads([...byNum.values()]).slice(0, MAX_LOCAL_THREADS)
  } catch {
    return []
  }
}

export function saveLocalThreads(threads: LocalFeedbackThread[], storage?: StorageLike | null): LocalFeedbackThread[] {
  const sorted = sortLocalThreads(threads).slice(0, MAX_LOCAL_THREADS)
  const s = resolveStorage(storage)
  if (s) {
    try {
      s.setItem(WEBSITE_FEEDBACK_THREADS_KEY, JSON.stringify(sorted))
    } catch {
      // ignore quota error
    }
  }
  return sorted
}

export function upsertLocalThread(
  threads: LocalFeedbackThread[],
  incoming: Partial<LocalFeedbackThread> & { issueNumber: number },
): LocalFeedbackThread[] {
  const existing = threads.find((t) => t.issueNumber === incoming.issueNumber)
  const nowIso = new Date().toISOString()
  const merged: LocalFeedbackThread = {
    issueNumber: incoming.issueNumber,
    threadToken: incoming.threadToken ?? existing?.threadToken ?? null,
    title: incoming.title?.trim() || existing?.title || `反馈 #${incoming.issueNumber}`,
    kind: incoming.kind ?? existing?.kind ?? 'bug',
    issueUrl: incoming.issueUrl ?? existing?.issueUrl ?? null,
    state: incoming.state ?? existing?.state ?? 'open',
    locked: incoming.locked ?? existing?.locked ?? false,
    createdAt: incoming.createdAt || existing?.createdAt || nowIso,
    updatedAt: incoming.updatedAt || existing?.updatedAt || nowIso,
    lastSyncedAtEpochMs: incoming.lastSyncedAtEpochMs ?? existing?.lastSyncedAtEpochMs ?? Date.now(),
    commentCount: incoming.commentCount ?? existing?.commentCount ?? 0,
    lastSeenOtherCommentId: incoming.lastSeenOtherCommentId ?? existing?.lastSeenOtherCommentId ?? 0,
    latestOtherCommentId: incoming.latestOtherCommentId ?? existing?.latestOtherCommentId ?? 0,
    latestOtherCommentRole:
      incoming.latestOtherCommentRole !== undefined
        ? incoming.latestOtherCommentRole
        : (existing?.latestOtherCommentRole ?? null),
    latestOtherCommentPreview:
      incoming.latestOtherCommentPreview !== undefined
        ? incoming.latestOtherCommentPreview
        : (existing?.latestOtherCommentPreview ?? null),
    latestOtherCommentAt:
      incoming.latestOtherCommentAt !== undefined
        ? incoming.latestOtherCommentAt
        : (existing?.latestOtherCommentAt ?? null),
  }
  const rest = threads.filter((t) => t.issueNumber !== incoming.issueNumber)
  return sortLocalThreads([merged, ...rest]).slice(0, MAX_LOCAL_THREADS)
}

export function applySyncSummariesToThreads(
  threads: LocalFeedbackThread[],
  summaries: FeedbackSyncSummary[],
  nowMs: number = Date.now(),
): LocalFeedbackThread[] {
  const byNum = new Map(summaries.map((s) => [s.issueNumber, s]))
  const updated = threads.map((t) => {
    const s = byNum.get(t.issueNumber)
    if (!s) return t
    return {
      ...t,
      title: s.title || t.title,
      state: s.state || t.state,
      locked: Boolean(s.locked),
      commentCount: s.commentCount,
      lastSyncedAtEpochMs: nowMs,
      latestOtherCommentId: s.latestOtherCommentId ?? t.latestOtherCommentId,
      latestOtherCommentRole: s.latestOtherCommentRole ?? t.latestOtherCommentRole,
      latestOtherCommentPreview: s.latestOtherCommentPreview ?? t.latestOtherCommentPreview,
      latestOtherCommentAt: s.latestOtherCommentAt ?? t.latestOtherCommentAt,
      updatedAt: s.latestCommentAt || t.updatedAt,
    }
  })
  return sortLocalThreads(updated)
}

export function markThreadDetailSeen(
  threads: LocalFeedbackThread[],
  detail: FeedbackThreadDetail,
  threadToken: string | null,
  nowMs: number = Date.now(),
): LocalFeedbackThread[] {
  const otherComments = detail.comments.filter((c) => c.authorRole !== 'user')
  const latestOther = otherComments.length ? otherComments[otherComments.length - 1] : null
  const existing = threads.find((t) => t.issueNumber === detail.issue.issueNumber)
  const seenId = Math.max(existing?.lastSeenOtherCommentId ?? 0, latestOther?.id ?? 0)
  return upsertLocalThread(threads, {
    issueNumber: detail.issue.issueNumber,
    threadToken: threadToken ?? existing?.threadToken ?? null,
    title: detail.issue.title,
    kind: detail.issue.kind,
    issueUrl: detail.issue.issueUrl,
    state: detail.issue.state,
    locked: detail.issue.locked,
    createdAt: detail.issue.createdAt,
    updatedAt: detail.issue.updatedAt,
    lastSyncedAtEpochMs: nowMs,
    commentCount: detail.comments.length,
    lastSeenOtherCommentId: seenId,
    latestOtherCommentId: Math.max(existing?.latestOtherCommentId ?? 0, latestOther?.id ?? 0),
    latestOtherCommentRole: latestOther?.authorRole ?? existing?.latestOtherCommentRole ?? null,
    latestOtherCommentPreview: latestOther
      ? stripMarkdownForPreview(latestOther.bodyText, 120) || (latestOther.images.length ? '[附图回复]' : '')
      : (existing?.latestOtherCommentPreview ?? null),
    latestOtherCommentAt: latestOther?.createdAt ?? existing?.latestOtherCommentAt ?? null,
  })
}

export async function submitFeedback(
  endpoint: string,
  payload: FeedbackSubmission,
  fetchFn: typeof fetch = globalThis.fetch,
): Promise<{ ok: true; data: FeedbackResponse } | { ok: false; error: string }> {
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), 15_000)

  try {
    const res = await fetchFn(endpoint, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
      },
      body: JSON.stringify(payload),
      signal: controller.signal,
    })

    let parsed: FeedbackResponse | null = null
    try {
      parsed = (await res.json()) as FeedbackResponse
    } catch {
      parsed = null
    }

    if (res.ok && parsed?.ok) {
      return { ok: true, data: parsed }
    }

    if (res.status === 429) {
      return { ok: false, error: parsed?.error || '提交过于频繁，请 10 分钟后再试。' }
    }
    if (res.status === 413) {
      return { ok: false, error: '请求体过大（超过 4 MB），请减少截图数量后重试。' }
    }
    if (res.status === 503) {
      return { ok: false, error: parsed?.error || '反馈图片托管暂不可用，请移除截图后重试。' }
    }
    return {
      ok: false,
      error: parsed?.error || parsed?.message || `提交失败（HTTP ${res.status}），请稍后重试或前往 GitHub Issues 提交。`,
    }
  } catch (err) {
    if (err instanceof Error && err.name === 'AbortError') {
      return { ok: false, error: '连接反馈中转超时，请检查网络或稍后再试。' }
    }
    return { ok: false, error: '无法连接反馈服务，请稍后重试或前往 GitHub Issues 提交。' }
  } finally {
    clearTimeout(timer)
  }
}

export async function fetchFeedbackThreadDetail(
  endpoint: string,
  issueNumber: number,
  threadToken: string | null,
  fetchFn: typeof fetch = globalThis.fetch,
): Promise<{ ok: true; detail: FeedbackThreadDetail } | { ok: false; error: string; status?: number }> {
  const baseUrl = resolveFeedbackBaseUrl(endpoint)
  const query = threadToken ? '' : '?readonly=1'
  const url = `${baseUrl}/v1/feedback/${issueNumber}${query}`
  const headers: Record<string, string> = { Accept: 'application/json' }
  if (threadToken) {
    headers['X-Feedback-Token'] = threadToken
  }

  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), 15_000)
  try {
    const res = await fetchFn(url, { method: 'GET', headers, signal: controller.signal })
    let parsed: { ok?: boolean; issue?: FeedbackIssueDetail; comments?: FeedbackCommentItem[]; error?: string } | null = null
    try {
      parsed = (await res.json()) as {
        ok?: boolean
        issue?: FeedbackIssueDetail
        comments?: FeedbackCommentItem[]
        error?: string
      }
    } catch {
      parsed = null
    }
    if (res.ok && parsed?.ok && parsed.issue && Array.isArray(parsed.comments)) {
      return {
        ok: true,
        detail: {
          issue: parsed.issue,
          comments: parsed.comments,
        },
      }
    }
    return {
      ok: false,
      status: res.status,
      error: parsed?.error || `读取反馈 #${issueNumber} 失败（HTTP ${res.status}）。`,
    }
  } catch (err) {
    if (err instanceof Error && err.name === 'AbortError') {
      return { ok: false, error: '读取反馈超时，请检查网络后重试。' }
    }
    return { ok: false, error: '无法连接反馈服务，请稍后重试。' }
  } finally {
    clearTimeout(timer)
  }
}

export async function postFeedbackReply(
  endpoint: string,
  issueNumber: number,
  threadToken: string,
  payload: {
    content: string
    images: Array<Pick<FeedbackImagePayload, 'name' | 'mimeType' | 'dataBase64'>>
    website?: string
  },
  fetchFn: typeof fetch = globalThis.fetch,
): Promise<{ ok: true; comment: FeedbackCommentItem; message: string } | { ok: false; error: string; status?: number }> {
  const baseUrl = resolveFeedbackBaseUrl(endpoint)
  const url = `${baseUrl}/v1/feedback/${issueNumber}/comments`

  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), 15_000)
  try {
    const res = await fetchFn(url, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'X-Feedback-Token': threadToken,
      },
      body: JSON.stringify({
        content: payload.content,
        images: payload.images,
        website: payload.website || '',
      }),
      signal: controller.signal,
    })
    let parsed: { ok?: boolean; comment?: FeedbackCommentItem; message?: string; error?: string } | null = null
    try {
      parsed = (await res.json()) as {
        ok?: boolean
        comment?: FeedbackCommentItem
        message?: string
        error?: string
      }
    } catch {
      parsed = null
    }
    if (res.ok && parsed?.ok && parsed.comment) {
      return {
        ok: true,
        comment: parsed.comment,
        message: parsed.message || '回复已发送',
      }
    }
    return {
      ok: false,
      status: res.status,
      error: parsed?.error || `发送回复失败（HTTP ${res.status}）。`,
    }
  } catch (err) {
    if (err instanceof Error && err.name === 'AbortError') {
      return { ok: false, error: '发送回复超时，请稍后重试。' }
    }
    return { ok: false, error: '无法连接反馈服务，请稍后重试。' }
  } finally {
    clearTimeout(timer)
  }
}

export async function syncFeedbackThreads(
  endpoint: string,
  threads: ReadonlyArray<LocalFeedbackThread>,
  fetchFn: typeof fetch = globalThis.fetch,
): Promise<{ ok: true; items: FeedbackSyncSummary[] } | { ok: false; error: string }> {
  const syncable = threads
    .filter((t): t is LocalFeedbackThread & { threadToken: string } => Boolean(t.threadToken))
    .slice(0, MAX_SYNC_ITEMS)
    .map((t) => ({ issueNumber: t.issueNumber, threadToken: t.threadToken }))

  if (!syncable.length) {
    return { ok: true, items: [] }
  }

  const baseUrl = resolveFeedbackBaseUrl(endpoint)
  const url = `${baseUrl}/v1/feedback/sync`
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), 15_000)
  try {
    const res = await fetchFn(url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ items: syncable }),
      signal: controller.signal,
    })
    let parsed: { ok?: boolean; items?: FeedbackSyncSummary[]; error?: string } | null = null
    try {
      parsed = (await res.json()) as { ok?: boolean; items?: FeedbackSyncSummary[]; error?: string }
    } catch {
      parsed = null
    }
    if (res.ok && parsed?.ok && Array.isArray(parsed.items)) {
      return { ok: true, items: parsed.items }
    }
    return { ok: false, error: parsed?.error || `同步状态失败（HTTP ${res.status}）。` }
  } catch (err) {
    if (err instanceof Error && err.name === 'AbortError') {
      return { ok: false, error: '同步状态超时，请稍后重试。' }
    }
    return { ok: false, error: '无法连接反馈服务，请稍后重试。' }
  } finally {
    clearTimeout(timer)
  }
}
