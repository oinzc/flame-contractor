import { initHeroWater } from './hero-water.ts'
import { initHeroParticles } from './hero-particles.ts'
import { initIntroCurtain } from './intro-curtain.ts'
import { mountAllGlassHosts, mountGlassLensTabs } from './liquid-glass/index.ts'
import {
  DEFAULT_RELEASE,
  applyReleaseToDom,
  fetchLatestRelease,
  formatByteSize,
  type ReleaseData,
} from './release.ts'
import {
  FEEDBACK_LIMITS,
  FEEDBACK_SYNC_THROTTLE_MS,
  applySyncSummariesToThreads,
  buildWebEnvironmentSummary,
  fetchFeedbackThreadDetail,
  getUnreadThreadCount,
  hasUnreadReplies,
  isSafeHttpUrl,
  loadLocalThreads,
  markThreadDetailSeen,
  parseIssueNumberInput,
  postFeedbackReply,
  prepareFeedbackImage,
  resolveFeedbackEndpoint,
  saveLocalThreads,
  submitFeedback,
  syncFeedbackThreads,
  upsertLocalThread,
  validateFeedbackInput,
  validateReplyInput,
  type FeedbackImagePayload,
  type FeedbackKind,
  type FeedbackThreadDetail,
  type LocalFeedbackThread,
} from './feedback.ts'
import {
  renderFeedbackMarkdownDom,
  stripMarkdownForPreview,
} from './feedbackMarkdown.ts'

declare global {
  interface Window {
    __heroWaterMode?: string | null
    __heroParticleCount?: number
    __liquidGlassMode?: string | null
    __introActive?: boolean
  }
}

type HeroStage = 'android-phone' | 'android-tablet' | 'android-widgets' | 'desktop'

const root = document.documentElement
let latestRelease: ReleaseData = DEFAULT_RELEASE

// 1. Device hint badge in Hero dropdown
if (/windows/i.test(navigator.userAgent || '')) {
  document.querySelectorAll('[data-device-badge="windows"]').forEach((el) => {
    el.classList.add('is-current')
  })
}

const PLATFORM_TIPS: Record<
  'android' | 'windows' | 'windows-portable',
  {
    title: string
    tip: string
    checksumKey: 'sha256-android' | 'sha256-windows'
  }
> = {
  android: {
    title: 'Android 独立版 APK 已开始下载',
    tip: '首次安装若系统提示「允许安装未知来源应用」，勾选允许即可；打开后跟随 7 步向导放行通知、精确闹钟与品牌自启动，再一键跳本机抖音确认登录。',
    checksumKey: 'sha256-android',
  },
  windows: {
    title: 'Windows 标准安装版已开始下载',
    tip: '个人开源项目暂无商业 EV 签名，首次运行若出现 Windows SmartScreen 拦截提示，点击「更多信息 → 仍要运行」即可。',
    checksumKey: 'sha256-windows',
  },
  'windows-portable': {
    title: 'Windows 绿色便携版已开始下载',
    tip: '解压到任意可写目录后双击 Flame Contractor.exe 即用；数据默认保存在同级 data/ 目录，删除文件夹即彻底卸载。',
    checksumKey: 'sha256-windows',
  },
}

// 2. Hero stage switcher (Android Phone default) + Liquid Glass sliding lens
const stageImg = document.getElementById('hero-stage-img') as HTMLImageElement | null
const stageBar = document.getElementById('hero-stage-bar')
const stageTabs = [...document.querySelectorAll<HTMLButtonElement>('[data-stage]')]
let activeStage: HeroStage = 'android-phone'
let stageLens: ReturnType<typeof mountGlassLensTabs> | null = null

function getStageAsset(stage: HeroStage): { src: string; caption: string } {
  if (stage === 'android-phone') {
    return {
      src: '/assets/android-app.webp',
      caption: `Android 独立客户端 ${latestRelease.tag} 四屏实拍（默认极简模式 / 标准工作台 / 好友对账 / 30 日审计）`,
    }
  }
  if (stage === 'android-tablet') {
    return {
      src: '/assets/android-tablet.webp',
      caption: `Android 平板横屏双栏自适应实拍（Xiaomi Pad 5 Pro · ${latestRelease.tag}）`,
    }
  }
  if (stage === 'android-widgets') {
    return {
      src: '/assets/android-widgets.webp',
      caption: `Android 5 款多尺寸原生桌面小组件 ${latestRelease.tag} 三套壁纸实机渲染`,
    }
  }
  const isLight = root.dataset.theme === 'light'
  return isLight
    ? {
        src: '/assets/dashboard.webp',
        caption: `Windows / Web 控制台 ${latestRelease.tag}（浅色主台 · 单账号工作台与待复核保护）`,
      }
    : {
        src: '/assets/accounts.webp',
        caption: `Windows / Web 控制台 ${latestRelease.tag}（深色碳黑 · 闹钟式调度、.zip 备份与免代理反馈）`,
      }
}

function renderHeroStage(stage: HeroStage, animate = true): void {
  activeStage = stage
  const asset = getStageAsset(stage)
  stageTabs.forEach((btn) => {
    const selected = btn.getAttribute('data-stage') === stage
    btn.classList.toggle('is-active', selected)
    btn.setAttribute('aria-selected', String(selected))
  })
  stageLens?.sync(animate)
  if (!stageImg) return
  if (stageImg.getAttribute('src') === asset.src) {
    stageImg.alt = asset.caption
    return
  }
  if (!animate) {
    stageImg.src = asset.src
    stageImg.alt = asset.caption
    return
  }
  stageImg.classList.add('is-swapping')
  window.setTimeout(() => {
    stageImg.src = asset.src
    stageImg.alt = asset.caption
    stageImg.classList.remove('is-swapping')
  }, 90)
}

stageTabs.forEach((btn) => {
  btn.addEventListener('click', () => {
    const next = btn.getAttribute('data-stage') as HeroStage | null
    if (next) renderHeroStage(next, true)
  })
})

