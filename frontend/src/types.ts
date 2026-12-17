export type AccountStatus =
  | 'pending_login'
  | 'healthy'
  | 'running'
  | 'paused'
  | 'auth_expired'
  | 'verification_required'
  | 'dom_broken'
  | 'cooldown'

export type JobStatus =
  | 'scheduled'
  | 'leased'
  | 'opening_chat'
  | 'sending'
  | 'confirming'
  | 'succeeded'
  | 'failed_retryable'
  | 'failed_terminal'
  | 'unknown_requires_review'
  | 'cancelled'

export type FailureClass =
  | 'network'
  | 'auth'
  | 'verification'
  | 'target_uncertain'
  | 'dom_changed'
  | 'unknown_outcome'
  | 'other'

export type ScheduleStatus =
  | 'pending'
  | 'leased'
  | 'sending'
  | 'succeeded'
  | 'failed'
  | 'unknown_requires_review'
  | 'skipped'
  | 'cancelled'

export interface SendSchedule {
  id: string
  accountId: string
  businessDate: string
  scheduledAt: string | null
  status: ScheduleStatus
  attemptCount: number
  startedAt: string | null
  finishedAt: string | null
  lastError: string | null
}

export type AutoScanStatusKind =
  | 'scheduled'
  | 'due'
  | 'running'
  | 'paused'
  | 'waiting_login'
  | 'disabled'
  | 'no_targets'

export interface AutoScanStatus {
  accountId: string
  taskId: string | null
  status: AutoScanStatusKind
  lastScanAt: string | null
  nextScanAt: string | null
  detail: string | null
}

export interface BrowserRuntimeInfo {
  ready: boolean
  kind: 'custom' | 'msedge' | 'chrome' | 'playwright-chromium' | 'missing'
  label: string
}

export interface SchedulerStatus {
  enabled: boolean
  paused: boolean
  runningAccounts: string[]
  todaySchedules: SendSchedule[]
  autoScanIntervalHours: number
  /** 定时到点是否忽略当天已发送记录再发一遍（「到点重发」开关） */
  scheduledAlwaysSend: boolean
  /** 定时到点前是否先只读核对抖音官方火花，今日已亮则自动跳过（默认关闭） */
  scheduledSkipOfficialLitToday?: boolean
  /** 固定发送时刻的宽限期（分钟）：超过才算错过、当天不再补发 */
  fixedTimeGraceMinutes: number
  /** 是否已配置 Bark 推送（页面配置或环境变量，绝不暴露完整 device_key） */
  barkConfigured?: boolean
  barkAlertsEnabled?: boolean
  /** 脱敏后的 Bark 推送地址预览，如 https://api.day.app/****9876 */
  barkMaskedUrl?: string | null
  /** 当前生效配置来源 */
  barkSource?: 'settings' | 'env' | 'none'
  /** 本机浏览器自动化内核探测结果 */
  browserRuntime?: BrowserRuntimeInfo | null
  autoScans: AutoScanStatus[]
}

export interface NotificationTestResult {
  ok: boolean
  detail: string
}

/** 调度设置增量更新：只传需要改的字段，未传的保持现值。 */
export interface SchedulerSettingsPatch {
  autoScanIntervalHours?: number
  scheduledAlwaysSend?: boolean
  scheduledSkipOfficialLitToday?: boolean
  fixedTimeGraceMinutes?: number
  barkUrl?: string
  barkAlertsEnabled?: boolean
}

export interface Account {
  id: string
  displayName: string
  status: AccountStatus
  enabled: boolean
  timezone: string
  sendWindowStart: string
  sendWindowEnd: string
  /** 账号级精确发送时刻 HH:MM；为空=在发送窗口内随机取时 */
  sendTimeHhmm: string | null
  lastVerifiedAt: string | null
  lastSuccessAt: string | null
  /** 登录成功后读到的抖音身份昵称（与平台标签 display_name 的对照） */
  douyinNickname: string | null
  createdAt: string
  updatedAt: string
}

