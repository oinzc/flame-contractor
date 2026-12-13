import {
  useEffect,
  useMemo,
  useRef,
  useState,
  type ChangeEvent,
  type FormEvent,
  type MouseEvent,
} from 'react'
import packageMeta from '../../../package.json'
import { api, ApiError } from '../../api.ts'
import {
  getDesktopAutostart,
  isTauriDesktop,
  openDesktopDataDir,
  openDesktopExternalUrl,
  setDesktopAutostart,
  type DesktopBootstrap,
} from '../../lib/desktop.ts'
import {
  SCHEDULE_STATUS_LABELS,
  SCHEDULE_STATUS_LIGHT_TONES,
  formatDateTime,
} from '../../lib/format.ts'
import {
  PROJECT_LINKS,
  formatProjectVersion,
} from '../../lib/links.ts'
import { getConfiguredFeedbackEndpoint } from '../../lib/feedback.ts'
import { paginateItems } from '../../lib/pagination.ts'
import { schedulerDraftFromStatus, syncSchedulerDraft } from '../../lib/schedulerDraft.ts'
import type { ResolvedTheme, ThemePreference } from '../../lib/theme.ts'
import {
  MAX_BACKUP_UPLOAD_BYTES,
  describeBarkCardState,
  formatBackupImportSummary,
  parseBarkInputPreview,
  parseSchedulerSettingsForm,
  validateBarkUrlInput,
  type BackupImportSummaryView,
} from '../../lib/workspace.ts'
import type { AppUpdateController } from '../../hooks/useAppUpdate.ts'
import type { Account, AuthSessionRead, SchedulerStatus, User } from '../../types.ts'
import { getGlassEngine } from '../liquid-glass/engine.ts'
import { GlassButton } from '../liquid-glass/glass-button.tsx'
import { GlassButtonGroup } from '../liquid-glass/glass-button-group.tsx'
import { GlassTabs, type GlassTabOption } from '../liquid-glass/glass-tabs.tsx'
import { useGlassToast } from '../liquid-glass/glass-toast.tsx'
import { FLAME_SWEEP_COLORS, canTriggerLoginSweep } from '../liquid-glass/policy.ts'
import { FeedbackComposer } from '../shell/FeedbackComposer.tsx'
import { FeedbackThreadsPanel } from '../shell/FeedbackThreadsPanel.tsx'
import {
  CheckIcon,
  CloseIcon,
  CopyIcon,
  DownloadIcon,
  ExternalLinkIcon,
  GithubIcon,
  SendIcon,
  UploadIcon,
} from '../ui/Icons.tsx'
import { PaginationBar } from '../ui/PaginationBar.tsx'
import { PillTabs, type PillTabItem } from '../ui/PillTabs.tsx'
import { StatusPill } from '../ui/StatusPill.tsx'
import { Switch } from '../ui/Switch.tsx'
import { ThemeSwitcher } from '../ui/ThemeSwitcher.tsx'

type SettingsTabKey = 'scheduler' | 'security' | 'admin'

export interface SettingsViewProps {
  user: User
  accounts: Account[]
  schedulerStatus: SchedulerStatus | null
  desktopBootstrap?: DesktopBootstrap | null
  themePreference: ThemePreference
  resolvedTheme: ResolvedTheme
  unreadFeedbackCount?: number
  appUpdate?: AppUpdateController | null
  onOpenUpdateDrawer?: () => void
  onChangeTheme: (next: ThemePreference) => void
  onChanged: () => Promise<void> | void
  onLogout: () => void
}

