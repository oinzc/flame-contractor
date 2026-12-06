export type DeployFlavor = 'desktop' | 'docker-official' | 'docker-custom' | 'self-hosted'
export type DistributionKind = 'installed' | 'portable' | 'unknown'

export interface UpdateReleaseHistoryItem {
  versionName: string
  publishedAt: string | null
  changelog: string
}

export interface DockerUpgradeGuide {
  canCopyCommand: boolean
  isPinnedOrEdge: boolean
  primaryCommand: string
  pinnedCommand: string | null
  hint: string
  steps: string[]
}

const SEMVER_RE = /^v?(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-([0-9A-Za-z.-]+))?$/

function parseSemver(raw: string): { major: number; minor: number; patch: number; pre: string[] } | null {
  const m = SEMVER_RE.exec(raw.trim())
  if (!m) return null
  return {
    major: Number(m[1]),
    minor: Number(m[2]),
    patch: Number(m[3]),
    pre: m[4] ? m[4].split('.') : [],
  }
}

export function normalizeVersionBare(raw: string): string {
  return raw.trim().replace(/^[vV]/, '')
}

export function compareSemver(leftRaw: string, rightRaw: string): number {
  const lp = parseSemver(leftRaw)
  const rp = parseSemver(rightRaw)
  if (!lp || !rp) {
    return normalizeVersionBare(leftRaw).localeCompare(normalizeVersionBare(rightRaw))
  }
  if (lp.major !== rp.major) return lp.major > rp.major ? 1 : -1
  if (lp.minor !== rp.minor) return lp.minor > rp.minor ? 1 : -1
  if (lp.patch !== rp.patch) return lp.patch > rp.patch ? 1 : -1
  if (lp.pre.length === 0 && rp.pre.length === 0) return 0
  if (lp.pre.length === 0) return 1
  if (rp.pre.length === 0) return -1
  const len = Math.min(lp.pre.length, rp.pre.length)
  for (let i = 0; i < len; i += 1) {
    const a = lp.pre[i]
    const b = rp.pre[i]
    if (a === b) continue
    const aNum = /^\d+$/.test(a)
    const bNum = /^\d+$/.test(b)
    if (aNum && bNum) return Number(a) > Number(b) ? 1 : -1
    if (aNum !== bNum) return aNum ? -1 : 1
    return a > b ? 1 : -1
  }
  if (lp.pre.length === rp.pre.length) return 0
  return lp.pre.length > rp.pre.length ? 1 : -1
}

export function partitionSkippedReleases(
  currentVersion: string,
  latestVersion: string,
  recentReleases: UpdateReleaseHistoryItem[],
): { skipped: UpdateReleaseHistoryItem[]; earlier: UpdateReleaseHistoryItem[] } {
  const skipped: UpdateReleaseHistoryItem[] = []
  const earlier: UpdateReleaseHistoryItem[] = []
  const seen = new Set<string>()
  const sorted = [...recentReleases].sort((a, b) => compareSemver(b.versionName, a.versionName))

  for (const item of sorted) {
    const key = normalizeVersionBare(item.versionName)
    if (!key || seen.has(key)) continue
    seen.add(key)
    const vsCurrent = compareSemver(key, currentVersion)
    const vsLatest = compareSemver(key, latestVersion)
    if (vsCurrent > 0 && vsLatest <= 0) {
      skipped.push({ ...item, versionName: key })
    } else {
      earlier.push({ ...item, versionName: key })
    }
  }
  return { skipped, earlier }
}

const OFFICIAL_DOCKER_IMAGE = 'ghcr.io/oinzc/flame-contractor'
const SAFE_DOCKER_TAG_RE = /^v?(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-[0-9A-Za-z.-]+)?$/