stageBar?.addEventListener('keydown', (e) => {
  if (e.key !== 'ArrowRight' && e.key !== 'ArrowLeft') return
  const idx = stageTabs.findIndex((b) => b.getAttribute('data-stage') === activeStage)
  if (idx < 0 || !stageTabs.length) return
  e.preventDefault()
  const delta = e.key === 'ArrowRight' ? 1 : -1
  const nextBtn = stageTabs[(idx + delta + stageTabs.length) % stageTabs.length]
  const nextStage = nextBtn?.getAttribute('data-stage') as HeroStage | null
  if (nextStage) {
    renderHeroStage(nextStage, true)
    nextBtn.focus()
  }
})

// 3. Theme toggle + WebGL Optical Water Surface + Flame Digitile Particles + Liquid Glass & Intro Curtain
const themeBtn = document.getElementById('theme-toggle')
const startWithIntro = root.dataset.introActive === 'true'
const heroWater = initHeroWater({ startPaused: startWithIntro })
window.__heroWaterMode = heroWater ? heroWater.mode : null
const heroParticles = initHeroParticles({ startPaused: startWithIntro })
window.__heroParticleCount = heroParticles ? heroParticles.pointCount : 0

let glassRegistry: ReturnType<typeof mountAllGlassHosts> | null = null
const ensureMainGlassMounted = () => {
  if (!glassRegistry) {
    glassRegistry = mountAllGlassHosts(document)
    window.__liquidGlassMode = glassRegistry.mode
  }
  if (!stageLens && stageBar) {
    stageLens = mountGlassLensTabs(stageBar)
  }
}

if (!startWithIntro) {
  ensureMainGlassMounted()
} else {
  window.__liquidGlassMode = 'pending-intro'
}

const introCurtain = initIntroCurtain({
  onShow() {
    window.__introActive = true
    heroWater?.pause()
    heroParticles?.pause()
  },
  onReveal() {
    window.__introActive = false
    heroWater?.resume()
    heroWater?.drop(0.5, 0.54, 0.28)
    heroParticles?.resume()
    window.requestAnimationFrame(() => {
      ensureMainGlassMounted()
      glassRegistry?.refreshAll()
      stageLens?.refresh()
    })
  },
})
window.__introActive = introCurtain.isOpen()
if (!introCurtain.isOpen()) {
  ensureMainGlassMounted()
}

document.querySelectorAll<HTMLElement>('[data-replay-intro]').forEach((btn) => {
  btn.addEventListener('click', () => {
    setMenuOpen(false)
    introCurtain.open(true)
  })
})

function applyTheme(theme: 'dark' | 'light'): void {
  root.dataset.theme = theme
  root.style.colorScheme = theme
  try {
    localStorage.setItem('flame_site_theme', theme)
  } catch {
    // ignore storage restriction
  }
  const meta = document.querySelector('meta[name="theme-color"]')
  if (meta) meta.setAttribute('content', theme === 'dark' ? '#0f1012' : '#fbfaf8')
  if (activeStage === 'desktop') {
    renderHeroStage('desktop', true)
  }
  heroWater?.setTheme(theme === 'light')
  heroParticles?.setTheme(theme === 'light')
  window.requestAnimationFrame(() => {
    glassRegistry?.refreshAll()
    stageLens?.refresh()
  })
}

renderHeroStage(activeStage, false)

themeBtn?.addEventListener('click', () => {
  applyTheme(root.dataset.theme === 'dark' ? 'light' : 'dark')
})

// 4. Hero download dropdown
const downloadSplit = document.getElementById('hero-download')
const downloadToggle = document.getElementById('hero-download-toggle')

function setMenuOpen(open: boolean): void {
  if (!downloadSplit || !downloadToggle) return
  downloadSplit.classList.toggle('is-open', open)
  downloadToggle.setAttribute('aria-expanded', String(open))
}

downloadToggle?.addEventListener('click', (e) => {
  e.stopPropagation()
  setMenuOpen(!downloadSplit?.classList.contains('is-open'))
})

document.addEventListener('click', (e) => {
  if (downloadSplit && e.target instanceof Node && !downloadSplit.contains(e.target)) {
    setMenuOpen(false)
  }
})

document.getElementById('menu-docker-link')?.addEventListener('click', () => setMenuOpen(false))

// 5. Interactive Android Widgets Surface Switcher
const widgetsCanvas = document.getElementById('widgets-canvas')
const surfaceBtns = [...document.querySelectorAll<HTMLButtonElement>('[data-widget-surface]')]
const widgetPanels = [...document.querySelectorAll<HTMLElement>('[data-widget-panel]')]

surfaceBtns.forEach((btn) => {
  btn.addEventListener('click', () => {
    const surface = btn.getAttribute('data-widget-surface')
    if (!surface || !widgetsCanvas) return
    widgetsCanvas.setAttribute('data-surface', surface)
    surfaceBtns.forEach((b) => {
      const active = b === btn
      b.classList.toggle('is-active', active)
      b.setAttribute('aria-selected', String(active))
    })
    widgetPanels.forEach((panel) => {
      panel.classList.toggle('is-active', panel.getAttribute('data-widget-panel') === surface)
    })
  })
})

// 6. Docker command copy
const copyBtn = document.getElementById('copy-docker-btn')
const dockerCmd = document.getElementById('docker-cmd')
copyBtn?.addEventListener('click', async () => {
  const text = dockerCmd?.textContent?.trim() || ''
  try {
    await navigator.clipboard.writeText(text)
    copyBtn.textContent = '✓ 已复制'
    window.setTimeout(() => {
      copyBtn.textContent = '复制命令'
    }, 1800)
  } catch {
    copyBtn.textContent = '请手动复制'
  }
})

// 7. Modals & Lightbox
let lastTrigger: HTMLElement | null = null
function openModal(el: HTMLElement | null, trigger?: HTMLElement | null): void {
  if (!el) return
  lastTrigger = trigger ?? (document.activeElement instanceof HTMLElement ? document.activeElement : null)
  el.hidden = false
  document.body.style.overflow = 'hidden'
  heroWater?.pause()
  heroParticles?.pause()
  const closeBtn = el.querySelector<HTMLElement>('[data-close-modal]')
  closeBtn?.focus()
}

function closeAllModals(): void {
  document.querySelectorAll<HTMLElement>('.modal-backdrop').forEach((m) => {
    m.hidden = true
  })
  if (!introCurtain.isOpen()) {
    document.body.style.overflow = ''
    heroWater?.resume()
    heroParticles?.resume()
  }
  if (lastTrigger && typeof lastTrigger.focus === 'function') {
    lastTrigger.focus()
  }
  lastTrigger = null
}