export function SettingsView({
  user,
  accounts,
  schedulerStatus,
  desktopBootstrap = null,
  themePreference,
  resolvedTheme,
  unreadFeedbackCount = 0,
  appUpdate = null,
  onOpenUpdateDrawer,
  onChangeTheme,
  onChanged,
  onLogout,
}: SettingsViewProps) {
  const toast = useGlassToast()
  const isDesktop = Boolean(desktopBootstrap?.desktopMode)
  const appVersionLabel = formatProjectVersion(desktopBootstrap?.version ?? packageMeta.version)
  const feedbackEndpoint = useMemo(() => getConfiguredFeedbackEndpoint(), [])
  const [tab, setTab] = useState<SettingsTabKey>('scheduler')
  const [feedbackCardTab, setFeedbackCardTab] = useState<'compose' | 'threads'>('compose')
  const [selectedFeedbackIssue, setSelectedFeedbackIssue] = useState<number | null>(null)
  const [copiedRepoUrl, setCopiedRepoUrl] = useState(false)
  const copyRepoTimerRef = useRef<number | null>(null)
  const sweepPreviewBtnRef = useRef<HTMLButtonElement | null>(null)
  const sweepResetTimerRef = useRef<number | null>(null)
  const mountedRef = useRef(true)
  const [previewingSweep, setPreviewingSweep] = useState(false)

  const feedbackCardTabs = useMemo<GlassTabOption<'compose' | 'threads'>[]>(
    () => [
      { key: 'compose', label: '提交新反馈' },
      {
        key: 'threads',
        label: (
          <>
            <span>我的反馈</span>
            {unreadFeedbackCount > 0 && (
              <span className="fc-feedback-tab-badge">
                {unreadFeedbackCount > 99 ? '99+' : unreadFeedbackCount}
              </span>
            )}
          </>
        ),
      },
    ],
    [unreadFeedbackCount],
  )

  function handlePreviewGlassToast() {
    toast.push({
      dedupeKey: 'settings-glass-preview',
      tone: 'info',
      message: '液态玻璃悬浮提示预览',
      detail: `当前为${resolvedTheme === 'dark' ? '曜石深色' : '柔光浅色'}玻璃模式，支持减弱动态自动降级`,
    })
  }

  async function handlePreviewFlameSweep() {
    const source = sweepPreviewBtnRef.current
    if (previewingSweep || !source || !mountedRef.current) return
    const reducedMotion =
      typeof window !== 'undefined' &&
      typeof window.matchMedia === 'function' &&
      window.matchMedia('(prefers-reduced-motion: reduce)').matches
    const supportsViewTransitions =
      typeof document !== 'undefined' &&
      typeof document.startViewTransition === 'function'
    const ready = canTriggerLoginSweep({
      webgl2Supported: Boolean(getGlassEngine()),
      reducedMotion,
      supportsViewTransitions,
      documentHidden: typeof document !== 'undefined' ? document.hidden : true,
      hasSourceElement: source.isConnected,
    })
    if (!ready) {
      toast.push({
        dedupeKey: 'settings-sweep-fallback',
        tone: 'info',
        message: reducedMotion
          ? '当前已开启「减弱动态」，炽焰光波转场已自动静默降级'
          : '当前浏览器环境不支持 WebGL2 光波转场，已保持轻量静态过渡',
      })
      return
    }
    setPreviewingSweep(true)
    let played = false
    try {
      const mod = await import('../liquid-glass/glass-sweep.ts')
      const currentSource = sweepPreviewBtnRef.current
      if (
        !mountedRef.current ||
        !currentSource ||
        currentSource !== source ||
        !currentSource.isConnected ||
        document.hidden
      ) {
        return
      }
      played = mod.sweepPage({
        ...mod.sweepFrom(currentSource, 'center'),
        from: 'center',
        colors: FLAME_SWEEP_COLORS,
        tune: {
          wave: {
            anticipation: 0.14,
            travel: 1.2,
            rimFade: 1.2,
            hairlineLinger: 0.35,
            aberration: 0.65,
            strength: 0.8,
            rimStrength: 0.72,
          },
        },
        work: Promise.resolve(),
        change: () => {
          // Non-destructive visual preview on the current settings stage
        },
      })
      if (!played && mountedRef.current) {
        toast.push({
          dedupeKey: 'settings-sweep-fallback',
          tone: 'info',
          message: '炽焰光波转场暂不可用，请稍后重试',
        })
      }
    } catch {
      if (mountedRef.current) {
        toast.push({
          dedupeKey: 'settings-sweep-fallback',
          tone: 'info',
          message: '炽焰光波转场暂不可用，请稍后重试',
        })
      }
    } finally {
      if (sweepResetTimerRef.current !== null) {
        window.clearTimeout(sweepResetTimerRef.current)
        sweepResetTimerRef.current = null
      }
      if (mountedRef.current) {
        if (played) {
          sweepResetTimerRef.current = window.setTimeout(() => {
            sweepResetTimerRef.current = null
            if (mountedRef.current) setPreviewingSweep(false)
          }, 900)
        } else {
          setPreviewingSweep(false)
        }
      }
    }
  }

  useEffect(() => {
    mountedRef.current = true
    return () => {
      mountedRef.current = false
      if (copyRepoTimerRef.current !== null) {
        window.clearTimeout(copyRepoTimerRef.current)
        copyRepoTimerRef.current = null
      }
      if (sweepResetTimerRef.current !== null) {
        window.clearTimeout(sweepResetTimerRef.current)
        sweepResetTimerRef.current = null
      }
    }
  }, [])

  function handleExternalClick(event: MouseEvent<HTMLAnchorElement>, url: string) {
    if (!isTauriDesktop()) return
    event.preventDefault()
    void openDesktopExternalUrl(url).catch(() => {
      window.open(url, '_blank', 'noopener,noreferrer')
    })
  }

  async function handleCopyRepoUrl() {
    try {
      await navigator.clipboard.writeText(PROJECT_LINKS.repoUrl)
      setCopiedRepoUrl(true)
      if (copyRepoTimerRef.current !== null) {
        window.clearTimeout(copyRepoTimerRef.current)
      }
      copyRepoTimerRef.current = window.setTimeout(() => {
        setCopiedRepoUrl(false)
      }, 1800)
    } catch {
      setNotice(`项目源码地址：${PROJECT_LINKS.repoUrl}`)
    }
  }

  // Scheduler form
  const serverDraft = schedulerDraftFromStatus(schedulerStatus)
  const [schedulerDraft, setSchedulerDraft] = useState(() => ({
    server: serverDraft,
    values: serverDraft,
  }))
  const { scanInterval, graceMinutes, alwaysSend, skipOfficialLitToday } = schedulerDraft.values
  const hasSchedulerStatus = schedulerStatus !== null
  const {
    scanInterval: serverScanInterval,
    graceMinutes: serverGraceMinutes,
    alwaysSend: serverAlwaysSend,
    skipOfficialLitToday: serverSkipOfficialLitToday,
  } = serverDraft
  const [savingScheduler, setSavingScheduler] = useState(false)
  const [togglingPause, setTogglingPause] = useState(false)
  const [barkUrlInput, setBarkUrlInput] = useState('')
  const [savingBark, setSavingBark] = useState(false)
  const [testingBark, setTestingBark] = useState(false)
  const [autostartEnabled, setAutostartEnabled] = useState(false)
  const [togglingAutostart, setTogglingAutostart] = useState(false)
  const [schedulePage, setSchedulePage] = useState(1)

  // Profile & password
  const [displayName, setDisplayName] = useState(user.displayName ?? '')
  const [email, setEmail] = useState(user.email ?? '')
  const [pwCurrent, setPwCurrent] = useState('')
  const [pwNew, setPwNew] = useState('')
  const [pwConfirm, setPwConfirm] = useState('')
  const [sessions, setSessions] = useState<AuthSessionRead[]>([])
  const [sessionPage, setSessionPage] = useState(1)

  // Superuser admin
  const [adminUsers, setAdminUsers] = useState<User[]>([])
  const [adminPage, setAdminPage] = useState(1)
  const [newUsername, setNewUsername] = useState('')
  const [newUserPw, setNewUserPw] = useState('')
  const [newUserSuper, setNewUserSuper] = useState(false)

  const [notice, setNotice] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    if (!notice) return
    toast.push({ tone: 'ok', message: notice })
    setNotice(null)
  }, [notice, toast])

  useEffect(() => {
    if (!error) return
    toast.push({ tone: 'error', message: error })
    setError(null)
  }, [error, toast])

  // Local backup & restore (.zip / .json)
  const [backupAction, setBackupAction] = useState<'idle' | 'export-zip' | 'export-json' | 'import'>('idle')
  const [backupImportResult, setBackupImportResult] = useState<{
    fileName: string
    summary: BackupImportSummaryView
  } | null>(null)
  const [backupError, setBackupError] = useState<string | null>(null)
  const backupFileInputRef = useRef<HTMLInputElement | null>(null)

  useEffect(() => {
    if (!hasSchedulerStatus) return
    setSchedulerDraft((current) => syncSchedulerDraft(current, {
      scanInterval: serverScanInterval,
      graceMinutes: serverGraceMinutes,
      alwaysSend: serverAlwaysSend,
      skipOfficialLitToday: serverSkipOfficialLitToday,
    }))
  }, [
    hasSchedulerStatus,
    serverScanInterval,
    serverGraceMinutes,
    serverAlwaysSend,
    serverSkipOfficialLitToday,
  ])

  function editSchedulerDraft(patch: Partial<typeof serverDraft>) {
    setSchedulerDraft((current) => ({
      ...current,
      values: { ...current.values, ...patch },
    }))
  }

  const loadSessions = () => {
    api
      .authSessions()
      .then(setSessions)
      .catch(() => {
        /* ignore */
      })
  }

  const loadAdminUsers = () => {
    if (!user.isSuperuser) return
    api
      .authListUsers()
      .then(setAdminUsers)
      .catch(() => {
        /* ignore */
      })
  }

  useEffect(() => {
    if (!isDesktop) {
      loadSessions()
      loadAdminUsers()
      return
    }
    getDesktopAutostart()
      .then(setAutostartEnabled)
      .catch(() => {
        /* ignore */
      })
  }, [isDesktop, user.isSuperuser])

  const accountNames = new Map(accounts.map((a) => [a.id, a.displayName]))

  async function handleTogglePause() {
    if (!schedulerStatus || togglingPause) return
    setTogglingPause(true)
    setError(null)
    try {
      if (schedulerStatus.paused) await api.schedulerResume()
      else await api.schedulerPause()
      await onChanged()
    } catch (err) {
      setError(err instanceof ApiError ? err.message : '切换全局调度状态失败')
    } finally {
      setTogglingPause(false)
    }
  }

  async function handleSaveScheduler(e: FormEvent) {
    e.preventDefault()
    if (savingScheduler) return
    const parsed = parseSchedulerSettingsForm(
      scanInterval,
      graceMinutes,
      alwaysSend,
      skipOfficialLitToday,
    )
    if (!parsed.ok) {
      setError(parsed.error)
      return
    }
    setSavingScheduler(true)
    setError(null)
    setNotice(null)
    try {
      const updated = await api.schedulerUpdateSettings(parsed.patch)
      setSchedulerDraft((current) =>
        syncSchedulerDraft(current, schedulerDraftFromStatus(updated), schedulerDraft.values),
      )
      setNotice('全局调度设置已更新')
      await onChanged()
    } catch (err) {
      setError(err instanceof ApiError ? err.message : '保存调度设置失败')
    } finally {
      setSavingScheduler(false)
    }
  }

  async function handleSaveBark(e: FormEvent) {
    e.preventDefault()
    if (savingBark) return
    const parsed = validateBarkUrlInput(barkUrlInput)
    if (!parsed.ok) {
      setError(parsed.error)
      return
    }
    setSavingBark(true)
    setError(null)
    setNotice(null)
    try {
      await api.schedulerUpdateSettings({ barkUrl: parsed.value })
      setBarkUrlInput('')
      setNotice('Bark 推送地址已保存并立即生效')
      await onChanged()
      await appUpdate?.refresh()
    } catch (err) {
      setError(err instanceof ApiError ? err.message : '保存 Bark 推送地址失败')
    } finally {
      setSavingBark(false)
    }
  }

  async function handleClearBark() {
    if (savingBark) return
    setSavingBark(true)
    setError(null)
    setNotice(null)
    try {
      const updated = await api.schedulerUpdateSettings({ barkUrl: '' })
      setBarkUrlInput('')
      setNotice(
        updated.barkSource === 'env'
          ? '已清除页面配置，当前回退使用环境变量 FLAME_BARK_URL'
          : '已清空 Bark 推送配置',
      )
      await onChanged()
      await appUpdate?.refresh()
    } catch (err) {
      setError(err instanceof ApiError ? err.message : '清空 Bark 推送地址失败')
    } finally {
      setSavingBark(false)
    }
  }

  async function handleToggleAutostart(next: boolean) {
    if (togglingAutostart) return
    setTogglingAutostart(true)
    setError(null)
    try {
      const result = await setDesktopAutostart(next)
      setAutostartEnabled(result)
      setNotice(result ? '已开启开机自动启动' : '已关闭开机自动启动')
    } catch (err) {
      setError(err instanceof Error ? err.message : '更新开机自启设置失败')
    } finally {
      setTogglingAutostart(false)
    }
  }

  async function handleTestBark() {
    if (testingBark) return
    setTestingBark(true)
    setError(null)
    setNotice(null)
    try {
      const res = await api.schedulerTestNotification()
      if (res.ok) {
        setNotice(res.detail)
      } else {
        setError(res.detail)
      }
    } catch (err) {
      setError(err instanceof ApiError ? err.message : '发送测试推送失败')
    } finally {
      setTestingBark(false)
    }
  }

  const barkState = describeBarkCardState(schedulerStatus)
  const barkPreview = useMemo(
    () => (barkUrlInput.trim() ? parseBarkInputPreview(barkUrlInput) : null),
    [barkUrlInput],
  )

  const backupBusy = backupAction !== 'idle'

  async function handleExportBackupArchive() {
    if (backupBusy) return
    setBackupAction('export-zip')
    setBackupError(null)
    try {
      await api.downloadBackupArchive()
    } catch (err) {
      setBackupError(err instanceof ApiError ? err.message : '完整备份导出失败')
    } finally {
      setBackupAction('idle')
    }
  }

  async function handleExportBackupJson() {
    if (backupBusy) return
    setBackupAction('export-json')
    setBackupError(null)
    try {
      await api.downloadBackup()
    } catch (err) {
      setBackupError(err instanceof ApiError ? err.message : 'JSON 备份导出失败')
    } finally {
      setBackupAction('idle')
    }
  }

  async function handleImportBackupFile(e: ChangeEvent<HTMLInputElement>) {
    const file = e.target.files?.[0]
    e.target.value = ''
    if (!file || backupBusy) return
    if (file.size <= 0) {
      setBackupError('所选备份文件为空，请重新选择')
      return
    }
    if (file.size > MAX_BACKUP_UPLOAD_BYTES) {
      setBackupError('备份文件超过 60 MB 上限，无法导入')
      return
    }
    setBackupAction('import')
    setBackupError(null)
    setBackupImportResult(null)
    try {
      const result = await api.importBackupArchive(file)
      setBackupImportResult({
        fileName: file.name,
        summary: formatBackupImportSummary(result),
      })
      await onChanged()
    } catch (err) {
      setBackupError(err instanceof ApiError ? err.message : '备份导入恢复失败')
    } finally {
      setBackupAction('idle')
    }
  }

  async function handleSaveProfile(e: FormEvent) {
    e.preventDefault()
    setError(null)
    setNotice(null)
    try {
      await api.authUpdateMe({
        displayName: displayName.trim() || null,
        email: email.trim() || null,
      })
      setNotice('个人资料已保存')
      await onChanged()
    } catch (err) {
      setError(err instanceof ApiError ? err.message : '保存个人资料失败')
    }
  }

  async function handleChangePassword(e: FormEvent) {
    e.preventDefault()
    if (pwNew.length < 8) {
      setError('新密码至少需要 8 个字符')
      return
    }
    if (pwNew !== pwConfirm) {
      setError('两次输入的新密码不一致')
      return
    }
    setError(null)
    setNotice(null)
    try {
      await api.authChangePassword({ currentPassword: pwCurrent, newPassword: pwNew })
      setPwCurrent('')
      setPwNew('')
      setPwConfirm('')
      setNotice('密码已更新')
    } catch (err) {
      setError(err instanceof ApiError ? err.message : '修改密码失败')
    }
  }

  async function handleCreateUser(e: FormEvent) {
    e.preventDefault()
    if (!newUsername.trim() || newUserPw.length < 8) {
      setError('新建用户需填写用户名且密码不少于 8 位')
      return
    }
    setError(null)
    setNotice(null)
    try {
      await api.authAdminCreateUser({
        username: newUsername.trim(),
        password: newUserPw,
        isSuperuser: newUserSuper,
      })
      setNewUsername('')
      setNewUserPw('')
      setNewUserSuper(false)
      setNotice('已创建新控制台用户')
      loadAdminUsers()
    } catch (err) {
      setError(err instanceof ApiError ? err.message : '创建用户失败')
    }
  }

  const settingsTabs: PillTabItem<SettingsTabKey>[] = isDesktop
    ? [{ key: 'scheduler', label: '调度与桌面设置' }]
    : [
        { key: 'scheduler', label: '调度与外观' },
        { key: 'security', label: '账户与会话', count: sessions.length || undefined },
        ...(user.isSuperuser
          ? [{ key: 'admin' as const, label: '用户管理', count: adminUsers.length || undefined }]
          : []),
      ]

  const pagedSchedules = paginateItems(
    schedulerStatus?.todaySchedules ?? [],
    schedulePage,
    4,
  )
  const pagedSessions = paginateItems(sessions, sessionPage, 5)
  const pagedAdminUsers = paginateItems(adminUsers, adminPage, 5)

  return (
    <>
      <header className="fc-page-header">
        <div>
          <h1 className="fc-page-title">系统与调度</h1>
          <p className="fc-page-meta">
            管理全站后台自动续火调度器、界面主题备份以及控制台会话安全。
          </p>
        </div>

        {!isDesktop && (
          <div className="fc-page-actions">
            <button type="button" className="fc-btn fc-btn-secondary" onClick={onLogout}>
              退出控制台
            </button>
          </div>
        )}
      </header>

      <div className="fc-toolbar">
        <PillTabs
          items={settingsTabs}
          value={tab}
          onChange={(next) => {
            setTab(next)
            setError(null)
            setNotice(null)
          }}
          ariaLabel="切换系统设置分组"
        />
      </div>

      <div className="fc-stage is-settings">
        {tab === 'scheduler' && (
          <div className="fc-settings-grid">
            {/* Left: Global Scheduler + Desktop Runtime + Backup */}
            <div className="fc-settings-col">
              <section className="fc-card">
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10, flexWrap: 'wrap' }}>
                  <div>
                    <h2 style={{ fontSize: 15.5, fontWeight: 600 }}>全局自动调度器</h2>
                    <p className="fc-hint">控制后台自动扫描会话快照与定时触发续火</p>
                  </div>
                  {schedulerStatus && (
                    <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                      <StatusPill tone={schedulerStatus.paused ? 'warn' : 'ok'} dot>
                        {schedulerStatus.paused ? '已全局暂停' : '自动调度运行中'}
                      </StatusPill>
                      <Switch
                        checked={!schedulerStatus.paused}
                        disabled={togglingPause}
                        label="启用全局自动调度"
                        onChange={() => void handleTogglePause()}
                      />
                    </div>
                  )}
                </div>

                <form
                  onSubmit={(e) => void handleSaveScheduler(e)}
                  style={{ display: 'flex', flexDirection: 'column', gap: 12, paddingTop: 4 }}
                >
                  <div className="fc-form-grid-2">
                    <div className="fc-field">
                      <label className="fc-label" htmlFor="st-scan-hours">
                        自动会话扫描间隔（1–168 小时）
                      </label>
                      <input
                        id="st-scan-hours"
                        type="number"
                        min={1}
                        max={168}
                        className="fc-input fc-mono"
                        value={scanInterval}
                        onChange={(e) => editSchedulerDraft({ scanInterval: e.target.value })}
                      />
                      <span className="fc-hint">
                        每隔几小时后台静默核对一次好友火花状态；数值越小越及时，越大越省资源。
                      </span>
                    </div>

                    <div className="fc-field">
                      <label className="fc-label" htmlFor="st-grace">
                        固定时刻宽限期（0–1440 分钟）
                      </label>
                      <input
                        id="st-grace"
                        type="number"
                        min={0}
                        max={1440}
                        className="fc-input fc-mono"
                        value={graceMinutes}
                        onChange={(e) => editSchedulerDraft({ graceMinutes: e.target.value })}
                      />
                      <span className="fc-hint">
                        若账号设置了固定发送时刻但到点时服务未在线，上线后在该分钟数内仍会自动补发；填 0 表示超时不补。
                      </span>
                    </div>
                  </div>

                  <div className="fc-settings-row">
                    <div>
                      <div style={{ fontWeight: 500 }}>定时跳过今日抖音已亮火花</div>
                      <div className="fc-hint">
                        {alwaysSend
                          ? '已开启「到点强制再发一遍」时以强制重发为准；关闭强制重发后本项生效'
                          : '默认关闭（按本机今日记录照常发）；开启后到点先只读核对官方火花，今日已亮自动跳过、仅发灰火或未续好友'}
                      </div>
                    </div>
                    <Switch
                      checked={skipOfficialLitToday}
                      label="定时跳过今日抖音已亮火花"
                      onChange={(next) => editSchedulerDraft({ skipOfficialLitToday: next })}
                    />
                  </div>

                  <div className="fc-settings-row" style={{ borderBottom: 'none', paddingBottom: 0 }}>
                    <div>
                      <div style={{ fontWeight: 500 }}>到点强制再发一遍（scheduledAlwaysSend）</div>
                      <div className="fc-hint">开启后定时排程到点忽略当天已成功记录；默认建议关闭</div>
                    </div>
                    <Switch
                      checked={alwaysSend}
                      label="到点强制再发一遍"
                      onChange={(next) => editSchedulerDraft({ alwaysSend: next })}
                    />
                  </div>

                  <div style={{ display: 'flex', justifyContent: 'flex-end' }}>
                    <GlassButton
                      type="submit"
                      material="tinted"
                      className="fc-btn fc-btn-primary fc-btn-sm"
                      disabled={savingScheduler}
                    >
                      {savingScheduler ? '保存中…' : '保存调度设置'}
                    </GlassButton>
                  </div>
                </form>

                {pagedSchedules.total > 0 && (
                  <>
                    <div className="fc-kv-list">
                      {pagedSchedules.pageItems.map((sch) => (
                        <div key={sch.id} className="fc-kv-row">
                          <span>
                            <strong>{accountNames.get(sch.accountId) ?? sch.accountId}</strong> ·{' '}
                            <span className="fc-mono">{formatDateTime(sch.scheduledAt)}</span>
                          </span>
                          <StatusPill tone={SCHEDULE_STATUS_LIGHT_TONES[sch.status]}>
                            {SCHEDULE_STATUS_LABELS[sch.status]}
                          </StatusPill>
                        </div>
                      ))}
                    </div>
                    {pagedSchedules.totalPages > 1 && (
                      <PaginationBar
                        compact
                        page={pagedSchedules.safePage}
                        totalPages={pagedSchedules.totalPages}
                        totalItems={pagedSchedules.total}
                        rangeStart={pagedSchedules.rangeStart}
                        rangeEnd={pagedSchedules.rangeEnd}
                        onPageChange={setSchedulePage}
                      />
                    )}
                  </>
                )}
              </section>

              {isDesktop && desktopBootstrap && (
                <section className="fc-card">
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10, flexWrap: 'wrap' }}>
                    <div>
                      <h2 style={{ fontSize: 15.5, fontWeight: 600 }}>桌面应用与运行环境</h2>
                      <p className="fc-hint">关闭窗口将缩进右下角系统托盘，继续准点续火</p>
                    </div>
                    {schedulerStatus?.browserRuntime && (
                      <StatusPill tone={schedulerStatus.browserRuntime.ready ? 'ok' : 'warn'} dot>
                        {schedulerStatus.browserRuntime.label}
                      </StatusPill>
                    )}
                  </div>

                  <div className="fc-settings-row" style={{ marginTop: 8 }}>
                    <div>
                      <div style={{ fontWeight: 500 }}>开机自动启动</div>
                      <div className="fc-hint">登录 Windows 后自动在托盘就绪，避免遗忘开启续火</div>
                    </div>
                    <Switch
                      checked={autostartEnabled}
                      disabled={togglingAutostart}
                      label="开机自动启动"
                      onChange={(next) => void handleToggleAutostart(next)}
                    />
                  </div>

                  <div className="fc-settings-row" style={{ borderBottom: 'none', paddingBottom: 0, flexWrap: 'wrap' }}>
                    <div style={{ minWidth: 0, flex: '1 1 200px' }}>
                      <div style={{ fontWeight: 500 }}>本机数据目录</div>
                      <div className="fc-hint">
                        默认跟随安装目录下的 data 文件夹（只读目录时回退系统目录），升级不丢数据
                      </div>
                      <div className="fc-hint fc-mono" style={{ wordBreak: 'break-all', marginTop: 2 }}>
                        {desktopBootstrap.dataDir}
                      </div>
                    </div>
                    <button
                      type="button"
                      className="fc-btn fc-btn-secondary fc-btn-sm"
                      onClick={() => void openDesktopDataDir().catch(() => setError('打开本机数据目录失败'))}
                    >
                      打开目录
                    </button>
                  </div>
                </section>
              )}

              <section className="fc-card">
                <div>
                  <h2 style={{ fontSize: 15.5, fontWeight: 600 }}>本地配置备份</h2>
                  <p className="fc-hint" style={{ marginTop: 3 }}>
                    支持导出与导入账号窗口、好友契约、全部消息模板（含图片模板）与历史记录；兼容跨端 .zip 与 .json，不含登录 Cookie 或密钥
                  </p>
                </div>

                <div className="fc-backup-actions">
                  <GlassButton
                    type="button"
                    material="tinted"
                    className="fc-btn fc-btn-primary fc-btn-sm"
                    disabled={backupBusy}
                    onClick={() => void handleExportBackupArchive()}
                  >
                    <DownloadIcon />
                    {backupAction === 'export-zip' ? '打包导出中…' : '导出完整备份 (.zip 含图)'}
                  </GlassButton>
                  <GlassButtonGroup variant="attached" size="sm" aria-label="其他备份操作">
                    <button
                      type="button"
                      className="fc-btn fc-btn-secondary fc-btn-sm"
                      disabled={backupBusy}
                      onClick={() => void handleExportBackupJson()}
                    >
                      <DownloadIcon />
                      {backupAction === 'export-json' ? '导出中…' : '仅导出 JSON'}
                    </button>
                    <button
                      type="button"
                      className="fc-btn fc-btn-secondary fc-btn-sm"
                      disabled={backupBusy}
                      onClick={() => backupFileInputRef.current?.click()}
                    >
                      <UploadIcon />
                      {backupAction === 'import' ? '正在导入恢复…' : '导入备份恢复'}
                    </button>
                  </GlassButtonGroup>
                  <input
                    ref={backupFileInputRef}
                    type="file"
                    accept=".zip,.json,application/zip,application/json"
                    aria-label="选择备份文件（支持 .zip 或 .json）"
                    style={{ display: 'none' }}
                    onChange={(e) => void handleImportBackupFile(e)}
                  />
                </div>

                {backupError && (
                  <div className="fc-alert is-error" role="alert">
                    {backupError}
                  </div>
                )}

                {backupImportResult && (
                  <div
                    className={`fc-backup-result is-${backupImportResult.summary.tone}`}
                    role="status"
                  >
                    <div className="fc-backup-result-head">
                      <div className="fc-backup-result-title">
                        <span>{backupImportResult.summary.headline}</span>
                        <span className="fc-mono fc-backup-result-file">
                          {backupImportResult.fileName}
                        </span>
                      </div>
                      <button
                        type="button"
                        className="fc-btn fc-btn-ghost fc-btn-icon"
                        aria-label="关闭导入结果提示"
                        onClick={() => setBackupImportResult(null)}
                      >
                        <CloseIcon width={14} height={14} />
                      </button>
                    </div>
                    <div className="fc-backup-result-meta">
                      <div>{backupImportResult.summary.countsDetail}</div>
                      {backupImportResult.summary.imagesDetail && (
                        <div>{backupImportResult.summary.imagesDetail}</div>
                      )}
                      {backupImportResult.summary.missingImagesHint && (
                        <div className="fc-backup-result-warn">
                          {backupImportResult.summary.missingImagesHint}
                        </div>
                      )}
                    </div>
                  </div>
                )}
              </section>
            </div>

            {/* Right: Appearance + Bark Notification */}
            <div className="fc-settings-col">
              <section className="fc-card">
                <div className="fc-settings-row" style={{ flexWrap: 'wrap' }}>
                  <div>
                    <h2 style={{ fontSize: 15.5, fontWeight: 600 }}>界面外观主题</h2>
                    <p className="fc-hint">
                      浅色、深色或跟随系统（当前生效：{resolvedTheme === 'dark' ? '曜石深色' : '柔光浅色'}）
                    </p>
                  </div>
                  <ThemeSwitcher value={themePreference} onChange={onChangeTheme} />
                </div>

                <div className="fc-settings-row" style={{ flexWrap: 'wrap' }}>
                  <div>
                    <div style={{ fontSize: 13.5, fontWeight: 500, color: 'var(--ink)' }}>
                      液态玻璃交互预览
                    </div>
                    <p className="fc-hint">
                      随时试看悬浮提示胶囊与登录炽焰光波转场（遵循系统减弱动态设置）
                    </p>
                  </div>
                  <GlassButtonGroup variant="attached" size="sm" aria-label="液态玻璃交互预览">
                    <button
                      type="button"
                      className="fc-btn fc-btn-secondary fc-btn-sm"
                      onClick={handlePreviewGlassToast}
                    >
                      预览玻璃提示
                    </button>
                    <button
                      ref={sweepPreviewBtnRef}
                      type="button"
                      className="fc-btn fc-btn-secondary fc-btn-sm"
                      disabled={previewingSweep}
                      onClick={() => void handlePreviewFlameSweep()}
                    >
                      {previewingSweep ? '光波演示中…' : '预览炽焰光波'}
                    </button>
                  </GlassButtonGroup>
                </div>
              </section>

              {appUpdate && (
                <section className="fc-card">
                  <div className="fc-settings-row" style={{ flexWrap: 'wrap', gap: 10 }}>
                    <div style={{ minWidth: 0, flex: '1 1 200px' }}>
                      <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                        <h2 style={{ fontSize: 15.5, fontWeight: 600 }}>应用版本与更新</h2>
                        <StatusPill
                          tone={appUpdate.updateAvailable ? 'warn' : appUpdate.status === 'error' ? 'err' : 'neutral'}
                          dot
                        >
                          {appUpdate.updateAvailable && appUpdate.targetVersion
                            ? `可更新至 ${formatProjectVersion(appUpdate.targetVersion)}`
                            : appVersionLabel}
                        </StatusPill>
                      </div>
                      <p className="fc-hint" style={{ marginTop: 3 }}>
                        {!appUpdate.configured
                          ? '当前构建未配置自动更新源，可手动前往官网或 GitHub 查看新版本。'
                          : appUpdate.lastCheckedAt
                            ? `最近检查：${formatDateTime(appUpdate.lastCheckedAt)}`
                            : '仅只读拉取官方版本清单，绝不上传任何业务或账号信息。'}
                      </p>
                    </div>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                      {(isDesktop || user.isSuperuser) && appUpdate.configured && (
                        <button
                          type="button"
                          className="fc-btn fc-btn-secondary fc-btn-sm"
                          disabled={appUpdate.busyAction || appUpdate.status === 'checking'}
                          onClick={() => void appUpdate.checkNow()}
                        >
                          {appUpdate.status === 'checking' || appUpdate.busyAction ? '检查中…' : '立即检查'}
                        </button>
                      )}
                      <button
                        type="button"
                        className="fc-btn fc-btn-primary fc-btn-sm"
                        onClick={() => onOpenUpdateDrawer?.()}
                      >
                        {appUpdate.updateAvailable ? '查看更新详情' : '历史版本日志'}
                      </button>
                    </div>
                  </div>
                  {(isDesktop || user.isSuperuser) && appUpdate.configured && (
                    <div
                      className="fc-settings-row"
                      style={isDesktop ? { borderBottom: 'none', paddingBottom: 0 } : undefined}
                    >
                      <div>
                        <div style={{ fontSize: 13.5, fontWeight: 500, color: 'var(--ink)' }}>
                          自动低频检查新版本
                        </div>
                        <p className="fc-hint">
                          {isDesktop
                            ? '桌面常驻托盘按 6 小时节流静默检查官方 R2 清单，不打扰续火执行。'
                            : '服务端每 3–6 小时静默检查一次正式版镜像清单，发现新版时在侧边栏轻提示。'}
                        </p>
                      </div>
                      <Switch
                        checked={appUpdate.autoCheckEnabled}
                        disabled={appUpdate.busyAction}
                        label="自动低频检查新版本"
                        onChange={(next) => void appUpdate.setAutoCheckEnabled(next)}
                      />
                    </div>
                  )}
                  {!isDesktop && user.isSuperuser && appUpdate.configured && (() => {
                    const effectiveBarkConfigured = schedulerStatus
                      ? Boolean(schedulerStatus.barkConfigured)
                      : appUpdate.barkConfigured
                    return (
                      <div className="fc-settings-row" style={{ borderBottom: 'none', paddingBottom: 0 }}>
                        <div>
                          <div style={{ fontSize: 13.5, fontWeight: 500, color: 'var(--ink)' }}>
                            新版本发布时发送 Bark 提醒
                          </div>
                          <p className="fc-hint">
                            {effectiveBarkConfigured
                              ? '使用静默低打扰（passive）推送，同一版本去重仅提醒一次；多台实例共用同一 Bark 时建议仅在主实例开启。'
                              : '请先在下方配置 Bark 推送地址，保存后即可开启新版本发布提醒。'}
                          </p>
                        </div>
                        <Switch
                          checked={appUpdate.barkNotifyOnUpdateEnabled}
                          disabled={appUpdate.busyAction || !effectiveBarkConfigured}
                          label="新版本发布时发送 Bark 提醒"
                          onChange={(next) => void appUpdate.setBarkNotifyOnUpdateEnabled(next)}
                        />
                      </div>
                    )
                  })()}
                  {(appUpdate.errorMessage || appUpdate.noticeMessage) && (
                    <div
                      className={`fc-feedback-status ${appUpdate.errorMessage ? 'is-err' : 'is-ok'}`}
                      role={appUpdate.errorMessage ? 'alert' : 'status'}
                      style={{ marginTop: 10 }}
                    >
                      {appUpdate.errorMessage ?? appUpdate.noticeMessage}
                    </div>
                  )}
                </section>
              )}

              <section className="fc-card">
                <div className="fc-settings-row" style={{ flexWrap: 'wrap', borderBottom: 'none', paddingBottom: 0 }}>
                  <div style={{ minWidth: 0, flex: '1 1 220px' }}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                      <h2 style={{ fontSize: 15.5, fontWeight: 600 }}>Bark 手机通知（iOS）</h2>
                      <StatusPill tone={barkState.configured ? 'ok' : 'neutral'} dot>
                        {barkState.badgeLabel}
                      </StatusPill>
                      {barkState.sourceLabel && (
                        <span className="fc-hint">{barkState.sourceLabel}</span>
                      )}
                    </div>
                    <p className="fc-hint" style={{ marginTop: 3 }}>
                      {barkState.hint}
                    </p>
                    {barkState.maskedUrl && (
                      <div className="fc-mono fc-bark-masked">{barkState.maskedUrl}</div>
                    )}
                  </div>
                  <button
                    type="button"
                    className="fc-btn fc-btn-secondary fc-btn-sm"
                    disabled={!barkState.canSendTest || testingBark}
                    onClick={() => void handleTestBark()}
                  >
                    <SendIcon /> {testingBark ? '推送中…' : '发送测试推送'}
                  </button>
                </div>

                {user.isSuperuser && (
                  <>
                    <details className="fc-bark-guide">
                      <summary className="fc-bark-guide-summary">
                        如何获取 Bark 推送地址？（支持直接粘贴使用示例）
                      </summary>
                      <ol className="fc-bark-guide-steps">
                        <li>在 iPhone App Store 安装并打开 <strong>Bark</strong>，允许通知权限。</li>
                        <li>
                          在 Bark 首页「使用示例」卡片中任选 <code>GET</code> / <code>POST</code> /{' '}
                          <code>JSON</code>，直接点<strong>「复制」</strong>。
                        </li>
                        <li>
                          粘贴到下方输入框，系统会自动提取服务地址与设备 Key；点击「保存地址」后可点「发送测试推送」验证。
                        </li>
                      </ol>
                    </details>

                    <form
                      onSubmit={(e) => void handleSaveBark(e)}
                      className="fc-bark-form"
                    >
                      <div className="fc-field" style={{ flex: 1 }}>
                        <label className="fc-label" htmlFor="st-bark-url">
                          Bark 推送地址或使用示例（保存后即热生效，仅脱敏回显）
                        </label>
                        <textarea
                          id="st-bark-url"
                          rows={3}
                          autoComplete="off"
                          spellCheck={false}
                          className="fc-textarea fc-mono fc-bark-textarea"
                          placeholder={'https://api.day.app/<你的设备Key>\n或直接粘贴 Bark 首页复制的 curl 示例（GET / POST / JSON）'}
                          value={barkUrlInput}
                          onChange={(e) => setBarkUrlInput(e.target.value)}
                        />
                        {barkPreview && (
                          <div
                            className={`fc-bark-preview ${barkPreview.ok ? 'is-ok' : 'is-err'}`}
                          >
                            {barkPreview.ok ? (
                              <>
                                <span>
                                  {barkPreview.extractedFromExample
                                    ? '已自动识别为：'
                                    : '识别地址：'}
                                </span>
                                <code className="fc-mono">{barkPreview.masked}</code>
                              </>
                            ) : (
                              <span>{barkPreview.error}</span>
                            )}
                          </div>
                        )}
                      </div>
                      <div className="fc-bark-actions">
                        <button
                          type="submit"
                          className="fc-btn fc-btn-primary fc-btn-sm"
                          disabled={savingBark || !barkUrlInput.trim()}
                        >
                          {savingBark ? '保存中…' : '保存地址'}
                        </button>
                        {barkState.canClearOverride && (
                          <button
                            type="button"
                            className="fc-btn fc-btn-secondary fc-btn-sm"
                            disabled={savingBark}
                            onClick={() => void handleClearBark()}
                          >
                            清空页面配置
                          </button>
                        )}
                      </div>
                    </form>
                  </>
                )}
              </section>

              <section className="fc-card" aria-labelledby="fc-about-support-heading">
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', gap: 10, flexWrap: 'wrap' }}>
                  <div>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                      <h2 id="fc-about-support-heading" style={{ fontSize: 15.5, fontWeight: 600 }}>
                        问题反馈与开源源码
                      </h2>
                      <StatusPill tone="neutral">{appVersionLabel}</StatusPill>
                      <StatusPill tone="neutral">PolyForm 非商许可</StatusPill>
                    </div>
                    <p className="fc-hint" style={{ marginTop: 4 }}>
                      {feedbackEndpoint
                        ? '可在此直接提交 Bug 或改进建议，无需跳转或代理；公开追踪前请勿填写好友昵称、Cookie 或密钥。'
                        : '当前构建未绑定直连反馈中转地址（发版配置 FLAME_FEEDBACK_ENDPOINT 后即可一键免魔法直提）；你可直接填写并一键复制完整脱敏反馈。'}
                    </p>
                  </div>
                </div>

                <div className="fc-feedback-tabs-bar is-embedded">
                  <GlassTabs<'compose' | 'threads'>
                    items={feedbackCardTabs}
                    value={feedbackCardTab}
                    onChange={(next) => {
                      setFeedbackCardTab(next)
                      if (next === 'threads') setSelectedFeedbackIssue(null)
                    }}
                    ariaLabel="设置页反馈切换"
                    size="sm"
                    fullWidth
                  />
                </div>

                {feedbackCardTab === 'compose' ? (
                  <FeedbackComposer
                    idPrefix="fc-settings-fb"
                    isDesktop={isDesktop}
                    appVersionLabel={appVersionLabel}
                    browserRuntimeLabel={schedulerStatus?.browserRuntime?.label ?? null}
                    onNotice={setNotice}
                    onViewThread={(issueNum) => {
                      setSelectedFeedbackIssue(issueNum)
                      setFeedbackCardTab('threads')
                    }}
                  />
                ) : (
                  <FeedbackThreadsPanel
                    isDesktop={isDesktop}
                    appVersionLabel={appVersionLabel}
                    selectedIssueNumber={selectedFeedbackIssue}
                    onSelectIssueNumber={setSelectedFeedbackIssue}
                    onSwitchToSubmit={() => setFeedbackCardTab('compose')}
                    onNotice={setNotice}
                  />
                )}

                <div className="fc-support-repo-row">
                  <a
                    href={PROJECT_LINKS.repoUrl}
                    target="_blank"
                    rel="noopener noreferrer"
                    className="fc-support-repo-link fc-mono"
                    onClick={(e) => handleExternalClick(e, PROJECT_LINKS.repoUrl)}
                  >
                    <GithubIcon width={15} height={15} />
                    <span>{PROJECT_LINKS.repoDisplayPath}</span>
                    <ExternalLinkIcon width={13} height={13} />
                  </a>
                  <button
                    type="button"
                    className="fc-btn fc-btn-ghost fc-btn-sm"
                    onClick={() => void handleCopyRepoUrl()}
                  >
                    {copiedRepoUrl ? (
                      <>
                        <CheckIcon width={14} height={14} /> 已复制
                      </>
                    ) : (
                      <>
                        <CopyIcon width={14} height={14} /> 复制地址
                      </>
                    )}
                  </button>
                </div>

                <div className="fc-support-actions">
                  <a
                    href={PROJECT_LINKS.repoUrl}
                    target="_blank"
                    rel="noopener noreferrer"
                    className="fc-btn fc-btn-secondary fc-btn-sm"
                    onClick={(e) => handleExternalClick(e, PROJECT_LINKS.repoUrl)}
                  >
                    <GithubIcon width={14} height={14} />
                    GitHub 源码
                  </a>
                  <a
                    href={PROJECT_LINKS.discussionsUrl}
                    target="_blank"
                    rel="noopener noreferrer"
                    className="fc-btn fc-btn-secondary fc-btn-sm"
                    onClick={(e) => handleExternalClick(e, PROJECT_LINKS.discussionsUrl)}
                  >
                    社区讨论
                  </a>
                  <a
                    href={PROJECT_LINKS.releasesUrl}
                    target="_blank"
                    rel="noopener noreferrer"
                    className="fc-btn fc-btn-secondary fc-btn-sm"
                    onClick={(e) => handleExternalClick(e, PROJECT_LINKS.releasesUrl)}
                  >
                    版本发布
                  </a>
                </div>

                <div className="fc-support-license-notice" role="note">
                  <strong>版权许可与防倒卖声明：</strong>
                  <span>
                    本软件采用 PolyForm Noncommercial 1.0.0 许可协议（源码公开可审计，仅供个人非商业自用）；未经作者书面授权，严禁任何商业售卖、换皮打包或收费代挂。唯一官方免费发布渠道为 GitHub（
                    <code className="fc-mono">oinzc/flame-contractor</code>
                    ），如在闲鱼等第三方花钱购得请立即退款。
                  </span>
                </div>
              </section>
            </div>
          </div>
        )}

        {tab === 'security' && (
          <div className="fc-settings-grid">
            <section className="fc-card">
              <h2 style={{ fontSize: 15.5, fontWeight: 600 }}>
                控制台账户安全（{user.username}）
              </h2>

              <form
                onSubmit={(e) => void handleSaveProfile(e)}
                className="fc-form-grid-profile"
              >
                <div className="fc-field">
                  <label className="fc-label" htmlFor="pf-name">
                    显示名称
                  </label>
                  <input
                    id="pf-name"
                    className="fc-input"
                    value={displayName}
                    onChange={(e) => setDisplayName(e.target.value)}
                  />
                </div>
                <div className="fc-field">
                  <label className="fc-label" htmlFor="pf-email">
                    备注邮箱
                  </label>
                  <input
                    id="pf-email"
                    className="fc-input"
                    value={email}
                    onChange={(e) => setEmail(e.target.value)}
                  />
                </div>
                <button type="submit" className="fc-btn fc-btn-secondary">
                  更新资料
                </button>
              </form>

              <form
                onSubmit={(e) => void handleChangePassword(e)}
                className="fc-form-grid-pw"
              >
                <div className="fc-field">
                  <label className="fc-label" htmlFor="pw-cur">
                    当前密码
                  </label>
                  <input
                    id="pw-cur"
                    type="password"
                    className="fc-input"
                    value={pwCurrent}
                    onChange={(e) => setPwCurrent(e.target.value)}
                    required
                  />
                </div>
                <div className="fc-field">
                  <label className="fc-label" htmlFor="pw-new">
                    新密码
                  </label>
                  <input
                    id="pw-new"
                    type="password"
                    className="fc-input"
                    value={pwNew}
                    onChange={(e) => setPwNew(e.target.value)}
                    required
                  />
                </div>
                <div className="fc-field">
                  <label className="fc-label" htmlFor="pw-cfm">
                    确认新密码
                  </label>
                  <input
                    id="pw-cfm"
                    type="password"
                    className="fc-input"
                    value={pwConfirm}
                    onChange={(e) => setPwConfirm(e.target.value)}
                    required
                  />
                </div>
                <button type="submit" className="fc-btn fc-btn-secondary">
                  修改密码
                </button>
              </form>
            </section>

            <section className="fc-card">
              <div>
                <h2 style={{ fontSize: 15.5, fontWeight: 600 }}>活跃登录会话</h2>
                <p className="fc-hint">可随时吊销其他设备或历史浏览器的登录态</p>
              </div>

              {pagedSessions.total === 0 ? (
                <div className="fc-hint">暂无活跃会话记录</div>
              ) : (
                <>
                  <div className="fc-kv-list">
                    {pagedSessions.pageItems.map((s) => (
                      <div key={s.id} className="fc-kv-row">
                        <div>
                          <span className="fc-mono">{s.ipAddress ?? '127.0.0.1'}</span> · 最近活跃{' '}
                          {formatDateTime(s.lastSeenAt ?? s.createdAt)}
                          {s.current && (
                            <span style={{ marginLeft: 8, color: 'var(--ok)', fontWeight: 600 }}>
                              当前会话
                            </span>
                          )}
                        </div>
                        {!s.current && !s.revokedAt && (
                          <button
                            type="button"
                            className="fc-btn fc-btn-secondary fc-btn-sm"
                            onClick={() =>
                              void api.authRevokeSession(s.id).then(loadSessions).catch((err) => {
                                setError(err instanceof ApiError ? err.message : '吊销会话失败')
                              })
                            }
                          >
                            吊销
                          </button>
                        )}
                      </div>
                    ))}
                  </div>
                  {pagedSessions.totalPages > 1 && (
                    <PaginationBar
                      compact
                      page={pagedSessions.safePage}
                      totalPages={pagedSessions.totalPages}
                      totalItems={pagedSessions.total}
                      rangeStart={pagedSessions.rangeStart}
                      rangeEnd={pagedSessions.rangeEnd}
                      onPageChange={setSessionPage}
                    />
                  )}
                </>
              )}
            </section>
          </div>
        )}

        {tab === 'admin' && user.isSuperuser && (
          <div className="fc-settings-grid">
            <section className="fc-card">
              <div>
                <h2 style={{ fontSize: 15.5, fontWeight: 600 }}>创建控制台用户</h2>
                <p className="fc-hint">新建本地账号后可独立管理各自的抖音号与好友列表</p>
              </div>

              <form
                onSubmit={(e) => void handleCreateUser(e)}
                className="fc-form-grid-admin"
              >
                <div className="fc-field">
                  <label className="fc-label" htmlFor="au-name">
                    新用户名
                  </label>
                  <input
                    id="au-name"
                    className="fc-input"
                    value={newUsername}
                    onChange={(e) => setNewUsername(e.target.value)}
                  />
                </div>
                <div className="fc-field">
                  <label className="fc-label" htmlFor="au-pw">
                    初始密码（≥8位）
                  </label>
                  <input
                    id="au-pw"
                    type="password"
                    className="fc-input"
                    value={newUserPw}
                    onChange={(e) => setNewUserPw(e.target.value)}
                  />
                </div>
                <label
                  htmlFor="fc-new-user-super"
                  style={{
                    display: 'inline-flex',
                    alignItems: 'center',
                    gap: 8,
                    height: 36,
                    fontSize: 12.5,
                    cursor: 'pointer',
                  }}
                >
                  <Switch
                    id="fc-new-user-super"
                    checked={newUserSuper}
                    label="设为超级管理员"
                    onChange={setNewUserSuper}
                  />
                  <span>超管</span>
                </label>
                <button type="submit" className="fc-btn fc-btn-secondary">
                  创建用户
                </button>
              </form>
            </section>

            <section className="fc-card">
              <div>
                <h2 style={{ fontSize: 15.5, fontWeight: 600 }}>本地控制台用户列表</h2>
                <p className="fc-hint">支持重置密码与切换管理员权限</p>
              </div>

              {pagedAdminUsers.total === 0 ? (
                <div className="fc-hint">暂无用户数据</div>
              ) : (
                <>
                  <div className="fc-kv-list">
                    {pagedAdminUsers.pageItems.map((u) => (
                      <div key={u.id} className="fc-kv-row">
                        <span>
                          <strong>{u.username}</strong>{' '}
                          {u.isSuperuser && <StatusPill tone="neutral">管理员</StatusPill>}
                          <span className="fc-hint" style={{ marginLeft: 8 }}>
                            创建于 {formatDateTime(u.createdAt)}
                          </span>
                        </span>
                        {u.id !== user.id && (
                          <div style={{ display: 'flex', gap: 6 }}>
                            <button
                              type="button"
                              className="fc-btn fc-btn-secondary fc-btn-sm"
                              onClick={() => {
                                const nextPw = window.prompt(
                                  `为用户「${u.username}」设置新密码（至少 8 位）：`,
                                )
                                if (!nextPw || nextPw.length < 8) return
                                void api
                                  .authAdminUpdateUser(u.id, { password: nextPw })
                                  .then(() => setNotice(`已重置 ${u.username} 的密码`))
                                  .catch((err) =>
                                    setError(err instanceof ApiError ? err.message : '重置密码失败'),
                                  )
                              }}
                            >
                              重置密码
                            </button>
                            <button
                              type="button"
                              className="fc-btn fc-btn-secondary fc-btn-sm"
                              onClick={() =>
                                void api
                                  .authAdminUpdateUser(u.id, { isSuperuser: !u.isSuperuser })
                                  .then(loadAdminUsers)
                                  .catch((err) =>
                                    setError(err instanceof ApiError ? err.message : '变更权限失败'),
                                  )
                              }
                            >
                              {u.isSuperuser ? '取消超管' : '设为超管'}
                            </button>
                          </div>
                        )}
                      </div>
                    ))}
                  </div>
                  {pagedAdminUsers.totalPages > 1 && (
                    <PaginationBar
                      compact
                      page={pagedAdminUsers.safePage}
                      totalPages={pagedAdminUsers.totalPages}
                      totalItems={pagedAdminUsers.total}
                      rangeStart={pagedAdminUsers.rangeStart}
                      rangeEnd={pagedAdminUsers.rangeEnd}
                      onPageChange={setAdminPage}
                    />
                  )}
                </>
              )}
            </section>
          </div>
        )}
      </div>
    </>
  )
}