export interface ContractTarget {
  id: string
  accountId: string
  platformUserId: string | null
  /** 抖音公开展示号；稳定 sec_uid 只用于安全核对，不直接展示。 */
  platformHandle: string | null
  /** 群聊不使用用户 sec_uid；这里保存抖音会话 protobuf 的唯一 ID。 */
  platformConversationId: string | null
  conversationType: 'user' | 'group' | null
  nicknameSnapshot: string
  templateId: string | null
  enabled: boolean
  /** 好友级精确发送时刻 HH:MM；为空=跟随账号（账号精确时刻或发送窗口随机） */
  sendTimeHhmm: string | null
  /** 抖音会话列表最近一次扫描到的官方数字火花天数，不参与发送决策 */
  sparkDays: number | null
  /** 抖音会话列表最近一次扫描到的官方展示状态，不参与发送决策 */
  sparkKind: string | null
  sparkLabel: string | null
  sparkScannedAt: string | null
  streakDays: number
  lastSentAt: string | null
  lastConfirmedAt: string | null
  /** 软删除标记：非空表示该好友已从列表隐藏，但历史任务保留审计。 */
  deletedAt: string | null
  createdAt: string
  updatedAt: string
}

export interface ScanChatEntry {
  title: string
  platformUserId: string | null
  platformHandle: string | null
  platformConversationId: string | null
  conversationType: 'user' | 'group' | null
  identityStatus: 'bound' | 'ambiguous' | 'not_observed'
  identitySource: 'remark_name' | 'nickname' | 'unique_id' | 'short_id' | null
  identityCandidateCount: number
  identityDetail: string | null
  conversationStatus: 'bound' | 'ambiguous' | 'not_observed'
  conversationCandidateCount: number
  conversationDetail: string | null
  preview: string
  streakDays: number | null
  streakKind: string | null
  streakLabel: string | null
}

export type ScanReconciliationCategory =
  | 'changed'
  | 'no_spark'
  | 'new'
  | 'not_observed'
  | 'unchanged'

export interface ScanOfficialState {
  days: number | null
  kind: string | null
  label: string | null
  scannedAt: string | null
}

export interface ScanReconciliationItem {
  targetId: string | null
  title: string
  conversationType: 'user' | 'group' | null
  category: ScanReconciliationCategory
  previous: ScanOfficialState
  current: ScanOfficialState
}

export interface ScanReconciliationCounts {
  changed: number
  noSpark: number
  new: number
  notObserved: number
  unchanged: number
}

export interface ScanReconciliation {
  schemaVersion: number | null
  counts: ScanReconciliationCounts
  entries: ScanReconciliationItem[]
}

export interface TargetBatchResult {
  created: string[]
  refreshed: string[]
  duplicates: string[]
  failed: string[]
  identityBound: string[]
  identityUnresolved: string[]
  identityAmbiguous: string[]
  conversationBound: string[]
  conversationUnresolved: string[]
  conversationAmbiguous: string[]
}

export interface ScanProgress {
  taskId: string
  accountId: string
  source: 'manual' | 'automatic'
  status: 'running' | 'completed' | 'failed' | 'interrupted' | 'cancelled'
  /** 会话列表滚动到底前总数未知；为 null 时只展示已发现计数。 */
  total: number | null
  completed: number
  stage: string
  currentItem: string | null
  round: number
  maxRounds: number
  overall: 'ok' | 'auth_expired' | 'error' | null
  detail: string | null
  entries: ScanChatEntry[]
  reconciliation: ScanReconciliation
  startedAt: string | null
  finishedAt: string | null
}

export interface ScanHistoryItem {
  taskId: string
  accountId: string
  source: 'manual' | 'automatic'
  status: 'running' | 'completed' | 'failed' | 'interrupted' | 'cancelled'
  total: number | null
  completed: number
  overall: 'ok' | 'auth_expired' | 'error' | null
  detail: string | null
  startedAt: string | null
  finishedAt: string | null
  reconciliation: ScanReconciliation
}