document.querySelectorAll<HTMLElement>('.modal-backdrop').forEach((backdrop) => {
  backdrop.addEventListener('click', (e) => {
    if (e.target === backdrop) closeAllModals()
  })
})
document.querySelectorAll('[data-close-modal]').forEach((btn) => {
  btn.addEventListener('click', closeAllModals)
})
document.addEventListener('keydown', (e) => {
  if (e.key === 'Escape' && !introCurtain.isOpen()) {
    setMenuOpen(false)
    closeAllModals()
  }
})

// Lightbox triggers
const lightboxModal = document.getElementById('lightbox-modal')
const lightboxImg = document.getElementById('lightbox-img') as HTMLImageElement | null
const lightboxCaption = document.getElementById('lightbox-caption')

function openLightbox(src: string, caption: string, trigger?: HTMLElement | null): void {
  if (!lightboxImg || !lightboxCaption) return
  lightboxImg.src = src
  lightboxImg.alt = caption
  lightboxCaption.textContent = caption
  openModal(lightboxModal, trigger)
}

document.getElementById('hero-stage-button')?.addEventListener('click', (e) => {
  const asset = getStageAsset(activeStage)
  openLightbox(asset.src, asset.caption, e.currentTarget as HTMLElement)
})

document.querySelectorAll<HTMLElement>('[data-zoom-src]').forEach((btn) => {
  btn.addEventListener('click', () => {
    openLightbox(
      btn.getAttribute('data-zoom-src') || '',
      btn.getAttribute('data-zoom-caption') || '实机预览',
      btn,
    )
  })
})

// 8. Real Non-Blocking Download Trigger + Tip Dialog
const dlModal = document.getElementById('download-modal')
const dlTitle = document.getElementById('download-modal-title')
const dlDesc = document.getElementById('download-modal-desc')
const dlFilename = document.getElementById('download-modal-filename')
const dlDirect = document.getElementById('download-modal-direct') as HTMLAnchorElement | null
const dlChecksum = document.getElementById('download-modal-checksum') as HTMLAnchorElement | null
const dlGithub = document.getElementById('download-modal-github') as HTMLAnchorElement | null
const dlTip = document.getElementById('download-modal-tip')

function startBrowserDownload(url: string, filename: string): void {
  const a = document.createElement('a')
  a.href = url
  a.download = filename
  a.rel = 'noopener'
  a.style.display = 'none'
  document.body.appendChild(a)
  a.click()
  window.setTimeout(() => a.remove(), 120)
}

function triggerDownload(platformRaw: string, trigger?: HTMLElement | null): void {
  const platform: 'android' | 'windows' | 'windows-portable' =
    platformRaw === 'windows' || platformRaw === 'windows-portable' ? platformRaw : 'android'
  const meta = PLATFORM_TIPS[platform]
  const asset = latestRelease.assets[platform]
  const checksumAsset = latestRelease.assets[meta.checksumKey]

  const assetTag = asset.tag || latestRelease.tag
  const downloadHref = asset.directDownloadUrl || asset.proxyUrl
  const checksumHref = checksumAsset ? checksumAsset.directDownloadUrl || checksumAsset.proxyUrl : ''

  setMenuOpen(false)
  startBrowserDownload(downloadHref, asset.name)

  const sizeLabel = formatByteSize(asset.size)
  if (dlTitle) dlTitle.textContent = `${meta.title}（${assetTag}）`
  if (dlDesc) {
    const channelLabel = asset.r2Url ? 'dl.20190415.cloud 国内高速直连节点' : 'flame.20190415.cloud 国内加速节点'
    dlDesc.textContent = `正在通过 ${channelLabel}为您下载${sizeLabel ? `（约 ${sizeLabel}）` : ''}：`
  }
  if (dlFilename) dlFilename.textContent = asset.name
  if (dlDirect) {
    dlDirect.href = downloadHref
    dlDirect.download = asset.name
  }
  if (dlChecksum && checksumAsset) {
    dlChecksum.href = checksumHref
    dlChecksum.textContent = `${checksumAsset.name} ↓`
  }
  if (dlGithub) {
    dlGithub.href = asset.githubUrl
  }
  if (dlTip) dlTip.textContent = meta.tip

  openModal(dlModal, trigger)
}

const primaryBtn = document.getElementById('hero-primary-download')
primaryBtn?.addEventListener('click', (e) => {
  triggerDownload(primaryBtn.getAttribute('data-platform') || 'android', e.currentTarget as HTMLElement)
})
document.querySelectorAll<HTMLElement>('[data-download-trigger]').forEach((btn) => {
  btn.addEventListener('click', (e) => {
    triggerDownload(
      btn.getAttribute('data-download-trigger') || 'android',
      e.currentTarget as HTMLElement,
    )
  })
})

// 9. Hydrate GitHub Release Metadata
applyReleaseToDom(DEFAULT_RELEASE)
void fetchLatestRelease().then((release) => {
  latestRelease = release
  applyReleaseToDom(release)
})

// 10. Real Two-Way Feedback Modal (Compose + My Feedback Threads)
const fbModal = document.getElementById('feedback-modal')
const fbTabBtns = [...document.querySelectorAll<HTMLButtonElement>('[data-fb-tab]')]
const fbThreadsCountEl = document.getElementById('fb-threads-count')
const fbUnreadBadgeEl = document.getElementById('fb-unread-badge')

const fbForm = document.getElementById('feedback-form') as HTMLFormElement | null
const fbTitle = document.getElementById('fb-title') as HTMLInputElement | null
const fbContent = document.getElementById('fb-content') as HTMLTextAreaElement | null
const fbWebsite = document.getElementById('fb-website') as HTMLInputElement | null
const fbCharHint = document.getElementById('fb-char-hint')
const fbImgCount = document.getElementById('fb-img-count')
const fbDropzone = document.getElementById('fb-dropzone')
const fbFileInput = document.getElementById('fb-file-input') as HTMLInputElement | null
const fbThumbs = document.getElementById('fb-thumbs')
const fbResult = document.getElementById('fb-result')
const fbSubmitBtn = document.getElementById('fb-submit-btn') as HTMLButtonElement | null
const kindBtns = [...document.querySelectorAll<HTMLButtonElement>('[data-kind]')]

