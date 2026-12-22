/**
 * Flame Contractor 轻量反馈中转服务（Cloudflare Worker 单文件版，零外部依赖）
 *
 * 作用：接收来自 Android App / Web / Windows 桌面端的应用内反馈 POST 请求，
 *       完成校验、限流、图片魔数验证与托管、以及敏感词兜底脱敏后，
 *       自动在目标 GitHub 仓库创建带标签与截图外链的 Issue。
 *       国内用户无需登录 GitHub 即可直接反馈，客户端不持有任何 GitHub 凭证。
 *
 * 环境变量（Secrets / Vars / Bindings）：
 * - GITHUB_APP_CLIENT_ID / GITHUB_APP_INSTALLATION_ID：反馈专用 GitHub App 的客户端 ID 和安装 ID
 * - GITHUB_APP_PRIVATE_KEY (Secret)：该 App 的 PKCS#8 PEM 私钥，仅用于换取当前仓库的短期安装令牌
 * - THREAD_TOKEN_SECRET (Secret，App 模式必填)：独立签发/校验匿名工单 threadToken
 * - LEGACY_THREAD_TOKEN_SEED (Secret，仅迁移时)：旧令牌派生的签名只用于验证历史凭证
 * - GITHUB_TOKEN (Secret，兼容旧部署)：仅未配置 App 的旧部署使用个人令牌访问 GitHub
 * - GITHUB_REPO  (Var，可选)：默认 `oinzc/flame-contractor`
 * - PUBLIC_BASE_URL (Var，可选)：图片公网访问基准 URL，默认使用当前请求的 `url.origin`
 * - RATE_LIMIT_MAX (Var，可选)：单 IP 时间窗内最大新建反馈次数，默认 `5`
 * - RATE_LIMIT_WINDOW_SEC (Var，可选)：限流窗口秒数，默认 `600`（10 分钟）
 * - READ_RATE_LIMIT_MAX (Var，可选)：单 IP 时间窗内读取工单详情最大次数，默认 `30`
 * - REPLY_RATE_LIMIT_MAX (Var，可选)：单 IP 时间窗内追加回复最大次数，默认 `10`
 * - SYNC_RATE_LIMIT_MAX (Var，可选)：单 IP 时间窗内批量同步最大次数，默认 `30`
 * - RATE_LIMIT_KV (可选 KV 命名空间)：绑定后跨节点共享限流计数；未绑定时自动退化为实例内限流
 * - FEEDBACK_IMAGES_R2 (可选 R2 存储桶)：优先用于托管反馈截图（永久存储、容量大）
 * - FEEDBACK_IMAGES_KV (可选 KV 命名空间)：免信用卡降级图片存储（TTL 180 天）；与 R2 同时存在时优先 R2
 */

const DEFAULT_REPO = 'oinzc/flame-contractor'
const MAX_BODY_BYTES = 4 * 1024 * 1024
const MAX_IMAGES = 3
const MAX_IMAGE_BYTES = 800 * 1024
const IMAGE_KV_TTL_SEC = 180 * 86400
const MIN_CONTENT_LEN = 5
const MIN_REPLY_LEN = 2
const MAX_CONTENT_LEN = 2000
const MAX_TITLE_LEN = 100
const MAX_ENV_LEN = 400
const MAX_DIAGNOSTIC_LOG_LEN = 16_000
const MAX_SYNC_ITEMS = 20
const SYNC_CONCURRENCY = 5
const SYNC_CACHE_TTL_MS = 60_000
const SYNC_ETAG_TTL_SEC = 3600
const SYNC_CACHE_MAX_ENTRIES = 200
const IMAGE_EDGE_TTL_SEC = 3600
const IMAGE_CLIENT_CACHE_CONTROL = 'public, max-age=31536000, immutable'
const USER_REPLY_MARKER = '<!-- flame-user-reply -->'

const IMAGE_PATH_REGEX = /^\/v1\/images\/([0-9a-f-]{36}\.(jpg|png|webp))$/i
const THREAD_DETAIL_PATH_REGEX = /^\/v1\/feedback\/([1-9]\d{0,7})$/
const THREAD_COMMENTS_PATH_REGEX = /^\/v1\/feedback\/([1-9]\d{0,7})\/comments$/
const DATA_URL_IMAGE_PREFIX_REGEX = /^data:image\/[a-z0-9.+-]+(?:;[^;,]*)*;base64,/i
const BASE64_REGEX = /^[A-Za-z0-9+/]+={0,2}$/

const EXT_TO_CONTENT_TYPE = {
  jpg: 'image/jpeg',
  png: 'image/png',
  webp: 'image/webp',
}

const ALLOWED_IMAGE_CONTENT_TYPES = new Set(Object.values(EXT_TO_CONTENT_TYPE))

const IMAGE_STORAGE_UNAVAILABLE_ERROR =
  '当前反馈中转服务尚未绑定图片存储（FEEDBACK_IMAGES_R2 / FEEDBACK_IMAGES_KV），请先移除图片或联系维护者配置后重试'

const memoryBuckets = new Map()
const syncSummaryCache = new Map()
const textEncoder = new TextEncoder()
let threadSigningKey = null
let legacyThreadKey = null
let installationToken = null

const KIND_META = {
  bug: { prefix: '[Bug] ', label: 'bug', display: 'Bug 反馈' },
  feature: { prefix: '[Feature] ', label: 'enhancement', display: '功能建议' },
  question: { prefix: '[Question] ', label: 'question', display: '使用疑问' },
}

const CLIENT_LABELS = {
  android: 'Android App',
  desktop: 'Windows 桌面端',
  web: 'Web / Docker 控制台',
}

function corsHeaders() {
  return {
    'Access-Control-Allow-Origin': '*',
    'Access-Control-Allow-Methods': 'POST, GET, HEAD, OPTIONS',
    'Access-Control-Allow-Headers': 'Content-Type, X-Feedback-Token',
    'Access-Control-Max-Age': '86400',
  }
}

function jsonResponse(payload, status = 200) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: {
      'Content-Type': 'application/json; charset=utf-8',
      'Cache-Control': 'no-store',
      ...corsHeaders(),
    },
  })
}