export interface ScanTaskState extends ScanProgress {
  /** 扫描完成后的本地快照同步状态，不属于后端扫描进度。 */
  syncStatus: 'pending' | 'done' | 'failed'
  batchResult: TargetBatchResult | null
  syncError: string | null
  pollError: string | null
}

export interface IdentityHydrationResult {
  targetId: string
  nickname: string
  status: 'bound' | 'ambiguous' | 'not_observed' | 'conflict'
  opened: boolean
  platformUserId: string | null
  platformHandle: string | null
  identitySource: 'remark_name' | 'nickname' | 'unique_id' | 'short_id' | null
  identityCandidateCount: number
  detail: string | null
}

export interface IdentityHydrationProgress {
  taskId: string
  accountId: string
  status: 'running' | 'completed' | 'failed' | 'interrupted' | 'cancelled'
  total: number
  completed: number
  stage: string
  currentItem: string | null
  overall: 'ok' | 'partial' | 'auth_expired' | 'error' | null
  detail: string | null
  results: IdentityHydrationResult[]
  startedAt: string | null
  finishedAt: string | null
}

export interface IdentityHydrationTaskState extends IdentityHydrationProgress {
  pollError: string | null
}

export interface PoolItem {
  id: string
  content: string
  weekdayMask: number
  enabled: boolean
  lastUsedAt: string | null
}

export interface MessageTemplate {
  id: string
  name: string
  type: 'text' | 'image' | 'sticker' | 'pool'
  content: string
  imagePath: string | null
  stickerName: string | null
  stickerLabel: string | null
  stickerCategory: string | null
  stickerFallbackIndex: number | null
  version: number
  enabled: boolean
  poolItems: PoolItem[]
  createdAt: string
  updatedAt: string
}

export interface PoolItemInput {
  content: string
  weekdayMask?: number
  enabled?: boolean
}

export interface StatsDailyRow {
  date: string
  total: number
  succeeded: number
  failed: number
  unknown: number
}

export interface StatsSummary {
  windowDays: number
  daily: StatsDailyRow[]
  currentSuccessStreak: number
  bestSuccessStreak: number
  totalJobs: number
  succeededJobs: number
  cumulativeSuccesses: number | null
  successRate: number | null
}

export type AttemptStatus = 'running' | 'succeeded' | 'failed'

export type ScreenshotState = 'none' | 'available' | 'expired'

export interface SendAttemptItem {
  id: string
  attemptNo: number
  stage: string
  status: AttemptStatus
  failureClass: FailureClass | null
  screenshotState: ScreenshotState
  startedAt: string
  finishedAt: string | null
}

export interface SendJob {
  id: string
  accountId: string
  targetId: string
  templateId: string | null
  businessDate: string
  messageSlotId: string
  status: JobStatus
  scheduledAt: string | null
  attemptCount: number
  failureClass: FailureClass | null
  confirmedAt: string | null
  createdAt: string
  updatedAt: string
}

export interface SendJobDetail extends SendJob {
  attempts: SendAttemptItem[]
  latestScreenshotAttemptNo: number | null
  latestScreenshotState: ScreenshotState
}

export interface JobsPageData {
  total: number
  statusCounts: Record<string, number>
  items: SendJob[]
}

export interface TemplateDeleteReferences {
  activeTargets: number
  deletedTargets: number
  jobs: number
  inFlightJobs: number
  busyAccounts: number
}

export type DeletableHistoryJobStatus = 'succeeded' | 'failed_terminal' | 'cancelled'

export interface JobsCleanupInput {
  accountId?: string | null
  beforeDate?: string | null
  statuses?: DeletableHistoryJobStatus[]
  dryRun?: boolean
}