const fbPanelThreads = document.getElementById('fb-panel-threads')
const fbThreadsListView = document.getElementById('fb-threads-list-view')
const fbThreadsList = document.getElementById('fb-threads-list')
const fbThreadsNotice = document.getElementById('fb-threads-notice')
const fbFollowForm = document.getElementById('fb-follow-form') as HTMLFormElement | null
const fbFollowInput = document.getElementById('fb-follow-input') as HTMLInputElement | null
const fbFollowBtn = document.getElementById('fb-follow-btn') as HTMLButtonElement | null
const fbSyncBtn = document.getElementById('fb-sync-btn') as HTMLButtonElement | null

const fbDetailView = document.getElementById('fb-thread-detail-view')
const fbDetailBack = document.getElementById('fb-detail-back') as HTMLButtonElement | null
const fbDetailRefresh = document.getElementById('fb-detail-refresh') as HTMLButtonElement | null
const fbDetailGithub = document.getElementById('fb-detail-github') as HTMLAnchorElement | null
const fbDetailMeta = document.getElementById('fb-detail-meta')
const fbDetailTitle = document.getElementById('fb-detail-title')
const fbDetailNotice = document.getElementById('fb-detail-notice')
const fbDetailTimeline = document.getElementById('fb-detail-timeline')
const fbReplyForm = document.getElementById('fb-reply-form') as HTMLFormElement | null
const fbReplyContent = document.getElementById('fb-reply-content') as HTMLTextAreaElement | null
const fbReplyFileInput = document.getElementById('fb-reply-file-input') as HTMLInputElement | null
const fbReplyAddImgBtn = document.getElementById('fb-reply-add-img') as HTMLButtonElement | null
const fbReplyThumbs = document.getElementById('fb-reply-thumbs')
const fbReplySubmitBtn = document.getElementById('fb-reply-submit') as HTMLButtonElement | null
const fbReadonlyHint = document.getElementById('fb-readonly-hint')

type FeedbackModalTab = 'compose' | 'threads'

let activeFbTab: FeedbackModalTab = 'compose'
let activeKind: FeedbackKind = 'bug'
let selectedImages: FeedbackImagePayload[] = []
let submittingFeedback = false

let localThreads: LocalFeedbackThread[] = loadLocalThreads()
let activeDetailIssueNumber: number | null = null
let activeDetailData: FeedbackThreadDetail | null = null
let replyImages: FeedbackImagePayload[] = []
let syncingThreads = false
let submittingReply = false
const nowAtLoadMs = Date.now()
let lastAutoSyncAtMs = localThreads.reduce(
  (latest, thread) => thread.lastSyncedAtEpochMs <= nowAtLoadMs
    ? Math.max(latest, thread.lastSyncedAtEpochMs)
    : latest,
  0,
)