export function sanitizeSensitiveText(raw) {
  if (!raw) return ''
  return String(raw)
    .replace(/(https?:\/\/api\.day\.app\/)([^/\s"'`<>]+)/gi, '$1[REDACTED_BARK_KEY]')
    .replace(/\b(sessionid|sessionid_ss|sid_tt|sid_guard|passport_csrf_token|ttwid)\s*=\s*[^;\s"'`]+/gi, '$1=[REDACTED]')
    .replace(
      /\b(device_key)\s*=\s*(?:\[REDACTED[^\]]*\]|(["'])[^;&,\s"'`<>)}\]]+\2?|[^;&,\s"'`<>)}\]]+)/gi,
      '$1=[REDACTED]',
    )
    .replace(/(["']device_key["']\s*:\s*["'])[^"']+(["'])/gi, '$1[REDACTED]$2')
    .replace(/\b(Authorization\s*:\s*Bearer\s+)[^\s"'`]+/gi, '$1[REDACTED_TOKEN]')
    .replace(/\b(ghp_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,})\b/g, '[REDACTED_GH_TOKEN]')
    .replace(/\bMS4wLjAB[A-Za-z0-9_-]{8,}/g, '[REDACTED_UID]')
    .replace(
      /(?<![0-9A-Za-z])(\+86[\s-]?)?(1[3-9]\d)\d{4}(\d{4})(?![0-9A-Za-z])/g,
      (_match, prefix = '', head, tail) => `${prefix}${head}****${tail}`,
    )
}

function escapeMarkdownCodeFences(raw) {
  if (!raw) return ''
  return String(raw).replace(/`{3,}/g, '` ` `')
}

function formatDiagnosticLogForIssue(raw) {
  if (typeof raw !== 'string') return ''
  const sanitized = sanitizeSensitiveText(raw).trim()
  if (!sanitized) return ''
  return escapeMarkdownCodeFences(sanitized)
}

function parseAndValidateDiagnosticLog(rawDiagnosticLog) {
  if (rawDiagnosticLog === undefined || rawDiagnosticLog === null) {
    return { diagnosticLog: '' }
  }
  if (typeof rawDiagnosticLog !== 'string') {
    return { error: '诊断日志参数必须为字符串' }
  }
  const trimmed = rawDiagnosticLog.trim()
  if (trimmed.length > MAX_DIAGNOSTIC_LOG_LEN) {
    return { error: `诊断日志请控制在 ${MAX_DIAGNOSTIC_LOG_LEN} 字以内` }
  }
  return { diagnosticLog: trimmed }
}

export function detectImageFormat(bytes) {
  if (!(bytes instanceof Uint8Array)) return null

  // JPEG: FF D8 FF
  if (bytes.length >= 3 && bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff) {
    return { ext: 'jpg', contentType: 'image/jpeg' }
  }

  // PNG: 89 50 4E 47 0D 0A 1A 0A
  if (
    bytes.length >= 8 &&
    bytes[0] === 0x89 &&
    bytes[1] === 0x50 &&
    bytes[2] === 0x4e &&
    bytes[3] === 0x47 &&
    bytes[4] === 0x0d &&
    bytes[5] === 0x0a &&
    bytes[6] === 0x1a &&
    bytes[7] === 0x0a
  ) {
    return { ext: 'png', contentType: 'image/png' }
  }

  // WebP: RIFF (0..3) + WEBP (8..11)
  if (
    bytes.length >= 12 &&
    bytes[0] === 0x52 &&
    bytes[1] === 0x49 &&
    bytes[2] === 0x46 &&
    bytes[3] === 0x46 &&
    bytes[8] === 0x57 &&
    bytes[9] === 0x45 &&
    bytes[10] === 0x42 &&
    bytes[11] === 0x50
  ) {
    return { ext: 'webp', contentType: 'image/webp' }
  }

  return null
}

function decodeBase64ToBytes(rawBase64, index) {
  if (typeof rawBase64 !== 'string') {
    return { error: `第 ${index + 1} 张图片缺少有效的 Base64 数据` }
  }

  const trimmed = rawBase64.trim()
  const withoutPrefix = trimmed.replace(DATA_URL_IMAGE_PREFIX_REGEX, '')
  const cleaned = withoutPrefix.replace(/\s+/g, '')

  if (!cleaned) {
    return { error: `第 ${index + 1} 张图片内容为空` }
  }

  if (cleaned.length % 4 !== 0 || !BASE64_REGEX.test(cleaned)) {
    return { error: `第 ${index + 1} 张图片 Base64 格式不正确` }
  }

  const paddingLen = cleaned.endsWith('==') ? 2 : cleaned.endsWith('=') ? 1 : 0
  const estimatedBytes = (cleaned.length / 4) * 3 - paddingLen
  if (estimatedBytes <= 0) {
    return { error: `第 ${index + 1} 张图片内容为空` }
  }
  if (estimatedBytes > MAX_IMAGE_BYTES) {
    return { error: `第 ${index + 1} 张图片体积超过 ${Math.floor(MAX_IMAGE_BYTES / 1024)} KB 限制` }
  }

  let binary
  try {
    binary = atob(cleaned)
  } catch {
    return { error: `第 ${index + 1} 张图片 Base64 解码失败` }
  }

  const bytes = new Uint8Array(binary.length)
  for (let i = 0; i < binary.length; i += 1) {
    bytes[i] = binary.charCodeAt(i)
  }

  if (bytes.byteLength === 0) {
    return { error: `第 ${index + 1} 张图片内容为空` }
  }
  if (bytes.byteLength > MAX_IMAGE_BYTES) {
    return { error: `第 ${index + 1} 张图片体积超过 ${Math.floor(MAX_IMAGE_BYTES / 1024)} KB 限制` }
  }

  return { bytes }
}

function parseAndValidateImages(rawImages) {
  if (rawImages === undefined || rawImages === null) {
    return { images: [] }
  }
  if (!Array.isArray(rawImages)) {
    return { error: 'images 参数必须为图片数组' }
  }
  if (rawImages.length > MAX_IMAGES) {
    return { error: `最多只能上传 ${MAX_IMAGES} 张截图` }
  }

  const parsed = []
  for (let i = 0; i < rawImages.length; i += 1) {
    const item = rawImages[i]
    if (!item || typeof item !== 'object' || Array.isArray(item)) {
      return { error: `第 ${i + 1} 张图片参数无效` }
    }

    const decoded = decodeBase64ToBytes(item.dataBase64, i)
    if (decoded.error) {
      return { error: decoded.error }
    }

    const format = detectImageFormat(decoded.bytes)
    if (!format) {
      return { error: `第 ${i + 1} 张图片格式不支持，仅允许 JPG、PNG 或 WebP 图片` }
    }

    parsed.push({
      bytes: decoded.bytes,
      ext: format.ext,
      contentType: format.contentType,
    })
  }

  return { images: parsed }
}

function getPreferredImageStorage(env) {
  if (env && env.FEEDBACK_IMAGES_R2 && typeof env.FEEDBACK_IMAGES_R2.put === 'function') {
    return 'r2'
  }
  if (env && env.FEEDBACK_IMAGES_KV && typeof env.FEEDBACK_IMAGES_KV.put === 'function') {
    return 'kv'
  }
  return 'none'
}

async function storeImage(image, storage, env) {
  const filename = `${crypto.randomUUID()}.${image.ext}`

  if (storage === 'r2') {
    await env.FEEDBACK_IMAGES_R2.put(filename, image.bytes, {
      httpMetadata: {
        contentType: image.contentType,
      },
    })
    return { filename, storage: 'r2' }
  }

  if (storage === 'kv') {
    await env.FEEDBACK_IMAGES_KV.put(filename, image.bytes, {
      expirationTtl: IMAGE_KV_TTL_SEC,
      metadata: {
        contentType: image.contentType,
      },
    })
    return { filename, storage: 'kv' }
  }

  throw new Error('Image storage is not configured')
}

async function cleanupUploadedImages(uploadedImages, env) {
  if (!Array.isArray(uploadedImages) || uploadedImages.length === 0) return

  await Promise.allSettled(
    uploadedImages.map(async (item) => {
      if (item.storage === 'r2' && env && env.FEEDBACK_IMAGES_R2 && typeof env.FEEDBACK_IMAGES_R2.delete === 'function') {
        await env.FEEDBACK_IMAGES_R2.delete(item.filename)
      } else if (
        item.storage === 'kv' &&
        env &&
        env.FEEDBACK_IMAGES_KV &&
        typeof env.FEEDBACK_IMAGES_KV.delete === 'function'
      ) {
        await env.FEEDBACK_IMAGES_KV.delete(item.filename)
      }
    }),
  )
}

async function uploadImages(images, storage, env) {
  const uploaded = await Promise.all(images.map((image) => storeImage(image, storage, env).catch(() => null)))
  if (uploaded.includes(null)) {
    await cleanupUploadedImages(uploaded.filter(Boolean), env)
    return null
  }
  return uploaded
}

function normalizeImageContentType(rawType, fallback) {
  if (typeof rawType === 'string' && ALLOWED_IMAGE_CONTENT_TYPES.has(rawType.toLowerCase())) {
    return rawType.toLowerCase()
  }
  return fallback
}

async function readImageFromStorage(filename, fallbackContentType, env) {
  if (env && env.FEEDBACK_IMAGES_R2 && typeof env.FEEDBACK_IMAGES_R2.get === 'function') {
    const obj = await env.FEEDBACK_IMAGES_R2.get(filename)
    if (obj) {
      const body =
        obj.body !== undefined && obj.body !== null
          ? obj.body
          : typeof obj.arrayBuffer === 'function'
            ? await obj.arrayBuffer()
            : null
      if (body !== null) {
        const rawType = obj.httpMetadata && obj.httpMetadata.contentType
        return {
          body,
          contentType: normalizeImageContentType(rawType, fallbackContentType),
        }
      }
    }
  }

  if (env && env.FEEDBACK_IMAGES_KV) {
    if (typeof env.FEEDBACK_IMAGES_KV.getWithMetadata === 'function') {
      const result = await env.FEEDBACK_IMAGES_KV.getWithMetadata(filename, 'arrayBuffer')
      if (result && result.value !== null && result.value !== undefined) {
        const rawType = result.metadata && result.metadata.contentType
        return {
          body: result.value,
          contentType: normalizeImageContentType(rawType, fallbackContentType),
        }
      }
    } else if (typeof env.FEEDBACK_IMAGES_KV.get === 'function') {
      const value = await env.FEEDBACK_IMAGES_KV.get(filename, 'arrayBuffer')
      if (value !== null && value !== undefined) {
        return {
          body: value,
          contentType: fallbackContentType,
        }
      }
    }
  }

  return null
}

function getRawPathname(rawUrl) {
  const schemeIdx = rawUrl.indexOf('://')
  const pathStart = schemeIdx >= 0 ? rawUrl.indexOf('/', schemeIdx + 3) : rawUrl.indexOf('/')
  if (pathStart < 0) return '/'
  const queryIdx = rawUrl.indexOf('?', pathStart)
  const hashIdx = rawUrl.indexOf('#', pathStart)
  let end = rawUrl.length
  if (queryIdx >= 0 && queryIdx < end) end = queryIdx
  if (hashIdx >= 0 && hashIdx < end) end = hashIdx
  return rawUrl.slice(pathStart, end)
}

function deriveTitle(rawTitle, content, kindMeta) {
  const cleanTitle = sanitizeSensitiveText(rawTitle).replace(/[\r\n]+/g, ' ').trim()
  if (cleanTitle) {
    const truncated = cleanTitle.slice(0, MAX_TITLE_LEN)
    return truncated.startsWith('[') ? truncated : `${kindMeta.prefix}${truncated}`
  }
  const firstLine = sanitizeSensitiveText(content)
    .split(/[\r\n]+/)
    .map((line) => line.trim())
    .find((line) => line.length > 0) || '应用内用户反馈'
  const summary = firstLine.length > 42 ? `${firstLine.slice(0, 42)}…` : firstLine
  return `${kindMeta.prefix}${summary}`
}

function parsePositiveInt(raw, fallback) {
  const num = Number.parseInt(String(raw ?? ''), 10)
  return Number.isFinite(num) && num >= 1 ? num : fallback
}

function getClientIp(request) {
  return (
    request.headers.get('CF-Connecting-IP') ||
    (request.headers.get('X-Forwarded-For') || '').split(',')[0].trim() ||
    'unknown'
  )
}

async function checkRateLimit(ip, env, prefix = 'rl', maxOverride = null) {
  const maxReq = maxOverride ?? parsePositiveInt(env && env.RATE_LIMIT_MAX, 5)
  const windowSec = Math.max(60, Number.parseInt((env && env.RATE_LIMIT_WINDOW_SEC) || '600', 10) || 600)
  const nowSec = Math.floor(Date.now() / 1000)
  const bucketKey = `${prefix}:${ip}:${Math.floor(nowSec / windowSec)}`

  // Keep track of every attempt locally, including when KV becomes unavailable mid-window.
  const memKey = `${prefix}:${ip}`
  const cutoff = nowSec - windowSec
  const history = (memoryBuckets.get(memKey) || []).filter((ts) => ts > cutoff)
  if (history.length >= maxReq) {
    memoryBuckets.set(memKey, history)
    return false
  }
  history.push(nowSec)
  memoryBuckets.delete(memKey)
  memoryBuckets.set(memKey, history)
  if (memoryBuckets.size > 500) {
    const oldestKey = memoryBuckets.keys().next().value
    if (oldestKey) memoryBuckets.delete(oldestKey)
  }

  const kv = env?.RATE_LIMIT_KV
  if (kv) {
    try {
      const current = Number.parseInt((await kv.get(bucketKey)) || '0', 10) || 0
      if (current >= maxReq) return false
      const bucketStart = Math.floor(nowSec / windowSec) * windowSec
      const localCount = history.filter((ts) => ts >= bucketStart).length
      await kv.put(bucketKey, String(Math.max(current + 1, localCount)), { expirationTtl: windowSec + 30 })
    } catch {
      // KV quota, throttling and binding errors leave the local limit in effect.
    }
  }
  return true
}

function bytesToBase64Url(bytes) {
  let binary = ''
  for (let i = 0; i < bytes.length; i += 1) {
    binary += String.fromCharCode(bytes[i])
  }
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')
}

function base64UrlToBytes(raw) {
  if (typeof raw !== 'string') return null
  const trimmed = raw.trim()
  if (!trimmed || !/^[A-Za-z0-9_-]+$/.test(trimmed)) return null
  const padded = trimmed.replace(/-/g, '+').replace(/_/g, '/') + '='.repeat((4 - (trimmed.length % 4)) % 4)
  try {
    const binary = atob(padded)
    const bytes = new Uint8Array(binary.length)
    for (let i = 0; i < binary.length; i += 1) {
      bytes[i] = binary.charCodeAt(i)
    }
    return bytes
  } catch {
    return null
  }
}

function resolveThreadHmacKey(env, legacy = false) {
  const explicit = !legacy && env?.THREAD_TOKEN_SECRET?.trim()
  const derived = !explicit
  const seed = legacy ? env?.LEGACY_THREAD_TOKEN_SEED : env?.GITHUB_TOKEN
  const secret = explicit || seed?.trim()
  if (!secret) return null
  const cached = legacy ? legacyThreadKey : threadSigningKey
  if (cached?.secret === secret && cached.derived === derived) {
    return cached.promise
  }

  const entry = { secret, derived, promise: null }
  entry.promise = (async () => {
    const material = derived
      ? await crypto.subtle.digest('SHA-256', textEncoder.encode(`${secret}:flame-feedback-thread-token-v1`))
      : textEncoder.encode(secret)
    const usages = legacy ? ['verify'] : ['sign', 'verify']
    return crypto.subtle.importKey('raw', material, { name: 'HMAC', hash: 'SHA-256' }, false, usages)
  })().catch((error) => {
    if (threadSigningKey === entry) threadSigningKey = null
    if (legacyThreadKey === entry) legacyThreadKey = null
    throw error
  })
  if (legacy) legacyThreadKey = entry
  else threadSigningKey = entry
  return entry.promise
}

export async function createThreadToken(issueNumber, env) {
  const parsedNumber = Number(issueNumber)
  if (!Number.isInteger(parsedNumber) || parsedNumber <= 0) return null
  const hmacKey = await resolveThreadHmacKey(env)
  if (!hmacKey) return null
  const repo = ((env && env.GITHUB_REPO) || DEFAULT_REPO).trim()
  const payload = `${repo}#${parsedNumber}`
  const sigBuf = await crypto.subtle.sign('HMAC', hmacKey, textEncoder.encode(payload))
  return bytesToBase64Url(new Uint8Array(sigBuf))
}

export async function verifyThreadToken(issueNumber, token, env) {
  const parsedNumber = Number(issueNumber)
  if (!Number.isInteger(parsedNumber) || parsedNumber <= 0) return false
  if (typeof token !== 'string' || token.trim().length !== 43) return false
  const actualBytes = base64UrlToBytes(token)
  if (!actualBytes) return false
  const hmacKey = await resolveThreadHmacKey(env)
  if (!hmacKey) return false
  const repo = ((env && env.GITHUB_REPO) || DEFAULT_REPO).trim()
  const payload = textEncoder.encode(`${repo}#${parsedNumber}`)
  if (await crypto.subtle.verify('HMAC', hmacKey, actualBytes, payload)) return true
  const legacyKey = await resolveThreadHmacKey(env, true)
  return legacyKey ? crypto.subtle.verify('HMAC', legacyKey, actualBytes, payload) : false
}

function extractMarkdownImages(rawText) {
  if (!rawText) return []
  const urls = []
  const regex = /!\[[^\]]*\]\((https?:\/\/[^\s)]+)\)/gi
  let match
  while ((match = regex.exec(rawText)) !== null) {
    urls.push(match[1])
  }
  return urls
}

function stripMarkdownImages(rawText) {
  if (!rawText) return ''
  return String(rawText)
    .replace(/!\[[^\]]*\]\((https?:\/\/[^\s)]+)\)/gi, '')
    .replace(/\n{3,}/g, '\n\n')
    .trim()
}

function inferKindFromLabels(labels) {
  if (!Array.isArray(labels)) return 'bug'
  for (const label of labels) {
    const name = typeof label === 'string' ? label : label && label.name
    if (name === 'enhancement') return 'feature'
    if (name === 'question') return 'question'
  }
  return 'bug'
}

export function hasInAppFeedbackLabel(issue) {
  if (!issue || !Array.isArray(issue.labels)) return false
  return issue.labels.some((label) => {
    const name = typeof label === 'string' ? label : label && label.name
    return name === 'in-app-feedback'
  })
}

export function parseIssueDetailBody(rawBody) {
  const source = String(rawBody || '').replace(/\r\n/g, '\n')
  const hasDiagnosticLog = /<details>\s*<summary>[\s\S]*?<\/summary>[\s\S]*?<\/details>/i.test(source)
  const withoutDetails = source.replace(/<details>[\s\S]*?<\/details>/gi, '').trim()

  const contentMatch = withoutDetails.match(/###\s*反馈内容\s*\n([\s\S]*?)(?=\n###\s+|$)/)
  const imagesSectionMatch = withoutDetails.match(/###\s*附图\s*\n([\s\S]*?)(?=\n###\s+|$)/)

  let bodyText = ''
  let images = []

  if (contentMatch) {
    bodyText = contentMatch[1].trim()
    images = imagesSectionMatch ? extractMarkdownImages(imagesSectionMatch[1]) : []
  } else {
    const cleaned = withoutDetails
      .replace(/^>\s*来源：[^\n]*\n*/i, '')
      .replace(/###\s*运行环境（已脱敏）[\s\S]*$/i, '')
      .trim()
    images = extractMarkdownImages(cleaned)
    bodyText = stripMarkdownImages(cleaned)
  }

  return {
    bodyText,
    images,
    hasDiagnosticLog,
  }
}

export function parseCommentItem(comment, repo = DEFAULT_REPO) {
  const rawBody = String((comment && comment.body) || '').replace(/\r\n/g, '\n')
  const isUserReply = rawBody.includes(USER_REPLY_MARKER)

  if (isUserReply) {
    let cleaned = rawBody.replace(USER_REPLY_MARKER, '').trim()
    cleaned = cleaned.replace(/^>\s*来自反馈用户补充[^\n]*\n*/i, '').trim()
    const splitParts = cleaned.split(/\n###\s*补充附图\s*\n/)
    const textPart = (splitParts[0] || '').trim()
    const imagesPart = splitParts.length > 1 ? splitParts.slice(1).join('\n') : ''
    const images = imagesPart ? extractMarkdownImages(imagesPart) : extractMarkdownImages(textPart)
    const bodyText = imagesPart ? textPart : stripMarkdownImages(textPart)
    return {
      id: comment && comment.id ? comment.id : 0,
      authorRole: 'user',
      authorLabel: '我',
      bodyText,
      images,
      createdAt: (comment && comment.created_at) || '',
    }
  }

  const repoOwner = String(repo || DEFAULT_REPO).split('/')[0].trim().toLowerCase()
  const assoc = String((comment && comment.author_association) || '').toUpperCase()
  const login = String((comment && comment.user && comment.user.login) || '').trim()
  const isMaintainer =
    assoc === 'OWNER' ||
    assoc === 'MEMBER' ||
    assoc === 'COLLABORATOR' ||
    (repoOwner && login.toLowerCase() === repoOwner)

  const images = extractMarkdownImages(rawBody)
  const bodyText = stripMarkdownImages(rawBody)

  return {
    id: comment && comment.id ? comment.id : 0,
    authorRole: isMaintainer ? 'maintainer' : 'community',
    authorLabel: isMaintainer ? '作者' : login || '社区用户',
    bodyText,
    images,
    createdAt: (comment && comment.created_at) || '',
  }
}

function stripMarkdownLinksInLine(line) {
  if (!line.includes('](')) return line
  const n = line.length
  const closeMap = new Int32Array(n).fill(-1)
  const stack = []
  for (let k = 0; k < n; k += 1) {
    const ch = line[k]
    if (/\s/.test(ch)) {
      stack.length = 0
    } else if (ch === '(') {
      stack.push(k)
    } else if (ch === ')' && stack.length > 0) {
      closeMap[stack.pop()] = k
    }
  }
  let out = ''
  let i = 0
  let nextRight = -1
  let nextOpen = -1
  while (i < n) {
    if (line[i] === '[') {
      if (nextRight <= i) {
        const found = line.indexOf(']', i + 1)
        nextRight = found < 0 ? n : found
      }
      if (nextOpen <= i) {
        const found = line.indexOf('[', i + 1)
        nextOpen = found < 0 ? n : found
      }
      if (
        nextRight > i + 1 &&
        nextRight < nextOpen &&
        nextRight + 1 < n &&
        line[nextRight + 1] === '('
      ) {
        const closeParen = closeMap[nextRight + 1]
        if (closeParen > nextRight + 2) {
          const url = line.slice(nextRight + 2, closeParen).trim().toLowerCase()
          if (url.startsWith('https://') || url.startsWith('http://')) {
            out += line.slice(i + 1, nextRight)
            i = closeParen + 1
            continue
          }
        }
      }
    }
    out += line[i]
    i += 1
  }
  return out
}

function stripMarkdownForRelayPreview(rawText) {
  const normalized = String(rawText || '').replace(/\r\n/g, '\n').replace(/\r/g, '\n')
  if (!normalized.trim()) return ''
  const bounded = normalized.length > 4096 ? normalized.slice(0, 4096) : normalized
  const parts = []
  for (const rawLine of bounded.split('\n')) {
    const trimmed = rawLine.trim()
    if (!trimmed || /^`{3,}/.test(trimmed) || /^(?:-{3,}|\*{3,}|_{3,})$/.test(trimmed)) {
      continue
    }
    let line = trimmed
      .replace(/^#{1,6}\s+/, '')
      .replace(/^>\s?/, '')
      .replace(/^[-*•]\s+/, '')
    line = stripMarkdownLinksInLine(line)
      .replace(/\*\*|__|`/g, '')
      .replace(/\s+/g, ' ')
      .trim()
    if (line) parts.push(line)
  }
  return parts.join(' ').replace(/\s+/g, ' ').trim()
}

function buildCommentPreview(parsedComment) {
  if (!parsedComment) return null
  const flat = stripMarkdownForRelayPreview(parsedComment.bodyText)
  if (flat) {
    return flat.length > 80 ? `${flat.slice(0, 80).trimEnd()}…` : flat
  }
  if (Array.isArray(parsedComment.images) && parsedComment.images.length > 0) {
    return '[附图]'
  }
  return null
}

function githubHeaders(token, hasJsonBody = false) {
  const headers = {
    Authorization: `Bearer ${token}`,
    Accept: 'application/vnd.github+json',
    'X-GitHub-Api-Version': '2022-11-28',
    'User-Agent': 'flame-contractor-feedback-relay',
  }
  if (hasJsonBody) {
    headers['Content-Type'] = 'application/json'
  }
  return headers
}

function usesGitHubApp(env) {
  return env?.GITHUB_APP_CLIENT_ID != null || env?.GITHUB_APP_INSTALLATION_ID != null ||
    env?.GITHUB_APP_PRIVATE_KEY != null || env?.LEGACY_THREAD_TOKEN_SEED != null
}

function githubConfigured(env) {
  if (!usesGitHubApp(env)) return Boolean(env?.GITHUB_TOKEN?.trim())
  return Boolean(
    env.GITHUB_APP_CLIENT_ID?.trim() &&
    /^[1-9]\d*$/.test(env.GITHUB_APP_INSTALLATION_ID) &&
    env.GITHUB_APP_PRIVATE_KEY?.trim().startsWith('-----BEGIN PRIVATE KEY-----') &&
    env.THREAD_TOKEN_SECRET?.trim(),
  )
}

async function signAppJwt(clientId, privateKey) {
  const pem = /^-----BEGIN PRIVATE KEY-----\s+([\s\S]+?)\s+-----END PRIVATE KEY-----$/.exec(privateKey.trim())
  if (!pem) throw new Error('Expected a PKCS#8 private key')
  const bytes = Uint8Array.from(atob(pem[1].replace(/\s/g, '')), (c) => c.charCodeAt(0))
  const key = await crypto.subtle.importKey(
    'pkcs8', bytes, { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' }, false, ['sign'],
  )
  const now = Math.floor(Date.now() / 1000)
  const encode = (value) => bytesToBase64Url(textEncoder.encode(JSON.stringify(value)))
  const header = encode({ alg: 'RS256', typ: 'JWT' })
  const payload = encode({ iat: now - 60, exp: now + 480, iss: clientId })
  const input = `${header}.${payload}`
  const signature = await crypto.subtle.sign('RSASSA-PKCS1-v1_5', key, textEncoder.encode(input))
  return `${input}.${bytesToBase64Url(new Uint8Array(signature))}`
}

// Never fall back to a personal identity when an installation is misconfigured or unavailable.
async function getGitHubToken(env, repo) {
  if (!usesGitHubApp(env)) return env.GITHUB_TOKEN.trim()
  const clientId = env.GITHUB_APP_CLIENT_ID.trim()
  const installationId = env.GITHUB_APP_INSTALLATION_ID
  const privateKey = env.GITHUB_APP_PRIVATE_KEY
  const cached = installationToken
  if (cached && cached.repo === repo && cached.clientId === clientId &&
    cached.installationId === installationId && cached.privateKey === privateKey &&
    cached.expiresAt > Date.now() + 60_000) return cached.token

  try {
    const jwt = await signAppJwt(clientId, privateKey)
    const response = await fetch(`https://api.github.com/app/installations/${installationId}/access_tokens`, {
      method: 'POST',
      headers: githubHeaders(jwt, true),
      body: JSON.stringify({ repositories: [repo.split('/')[1]], permissions: { issues: 'write' } }),
      redirect: 'manual',
      signal: AbortSignal.timeout(5000),
    })
    if (!response.ok) return null
    const result = await response.json()
    const token = result.token
    const expiresAt = Date.parse(result.expires_at)
    if (typeof token !== 'string' || !token.trim() || !(expiresAt > Date.now() + 60_000)) return null
    // Only cache the completed result, never share an in-flight Worker fetch between requests.
    installationToken = { repo, clientId, installationId, privateKey, token, expiresAt }
    return token
  } catch {
    return null
  }
}

function githubUnavailable() {
  return jsonResponse({ ok: false, error: '反馈服务暂时不可用，请稍后再试' }, 503)
}

async function githubRequest(url, token, { body, etag } = {}) {
  const headers = githubHeaders(token, body !== undefined)
  if (etag) headers['If-None-Match'] = etag
  const response = await fetch(url, {
    method: body === undefined ? 'GET' : 'POST',
    headers,
    body: JSON.stringify(body),
    signal: AbortSignal.timeout(8000),
    redirect: 'manual',
  })
  // Refresh on the next request. Never replay a write after an ambiguous outcome.
  if (response.status === 401 && installationToken?.token === token) installationToken = null
  return response
}

async function fetchIssueAndComments(repo, issueNumber, token, includeComments = true, cached = null) {
  const issueResp = await githubRequest(`https://api.github.com/repos/${repo}/issues/${issueNumber}`, token, {
    etag: cached?.issueEtag,
  })
  if (issueResp.status === 404 || issueResp.status === 410) {
    return { notFound: true }
  }
  const issueNotModified = issueResp.status === 304 && cached?.issueEtag
  if (!issueResp.ok && !issueNotModified) {
    return { upstreamErrorStatus: issueResp.status }
  }
  const issue = issueNotModified ? cached.issue : await issueResp.json()
  if (!issue || (!issueNotModified && (issue.pull_request || !hasInAppFeedbackLabel(issue)))) {
    return { notFound: true }
  }
  const issueEtag = issueResp.headers.get('ETag') || (issueNotModified ? cached.issueEtag : null)
  if (!includeComments || issue.comments === 0) {
    return { issue, issueEtag, comments: [] }
  }
  const commentsResp = await githubRequest(
    `https://api.github.com/repos/${repo}/issues/${issueNumber}/comments?per_page=100`,
    token, { etag: cached?.commentsEtag },
  )
  if (commentsResp.status === 304 && cached?.commentsEtag) {
    return { issue, issueEtag, commentsEtag: commentsResp.headers.get('ETag') || cached.commentsEtag,
      commentSummary: cached.commentSummary }
  }
  if (!commentsResp.ok) {
    return { upstreamErrorStatus: commentsResp.status }
  }
  const rawComments = await commentsResp.json()
  return {
    issue,
    issueEtag,
    comments: Array.isArray(rawComments) ? rawComments : [],
    commentsEtag: commentsResp.headers.get('ETag'),
  }
}

function buildCommentSummary(rawComments, repo) {
  const parsedComments = rawComments.map((item) => parseCommentItem(item, repo))
  const latest = parsedComments.length > 0 ? parsedComments[parsedComments.length - 1] : null
  const otherComments = parsedComments.filter((item) => item.authorRole !== 'user')
  const latestOther = otherComments.length > 0 ? otherComments[otherComments.length - 1] : null
  return {
    commentCount: parsedComments.length,
    latestCommentId: latest ? latest.id : null,
    latestCommentAt: latest ? latest.createdAt : null,
    latestCommentRole: latest ? latest.authorRole : null,
    latestCommentPreview: latest ? buildCommentPreview(latest) : null,
    latestOtherCommentId: latestOther ? latestOther.id : null,
    latestOtherCommentAt: latestOther ? latestOther.createdAt : null,
    latestOtherCommentRole: latestOther ? latestOther.authorRole : null,
    latestOtherCommentPreview: latestOther ? buildCommentPreview(latestOther) : null,
  }
}

function buildSyncSummary(entry) {
  const issue = entry.issue
  return {
    issueNumber: issue.number,
    title: issue.title,
    state: issue.state,
    locked: issue.locked,
    ...entry.commentSummary,
  }
}

function setCachedSyncSummary(cacheKey, entry) {
  syncSummaryCache.delete(cacheKey)
  syncSummaryCache.set(cacheKey, entry)
  while (syncSummaryCache.size > SYNC_CACHE_MAX_ENTRIES) {
    const oldestKey = syncSummaryCache.keys().next().value
    if (!oldestKey) break
    syncSummaryCache.delete(oldestKey)
  }
}

function getEdgeSyncKey(origin, repo, issueNumber) {
  return new Request(new URL(`/_relay-cache/v1/sync/${encodeURIComponent(repo)}/${issueNumber}`, origin))
}

async function readEdgeCache(key) {
  try {
    return await globalThis.caches?.default?.match(key)
  } catch {
    return undefined
  }
}

async function writeEdgeCache(key, response) {
  try {
    await globalThis.caches?.default?.put(key, response)
  } catch {
    // Edge caching is optional. Origin reads and writes still work during a cache outage.
  }
}

async function resolveSyncSummary(repo, issueNumber, token, cacheKey, cached, edgeKey) {
  try {
    if (edgeKey && !cached) {
      const hit = await readEdgeCache(edgeKey)
      if (hit) {
        cached = await hit.json().catch(() => null)
        if (cached?.issue?.number !== issueNumber || !cached.commentSummary || !Number.isFinite(cached.cachedAt)) {
          cached = null
        }
        if (cached && Date.now() - cached.cachedAt <= SYNC_CACHE_TTL_MS) {
          setCachedSyncSummary(cacheKey, cached)
          return buildSyncSummary(cached)
        }
      }
    }

    const fetched = await fetchIssueAndComments(repo, issueNumber, token, true, cached)
    if (fetched.notFound || fetched.upstreamErrorStatus) return null
    const issue = fetched.issue
    const entry = {
      cachedAt: Date.now(),
      issue: {
        number: issue.number,
        title: issue.title || '',
        state: issue.state || 'open',
        locked: Boolean(issue.locked),
        comments: issue.comments,
      },
      issueEtag: fetched.issueEtag,
      commentsEtag: fetched.commentsEtag ?? null,
      commentSummary: fetched.commentSummary ?? buildCommentSummary(fetched.comments, repo),
    }
    setCachedSyncSummary(cacheKey, entry)
    if (edgeKey) {
      await writeEdgeCache(edgeKey, Response.json(entry, {
        headers: { 'Cache-Control': `public, max-age=${SYNC_ETAG_TTL_SEC}` },
      }))
    }
    return buildSyncSummary(entry)
  } catch {
    return null
  }
}

export function invalidateSyncCache(repo, issueNumber) {
  syncSummaryCache.delete(`${repo}#${issueNumber}`)
}

export function resetRelayCachesForTest() {
  memoryBuckets.clear()
  syncSummaryCache.clear()
  threadSigningKey = null
  legacyThreadKey = null
  installationToken = null
}

async function readRateLimitedJsonBody(request, env, prefix, max, rateError) {
  const length = request.headers.get('Content-Length')
  if (length !== null && !/^\d+$/.test(length)) {
    return { errorResponse: jsonResponse({ ok: false, error: '请求体长度无效' }, 400) }
  }
  if (Number(length) > MAX_BODY_BYTES) {
    return { errorResponse: jsonResponse({ ok: false, error: '提交内容体积过大' }, 413) }
  }
  if (!(await checkRateLimit(getClientIp(request), env, prefix, max))) {
    return { errorResponse: jsonResponse({ ok: false, error: rateError }, 429) }
  }

  let rawBytes = new Uint8Array(0)
  let used = 0
  const reader = request.body?.getReader()
  if (reader) {
    try {
      while (true) {
        const { done, value } = await reader.read()
        if (done) break
        const nextSize = used + value.byteLength
        if (nextSize > MAX_BODY_BYTES) {
          void reader.cancel().catch(() => {})
          return { errorResponse: jsonResponse({ ok: false, error: '提交内容体积过大' }, 413) }
        }
        if (nextSize > rawBytes.length) {
          const capacity = Math.min(MAX_BODY_BYTES, Math.max(4096, nextSize, rawBytes.length * 2))
          const expanded = new Uint8Array(capacity)
          expanded.set(rawBytes)
          rawBytes = expanded
        }
        rawBytes.set(value, used)
        used = nextSize
      }
    } finally {
      reader.releaseLock()
    }
  }

  let body
  try {
    body = JSON.parse(new TextDecoder().decode(rawBytes.subarray(0, used)))
  } catch {
    return { errorResponse: jsonResponse({ ok: false, error: '请求体 JSON 格式不正确' }, 400) }
  }

  if (!body || typeof body !== 'object' || Array.isArray(body)) {
    return { errorResponse: jsonResponse({ ok: false, error: '请求参数无效' }, 400) }
  }

  return { body }
}

function buildReplyCommentBody(input, imageUrls = []) {
  const clientKey = Object.prototype.hasOwnProperty.call(CLIENT_LABELS, input.client) ? input.client : 'web'
  const clientLabel = CLIENT_LABELS[clientKey]
  const version = sanitizeSensitiveText(input.version || '').trim().slice(0, 40) || '未提供'
  const content = sanitizeSensitiveText(input.content).trim()

  const sections = [
    USER_REPLY_MARKER,
    `> 来自反馈用户补充（\`${clientLabel}\` · \`${version}\`）`,
    '',
    content,
  ]
  if (Array.isArray(imageUrls) && imageUrls.length > 0) {
    sections.push(
      '',
      '### 补充附图',
      ...imageUrls.map((imageUrl, index) => `![补充截图 ${index + 1}](${imageUrl})`),
    )
  }
  return sections.join('\n')
}

export function buildIssuePayload(input, imageUrls = []) {
  const kindKey = Object.prototype.hasOwnProperty.call(KIND_META, input.kind) ? input.kind : 'bug'
  const kindMeta = KIND_META[kindKey]
  const clientKey = Object.prototype.hasOwnProperty.call(CLIENT_LABELS, input.client) ? input.client : 'web'
  const clientLabel = CLIENT_LABELS[clientKey]

  const content = sanitizeSensitiveText(input.content).trim()
  const title = deriveTitle(input.title || '', content, kindMeta)
  const version = sanitizeSensitiveText(input.version || '').trim().slice(0, 40) || '未提供'
  // 隐私加固：彻底忽略/丢弃旧版客户端传入的 input.contact，绝不写入公开 GitHub Issue
  const includeEnv = input.includeEnv !== false
  const envInfo = includeEnv ? sanitizeSensitiveText(input.environment || '').trim().slice(0, MAX_ENV_LEN) : ''
  const diagnosticLog = formatDiagnosticLogForIssue(input.diagnosticLog)

  const sections = [
    `> 来源：应用内直连反馈（\`${clientLabel}\` · ${kindMeta.display}）`,
    '',
    '### 反馈内容',
    content,
  ]

  if (Array.isArray(imageUrls) && imageUrls.length > 0) {
    sections.push(
      '',
      '### 附图',
      ...imageUrls.map((imageUrl, index) => `![反馈截图 ${index + 1}](${imageUrl})`),
    )
  }

  sections.push(
    '',
    '### 运行环境（已脱敏）',
    `- 客户端：${clientLabel}`,
    `- 版本：\`${version}\``,
  )

  if (envInfo) {
    sections.push('', '```text', envInfo, '```')
  }

  if (diagnosticLog) {
    sections.push(
      '',
      '<details>',
      '<summary>展开脱敏诊断日志（供排查定位）</summary>',
      '',
      '```text',
      diagnosticLog,
      '```',
      '',
      '</details>',
    )
  }

  return {
    title,
    body: sections.join('\n'),
    labels: [kindMeta.label, 'in-app-feedback'],
  }
}

async function handleGetThreadDetail(issueNumber, request, url, env) {
  if (!githubConfigured(env)) return githubUnavailable()

  const headerToken = (request.headers.get('X-Feedback-Token') || '').trim()
  const queryToken = (url.searchParams.get('token') || '').trim()
  const suppliedToken = headerToken || queryToken
  const readonlyRequested = url.searchParams.get('readonly') === '1'

  let tokenVerified = false
  if (suppliedToken) {
    tokenVerified = await verifyThreadToken(issueNumber, suppliedToken, env)
    if (!tokenVerified) {
      return jsonResponse({ ok: false, error: '无权访问该反馈凭据' }, 403)
    }
  } else if (!readonlyRequested) {
    return jsonResponse({ ok: false, error: '缺少反馈访问凭据' }, 401)
  }

  const readMax = parsePositiveInt(env.READ_RATE_LIMIT_MAX, 30)
  const allowed = await checkRateLimit(getClientIp(request), env, 'rl_read', readMax)
  if (!allowed) {
    return jsonResponse({ ok: false, error: '查询过于频繁，请稍后再试' }, 429)
  }

  const repo = (env.GITHUB_REPO || DEFAULT_REPO).trim()
  const githubToken = await getGitHubToken(env, repo)
  if (!githubToken) return githubUnavailable()
  let fetched
  try {
    fetched = await fetchIssueAndComments(repo, issueNumber, githubToken, true)
  } catch {
    return jsonResponse({ ok: false, error: '读取反馈失败（上游网络异常），请稍后重试' }, 502)
  }

  if (fetched.notFound) {
    return jsonResponse({ ok: false, error: '反馈记录不存在' }, 404)
  }
  if (fetched.upstreamErrorStatus) {
    return jsonResponse(
      { ok: false, error: `读取反馈失败（上游 HTTP ${fetched.upstreamErrorStatus}），请稍后重试` },
      502,
    )
  }

  const { issue, comments } = fetched
  const detailBody = parseIssueDetailBody(issue.body)
  const parsedComments = comments.map((item) => parseCommentItem(item, repo))
  const canReply = tokenVerified && issue.state === 'open' && !issue.locked

  return jsonResponse({
    ok: true,
    issue: {
      issueNumber: issue.number,
      issueUrl: issue.html_url ?? null,
      title: issue.title || '',
      kind: inferKindFromLabels(issue.labels),
      state: issue.state || 'open',
      locked: Boolean(issue.locked),
      canReply,
      bodyText: detailBody.bodyText,
      images: detailBody.images,
      hasDiagnosticLog: detailBody.hasDiagnosticLog,
      createdAt: issue.created_at || '',
      updatedAt: issue.updated_at || issue.created_at || '',
    },
    comments: parsedComments,
  })
}

function isUpstreamTimeoutError(err) {
  return Boolean(err && (err.name === 'TimeoutError' || err.name === 'AbortError'))
}

async function handlePostThreadComment(issueNumber, request, url, env) {
  if (!githubConfigured(env)) return githubUnavailable()

  const token = (request.headers.get('X-Feedback-Token') || '').trim()
  if (!token) {
    return jsonResponse({ ok: false, error: '缺少反馈访问凭据' }, 401)
  }
  const verified = await verifyThreadToken(issueNumber, token, env)
  if (!verified) {
    return jsonResponse({ ok: false, error: '无权访问该反馈凭据' }, 403)
  }

  const replyMax = parsePositiveInt(env.REPLY_RATE_LIMIT_MAX, 10)
  const parsedJson = await readRateLimitedJsonBody(request, env, 'rl_reply', replyMax, '回复过于频繁，请稍后再试')
  if (parsedJson.errorResponse) return parsedJson.errorResponse
  const body = parsedJson.body

  if (typeof body.website === 'string' && body.website.trim().length > 0) {
    return jsonResponse({ ok: false, error: '请求被拦截' }, 400)
  }

  const rawContent = typeof body.content === 'string' ? body.content.trim() : ''
  const imageValidation = parseAndValidateImages(body.images)
  if (imageValidation.error) {
    return jsonResponse({ ok: false, error: imageValidation.error }, 400)
  }
  const parsedImages = imageValidation.images

  if (rawContent.length < MIN_REPLY_LEN) {
    return jsonResponse({ ok: false, error: `请至少输入 ${MIN_REPLY_LEN} 个字的回复内容` }, 400)
  }
  if (rawContent.length > MAX_CONTENT_LEN) {
    return jsonResponse({ ok: false, error: `回复内容请控制在 ${MAX_CONTENT_LEN} 字以内` }, 400)
  }

  const storage = parsedImages.length > 0 ? getPreferredImageStorage(env) : 'none'
  if (parsedImages.length > 0 && storage === 'none') {
    return jsonResponse({ ok: false, error: IMAGE_STORAGE_UNAVAILABLE_ERROR }, 503)
  }

  const repo = (env.GITHUB_REPO || DEFAULT_REPO).trim()
  const githubToken = await getGitHubToken(env, repo)
  if (!githubToken) return githubUnavailable()
  let issueCheck
  try {
    issueCheck = await fetchIssueAndComments(repo, issueNumber, githubToken, false)
  } catch {
    return jsonResponse({ ok: false, error: '发送回复失败（上游网络异常），请稍后重试' }, 502)
  }

  if (issueCheck.notFound) {
    return jsonResponse({ ok: false, error: '反馈记录不存在' }, 404)
  }
  if (issueCheck.upstreamErrorStatus) {
    return jsonResponse(
      { ok: false, error: `发送回复失败（上游 HTTP ${issueCheck.upstreamErrorStatus}），请稍后重试` },
      502,
    )
  }
  if (issueCheck.issue.state !== 'open' || issueCheck.issue.locked) {
    return jsonResponse({ ok: false, error: '该反馈已关闭，如有新问题请提交新反馈' }, 409)
  }

  const uploadedImages = await uploadImages(parsedImages, storage, env)
  if (!uploadedImages) {
    return jsonResponse({ ok: false, error: '图片上传失败，请稍后重试' }, 502)
  }

  const configuredPublicBase =
    env && typeof env.PUBLIC_BASE_URL === 'string' ? env.PUBLIC_BASE_URL.trim() : ''
  const publicBaseUrl = (configuredPublicBase || url.origin).replace(/\/+$/, '')
  const imageUrls = uploadedImages.map((item) => `${publicBaseUrl}/v1/images/${item.filename}`)
  const commentMarkdown = buildReplyCommentBody(body, imageUrls)

  let ghResp
  try {
    ghResp = await githubRequest(`https://api.github.com/repos/${repo}/issues/${issueNumber}/comments`, githubToken, {
      body: { body: commentMarkdown },
    })
  } catch (err) {
    if (isUpstreamTimeoutError(err)) {
      return jsonResponse(
        { ok: false, error: '发送回复超时，回复可能已提交成功，请先刷新「我的反馈」确认后再决定是否重试' },
        504,
      )
    }
    await cleanupUploadedImages(uploadedImages, env)
    return jsonResponse({ ok: false, error: '发送回复暂时不可用（上游网络异常），请稍后重试' }, 502)
  }

  if (!ghResp.ok) {
    await cleanupUploadedImages(uploadedImages, env)
    return jsonResponse(
      { ok: false, error: `发送回复暂时不可用（上游 HTTP ${ghResp.status}），请稍后重试` },
      502,
    )
  }

  const createdComment = await ghResp.json()
  invalidateSyncCache(repo, issueNumber)
  try {
    await globalThis.caches?.default?.delete(getEdgeSyncKey(url.origin, repo, issueNumber))
  } catch {
    // The local entry is gone. An edge entry will be revalidated after its freshness window.
  }
  const parsedComment = parseCommentItem(
    {
      ...createdComment,
      body: createdComment.body || commentMarkdown,
    },
    repo,
  )

  return jsonResponse(
    {
      ok: true,
      comment: parsedComment,
      message: '回复已发送',
    },
    201,
  )
}

async function handleSyncThreads(request, url, env) {
  if (!githubConfigured(env)) return githubUnavailable()

  const syncMax = parsePositiveInt(env.SYNC_RATE_LIMIT_MAX, 30)
  const parsedJson = await readRateLimitedJsonBody(request, env, 'rl_sync', syncMax, '同步过于频繁，请稍后再试')
  if (parsedJson.errorResponse) return parsedJson.errorResponse
  const body = parsedJson.body

  if (!Array.isArray(body.items)) {
    return jsonResponse({ ok: false, error: 'items 参数必须为数组' }, 400)
  }
  if (body.items.length > MAX_SYNC_ITEMS) {
    return jsonResponse({ ok: false, error: `单次最多同步 ${MAX_SYNC_ITEMS} 条反馈` }, 400)
  }
  if (body.items.length === 0) {
    return jsonResponse({ ok: true, items: [] })
  }

  const repo = (env.GITHUB_REPO || DEFAULT_REPO).trim()
  const seen = new Set()
  const validItems = []

  for (const item of body.items) {
    if (!item || typeof item !== 'object' || Array.isArray(item)) continue
    const num = Number(item.issueNumber)
    const token = typeof item.threadToken === 'string' ? item.threadToken.trim() : ''
    if (!Number.isInteger(num) || num <= 0 || !token || seen.has(num)) continue
    const verified = await verifyThreadToken(num, token, env)
    if (!verified) continue
    seen.add(num)
    validItems.push(num)
  }

  if (!validItems.length) return jsonResponse({ ok: true, items: [] })
  const githubToken = await getGitHubToken(env, repo)
  if (!githubToken) return githubUnavailable()
  const results = new Array(validItems.length)
  let nextIndex = 0
  // 50 subrequests: up to two KV operations, one App token exchange and two reads per issue.
  const edgePairs = usesGitHubApp(env) ? 23 : 24
  let edgeSlots = globalThis.caches?.default ? edgePairs - validItems.length : 0
  const runners = Array.from({ length: Math.min(SYNC_CONCURRENCY, validItems.length) }, async () => {
    while (nextIndex < validItems.length) {
      const index = nextIndex++
      const issueNumber = validItems[index]
      const cacheKey = `${repo}#${issueNumber}`
      const cached = syncSummaryCache.get(cacheKey)
      const age = cached ? Date.now() - cached.cachedAt : Infinity
      if (age <= SYNC_CACHE_TTL_MS) {
        results[index] = buildSyncSummary(cached)
        continue
      }
      const edgeKey = edgeSlots > 0 ? getEdgeSyncKey(url.origin, repo, issueNumber) : null
      if (edgeKey) edgeSlots -= 1
      const staleEntry = age <= SYNC_ETAG_TTL_SEC * 1000 ? cached : null
      results[index] = await resolveSyncSummary(repo, issueNumber, githubToken, cacheKey, staleEntry, edgeKey)
    }
  })
  await Promise.all(runners)

  return jsonResponse({
    ok: true,
    items: results.filter(Boolean),
  })
}

async function handleGetImage(request, url, match, env, ctx) {
  const isHead = request.method === 'HEAD'
  const key = new Request(new URL(url.pathname, url.origin))
  const cached = await readEdgeCache(key)
  if (cached) {
    const headers = new Headers(cached.headers)
    headers.set('Cache-Control', IMAGE_CLIENT_CACHE_CONTROL)
    if (isHead) void cached.body?.cancel().catch(() => {})
    return new Response(isHead ? null : cached.body, { headers })
  }

  const [, filename, ext] = match
  const found = await readImageFromStorage(filename, EXT_TO_CONTENT_TYPE[ext.toLowerCase()], env)
  if (!found) {
    const missing = jsonResponse({ ok: false, error: '图片不存在或已过期' }, 404)
    return isHead ? new Response(null, missing) : missing
  }

  const headers = new Headers({
    'Content-Type': found.contentType,
    'X-Content-Type-Options': 'nosniff',
    'Content-Security-Policy': "default-src 'none'; sandbox",
    'Cache-Control': IMAGE_CLIENT_CACHE_CONTROL,
    'Cross-Origin-Resource-Policy': 'cross-origin',
    ...corsHeaders(),
  })
  if (isHead) {
    void found.body.cancel?.().catch(() => {})
    return new Response(null, { headers })
  }
  const response = new Response(found.body, { headers })
  if (globalThis.caches?.default) {
    headers.set('Cache-Control', `public, max-age=${IMAGE_EDGE_TTL_SEC}`)
    const write = writeEdgeCache(key, new Response(response.clone().body, { headers }))
    if (ctx) ctx.waitUntil(write)
    else await write
  }
  return response
}

export default {
  async fetch(request, env, ctx) {
    try {
      return await routeRequest(request, env, ctx)
    } catch {
      console.error('Unhandled feedback relay request failure')
      return jsonResponse({ ok: false, error: '反馈中转服务暂时不可用，请稍后重试' }, 500)
    }
  },
}

async function routeRequest(request, env, ctx) {
    const url = new URL(request.url)

    if (request.method === 'OPTIONS') {
      return new Response(null, { status: 204, headers: corsHeaders() })
    }

    if (request.method === 'GET' && (url.pathname === '/health' || url.pathname === '/')) {
      return jsonResponse({
        ok: true,
        service: 'flame-contractor-feedback-relay',
        configured: githubConfigured(env),
        imageUploadSupported: Boolean(env && (env.FEEDBACK_IMAGES_R2 || env.FEEDBACK_IMAGES_KV)),
        imageStorage: env && env.FEEDBACK_IMAGES_R2 ? 'r2' : env && env.FEEDBACK_IMAGES_KV ? 'kv' : 'none',
        diagnosticLogSupported: true,
        contactPubliclyDropped: true,
        twoWayFeedbackSupported: true,
      })
    }

    if (request.method === 'GET' || request.method === 'HEAD') {
      const rawPathname = getRawPathname(request.url)
      const imageMatch = rawPathname === url.pathname ? IMAGE_PATH_REGEX.exec(url.pathname) : null
      if (imageMatch) {
        return handleGetImage(request, url, imageMatch, env, ctx)
      }

      const threadMatch = rawPathname === url.pathname ? THREAD_DETAIL_PATH_REGEX.exec(url.pathname) : null
      if (request.method === 'GET' && threadMatch) {
        const issueNumber = Number.parseInt(threadMatch[1], 10)
        return handleGetThreadDetail(issueNumber, request, url, env)
      }
    }

    if (request.method === 'POST' && url.pathname === '/v1/feedback/sync') {
      return handleSyncThreads(request, url, env)
    }

    if (request.method === 'POST') {
      const rawPathname = getRawPathname(request.url)
      const commentsMatch =
        rawPathname === url.pathname ? THREAD_COMMENTS_PATH_REGEX.exec(url.pathname) : null
      if (commentsMatch) {
        const issueNumber = Number.parseInt(commentsMatch[1], 10)
        return handlePostThreadComment(issueNumber, request, url, env)
      }
    }

    if (request.method !== 'POST' || (url.pathname !== '/' && url.pathname !== '/v1/feedback')) {
      return jsonResponse({ ok: false, error: '接口路径不存在' }, 404)
    }

    if (!githubConfigured(env)) return githubUnavailable()

    const parsedJson = await readRateLimitedJsonBody(request, env, 'rl', null, '提交过于频繁，请稍后再试')
    if (parsedJson.errorResponse) return parsedJson.errorResponse
    const body = parsedJson.body

    // 蜜罐字段：正常客户端始终为空字符串，机器人填充则直接拦截
    if (typeof body.website === 'string' && body.website.trim().length > 0) {
      return jsonResponse({ ok: false, error: '请求被拦截' }, 400)
    }

    const rawContent = typeof body.content === 'string' ? body.content.trim() : ''
    if (rawContent.length < MIN_CONTENT_LEN) {
      return jsonResponse({ ok: false, error: `请至少输入 ${MIN_CONTENT_LEN} 个字的反馈描述` }, 400)
    }
    if (rawContent.length > MAX_CONTENT_LEN) {
      return jsonResponse({ ok: false, error: `反馈内容请控制在 ${MAX_CONTENT_LEN} 字以内` }, 400)
    }

    const diagnosticLogValidation = parseAndValidateDiagnosticLog(body.diagnosticLog)
    if (diagnosticLogValidation.error) {
      return jsonResponse({ ok: false, error: diagnosticLogValidation.error }, 400)
    }
    const sanitizedDiagnosticLog = formatDiagnosticLogForIssue(diagnosticLogValidation.diagnosticLog)

    const imageValidation = parseAndValidateImages(body.images)
    if (imageValidation.error) {
      return jsonResponse({ ok: false, error: imageValidation.error }, 400)
    }
    const parsedImages = imageValidation.images

    const storage = parsedImages.length > 0 ? getPreferredImageStorage(env) : 'none'
    if (parsedImages.length > 0 && storage === 'none') {
      return jsonResponse({ ok: false, error: IMAGE_STORAGE_UNAVAILABLE_ERROR }, 503)
    }

    const repo = (env.GITHUB_REPO || DEFAULT_REPO).trim()
    const githubToken = await getGitHubToken(env, repo)
    if (!githubToken) return githubUnavailable()
    const uploadedImages = await uploadImages(parsedImages, storage, env)
    if (!uploadedImages) {
      return jsonResponse({ ok: false, error: '图片上传失败，请稍后重试' }, 502)
    }

    const configuredPublicBase =
      env && typeof env.PUBLIC_BASE_URL === 'string' ? env.PUBLIC_BASE_URL.trim() : ''
    const publicBaseUrl = (configuredPublicBase || url.origin).replace(/\/+$/, '')
    const imageUrls = uploadedImages.map((item) => `${publicBaseUrl}/v1/images/${item.filename}`)

    const issuePayload = buildIssuePayload(body, imageUrls)

    let ghResp
    try {
      ghResp = await githubRequest(`https://api.github.com/repos/${repo}/issues`, githubToken, { body: issuePayload })
    } catch (err) {
      if (isUpstreamTimeoutError(err)) {
        return jsonResponse(
          { ok: false, error: '反馈提交超时，请稍后再试；若重复提交我们会自动合并处理' },
          504,
        )
      }
      await cleanupUploadedImages(uploadedImages, env)
      return jsonResponse(
        { ok: false, error: '反馈提交暂时不可用（上游网络异常），请稍后重试' },
        502,
      )
    }

    if (!ghResp.ok) {
      await cleanupUploadedImages(uploadedImages, env)
      return jsonResponse(
        { ok: false, error: `反馈提交暂时不可用（上游 HTTP ${ghResp.status}），请稍后重试` },
        502,
      )
    }

    const created = await ghResp.json()
    const imageCount = uploadedImages.length
    const imageSummary = imageCount > 0 ? `，含 ${imageCount} 张截图` : ''
    const issueNumber = created.number ?? null
    const threadToken = issueNumber ? await createThreadToken(issueNumber, env) : null
    const createdAt = created.created_at || new Date().toISOString()

    return jsonResponse(
      {
        ok: true,
        issueNumber,
        issueUrl: created.html_url ?? null,
        threadToken,
        createdAt,
        imageCount,
        hasDiagnosticLog: Boolean(sanitizedDiagnosticLog),
        message: issueNumber
          ? `反馈已提交（#${issueNumber}${imageSummary}），感谢你的帮助！`
          : imageCount > 0
            ? `反馈已提交成功（含 ${imageCount} 张截图），感谢你的帮助！`
            : '反馈已提交成功，感谢你的帮助！',
      },
      201,
    )
}