export function resolveDockerUpgradeGuide(
  deployFlavor: DeployFlavor,
  configuredImage: string | null | undefined,
  stableTag: string,
  imageRepo = OFFICIAL_DOCKER_IMAGE,
): DockerUpgradeGuide {
  const rawTag = stableTag.trim()
  const safeTagValid = SAFE_DOCKER_TAG_RE.test(rawTag)
  const cleanTag = safeTagValid ? (rawTag.startsWith('v') ? rawTag : `v${rawTag}`) : ''
  const safeRepo = imageRepo.trim().toLowerCase() === OFFICIAL_DOCKER_IMAGE ? OFFICIAL_DOCKER_IMAGE : OFFICIAL_DOCKER_IMAGE
  const cleanImage = (configuredImage ?? '').trim()

  if (deployFlavor === 'docker-custom' || deployFlavor === 'self-hosted') {
    const tagHint = cleanTag || '最新正式版 Tag'
    return {
      canCopyCommand: false,
      isPinnedOrEdge: false,
      primaryCommand: '',
      pinnedCommand: null,
      hint: `当前为源码自建部署，请先 git pull 至 ${tagHint} 并按自有构建流程重新构建并重启服务。`,
      steps: [
        '确认上方活跃发送与扫描任务为 0，避免中断进行中的续火任务。',
        `在代码目录执行 git fetch --tags && git checkout ${tagHint} 并按自有构建命令重新部署。`,
        '重启完成后访问 /health 确认返回的新版本号与 database=ready。',
      ],
    }
  }

  const colonIdx = cleanImage.lastIndexOf(':')
  const imageTag = colonIdx >= 0 ? cleanImage.slice(colonIdx + 1) : ''
  const isEdge = imageTag === 'edge' || imageTag === 'main'
  const isFixedOldTag =
    Boolean(imageTag) &&
    imageTag !== 'latest' &&
    !isEdge &&
    safeTagValid &&
    compareSemver(imageTag, cleanTag) < 0
  const isPinnedOrEdge = isEdge || isFixedOldTag
  const pinnedCommand = safeTagValid
    ? `FLAME_IMAGE=${safeRepo}:${cleanTag} docker compose pull app && FLAME_IMAGE=${safeRepo}:${cleanTag} docker compose up -d app`
    : null

  if (isPinnedOrEdge) {
    if (!pinnedCommand) {
      return {
        canCopyCommand: false,
        isPinnedOrEdge: true,
        primaryCommand: '',
        pinnedCommand: null,
        hint: '未能从更新清单解析出合法版本号标签，请前往 GitHub Releases 核对官方标签后再升级。',
        steps: [
          '确认上方无正在执行的续火/扫描任务。',
          '在 GitHub Releases 核对最新正式版版本号后更新 compose.yaml 或 .env 中的 FLAME_IMAGE。',
        ],
      }
    }
    return {
      canCopyCommand: true,
      isPinnedOrEdge: true,
      primaryCommand: pinnedCommand,
      pinnedCommand,
      hint: `检测到当前部署已指定镜像标签（${cleanImage}），请先更新 compose.yaml 或 .env 中的 FLAME_IMAGE 为 ${safeRepo}:${cleanTag}，或直接运行下方锁定版本命令。`,
      steps: [
        '确认上方无正在执行的续火/扫描任务。',
        '在原 compose.yaml 所在目录执行下方命令（切勿执行 docker compose down -v，以免清空数据卷）。',
        '更新后访问 /health 确认新版本已上线。',
      ],
    }
  }

  return {
    canCopyCommand: true,
    isPinnedOrEdge: false,
    primaryCommand: 'docker compose pull app && docker compose up -d app',
    pinnedCommand,
    hint: '官方预构建镜像的 :latest 标签仅指向已完成 amd64/arm64 双架构校验的正式版本。',
    steps: [
      '确认上方无正在执行的续火/扫描任务。',
      '在原 compose.yaml 所在目录执行下方命令（切勿执行 docker compose down -v）。',
      '更新完成后访问 /health 确认已切换至最新版本号。',
    ],
  }
}

export function formatUpdateBytes(bytes: number | null | undefined): string {
  if (typeof bytes !== 'number' || !Number.isFinite(bytes) || bytes <= 0) return ''
  const mb = bytes / (1024 * 1024)
  if (mb >= 1) return `${mb.toFixed(1)} MB`
  const kb = bytes / 1024
  return `${Math.max(1, Math.round(kb))} KB`
}