export interface JobsCleanupResult {
  deletedCount: number
  matchedCount: number
  protectedTodayCount: number
  protectedReviewCount: number
  protectedActiveCount: number
  cleanedScreenshots: number
  estimatedScreenshots: number
}

export interface DashboardSummary {
  accountCount: number
  healthyAccountCount: number
  activeContractCount: number
  todaySucceeded: number
  todayPending: number
  needsAttention: number
  accounts: Account[]
  recentJobs: SendJob[]
}

export interface Health {
  status: string
  app: string
  version: string
  database: string
}

export interface User {
  id: string
  username: string
  displayName: string | null
  email: string | null
  isSuperuser: boolean
  createdAt: string
  updatedAt: string
}

export interface AuthRead {
  token: string
  user: User
}

export interface AuthSetupRead {
  needsSetup: boolean
  desktopMode?: boolean
}

export interface AuthSessionRead {
  id: string
  createdAt: string
  lastSeenAt: string | null
  expiresAt: string
  current: boolean
  userAgent: string | null
  ipAddress: string | null
  revokedAt: string | null
}

export interface AccountCreateInput {
  displayName: string
  timezone: string
  sendWindowStart: string
  sendWindowEnd: string
  sendTimeHhmm?: string | null
}

export type LoginState =
  | 'idle'
  /** 截图扫码：已开始渲染登录页，二维码尚未可读（慢网络下可达数十秒） */
  | 'preparing'
  | 'waiting_scan'
  /** 扫码后抖音弹「身份验证」风控：等账号本人在 App 内确认授权，等待窗口已延长 */
  | 'verification_required'
  | 'succeeded'
  | 'failed'
  | 'expired'

export interface LoginStatus {
  state: LoginState
  detail: string | null
  /** 截图扫码：二维码截图的落盘路径；为空表示这一帧还没生成 */
  qrImage?: string | null
  /** 登录成功后读到的当前抖音身份昵称（控制台标签与抖音身份的对照） */
  selfNickname?: string | null
}

export interface LoginVerificationOptions {
  state: LoginState
  detail: string | null
  /** 「身份验证」弹窗当前可见的验证方式文案 */
  options: string[]
  /** 已自动点选的验证方式（如手机验证码验证）；非空时手动按钮隐藏 */
  autoOption?: string | null
  /** 当前验证阶段：choose / code / captcha / unknown / none */
  stage?: string
  /** 是否已触发短信发送（进入倒计时或页面提示已发送） */
  smsSent?: boolean
  /** 页面识别到的脱敏手机号 */
  maskedPhone?: string | null
  /** 距下次可重发验证码的剩余秒数 */
  resendAfterSeconds?: number
  /** 是否检出滑块/图形人机验证（出现时不可自动绕过，需切换窗口/人工处理） */
  captchaRequired?: boolean
  /** 验证弹窗内的可见报错文案 */
  errorMessage?: string | null
}

export interface LoginVerificationAction {
  ok: boolean
  state: LoginState
  detail: string | null
}

export type DryRunTargetStatus = 'found' | 'not_found' | 'ambiguous'

export interface DryRunTargetResult {
  target: string
  status: DryRunTargetStatus
  title: string | null
  detail: string | null
}

export interface DryRunRead {
  accountId: string
  overall: 'ok' | 'auth_expired' | 'error'
  detail: string | null
  targets: DryRunTargetResult[]
  visibleTitles: string[]
  diagnostics: Record<string, unknown> | null
  artifactPath: string | null
}

export type SelectorValue = string | string[]

export interface SelectorBundleRead {
  file_path: string
  override_path: string | null
  count: number
  loaded_mtime: number | null
  bundle_digest: string
  has_overrides: boolean
  editable_keys: string[]
  overrides: Record<string, SelectorValue>
  base_selectors: Record<string, SelectorValue>
  selectors: Record<string, SelectorValue>
}