function formatFeedbackTime(iso: string | null | undefined): string {
  if (!iso) return ''
  const ts = Date.parse(iso)
  if (!Number.isFinite(ts)) return ''
  const d = new Date(ts)
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

function getKindLabel(kind: FeedbackKind): string {
  if (kind === 'feature') return '功能建议'
  if (kind === 'question') return '使用疑问'
  return 'Bug 反馈'
}

function setBannerNotice(el: HTMLElement | null, message: string | null, isError = false): void {
  if (!el) return
  if (!message) {
    el.hidden = true
    el.textContent = ''
    return
  }
  el.hidden = false
  el.classList.toggle('is-err', isError)
  el.textContent = message
}

function setFeedbackNotice(message: string, isError: boolean, issueUrl?: string, issueNumber?: number): void {
  if (!fbResult) return
  fbResult.hidden = false
  fbResult.classList.toggle('is-err', isError)
  fbResult.textContent = ''
  const span = document.createElement('span')
  span.textContent = message
  fbResult.appendChild(span)
  if (!isError && typeof issueNumber === 'number' && issueNumber > 0) {
    const viewBtn = document.createElement('button')
    viewBtn.type = 'button'
    viewBtn.className = 'fb-notice-action'
    viewBtn.textContent = '在「我的反馈」中查看对话 →'
    viewBtn.addEventListener('click', () => {
      switchFeedbackTab('threads')
      void openThreadDetail(issueNumber)
    })
    fbResult.appendChild(viewBtn)
  }
  if (!isError && isSafeHttpUrl(issueUrl)) {
    fbResult.appendChild(document.createTextNode(' '))
    const a = document.createElement('a')
    a.href = issueUrl
    a.target = '_blank'
    a.rel = 'noopener noreferrer'
    a.className = 'inline-link'
    a.textContent = 'GitHub ↗'
    fbResult.appendChild(a)
  }
}

function updateThreadsBadges(): void {
  const count = localThreads.length
  const unread = getUnreadThreadCount(localThreads)
  if (fbThreadsCountEl) {
    fbThreadsCountEl.textContent = String(count)
    fbThreadsCountEl.hidden = count === 0 || unread > 0
  }
  if (fbUnreadBadgeEl) {
    fbUnreadBadgeEl.textContent = unread > 9 ? '9+' : String(unread)
    fbUnreadBadgeEl.hidden = unread === 0
  }
}

function switchFeedbackTab(tab: FeedbackModalTab): void {
  activeFbTab = tab
  fbTabBtns.forEach((btn) => {
    const selected = btn.getAttribute('data-fb-tab') === tab
    btn.classList.toggle('is-active', selected)
    btn.setAttribute('aria-selected', String(selected))
  })
  if (fbForm) fbForm.hidden = tab !== 'compose'
  if (fbPanelThreads) fbPanelThreads.hidden = tab !== 'threads'
  if (tab === 'threads') {
    if (activeDetailIssueNumber === null) {
      showThreadsListView()
    }
    void maybeAutoSyncThreads(false)
  }
}

function showThreadsListView(): void {
  activeDetailIssueNumber = null
  activeDetailData = null
  replyImages = []
  renderReplyThumbs()
  if (fbThreadsListView) fbThreadsListView.hidden = false
  if (fbDetailView) fbDetailView.hidden = true
  renderThreadsList()
}

function renderThreadsList(): void {
  updateThreadsBadges()
  if (!fbThreadsList) return
  fbThreadsList.textContent = ''

  if (!localThreads.length) {
    const empty = document.createElement('div')
    empty.className = 'fb-empty-state'
    const strong = document.createElement('strong')
    strong.textContent = '暂无本地反馈记录'
    empty.appendChild(strong)
    empty.appendChild(
      document.createTextNode(
        '在本浏览器提交反馈后会自动保存匿名凭证，方便随时查看作者回复与带图追评；也可以在上方输入历史工单编号（如 #29）进行只读关注。',
      ),
    )
    fbThreadsList.appendChild(empty)
    return
  }

  for (const thread of localThreads) {
    const unread = hasUnreadReplies(thread)
    const card = document.createElement('div')
    card.className = `fb-thread-card${unread ? ' has-unread' : ''}`
    card.setAttribute('role', 'button')
    card.tabIndex = 0

    const openHandler = () => {
      void openThreadDetail(thread.issueNumber)
    }
    card.addEventListener('click', openHandler)
    card.addEventListener('keydown', (e) => {
      if (e.key === 'Enter' || e.key === ' ') {
        e.preventDefault()
        openHandler()
      }
    })

    const top = document.createElement('div')
    top.className = 'fb-thread-card-top'

    const badges = document.createElement('div')
    badges.className = 'fb-thread-badges'

    const numPill = document.createElement('span')
    numPill.className = 'fb-pill fb-pill-num'
    numPill.textContent = `#${thread.issueNumber}`
    badges.appendChild(numPill)

    const statePill = document.createElement('span')
    statePill.className = `fb-pill${thread.state === 'open' ? ' fb-pill-open' : ''}`
    statePill.textContent = thread.state === 'open' ? '处理中' : '已关闭'
    badges.appendChild(statePill)

    const kindPill = document.createElement('span')
    kindPill.className = 'fb-pill'
    kindPill.textContent = getKindLabel(thread.kind)
    badges.appendChild(kindPill)

    if (!thread.threadToken) {
      const roPill = document.createElement('span')
      roPill.className = 'fb-pill'
      roPill.textContent = '只读关注'
      badges.appendChild(roPill)
    }

    if (unread) {
      const unreadPill = document.createElement('span')
      unreadPill.className = 'fb-pill fb-pill-unread'
      unreadPill.textContent = '有新回复'
      badges.appendChild(unreadPill)
    }

    top.appendChild(badges)

    const removeBtn = document.createElement('button')
    removeBtn.type = 'button'
    removeBtn.className = 'fb-thread-remove'
    removeBtn.textContent = '移除'
    removeBtn.setAttribute('aria-label', `从本地列表移除反馈 #${thread.issueNumber}`)
    removeBtn.addEventListener('click', (e) => {
      e.stopPropagation()
      localThreads = saveLocalThreads(localThreads.filter((item) => item.issueNumber !== thread.issueNumber))
      renderThreadsList()
    })
    top.appendChild(removeBtn)
    card.appendChild(top)

    const titleEl = document.createElement('div')
    titleEl.className = 'fb-thread-title'
    titleEl.textContent = thread.title
    card.appendChild(titleEl)

    if (thread.latestOtherCommentPreview) {
      const cleanPreview = stripMarkdownForPreview(thread.latestOtherCommentPreview)
      if (cleanPreview) {
        const previewEl = document.createElement('div')
        previewEl.className = 'fb-thread-preview'
        const rolePrefix = thread.latestOtherCommentRole === 'maintainer' ? '作者回复：' : '最新评论：'
        previewEl.textContent = `${rolePrefix}${cleanPreview}`
        card.appendChild(previewEl)
      }
    }

    const foot = document.createElement('div')
    foot.className = 'fb-thread-foot'
    const replySummary = document.createElement('span')
    replySummary.textContent = `${thread.commentCount} 条讨论`
    foot.appendChild(replySummary)
    const timeSpan = document.createElement('span')
    timeSpan.textContent = formatFeedbackTime(thread.latestOtherCommentAt || thread.updatedAt || thread.createdAt)
    foot.appendChild(timeSpan)
    card.appendChild(foot)

    fbThreadsList.appendChild(card)
  }
}

function renderMessageCard(opts: {
  authorLabel: string
  authorRole: 'user' | 'maintainer' | 'community'
  createdAt: string
  bodyText: string
  images: string[]
}): HTMLElement {
  const item = document.createElement('article')
  item.className = `fb-msg${opts.authorRole === 'maintainer' ? ' fb-msg-maintainer' : ''}`

  const head = document.createElement('div')
  head.className = 'fb-msg-head'
  const author = document.createElement('span')
  author.className = 'fb-msg-author'
  author.textContent = opts.authorLabel
  head.appendChild(author)
  const time = document.createElement('span')
  time.textContent = formatFeedbackTime(opts.createdAt)
  head.appendChild(time)
  item.appendChild(head)

  if (opts.bodyText) {
    const body = document.createElement('div')
    body.className = 'fb-msg-body fb-md'
    renderFeedbackMarkdownDom(body, opts.bodyText)
    item.appendChild(body)
  }

  const safeImgs = opts.images.filter((url) => isSafeHttpUrl(url))
  if (safeImgs.length) {
    const grid = document.createElement('div')
    grid.className = 'fb-msg-images'
    safeImgs.forEach((url, idx) => {
      const a = document.createElement('a')
      a.href = url
      a.target = '_blank'
      a.rel = 'noopener noreferrer'
      const img = document.createElement('img')
      img.src = url
      img.alt = `反馈附图 ${idx + 1}`
      img.loading = 'lazy'
      a.appendChild(img)
      grid.appendChild(a)
    })
    item.appendChild(grid)
  }

  return item
}

function renderThreadDetail(detail: FeedbackThreadDetail, hasToken: boolean): void {
  activeDetailData = detail
  if (fbDetailTitle) fbDetailTitle.textContent = detail.issue.title || `反馈 #${detail.issue.issueNumber}`
  if (fbDetailGithub) {
    fbDetailGithub.href = isSafeHttpUrl(detail.issue.issueUrl)
      ? detail.issue.issueUrl
      : `https://github.com/oinzc/flame-contractor/issues/${detail.issue.issueNumber}`
  }

  if (fbDetailMeta) {
    fbDetailMeta.textContent = ''
    const num = document.createElement('span')
    num.className = 'fb-pill fb-pill-num'
    num.textContent = `#${detail.issue.issueNumber}`
    fbDetailMeta.appendChild(num)

    const st = document.createElement('span')
    st.className = `fb-pill${detail.issue.state === 'open' ? ' fb-pill-open' : ''}`
    st.textContent = detail.issue.state === 'open' ? '处理中' : '已关闭'
    fbDetailMeta.appendChild(st)

    const kd = document.createElement('span')
    kd.className = 'fb-pill'
    kd.textContent = getKindLabel(detail.issue.kind)
    fbDetailMeta.appendChild(kd)

    if (!hasToken) {
      const ro = document.createElement('span')
      ro.className = 'fb-pill'
      ro.textContent = '只读关注'
      fbDetailMeta.appendChild(ro)
    }
  }

  if (fbDetailTimeline) {
    fbDetailTimeline.textContent = ''
    fbDetailTimeline.appendChild(
      renderMessageCard({
        authorLabel: hasToken ? '我（原反馈）' : '反馈正文',
        authorRole: 'user',
        createdAt: detail.issue.createdAt,
        bodyText: detail.issue.bodyText || '（无正文）',
        images: detail.issue.images,
      }),
    )

    for (const c of detail.comments) {
      fbDetailTimeline.appendChild(
        renderMessageCard({
          authorLabel: c.authorLabel || (c.authorRole === 'maintainer' ? '作者' : c.authorRole === 'user' ? '我' : '社区用户'),
          authorRole: c.authorRole,
          createdAt: c.createdAt,
          bodyText: c.bodyText,
          images: c.images,
        }),
      )
    }
  }

  const canReply = detail.issue.canReply && hasToken
  if (fbReplyForm) fbReplyForm.hidden = !canReply
  if (fbReadonlyHint) {
    if (canReply) {
      fbReadonlyHint.hidden = true
      fbReadonlyHint.textContent = ''
    } else if (detail.issue.state !== 'open' || detail.issue.locked) {
      fbReadonlyHint.hidden = false
      fbReadonlyHint.textContent = '该反馈已关闭或锁定；如有新问题，请切回「提交反馈」新建工单。'
    } else {
      fbReadonlyHint.hidden = false
      fbReadonlyHint.textContent = '当前为按编号只读关注模式（无本浏览器提交凭证），仅支持查看讨论进展。'
    }
  }
}

async function openThreadDetail(issueNumber: number): Promise<void> {
  activeDetailIssueNumber = issueNumber
  if (fbThreadsListView) fbThreadsListView.hidden = true
  if (fbDetailView) fbDetailView.hidden = false
  setBannerNotice(fbDetailNotice, null)
  if (fbDetailTitle) fbDetailTitle.textContent = `正在加载反馈 #${issueNumber}…`
  if (fbDetailTimeline) fbDetailTimeline.textContent = ''
  if (fbReplyForm) fbReplyForm.hidden = true
  if (fbReadonlyHint) fbReadonlyHint.hidden = true

  const existing = localThreads.find((t) => t.issueNumber === issueNumber)
  const token = existing?.threadToken ?? null
  const res = await fetchFeedbackThreadDetail(resolveFeedbackEndpoint(), issueNumber, token)
  if (activeDetailIssueNumber !== issueNumber) return

  if (!res.ok) {
    setBannerNotice(fbDetailNotice, res.error, true)
    if (fbDetailTitle) fbDetailTitle.textContent = existing?.title || `反馈 #${issueNumber}`
    return
  }

  localThreads = saveLocalThreads(markThreadDetailSeen(localThreads, res.detail, token))
  updateThreadsBadges()
  renderThreadDetail(res.detail, Boolean(token))
}

async function maybeAutoSyncThreads(force: boolean): Promise<void> {
  if (syncingThreads) return
  const hasSyncable = localThreads.some((t) => Boolean(t.threadToken))
  if (!hasSyncable) {
    if (force) setBannerNotice(fbThreadsNotice, '仅本浏览器提交的反馈支持批量未读同步；只读关注工单可点开刷新查看。', false)
    return
  }
  const now = Date.now()
  if (!force && now - lastAutoSyncAtMs < FEEDBACK_SYNC_THROTTLE_MS) return

  syncingThreads = true
  if (fbSyncBtn) {
    fbSyncBtn.disabled = true
    fbSyncBtn.textContent = '同步中…'
  }
  setBannerNotice(fbThreadsNotice, null)

  const res = await syncFeedbackThreads(resolveFeedbackEndpoint(), localThreads)
  syncingThreads = false
  if (fbSyncBtn) {
    fbSyncBtn.disabled = false
    fbSyncBtn.textContent = '刷新同步'
  }

  if (res.ok) {
    lastAutoSyncAtMs = Date.now()
    localThreads = saveLocalThreads(applySyncSummariesToThreads(localThreads, res.items))
    renderThreadsList()
    if (force) {
      setBannerNotice(fbThreadsNotice, `已同步 ${res.items.length} 条反馈的最新回复状态。`, false)
    }
  } else if (force) {
    setBannerNotice(fbThreadsNotice, res.error, true)
  }
}

function renderThumbsTo(
  container: HTMLElement | null,
  images: FeedbackImagePayload[],
  onChange: () => void,
): void {
  if (!container) return
  container.textContent = ''
  if (!images.length) {
    container.hidden = true
    return
  }
  container.hidden = false
  images.forEach((img, index) => {
    const item = document.createElement('div')
    item.className = 'fb-thumb'

    const preview = document.createElement('img')
    preview.src = img.previewUrl || img.dataBase64
    preview.alt = img.name
    item.appendChild(preview)

    const meta = document.createElement('span')
    meta.className = 'fb-thumb-size'
    meta.textContent = formatByteSize(img.decodedBytes) || img.name
    item.appendChild(meta)

    const removeBtn = document.createElement('button')
    removeBtn.type = 'button'
    removeBtn.className = 'fb-thumb-remove'
    removeBtn.setAttribute('aria-label', `移除 ${img.name}`)
    removeBtn.textContent = '✕'
    removeBtn.addEventListener('click', () => {
      images.splice(index, 1)
      onChange()
    })
    item.appendChild(removeBtn)

    container.appendChild(item)
  })
}

function renderThumbs(): void {
  if (fbImgCount) fbImgCount.textContent = `${selectedImages.length} / ${FEEDBACK_LIMITS.maxImages}`
  renderThumbsTo(fbThumbs, selectedImages, renderThumbs)
}

function renderReplyThumbs(): void {
  if (fbReplyAddImgBtn) {
    fbReplyAddImgBtn.textContent = `添加截图 (${replyImages.length}/${FEEDBACK_LIMITS.maxImages})`
  }
  renderThumbsTo(fbReplyThumbs, replyImages, renderReplyThumbs)
}

async function addFilesToList(
  files: FileList | File[],
  target: FeedbackImagePayload[],
  onSuccess: () => void,
  onError: (msg: string) => void,
  onClearError: () => void,
): Promise<void> {
  const incoming = [...files].filter((f) => f.type.startsWith('image/'))
  if (!incoming.length) return
  if (target.length >= FEEDBACK_LIMITS.maxImages) {
    onError(`最多只能附带 ${FEEDBACK_LIMITS.maxImages} 张截图。`)
    return
  }
  for (const file of incoming) {
    if (target.length >= FEEDBACK_LIMITS.maxImages) break
    try {
      const prepared = await prepareFeedbackImage(file)
      target.push(prepared)
      onClearError()
    } catch (err) {
      onError(err instanceof Error ? err.message : '图片处理失败。')
      break
    }
  }
  onSuccess()
}

async function addFilesToFeedback(files: FileList | File[]): Promise<void> {
  await addFilesToList(
    files,
    selectedImages,
    renderThumbs,
    (msg) => setFeedbackNotice(msg, true),
    () => {
      if (fbResult && !fbResult.hidden && fbResult.classList.contains('is-err')) {
        fbResult.hidden = true
      }
    },
  )
}

async function addFilesToReply(files: FileList | File[]): Promise<void> {
  await addFilesToList(
    files,
    replyImages,
    renderReplyThumbs,
    (msg) => setBannerNotice(fbDetailNotice, msg, true),
    () => setBannerNotice(fbDetailNotice, null),
  )
}

document.querySelectorAll<HTMLElement>('[data-open-feedback]').forEach((btn) => {
  btn.addEventListener('click', (e) => {
    if (fbResult) fbResult.hidden = true
    setBannerNotice(fbThreadsNotice, null)
    const defaultTab: FeedbackModalTab = getUnreadThreadCount(localThreads) > 0 ? 'threads' : 'compose'
    switchFeedbackTab(defaultTab)
    openModal(fbModal, e.currentTarget as HTMLElement)
    void maybeAutoSyncThreads(false)
  })
})

fbTabBtns.forEach((btn) => {
  btn.addEventListener('click', () => {
    const target = btn.getAttribute('data-fb-tab') as FeedbackModalTab | null
    if (target) switchFeedbackTab(target)
  })
})

fbDetailBack?.addEventListener('click', showThreadsListView)
fbDetailRefresh?.addEventListener('click', () => {
  if (activeDetailIssueNumber !== null) {
    void openThreadDetail(activeDetailIssueNumber)
  }
})
fbSyncBtn?.addEventListener('click', () => {
  void maybeAutoSyncThreads(true)
})

fbFollowForm?.addEventListener('submit', async (e) => {
  e.preventDefault()
  if (!fbFollowInput) return
  const parsed = parseIssueNumberInput(fbFollowInput.value)
  if (!parsed) {
    setBannerNotice(fbThreadsNotice, '请输入有效的工单编号（如 29 或 #29）或 GitHub Issue 链接。', true)
    fbFollowInput.focus()
    return
  }
  setBannerNotice(fbThreadsNotice, null)
  if (fbFollowBtn) {
    fbFollowBtn.disabled = true
    fbFollowBtn.textContent = '查询中…'
  }
  const existing = localThreads.find((t) => t.issueNumber === parsed)
  const token = existing?.threadToken ?? null
  const res = await fetchFeedbackThreadDetail(resolveFeedbackEndpoint(), parsed, token)
  if (fbFollowBtn) {
    fbFollowBtn.disabled = false
    fbFollowBtn.textContent = '关注'
  }
  if (!res.ok) {
    setBannerNotice(fbThreadsNotice, res.error, true)
    return
  }
  localThreads = saveLocalThreads(markThreadDetailSeen(localThreads, res.detail, token))
  fbFollowInput.value = ''
  renderThreadsList()
  activeDetailIssueNumber = parsed
  if (fbThreadsListView) fbThreadsListView.hidden = true
  if (fbDetailView) fbDetailView.hidden = false
  renderThreadDetail(res.detail, Boolean(token))
})

fbReplyAddImgBtn?.addEventListener('click', () => fbReplyFileInput?.click())
fbReplyFileInput?.addEventListener('change', () => {
  if (fbReplyFileInput.files?.length) {
    void addFilesToReply(fbReplyFileInput.files)
    fbReplyFileInput.value = ''
  }
})

fbReplyForm?.addEventListener('submit', async (e) => {
  e.preventDefault()
  if (!fbReplyContent || submittingReply || activeDetailIssueNumber === null) return
  const thread = localThreads.find((t) => t.issueNumber === activeDetailIssueNumber)
  if (!thread?.threadToken) {
    setBannerNotice(fbDetailNotice, '缺少匿名会话凭证，无法发送追评。', true)
    return
  }

  const content = fbReplyContent.value.trim()
  const errMsg = validateReplyInput(content, replyImages.length)
  if (errMsg) {
    setBannerNotice(fbDetailNotice, errMsg, true)
    fbReplyContent.focus()
    return
  }

  submittingReply = true
  if (fbReplySubmitBtn) {
    fbReplySubmitBtn.disabled = true
    fbReplySubmitBtn.textContent = '发送中…'
  }
  setBannerNotice(fbDetailNotice, null)

  const res = await postFeedbackReply(resolveFeedbackEndpoint(), activeDetailIssueNumber, thread.threadToken, {
    content,
    images: replyImages.map(({ name, mimeType, dataBase64 }) => ({ name, mimeType, dataBase64 })),
    website: fbWebsite?.value || '',
  })

  submittingReply = false
  if (fbReplySubmitBtn) {
    fbReplySubmitBtn.disabled = false
    fbReplySubmitBtn.textContent = '发送追评'
  }

  if (!res.ok) {
    setBannerNotice(fbDetailNotice, res.error, true)
    return
  }

  fbReplyContent.value = ''
  replyImages = []
  renderReplyThumbs()
  if (activeDetailData) {
    const nextDetail: FeedbackThreadDetail = {
      issue: {
        ...activeDetailData.issue,
        updatedAt: res.comment.createdAt || new Date().toISOString(),
      },
      comments: [...activeDetailData.comments, res.comment],
    }
    localThreads = saveLocalThreads(markThreadDetailSeen(localThreads, nextDetail, thread.threadToken))
    renderThreadDetail(nextDetail, true)
  }
  setBannerNotice(fbDetailNotice, res.message || '回复已发送。', false)
})

kindBtns.forEach((btn) => {
  btn.addEventListener('click', () => {
    const k = btn.getAttribute('data-kind') as FeedbackKind | null
    if (!k) return
    activeKind = k
    kindBtns.forEach((b) => b.classList.toggle('is-active', b === btn))
  })
})

function updateCharHint(): void {
  if (!fbContent || !fbCharHint) return
  const len = fbContent.value.trim().length
  if (len < FEEDBACK_LIMITS.minContentLen) {
    fbCharHint.textContent = `还差 ${FEEDBACK_LIMITS.minContentLen - len} 字`
    fbCharHint.classList.remove('is-ok')
  } else {
    fbCharHint.textContent = `${len} / ${FEEDBACK_LIMITS.maxContentLen}`
    fbCharHint.classList.add('is-ok')
    fbCharHint.classList.remove('is-err')
    fbContent.classList.remove('is-invalid')
  }
}

fbContent?.addEventListener('input', updateCharHint)
updateCharHint()
renderThumbs()
renderReplyThumbs()
renderThreadsList()
if (localThreads.some((t) => Boolean(t.threadToken)) && typeof window.requestIdleCallback === 'function') {
  window.requestIdleCallback(() => void maybeAutoSyncThreads(false))
}

fbDropzone?.addEventListener('click', () => fbFileInput?.click())
fbDropzone?.addEventListener('keydown', (e) => {
  if (e.key === 'Enter' || e.key === ' ') {
    e.preventDefault()
    fbFileInput?.click()
  }
})
fbDropzone?.addEventListener('dragover', (e) => {
  e.preventDefault()
  fbDropzone.classList.add('is-dragover')
})
fbDropzone?.addEventListener('dragleave', () => {
  fbDropzone.classList.remove('is-dragover')
})
fbDropzone?.addEventListener('drop', (e) => {
  e.preventDefault()
  fbDropzone.classList.remove('is-dragover')
  if (e.dataTransfer?.files.length) {
    void addFilesToFeedback(e.dataTransfer.files)
  }
})
fbFileInput?.addEventListener('change', () => {
  if (fbFileInput.files?.length) {
    void addFilesToFeedback(fbFileInput.files)
    fbFileInput.value = ''
  }
})

fbModal?.addEventListener('paste', (e) => {
  const items = e.clipboardData?.items
  if (!items) return
  const files: File[] = []
  for (const item of items) {
    if (item.kind === 'file' && item.type.startsWith('image/')) {
      const f = item.getAsFile()
      if (f) files.push(f)
    }
  }
  if (!files.length) return
  if (activeFbTab === 'threads' && activeDetailIssueNumber !== null && fbReplyForm && !fbReplyForm.hidden) {
    void addFilesToReply(files)
  } else if (activeFbTab === 'compose') {
    void addFilesToFeedback(files)
  }
})

fbForm?.addEventListener('submit', async (e) => {
  e.preventDefault()
  if (!fbContent || submittingFeedback) return

  const title = fbTitle?.value.trim() || ''
  const content = fbContent.value.trim()
  const errMsg = validateFeedbackInput({
    kind: activeKind,
    title,
    content,
    imageCount: selectedImages.length,
  })

  if (errMsg) {
    fbContent.classList.add('is-invalid')
    fbCharHint?.classList.add('is-err')
    setFeedbackNotice(errMsg, true)
    fbContent.focus()
    return
  }

  submittingFeedback = true
  if (fbSubmitBtn) {
    fbSubmitBtn.disabled = true
    fbSubmitBtn.textContent = '提交中…'
  }

  const res = await submitFeedback(resolveFeedbackEndpoint(), {
    kind: activeKind,
    title,
    content,
    client: 'web',
    version: `website-${latestRelease.tag}`,
    environment: buildWebEnvironmentSummary(latestRelease.tag),
    includeEnv: true,
    website: fbWebsite?.value || '',
    images: selectedImages.map(({ name, mimeType, dataBase64 }) => ({
      name,
      mimeType,
      dataBase64,
    })),
  })

  submittingFeedback = false
  if (fbSubmitBtn) {
    fbSubmitBtn.disabled = false
    fbSubmitBtn.textContent = '提交反馈'
  }

  if (res.ok) {
    if (typeof res.data.issueNumber === 'number' && res.data.issueNumber > 0) {
      localThreads = saveLocalThreads(
        upsertLocalThread(localThreads, {
          issueNumber: res.data.issueNumber,
          threadToken: res.data.threadToken ?? null,
          title: title || content.slice(0, 48),
          kind: activeKind,
          issueUrl: res.data.issueUrl ?? null,
          state: 'open',
          locked: false,
          createdAt: res.data.createdAt || new Date().toISOString(),
          updatedAt: res.data.createdAt || new Date().toISOString(),
        }),
      )
      updateThreadsBadges()
    }
    setFeedbackNotice(
      res.data.message || `反馈已提交（#${res.data.issueNumber ?? ''}），感谢你的帮助！`,
      false,
      res.data.issueUrl,
      res.data.issueNumber,
    )
    if (fbTitle) fbTitle.value = ''
    fbContent.value = ''
    selectedImages = []
    updateCharHint()
    renderThumbs()
  } else {
    setFeedbackNotice(res.error, true)
  }
})
