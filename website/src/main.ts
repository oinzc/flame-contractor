import { initHeroWater } from './hero-water.ts'
import { initHeroParticles } from './hero-particles.ts'
import {
  DEFAULT_RELEASE,
  applyReleaseToDom,
  fetchLatestRelease,
  formatByteSize,
  type ReleaseData,
} from './release.ts'
import {
  FEEDBACK_LIMITS,
  buildWebEnvironmentSummary,
  prepareFeedbackImage,
  resolveFeedbackEndpoint,
  submitFeedback,
  validateFeedbackInput,
  type FeedbackImagePayload,
  type FeedbackKind,
} from './feedback.ts'

declare global {
  interface Window {
    __heroWaterMode?: string | null
    __heroParticleCount?: number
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

// 2. Hero stage switcher (Android Phone default)
const stageImg = document.getElementById('hero-stage-img') as HTMLImageElement | null
const stageTabs = [...document.querySelectorAll<HTMLButtonElement>('[data-stage]')]
let activeStage: HeroStage = 'android-phone'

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

// 3. Theme toggle + WebGL Optical Water Surface + Flame Digitile Particles
const themeBtn = document.getElementById('theme-toggle')
const heroWater = initHeroWater()
window.__heroWaterMode = heroWater ? heroWater.mode : null
const heroParticles = initHeroParticles()
window.__heroParticleCount = heroParticles ? heroParticles.pointCount : 0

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
  const closeBtn = el.querySelector<HTMLElement>('[data-close-modal]')
  closeBtn?.focus()
}

function closeAllModals(): void {
  document.querySelectorAll<HTMLElement>('.modal-backdrop').forEach((m) => {
    m.hidden = true
  })
  document.body.style.overflow = ''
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
  if (e.key === 'Escape') {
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

  setMenuOpen(false)
  startBrowserDownload(asset.proxyUrl, asset.name)

  const sizeLabel = formatByteSize(asset.size)
  if (dlTitle) dlTitle.textContent = `${meta.title}（${latestRelease.tag}）`
  if (dlDesc) {
    dlDesc.textContent = `正在通过 flame.20190415.cloud 国内加速节点为您下载${sizeLabel ? `（约 ${sizeLabel}）` : ''}：`
  }
  if (dlFilename) dlFilename.textContent = asset.name
  if (dlDirect) {
    dlDirect.href = asset.proxyUrl
    dlDirect.download = asset.name
  }
  if (dlChecksum && checksumAsset) {
    dlChecksum.href = checksumAsset.proxyUrl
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

// 10. Real Feedback Modal (No contact field; EXIF-stripped screenshots)
const fbModal = document.getElementById('feedback-modal')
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

let activeKind: FeedbackKind = 'bug'
let selectedImages: FeedbackImagePayload[] = []
let submittingFeedback = false

function setFeedbackNotice(message: string, isError: boolean, issueUrl?: string): void {
  if (!fbResult) return
  fbResult.hidden = false
  fbResult.classList.toggle('is-err', isError)
  fbResult.textContent = ''
  const span = document.createElement('span')
  span.textContent = message
  fbResult.appendChild(span)
  if (!isError && issueUrl) {
    fbResult.appendChild(document.createTextNode(' '))
    const a = document.createElement('a')
    a.href = issueUrl
    a.target = '_blank'
    a.rel = 'noopener noreferrer'
    a.className = 'inline-link'
    a.textContent = '查看公开 Issue ↗'
    fbResult.appendChild(a)
  }
}

function renderThumbs(): void {
  if (!fbThumbs || !fbImgCount) return
  fbImgCount.textContent = `${selectedImages.length} / ${FEEDBACK_LIMITS.maxImages}`
  fbThumbs.innerHTML = ''
  if (!selectedImages.length) {
    fbThumbs.hidden = true
    return
  }
  fbThumbs.hidden = false
  selectedImages.forEach((img, index) => {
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
      selectedImages.splice(index, 1)
      renderThumbs()
    })
    item.appendChild(removeBtn)

    fbThumbs.appendChild(item)
  })
}

async function addFilesToFeedback(files: FileList | File[]): Promise<void> {
  const incoming = [...files].filter((f) => f.type.startsWith('image/'))
  if (!incoming.length) return
  if (selectedImages.length >= FEEDBACK_LIMITS.maxImages) {
    setFeedbackNotice(`最多只能附带 ${FEEDBACK_LIMITS.maxImages} 张截图。`, true)
    return
  }
  for (const file of incoming) {
    if (selectedImages.length >= FEEDBACK_LIMITS.maxImages) break
    try {
      const prepared = await prepareFeedbackImage(file)
      selectedImages.push(prepared)
      if (fbResult && !fbResult.hidden && fbResult.classList.contains('is-err')) {
        fbResult.hidden = true
      }
    } catch (err) {
      setFeedbackNotice(err instanceof Error ? err.message : '图片处理失败。', true)
      break
    }
  }
  renderThumbs()
}

document.querySelectorAll<HTMLElement>('[data-open-feedback]').forEach((btn) => {
  btn.addEventListener('click', (e) => {
    if (fbResult) fbResult.hidden = true
    openModal(fbModal, e.currentTarget as HTMLElement)
  })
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
  if (files.length) {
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
    setFeedbackNotice(
      res.data.message || `反馈已提交（#${res.data.issueNumber ?? ''}），感谢你的帮助！`,
      false,
      res.data.issueUrl,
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
