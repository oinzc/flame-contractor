export type FeedbackKind = 'bug' | 'feature' | 'question'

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
  message?: string
  error?: string
}

export const DEFAULT_FEEDBACK_ENDPOINT = 'https://feedback.20190415.cloud/v1/feedback'

export const FEEDBACK_LIMITS = {
  minContentLen: 5,
  maxContentLen: 2000,
  maxTitleLen: 100,
  maxImages: 3,
  maxImageBytes: 800 * 1024,
  maxEdgePx: 1600,
} as const

const SUPPORTED_IMAGE_MIME = new Set(['image/jpeg', 'image/png', 'image/webp'])

export function resolveFeedbackEndpoint(): string {
  const fromEnv = (import.meta as { env?: Record<string, string | undefined> }).env?.VITE_FEEDBACK_ENDPOINT
  const trimmed = fromEnv?.trim()
  return trimmed && /^https?:\/\//i.test(trimmed) ? trimmed : DEFAULT_FEEDBACK_ENDPOINT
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

    const outputMime: 'image/jpeg' | 'image/webp' =
      file.type === 'image/png' || file.type === 'image/webp' ? 'image/webp' : 'image/jpeg'

    const qualities = [0.88, 0.76, 0.62, 0.48]
    for (const quality of qualities) {
      const dataUrl = canvas.toDataURL(outputMime, quality)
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
