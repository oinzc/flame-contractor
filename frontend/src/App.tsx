import { lazy, Suspense, useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { flushSync } from 'react-dom'
import packageMeta from '../package.json'
import { api, ApiError, getToken, onUnauthorized, setApiRuntime, setToken } from './api.ts'
import {
  FLAME_SWEEP_COLORS,
  canTriggerLoginSweep,
} from './components/liquid-glass/policy.ts'
import { getGlassEngine } from './components/liquid-glass/engine.ts'
import { GlassButton } from './components/liquid-glass/glass-button.tsx'
import { useGlassToast } from './components/liquid-glass/glass-toast.tsx'
import type * as SweepModule from './components/liquid-glass/glass-sweep.ts'
import { loadDesktopBootstrap, subscribeDesktopEvents, type DesktopBootstrap } from './lib/desktop.ts'
import {
  FEEDBACK_SYNC_THROTTLE_MS,
  FEEDBACK_THREADS_SYNC_EVENT,
  applyFeedbackSyncSummaries,
  countUnreadFeedbackThreads,
  getConfiguredFeedbackEndpoint,
  getLastFeedbackSyncAttemptAt,
  loadLocalFeedbackThreads,
  recordFeedbackSyncAttemptAt,
  syncFeedbackThreads,
} from './lib/feedback.ts'
import { formatProjectVersion } from './lib/links.ts'
import { Sidebar } from './components/shell/Sidebar.tsx'
import { FeedbackIcon, MenuIcon } from './components/ui/Icons.tsx'
import { LoginView } from './components/views/LoginView.tsx'
import { TargetsWorkspaceView } from './components/views/TargetsWorkspaceView.tsx'
import { useAppUpdate } from './hooks/useAppUpdate.ts'
import { useBackgroundTasks } from './hooks/useBackgroundTasks.ts'
import { useThemePreference } from './hooks/useThemePreference.ts'
import {
  resolvePreferredAccountId,
  useWorkspaceUrlState,
} from './hooks/useWorkspaceUrlState.ts'
import { dateInAccountTimezone } from './lib/date.ts'
import { collectAccountReviewItems, deriveTargetDayMap } from './lib/workspace.ts'
import { ErrorBoundary } from './components/ui/ErrorBoundary.tsx'
import {
  createRequestSequence, createWorkspaceSnapshot, getAccountJobs,
  getWorkspacePollIntervals, mergeWorkspaceSnapshot, type WorkspaceSnapshot,
} from './lib/workspaceRefresh.ts'
import type { DrawerState, User } from './types.ts'

const AccountManageDrawer = lazy(() => import('./components/drawers/AccountManageDrawer.tsx').then((module) => ({ default: module.AccountManageDrawer })))
const AppUpdateDrawer = lazy(() => import('./components/drawers/AppUpdateDrawer.tsx').then((module) => ({ default: module.AppUpdateDrawer })))
const CreateEntityDrawer = lazy(() => import('./components/drawers/CreateEntityDrawer.tsx').then((module) => ({ default: module.CreateEntityDrawer })))
const DryRunDrawer = lazy(() => import('./components/drawers/DryRunDrawer.tsx').then((module) => ({ default: module.DryRunDrawer })))
const JobDetailDrawer = lazy(() => import('./components/drawers/JobDetailDrawer.tsx').then((module) => ({ default: module.JobDetailDrawer })))
const JobsCleanupDrawer = lazy(() => import('./components/drawers/JobsCleanupDrawer.tsx').then((module) => ({ default: module.JobsCleanupDrawer })))
const ScanReconcileDrawer = lazy(() => import('./components/drawers/ScanReconcileDrawer.tsx').then((module) => ({ default: module.ScanReconcileDrawer })))
const SendAccountDrawer = lazy(() => import('./components/drawers/SendAccountDrawer.tsx').then((module) => ({ default: module.SendAccountDrawer })))
const TargetDetailDrawer = lazy(() => import('./components/drawers/TargetDetailDrawer.tsx').then((module) => ({ default: module.TargetDetailDrawer })))
const TemplateEditorDrawer = lazy(() => import('./components/drawers/TemplateEditorDrawer.tsx').then((module) => ({ default: module.TemplateEditorDrawer })))
const FeedbackModal = lazy(() => import('./components/shell/FeedbackModal.tsx').then((module) => ({ default: module.FeedbackModal })))
const JobsStatsView = lazy(() => import('./components/views/JobsStatsView.tsx').then((module) => ({ default: module.JobsStatsView })))
const SettingsView = lazy(() => import('./components/views/SettingsView.tsx').then((module) => ({ default: module.SettingsView })))
const TemplatesView = lazy(() => import('./components/views/TemplatesView.tsx').then((module) => ({ default: module.TemplatesView })))

function waitForDesktopRetry(signal: AbortSignal): Promise<void> {
  return new Promise((resolve) => {
    if (signal.aborted) {
      resolve()
      return
    }
    const timer = window.setTimeout(finish, 400)
    function finish() {
      window.clearTimeout(timer)
      signal.removeEventListener('abort', finish)
      resolve()
    }
    signal.addEventListener('abort', finish, { once: true })
  })
}

async function preloadWorkspaceSnapshot(): Promise<WorkspaceSnapshot | null> {
  try {
    const accountsRequest = api.accounts({ timeoutMs: 2_500 })
    const jobsRequest = accountsRequest.then(async (nextAccounts) => {
      const accountId = resolvePreferredAccountId(nextAccounts)
      if (!accountId) return { accountId: '', pages: null }
      const pages = await Promise.all([
        api.listJobs({ accountId, limit: 100 }, { timeoutMs: 2_500 }),
        api.listJobs({ accountId, status: 'unknown_requires_review', limit: 100 }, { timeoutMs: 2_500 }),
      ])
      return { accountId, pages }
    })
    const schedulerRequest = api.schedulerStatus({ timeoutMs: 2_500 }).catch(() => undefined)
    const [accounts, targets, templates, { accountId, pages }, schedulerStatus] = await Promise.all([
      accountsRequest,
      api.targets({ timeoutMs: 2_500 }),
      api.templates({ timeoutMs: 2_500 }),
      jobsRequest,
      schedulerRequest,
    ])
    return mergeWorkspaceSnapshot(createWorkspaceSnapshot(), {
      accounts,
      targets,
      templates,
      schedulerStatus,
      jobsAccountId: accountId,
      accountJobs: pages?.[0].items ?? [],
      unresolvedReviewJobs: pages?.[1].items ?? [],
    })
  } catch {
    return null
  }
}

export default function App() {
  const [currentUser, setCurrentUser] = useState<User | null>(null)
  const [preloadedSnapshot, setPreloadedSnapshot] = useState<WorkspaceSnapshot | null>(null)
  const [authInitializing, setAuthInitializing] = useState(true)
  const [desktopBootstrap, setDesktopBootstrap] = useState<DesktopBootstrap | null>(null)
  const [bootError, setBootError] = useState<string | null>(null)
  const authRequest = useRef<AbortController | null>(null)
  const currentUserRef = useRef<User | null>(null)
  const theme = useThemePreference()

  useLayoutEffect(() => {
    currentUserRef.current = currentUser
  }, [currentUser])

  const checkAuth = useCallback(async () => {
    authRequest.current?.abort()
    const controller = new AbortController()
    authRequest.current = controller
    const { signal } = controller
    const cancelled = () => signal.aborted
    setAuthInitializing(true)
    setBootError(null)
    try {
      const desktop = await loadDesktopBootstrap()
      if (cancelled()) return
      if (desktop?.desktopMode && desktop.desktopToken) {
        setDesktopBootstrap(desktop)
        setApiRuntime({ apiBaseUrl: desktop.apiBaseUrl, desktopToken: desktop.desktopToken })
        let lastErr: unknown = null
        for (let attempt = 0; attempt < 25 && !cancelled(); attempt += 1) {
          if (attempt > 0) {
            const refreshed = await loadDesktopBootstrap().catch(() => null)
            if (cancelled()) return
            if (refreshed?.desktopMode && refreshed.desktopToken) {
              setDesktopBootstrap(refreshed)
              setApiRuntime({ apiBaseUrl: refreshed.apiBaseUrl, desktopToken: refreshed.desktopToken })
            }
          }
          try {
            const user = await api.authMe({ signal, timeoutMs: 2_000 })
            if (!cancelled()) setCurrentUser(user)
            return
          } catch (err) {
            lastErr = err
            if (attempt < 24) await waitForDesktopRetry(signal)
          }
        }
        if (cancelled()) return
        setCurrentUser(null)
        setBootError(
          lastErr instanceof ApiError
            ? `连接本机引擎失败：${lastErr.message}`
            : '本机续火引擎尚未就绪，请重试或查看数据目录日志。',
        )
        return
      }
      if (!getToken()) {
        setCurrentUser(null)
        return
      }
      try {
        const user = await api.authMe({ signal })
        if (!cancelled()) setCurrentUser(user)
      } catch (err) {
        if (cancelled()) return
        if (err instanceof ApiError && err.status === 401) setToken(null)
        setCurrentUser(null)
      }
    } catch (err) {
      if (cancelled()) return
      setCurrentUser(null)
      setBootError(err instanceof Error ? err.message : '初始化本机控制面失败')
    } finally {
      if (!cancelled()) setAuthInitializing(false)
    }
  }, [])

  useEffect(() => {
    void checkAuth()
    return () => authRequest.current?.abort()
  }, [checkAuth])

  useEffect(() => {
    return subscribeDesktopEvents((evt) => {
      if (evt.type === 'backend-reconnected' && evt.payload?.apiBaseUrl) {
        setApiRuntime({
          apiBaseUrl: evt.payload.apiBaseUrl,
          desktopToken: evt.payload.desktopToken,
        })
        setDesktopBootstrap((previous) =>
          previous ? { ...previous, ...evt.payload } : previous,
        )
        if (!currentUserRef.current) {
          void checkAuth()
        }
      }
    })
  }, [checkAuth])

  const resetSession = useCallback(() => {
    authRequest.current?.abort()
    setToken(null)
    setCurrentUser(null)
    setPreloadedSnapshot(null)
    setAuthInitializing(false)
  }, [])

  useLayoutEffect(() => {
    if (currentUser) return onUnauthorized(resetSession)
  }, [currentUser, resetSession])

  const handleLogout = useCallback(() => {
    void api.authLogout().catch(() => { /* 本地会话立即失效 */ })
    resetSession()
  }, [resetSession])

  const handleDesktopReconnect = useCallback((payload: { apiBaseUrl: string; desktopToken: string }) => {
    setDesktopBootstrap((previous) => previous ? { ...previous, ...payload } : previous)
  }, [])

  const handleAuthed = useCallback(
    (
      user?: User,
      sourceElement?: HTMLElement | null,
      loadedSweep?: typeof SweepModule | null,
    ) => {
      if (!user) {
        void checkAuth()
        return
      }
      let nextSnapshot: WorkspaceSnapshot | null = null
      const commitUser = () => {
        if (nextSnapshot) setPreloadedSnapshot(nextSnapshot)
        setCurrentUser(user)
        setAuthInitializing(false)
        setBootError(null)
      }
      const reducedMotion =
        typeof window !== 'undefined' &&
        typeof window.matchMedia === 'function' &&
        window.matchMedia('(prefers-reduced-motion: reduce)').matches
      const supportsViewTransitions =
        typeof document !== 'undefined' &&
        typeof document.startViewTransition === 'function'
      const shouldSweep = canTriggerLoginSweep({
        webgl2Supported: Boolean(getGlassEngine()),
        reducedMotion,
        supportsViewTransitions,
        documentHidden: typeof document !== 'undefined' ? document.hidden : true,
        hasSourceElement: Boolean(sourceElement && sourceElement.isConnected),
      })

      if (shouldSweep && sourceElement) {
        let committed = false
        let fallbackTimer = 0
        const commitNow = (sync: boolean) => {
          if (committed) return
          committed = true
          window.clearTimeout(fallbackTimer)
          if (sync) {
            flushSync(commitUser)
          } else {
            commitUser()
          }
        }
        const preloadWork = Promise.race([
          preloadWorkspaceSnapshot().then((snap) => {
            nextSnapshot = snap
          }),
          new Promise<void>((resolve) => window.setTimeout(resolve, 450)),
        ])
        const runSweep = (mod: typeof SweepModule) => {
          try {
            const played = mod.sweepPage({
              ...mod.sweepFrom(sourceElement, 'center'),
              from: 'center',
              colors: FLAME_SWEEP_COLORS,
              tune: {
                wave: {
                  anticipation: 0.14,
                  travel: 1.35,
                  rimFade: 1.3,
                  hairlineLinger: 0.45,
                  aberration: 0.65,
                  strength: 0.82,
                  rimStrength: 0.72,
                },
              },
              work: preloadWork,
              change: () => commitNow(true),
            })
            if (played) return
          } catch {
            // Graceful fallback so login is never blocked.
          }
          void preloadWork.finally(() => commitNow(false))
        }
        fallbackTimer = window.setTimeout(() => commitNow(false), 1800)
        if (loadedSweep) {
          runSweep(loadedSweep)
        } else {
          void import('./components/liquid-glass/glass-sweep.ts')
            .then(runSweep)
            .catch(() => commitNow(false))
        }
        return
      }

      commitUser()
    },
    [checkAuth],
  )

  if (authInitializing) {
    return (
      <main className="fc-auth-shell">
        <div className="fc-hint">
          {desktopBootstrap ? '正在启动本机续火引擎…' : '正在连接本机控制面…'}
        </div>
      </main>
    )
  }

  if (bootError) {
    return (
      <main className="fc-auth-shell">
        <div className="fc-card" style={{ maxWidth: 420, width: '100%' }}>
          <h2 style={{ fontSize: 16, fontWeight: 600 }}>无法连接本机引擎</h2>
          <p className="fc-hint">{bootError}</p>
          <div style={{ display: 'flex', justifyContent: 'flex-end', marginTop: 8 }}>
            <GlassButton
              type="button"
              material="tinted"
              className="fc-btn fc-btn-primary fc-btn-sm"
              onClick={() => void checkAuth()}
            >
              重新连接
            </GlassButton>
          </div>
        </div>
      </main>
    )
  }

  if (!currentUser) {
    return (
      <LoginView
        themePreference={theme.preference}
        onChangeTheme={theme.setPreference}
        onAuthed={handleAuthed}
      />
    )
  }

  return (
    <AuthenticatedWorkspace
      key={currentUser.id}
      currentUser={currentUser}
      initialSnapshot={preloadedSnapshot}
      desktopBootstrap={desktopBootstrap}
      theme={theme}
      onLogout={handleLogout}
      onDesktopReconnect={handleDesktopReconnect}
    />
  )
}

interface AuthenticatedWorkspaceProps {
  currentUser: User
  initialSnapshot: WorkspaceSnapshot | null
  desktopBootstrap: DesktopBootstrap | null
  theme: ReturnType<typeof useThemePreference>
  onLogout: () => void
  onDesktopReconnect: (payload: { apiBaseUrl: string; desktopToken: string }) => void
}

function AuthenticatedWorkspace({
  currentUser,
  initialSnapshot,
  desktopBootstrap,
  theme: { preference: themePreference, resolvedTheme, setPreference: setThemePreference },
  onLogout,
  onDesktopReconnect,
}: AuthenticatedWorkspaceProps) {
  const toast = useGlassToast()
  const [snapshot, setSnapshot] = useState(() => initialSnapshot ?? createWorkspaceSnapshot())
  const { accounts, targets, templates, schedulerStatus, refreshRevision } = snapshot
  const [globalError, setGlobalError] = useState<string | null>(null)
  const [mobileNavOpen, setMobileNavOpen] = useState(false)
  const [feedbackModalOpen, setFeedbackModalOpen] = useState(false)
  const [unreadFeedbackCount, setUnreadFeedbackCount] = useState(() =>
    countUnreadFeedbackThreads(loadLocalFeedbackThreads()),
  )
  const handleOpenFeedbackModal = useCallback(() => setFeedbackModalOpen(true), [])
  const handleCloseFeedbackModal = useCallback(() => setFeedbackModalOpen(false), [])

  useEffect(() => {
    const syncUnreadCount = () => {
      setUnreadFeedbackCount(countUnreadFeedbackThreads(loadLocalFeedbackThreads()))
    }
    window.addEventListener(FEEDBACK_THREADS_SYNC_EVENT, syncUnreadCount)
    return () => window.removeEventListener(FEEDBACK_THREADS_SYNC_EVENT, syncUnreadCount)
  }, [])

  useEffect(() => {
    const endpoint = getConfiguredFeedbackEndpoint()
    if (!endpoint) return undefined

    let disposed = false
    const syncIfDue = async () => {
      const threads = loadLocalFeedbackThreads()
      if (!threads.some((t) => Boolean(t.threadToken))) return
      const lastAttempt = getLastFeedbackSyncAttemptAt()
      if (lastAttempt > 0 && Date.now() - lastAttempt < FEEDBACK_SYNC_THROTTLE_MS) return
      recordFeedbackSyncAttemptAt(Date.now())
      const outcome = await syncFeedbackThreads(threads, { endpoint })
      if (!disposed && outcome.ok) {
        const updated = applyFeedbackSyncSummaries(outcome.items, Date.now())
        setUnreadFeedbackCount(countUnreadFeedbackThreads(updated))
      }
    }

    void syncIfDue()
    const onFocus = () => void syncIfDue()
    window.addEventListener('focus', onFocus)
    return () => {
      disposed = true
      window.removeEventListener('focus', onFocus)
    }
  }, [])

  const isDesktop = Boolean(desktopBootstrap?.desktopMode)
  const appVersionLabel = formatProjectVersion(desktopBootstrap?.version ?? packageMeta.version)

  const {
    selectedAccountId,
    setSelectedAccountId,
    view,
    setView,
    drawer,
    setDrawer,
    closeDrawer,
  } = useWorkspaceUrlState(accounts, snapshot.jobsAccountId !== null)

  const selectedAccount = useMemo(
    () => accounts.find((account) => account.id === selectedAccountId) ?? accounts[0] ?? null,
    [accounts, selectedAccountId],
  )
  const activeAccountId = selectedAccount?.id ?? ''
  const { accountJobs, unresolvedReviewJobs } = getAccountJobs(snapshot, activeAccountId)
  const requestSeqRef = useRef(createRequestSequence())
  const activeRef = useRef(false)
  const selectionRef = useRef({ requested: selectedAccountId, active: activeAccountId })
  const drawerRef = useRef(drawer)
  const lastActivityRef = useRef<number | null>(null)
  const lastRefreshRef = useRef({ workspace: 0, scheduler: 0, foreground: 0 })
  const wakePollRef = useRef<() => void>(() => {})

  useLayoutEffect(() => {
    activeRef.current = true
    return () => {
      activeRef.current = false
      requestSeqRef.current.cancel()
    }
  }, [])

  useLayoutEffect(() => {
    selectionRef.current = { requested: selectedAccountId, active: activeAccountId }
    drawerRef.current = drawer
  }, [selectedAccountId, activeAccountId, drawer])

  const markActivity = useCallback(() => {
    lastActivityRef.current = Date.now()
    wakePollRef.current()
  }, [])

  const loadData = useCallback(async (
    scope: 'full' | 'incremental' | 'scheduler',
    invalidateJobs = false,
  ) => {
    if (!activeRef.current) return
    const request = requestSeqRef.current.start()
    const options = { signal: request.signal }
    const now = Date.now()
    lastRefreshRef.current.scheduler = now
    if (scope === 'full') lastRefreshRef.current.workspace = now
    if (scope !== 'scheduler') lastRefreshRef.current.foreground = now

    try {
      const scheduler = api.schedulerStatus(options)
      if (scope === 'scheduler') {
        const next = await scheduler
        if (request.isCurrent()) {
          setSnapshot((previous) => mergeWorkspaceSnapshot(previous, { schedulerStatus: next }))
        }
        return
      }

      const fetchJobs = (accountId: string) => accountId
        ? Promise.all([
            api.listJobs({ accountId, limit: 100 }, options),
            api.listJobs({ accountId, status: 'unknown_requires_review', limit: 100 }, options),
          ])
        : Promise.resolve(null)
      const schedulerSnapshot = scheduler.catch((err: unknown) => {
        if (err instanceof ApiError && err.status === 401) throw err
        return undefined
      })
      let patch
      if (scope === 'full') {
        const accountsRequest = api.accounts(options)
        const accountSelection = selectionRef.current
        const jobs = accountsRequest.then(async (nextAccounts) => {
          const accountId = nextAccounts.find((account) => account.id === accountSelection.requested)?.id
            ?? nextAccounts[0]?.id ?? ''
          return { accountId, pages: await fetchJobs(accountId) }
        })
        const [nextAccounts, nextTargets, nextTemplates, { accountId, pages }, nextScheduler] =
          await Promise.all([accountsRequest, api.targets(options), api.templates(options), jobs, schedulerSnapshot])
        patch = {
          accounts: nextAccounts,
          targets: nextTargets,
          templates: nextTemplates,
          schedulerStatus: nextScheduler,
          jobsAccountId: accountId,
          accountJobs: pages?.[0].items ?? [],
          unresolvedReviewJobs: pages?.[1].items ?? [],
        }
      } else {
        const accountId = selectionRef.current.active
        const [pages, nextScheduler] = await Promise.all([fetchJobs(accountId), schedulerSnapshot])
        patch = {
          schedulerStatus: nextScheduler,
          jobsAccountId: accountId,
          accountJobs: pages?.[0].items ?? [],
          unresolvedReviewJobs: pages?.[1].items ?? [],
        }
      }

      if (request.isCurrent()) {
        setSnapshot((previous) => mergeWorkspaceSnapshot(previous, patch, invalidateJobs))
        setGlobalError(null)
      }
    } catch (err) {
      if (request.isCurrent()) {
        requestSeqRef.current.cancel()
        if (scope !== 'scheduler' && !(err instanceof ApiError && err.status === 401)) {
          setGlobalError(err instanceof Error ? err.message : '同步本机控制台状态失败')
        }
      }
    } finally {
      request.finish()
    }
  }, [])

  const refresh = useCallback(async () => {
    if (!activeRef.current) return
    markActivity()
    await loadData('full', true)
  }, [loadData, markActivity])

  // Schedule the initial load after the StrictMode setup/cleanup probe.
  useEffect(() => {
    let cancelled = false
    queueMicrotask(() => {
      if (!cancelled) void loadData('full')
    })
    return () => { cancelled = true }
  }, [loadData])

  const changeAccount = useCallback((id: string) => {
    if (id !== selectionRef.current.active) {
      requestSeqRef.current.cancel()
      setSnapshot((previous) => mergeWorkspaceSnapshot(previous, {
        jobsAccountId: null, accountJobs: [], unresolvedReviewJobs: [],
      }))
      markActivity()
    }
    setSelectedAccountId(id)
  }, [markActivity, setSelectedAccountId])

  useEffect(() => {
    if (activeAccountId && snapshot.jobsAccountId !== activeAccountId && !requestSeqRef.current.pending) {
      void loadData('incremental')
    }
  }, [activeAccountId, loadData, snapshot.jobsAccountId])

  const handleOpenUpdateDrawer = useCallback(() => {
    markActivity()
    setDrawer({ kind: 'app-update' })
  }, [markActivity, setDrawer])

  const handleBackendReconnected = useCallback(
    (payload: { apiBaseUrl: string; desktopToken: string }) => {
      onDesktopReconnect(payload)
      void refresh()
    },
    [onDesktopReconnect, refresh],
  )

  const appUpdate = useAppUpdate({
    authenticated: Boolean(currentUser),
    canManageWebSettings: Boolean(currentUser?.isSuperuser),
    desktopBootstrap,
    onOpenDrawer: handleOpenUpdateDrawer,
    onBackendReconnected: handleBackendReconnected,
  })

  const postUpgradeVersion = appUpdate.postUpgradeNoticeVersion
  const dismissPostUpgradeNotice = appUpdate.dismissPostUpgradeNotice

  useEffect(() => {
    if (!postUpgradeVersion) {
      toast.dismissByKey('post-upgrade-notice')
      return
    }
    const versionLabel = formatProjectVersion(postUpgradeVersion)
    toast.push({
      dedupeKey: 'post-upgrade-notice',
      tone: 'ok',
      message: `已安全升级至 ${versionLabel}，内置后台服务已就绪。`,
      durationMs: 6000,
      action: {
        label: '查看更新日志',
        onClick: handleOpenUpdateDrawer,
      },
      onDismiss: () => {
        void dismissPostUpgradeNotice().catch(() => setGlobalError('关闭升级提示失败'))
      },
    })
  }, [dismissPostUpgradeNotice, handleOpenUpdateDrawer, postUpgradeVersion, toast])

  useEffect(() => {
    if (!globalError) {
      toast.dismissByKey('global-error')
      return
    }
    toast.push({
      dedupeKey: 'global-error',
      tone: 'error',
      message: globalError,
      durationMs: 6500,
      onDismiss: () => setGlobalError(null),
    })
  }, [globalError, toast])

  const tasks = useBackgroundTasks({
    accounts,
    targets,
    schedulerStatus,
    onDataChanged: refresh,
  })

  const running = Boolean(
    schedulerStatus?.runningAccounts.length ||
    schedulerStatus?.autoScans.some((scan) => scan.status === 'running') ||
    tasks.scanTask?.status === 'running' ||
    tasks.autoScanTask?.status === 'running' ||
    tasks.identityTask?.status === 'running' ||
    tasks.sendTask?.status === 'running',
  )

  useEffect(() => {
    let timer: number | undefined
    let disposed = false
    const canPoll = () => !disposed && !document.hidden
    const deadlines = () => {
      const intervals = getWorkspacePollIntervals(running, lastActivityRef.current, Date.now())
      const last = lastRefreshRef.current
      return {
        full: last.workspace + intervals.workspace,
        scheduler: last.scheduler + intervals.scheduler,
      }
    }

    function schedule() {
      window.clearTimeout(timer)
      if (!canPoll()) return
      const due = deadlines()
      const delay = Math.max(0, Math.min(due.full, due.scheduler) - Date.now())
      timer = window.setTimeout(tick, requestSeqRef.current.pending ? Math.max(delay, 1_000) : delay)
    }

    async function tick() {
      if (!canPoll()) return
      if (!requestSeqRef.current.pending) {
        const now = Date.now()
        const due = deadlines()
        if (due.full <= now) await loadData('full')
        else if (due.scheduler <= now) await loadData('scheduler')
      }
      schedule()
    }

    function resume(force: boolean) {
      if (!canPoll()) return
      if (!requestSeqRef.current.pending &&
          (force || Date.now() - lastRefreshRef.current.foreground > 5_000)) {
        const loaded = lastRefreshRef.current.workspace > 0 && selectionRef.current.active
        void loadData(loaded ? 'incremental' : 'full').then(schedule)
      }
      schedule()
    }

    const onVisibility = () => {
      if (document.hidden) window.clearTimeout(timer)
      else resume(false)
    }
    const onOnline = () => resume(true)

    wakePollRef.current = schedule
    document.addEventListener('visibilitychange', onVisibility)
    window.addEventListener('online', onOnline)
    schedule()
    return () => {
      disposed = true
      window.clearTimeout(timer)
      document.removeEventListener('visibilitychange', onVisibility)
      window.removeEventListener('online', onOnline)
    }
  }, [loadData, running])

  const openDrawer = useCallback((next: DrawerState) => {
    markActivity()
    setDrawer(next)
  }, [markActivity, setDrawer])

  const accountTargets = useMemo(
    () =>
      selectedAccount
        ? targets.filter((t) => t.accountId === selectedAccount.id && t.deletedAt === null)
        : [],
    [selectedAccount, targets],
  )

  const todayBusinessDate = dateInAccountTimezone(
    new Date(),
    selectedAccount?.timezone ?? 'Asia/Shanghai',
  )

  const dayMap = useMemo(
    () =>
      deriveTargetDayMap(
        accountTargets,
        accountJobs,
        unresolvedReviewJobs,
        todayBusinessDate,
      ),
    [accountJobs, accountTargets, todayBusinessDate, unresolvedReviewJobs],
  )

  const attentionItems = useMemo(
    () =>
      collectAccountReviewItems(
        selectedAccount,
        accountTargets,
        unresolvedReviewJobs,
        todayBusinessDate,
      ),
    [accountTargets, selectedAccount, todayBusinessDate, unresolvedReviewJobs],
  )

  const todaySchedule = useMemo(
    () =>
      selectedAccount
        ? (schedulerStatus?.todaySchedules.find(
            (s) => s.accountId === selectedAccount.id,
          ) ?? null)
        : null,
    [schedulerStatus?.todaySchedules, selectedAccount],
  )

  const activeTargetForDrawer = useMemo(
    () =>
      drawer.kind === 'target-detail'
        ? (accountTargets.find((t) => t.id === drawer.targetId) ?? null)
        : null,
    [accountTargets, drawer],
  )

  return (
    <div className="fc-app">
      {/* Mobile Header (< 768px) */}
      <div className="fc-mobile-topbar">
        <button
          type="button"
          className="fc-btn fc-btn-secondary fc-btn-icon"
          aria-label="打开导航菜单"
          onClick={() => setMobileNavOpen(true)}
        >
          <MenuIcon />
        </button>
        <div style={{ fontWeight: 600, fontSize: 14, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
          {selectedAccount ? selectedAccount.displayName : 'Flame Contractor'}
        </div>
        <button
          type="button"
          className="fc-btn fc-btn-secondary fc-btn-icon fc-mobile-fb-btn"
          aria-label={
            unreadFeedbackCount > 0
              ? `问题反馈与建议，有 ${unreadFeedbackCount} 条新回复`
              : '问题反馈与建议'
          }
          title="问题反馈与建议"
          onClick={handleOpenFeedbackModal}
        >
          <FeedbackIcon width={16} height={16} />
          {unreadFeedbackCount > 0 && (
            <span className="fc-mobile-fb-badge">
              {unreadFeedbackCount > 99 ? '99+' : unreadFeedbackCount}
            </span>
          )}
        </button>
      </div>

      <div className="fc-workspace">
        <Sidebar
          accounts={accounts}
          selectedAccountId={selectedAccount?.id ?? ''}
          view={view}
          enabledTargetsCount={accountTargets.filter((t) => t.enabled).length}
          attentionCount={attentionItems.length}
          templatesCount={templates.length}
          mobileOpen={mobileNavOpen}
          themePreference={themePreference}
          tasks={tasks}
          onCloseMobile={() => setMobileNavOpen(false)}
          onSelectAccount={(id) => {
            changeAccount(id)
            if (view === 'templates' || view === 'settings') {
              setView('targets')
            }
          }}
          onSelectView={setView}
          onChangeTheme={setThemePreference}
          onCreateAccount={() => openDrawer({ kind: 'create-account' })}
          onInspectScan={() => {
            setView('targets')
            openDrawer({ kind: 'scan-reconcile' })
          }}
          onOpenFeedback={handleOpenFeedbackModal}
          onOpenUpdate={handleOpenUpdateDrawer}
          appVersionLabel={appVersionLabel}
          updateAvailableVersion={
            appUpdate.hasUnignoredUpdate && appUpdate.targetVersion
              ? formatProjectVersion(appUpdate.targetVersion)
              : null
          }
          unreadFeedbackCount={unreadFeedbackCount}
        />

        <main className="fc-main">
          <ErrorBoundary key={view}>
            <Suspense fallback={<div className="fc-hint" role="status">正在加载页面…</div>}>
              {view === 'targets' && (
                <TargetsWorkspaceView
                  account={selectedAccount}
                  targets={targets}
                  templates={templates}
                  dayMap={dayMap}
                  attentionItems={attentionItems}
                  todaySchedule={todaySchedule}
                  browserRuntime={schedulerStatus?.browserRuntime ?? null}
                  drawer={drawer}
                  onOpenDrawer={openDrawer}
                  onChanged={refresh}
                />
              )}

              {view === 'jobs' && (
                <JobsStatsView
                  accounts={accounts}
                  selectedAccount={selectedAccount}
                  targets={targets}
                  templates={templates}
                  selectedJobId={drawer.kind === 'job-detail' ? drawer.jobId : null}
                  refreshRevision={refreshRevision}
                  onInspectJob={(jobId) => setDrawer({ kind: 'job-detail', jobId })}
                  onOpenCleanup={(defaultScope) => setDrawer({ kind: 'jobs-cleanup', defaultScope })}
                  onJobDeleted={(jobId) => {
                    if (drawer.kind === 'job-detail' && drawer.jobId === jobId) {
                      closeDrawer()
                    }
                  }}
                  onChanged={refresh}
                />
              )}

              {view === 'templates' && (
                <TemplatesView
                  templates={templates}
                  drawer={drawer}
                  onOpenDrawer={openDrawer}
                  onChanged={refresh}
                />
              )}

              {view === 'settings' && (
                <SettingsView
                  user={currentUser}
                  accounts={accounts}
                  schedulerStatus={schedulerStatus}
                  desktopBootstrap={desktopBootstrap}
                  themePreference={themePreference}
                  resolvedTheme={resolvedTheme}
                  unreadFeedbackCount={unreadFeedbackCount}
                  appUpdate={appUpdate}
                  onOpenUpdateDrawer={handleOpenUpdateDrawer}
                  onChangeTheme={setThemePreference}
                  onChanged={refresh}
                  onLogout={onLogout}
                />
              )}
            </Suspense>
          </ErrorBoundary>
        </main>

        <ErrorBoundary key={drawer.kind} onDismiss={closeDrawer}>
          <Suspense fallback={null}>
            {/* Unified Right Context Drawer */}
            {selectedAccount && drawer.kind === 'target-detail' && (
              <TargetDetailDrawer
                open
                account={selectedAccount}
                target={activeTargetForDrawer}
                templates={templates}
                daySummary={activeTargetForDrawer ? dayMap.get(activeTargetForDrawer.id) : undefined}
                accountJobs={accountJobs}
                unresolvedReviewJobs={unresolvedReviewJobs}
                jobsReady={snapshot.jobsAccountId === selectedAccount.id}
                activeTab={drawer.tab}
                tasks={tasks}
                onTabChange={(tab) =>
                  setDrawer({ kind: 'target-detail', targetId: drawer.targetId, tab })
                }
                onInspectJob={(jobId) => setDrawer({ kind: 'job-detail', jobId })}
                onClose={closeDrawer}
                onChanged={refresh}
              />
            )}

            {drawer.kind === 'job-detail' && (
              <JobDetailDrawer
                open
                jobId={drawer.jobId}
                externalJobSnapshot={
                  unresolvedReviewJobs.find((job) => job.id === drawer.jobId) ??
                  accountJobs.find((job) => job.id === drawer.jobId) ?? null
                }
                accounts={accounts}
                targets={targets}
                templates={templates}
                onClose={closeDrawer}
                onChanged={refresh}
              />
            )}

            {drawer.kind === 'jobs-cleanup' && (
              <JobsCleanupDrawer
                open
                accounts={accounts}
                selectedAccount={selectedAccount}
                defaultScope={drawer.defaultScope ?? (selectedAccount ? 'current' : 'all')}
                onClose={closeDrawer}
                onCleaned={async (summary) => {
                  toast.push({ tone: 'ok', message: summary })
                  await refresh()
                }}
              />
            )}

            {drawer.kind === 'send-account' && (
              <SendAccountDrawer
                open
                account={selectedAccount}
                targets={targets}
                dayMap={dayMap}
                tasks={tasks}
                onClose={closeDrawer}
              />
            )}

            {drawer.kind === 'scan-reconcile' && (
              <ScanReconcileDrawer
                open
                account={selectedAccount}
                targets={targets}
                templates={templates}
                tasks={tasks}
                onClose={closeDrawer}
                onChanged={refresh}
              />
            )}

            {drawer.kind === 'account-manage' && (
              <AccountManageDrawer
                open
                account={selectedAccount}
                onClose={closeDrawer}
                onChanged={refresh}
                onDeleted={refresh}
              />
            )}

            {drawer.kind === 'dry-run' && (
              <DryRunDrawer
                open
                account={selectedAccount}
                canManageSelectors={currentUser.isSuperuser}
                onClose={closeDrawer}
                onChanged={refresh}
              />
            )}

            {(drawer.kind === 'create-account' || drawer.kind === 'create-target') && (
              <CreateEntityDrawer
                mode={drawer.kind}
                selectedAccount={selectedAccount}
                templates={templates}
                onClose={closeDrawer}
                onAccountCreated={async (created) => {
                  const opened = drawerRef.current
                  await refresh()
                  if (!activeRef.current || drawerRef.current !== opened) return
                  changeAccount(created.id)
                  setView('targets')
                  setDrawer({ kind: 'account-manage' })
                }}
                onTargetCreated={refresh}
              />
            )}

            {drawer.kind === 'template-editor' && (
              <TemplateEditorDrawer
                open
                templateId={drawer.templateId}
                templates={templates}
                sampleTargets={accountTargets.length > 0 ? accountTargets : targets.filter((t) => t.deletedAt === null)}
                onClose={closeDrawer}
                onSaved={async (saved) => {
                  const opened = drawerRef.current
                  await refresh()
                  if (!activeRef.current || drawerRef.current !== opened) return
                  setDrawer({ kind: 'template-editor', templateId: saved.id })
                }}
              />
            )}

            {drawer.kind === 'app-update' && (
              <AppUpdateDrawer
                open
                canManageWebSettings={Boolean(currentUser.isSuperuser)}
                update={appUpdate}
                onClose={closeDrawer}
              />
            )}
          </Suspense>
        </ErrorBoundary>
      </div>

      {feedbackModalOpen && (
        <ErrorBoundary onDismiss={handleCloseFeedbackModal}>
          <Suspense fallback={null}>
            <FeedbackModal
              open
              isDesktop={isDesktop}
              appVersionLabel={appVersionLabel}
              browserRuntimeLabel={schedulerStatus?.browserRuntime?.label ?? null}
              unreadFeedbackCount={unreadFeedbackCount}
              onClose={handleCloseFeedbackModal}
            />
          </Suspense>
        </ErrorBoundary>
      )}
    </div>
  )
}