export interface SelectorProbeItem {
  key: string
  label: string
  stage: 'list' | 'composer' | 'sticker'
  status: 'ok' | 'optional_when_empty' | 'skipped' | 'missing'
  matchedSelector: string | null
  count: number
  detail: string | null
}

export interface SelectorProbeRead {
  accountId: string
  overall: 'ok' | 'degraded' | 'auth_expired' | 'error'
  detail: string | null
  sampleConversation: string | null
  heartStickerFound: boolean | null
  bundleDigest: string
  hasOverrides: boolean
  items: SelectorProbeItem[]
}

export interface TargetCreateInput {
  accountId: string
  nicknameSnapshot: string
  platformUserId?: string
  platformHandle?: string
  platformConversationId?: string
  conversationType?: 'user' | 'group'
  templateId?: string
  streakDays: number
}

export interface TemplateCreateInput {
  name: string
  type: 'text' | 'image' | 'sticker' | 'pool'
  content: string
  imagePath?: string
  stickerName?: string
  stickerLabel?: string
  stickerCategory?: string
  poolItems?: PoolItemInput[]
}

export interface SendPreviewItem {
  targetId: string
  targetName: string
  templateId: string | null
  message: string | null
  reason: string | null
}

export interface SendPreviewRead {
  accountId: string
  businessDate: string
  items: SendPreviewItem[]
}

export interface SendTargetResult {
  target: string
  status: string
  failureClass: string | null
  detail: string | null
  message: string | null
  screenshot: string | null
  pageUrl: string | null
}

export interface SendRead {
  accountId: string
  overall: 'ok' | 'partial' | 'auth_expired' | 'error' | 'network_unavailable'
  detail: string | null
  results: SendTargetResult[]
  artifactPath: string | null
}

export interface SendTargetInput {
  templateId?: string
  content?: string
}

export interface SendProgress {
  accountId: string
  status: 'idle' | 'running' | 'completed' | 'failed'
  total: number
  completed: number
  currentTarget: string | null
  stage: string
  lastResult: string | null
  overall: SendRead['overall'] | null
  detail: string | null
  startedAt: string | null
  finishedAt: string | null
}

export interface BackupImportResult {
  inserted: Record<string, number>
  updated: Record<string, number>
  restoredImages: number
  missingImageTemplates: number
}

export type WorkspaceView = 'targets' | 'jobs' | 'templates' | 'settings'

export type DrawerState =
  | { kind: 'closed' }
  | { kind: 'target-detail'; targetId: string; tab: 'config' | 'history' }
  | { kind: 'job-detail'; jobId: string }
  | { kind: 'jobs-cleanup'; defaultScope?: 'current' | 'all' }
  | { kind: 'send-account' }
  | { kind: 'scan-reconcile' }
  | { kind: 'account-manage' }
  | { kind: 'dry-run' }
  | { kind: 'create-account' }
  | { kind: 'create-target' }
  | { kind: 'template-editor'; templateId: string | null }
  | { kind: 'app-update' }

export interface SystemUpdateRelease {
  versionName: string
  publishedAt: string | null
  releasePageUrl: string | null
  image: string
  stableTag: string
  digest: string | null
  architectures: string[]
  changelog: string
  recentReleases: Array<{
    versionName: string
    publishedAt: string | null
    changelog: string
  }>
}

export interface SystemUpdateSnapshot {
  currentVersion: string
  deployFlavor: 'desktop' | 'docker-official' | 'docker-custom' | 'self-hosted'
  configuredImage: string | null
  configured: boolean
  autoCheckEnabled: boolean
  ignoredVersion: string | null
  barkConfigured?: boolean
  barkNotifyOnUpdateEnabled?: boolean
  status: 'idle' | 'checking' | 'up_to_date' | 'update_available' | 'error'
  lastCheckedAt: string | null
  updateAvailable: boolean
  latestRelease: SystemUpdateRelease | null
  activeTasksCount: number
  errorMessage: string | null
}
