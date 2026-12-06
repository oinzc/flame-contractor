import { useCallback, useEffect, useMemo, useState } from 'react'
import packageMeta from '../package.json'
import { api, ApiError, getToken, setApiRuntime, setToken } from './api.ts'
import { loadDesktopBootstrap, type DesktopBootstrap } from './lib/desktop.ts'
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
import { AccountManageDrawer } from './components/drawers/AccountManageDrawer.tsx'
import { AppUpdateDrawer } from './components/drawers/AppUpdateDrawer.tsx'
import { CreateEntityDrawer } from './components/drawers/CreateEntityDrawer.tsx'
import { DryRunDrawer } from './components/drawers/DryRunDrawer.tsx'
import { JobDetailDrawer } from './components/drawers/JobDetailDrawer.tsx'
import { JobsCleanupDrawer } from './components/drawers/JobsCleanupDrawer.tsx'
import { ScanReconcileDrawer } from './components/drawers/ScanReconcileDrawer.tsx'
import { SendAccountDrawer } from './components/drawers/SendAccountDrawer.tsx'
import { TargetDetailDrawer } from './components/drawers/TargetDetailDrawer.tsx'
import { TemplateEditorDrawer } from './components/drawers/TemplateEditorDrawer.tsx'
import { FeedbackModal } from './components/shell/FeedbackModal.tsx'
import { Sidebar } from './components/shell/Sidebar.tsx'
import { CheckIcon, CloseIcon, FeedbackIcon, MenuIcon } from './components/ui/Icons.tsx'
import { JobsStatsView } from './components/views/JobsStatsView.tsx'
import { LoginView } from './components/views/LoginView.tsx'
import { SettingsView } from './components/views/SettingsView.tsx'
import { TargetsWorkspaceView } from './components/views/TargetsWorkspaceView.tsx'
import { TemplatesView } from './components/views/TemplatesView.tsx'
import { useAppUpdate } from './hooks/useAppUpdate.ts'
import { useBackgroundTasks } from './hooks/useBackgroundTasks.ts'
import { useThemePreference } from './hooks/useThemePreference.ts'
import { useWorkspaceUrlState } from './hooks/useWorkspaceUrlState.ts'
import { dateInAccountTimezone } from './lib/date.ts'
import { collectAccountReviewItems, deriveTargetDayMap } from './lib/workspace.ts'
import type {
  Account,
  ContractTarget,
  MessageTemplate,
  SchedulerStatus,
  SendJob,
  User,
} from './types.ts'

export default function App() {
  const [currentUser, setCurrentUser] = useState<User | null>(null)
  const [authInitializing, setAuthInitializing] = useState(true)
  const [desktopBootstrap, setDesktopBootstrap] = useState<DesktopBootstrap | null>(null)
  const [bootError, setBootError] = useState<string | null>(null)

  const [accounts, setAccounts] = useState<Account[]>([])
  const [targets, setTargets] = useState<ContractTarget[]>([])
  const [templates, setTemplates] = useState<MessageTemplate[]>([])
  const [schedulerStatus, setSchedulerStatus] = useState<SchedulerStatus | null>(null)
  const [accountJobs, setAccountJobs] = useState<SendJob[]>([])
  const [unresolvedReviewJobs, setUnresolvedReviewJobs] = useState<SendJob[]>([])
  const [refreshRevision, setRefreshRevision] = useState(0)
  const [globalError, setGlobalError] = useState<string | null>(null)
  const [jobsCleanupNotice, setJobsCleanupNotice] = useState<{ id: number; text: string } | null>(
    null,
  )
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
    preference: themePreference,
    resolvedTheme,
    setPreference: setThemePreference,
  } = useThemePreference()

  const {
    selectedAccountId,
    setSelectedAccountId,
    view,
    setView,
    drawer,
    setDrawer,
    closeDrawer,
  } = useWorkspaceUrlState(accounts, Boolean(currentUser))

  const checkAuth = useCallback(async () => {
    setAuthInitializing(true)
    setBootError(null)
    try {
      const desktop = await loadDesktopBootstrap()
      if (desktop?.desktopMode && desktop.desktopToken) {
        setDesktopBootstrap(desktop)
        setApiRuntime({
          apiBaseUrl: desktop.apiBaseUrl,
          desktopToken: desktop.desktopToken,
        })
        // 桌面版冷启动时 Sidecar 可能仍在执行迁移；最多温和重试 25 次（约 10 秒）。
        let lastErr: unknown = null
        for (let attempt = 0; attempt < 25; attempt += 1) {
          try {
            const user = await api.authMe()
            setCurrentUser(user)
            return
          } catch (err) {
            lastErr = err
            await new Promise((resolve) => window.setTimeout(resolve, 400))
          }
        }
        setCurrentUser(null)
        setBootError(
          lastErr instanceof ApiError
            ? `连接本机引擎失败：${lastErr.message}`
            : '本机续火引擎尚未就绪，请重试或查看数据目录日志。',
        )
        return
      }

      const token = getToken()
      if (!token) {
        setCurrentUser(null)
        return
      }
      try {
        const user = await api.authMe()
        setCurrentUser(user)
      } catch (err) {
        if (err instanceof ApiError && err.status === 401) {
          setToken(null)
        }
        setCurrentUser(null)
      }
    } catch (err) {
      setCurrentUser(null)
      setBootError(err instanceof Error ? err.message : '初始化本机控制面失败')
    } finally {
      setAuthInitializing(false)
    }
  }, [])

  useEffect(() => {
    void checkAuth()
  }, [checkAuth])

  const refresh = useCallback(async () => {
    if (!currentUser) return
    try {
      const [acctList, targetList, templateList, sched] = await Promise.all([
        api.accounts(),
        api.targets(),
        api.templates(),
        api.schedulerStatus().catch(() => null),
      ])
      setAccounts(acctList)
      setTargets(targetList)
      setTemplates(templateList)
      if (sched) setSchedulerStatus(sched)
      setGlobalError(null)

      const activeId =
        acctList.find((a) => a.id === selectedAccountId)?.id ?? acctList[0]?.id ?? ''
      if (activeId) {
        const [recentPage, reviewPage] = await Promise.all([
          api.listJobs({ accountId: activeId, limit: 100 }),
          api.listJobs({
            accountId: activeId,
            status: 'unknown_requires_review',
            limit: 100,
          }),
        ])
        setAccountJobs(recentPage.items)
        setUnresolvedReviewJobs(reviewPage.items)
      } else {
        setAccountJobs([])
        setUnresolvedReviewJobs([])
      }
      setRefreshRevision((n) => n + 1)
    } catch (err) {
      if (err instanceof ApiError && err.status === 401) {
        setToken(null)
        setCurrentUser(null)
        return
      }
      setGlobalError(err instanceof ApiError ? err.message : '同步本机控制台状态失败')
    }
  }, [currentUser, selectedAccountId])

  useEffect(() => {
    if (!currentUser) return
    void refresh()
  }, [currentUser, refresh])

  // 15s foreground workspace refresh
  useEffect(() => {
    if (!currentUser) return undefined
    const timer = window.setInterval(() => {
      if (!document.hidden) void refresh()
    }, 15000)
    return () => window.clearInterval(timer)
  }, [currentUser, refresh])

  // 3s lightweight scheduler status poll when enabled
  useEffect(() => {
    if (!currentUser || !schedulerStatus?.enabled) return undefined
    let cancelled = false
    const timer = window.setInterval(() => {
      if (document.hidden) return
      api
        .schedulerStatus()
        .then((next) => {
          if (!cancelled) setSchedulerStatus(next)
        })
        .catch(() => {
          /* silent background poll */
        })
    }, 3000)
    return () => {
      cancelled = true
      window.clearInterval(timer)
    }
  }, [currentUser, schedulerStatus?.enabled])

  const handleOpenUpdateDrawer = useCallback(() => {
    setDrawer({ kind: 'app-update' })
  }, [setDrawer])

  const handleBackendReconnected = useCallback(
    (payload: { apiBaseUrl: string; desktopToken: string }) => {
      setDesktopBootstrap((prev) =>
        prev
          ? {
              ...prev,
              apiBaseUrl: payload.apiBaseUrl,
              desktopToken: payload.desktopToken,
            }
          : prev,
      )
      setGlobalError(null)
      if (currentUser) {
        void refresh()
      } else {
        void checkAuth()
      }
    },
    [checkAuth, currentUser, refresh],
  )

  const appUpdate = useAppUpdate({
    authenticated: Boolean(currentUser),
    canManageWebSettings: Boolean(currentUser?.isSuperuser),
    desktopBootstrap,
    onOpenDrawer: handleOpenUpdateDrawer,
    onBackendReconnected: handleBackendReconnected,
  })

  const tasks = useBackgroundTasks({
    accounts,
    targets,
    schedulerStatus,
    onDataChanged: refresh,
  })

  const selectedAccount = useMemo(
    () => accounts.find((a) => a.id === selectedAccountId) ?? accounts[0] ?? null,
    [accounts, selectedAccountId],
  )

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

  async function handleLogout() {
    try {
      await api.authLogout()
    } catch {
      /* ignore */
    }
    setToken(null)
    setCurrentUser(null)
  }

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
            <button
              type="button"
              className="fc-btn fc-btn-primary fc-btn-sm"
              onClick={() => void checkAuth()}
            >
              重新连接
            </button>
          </div>
        </div>
      </main>
    )
  }

  if (!currentUser) {
    return (
      <LoginView
        themePreference={themePreference}
        onChangeTheme={setThemePreference}
        onAuthed={() => void checkAuth()}
      />
    )
  }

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
            setSelectedAccountId(id)
            if (view === 'templates' || view === 'settings') {
              setView('targets')
            }
          }}
          onSelectView={setView}
          onChangeTheme={setThemePreference}
          onCreateAccount={() => setDrawer({ kind: 'create-account' })}
          onInspectScan={() => {
            setView('targets')
            setDrawer({ kind: 'scan-reconcile' })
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
          {appUpdate.postUpgradeNoticeVersion && (
            <div className="fc-upgrade-notice-banner" role="status">
              <div className="fc-upgrade-notice-main">
                <CheckIcon width={15} height={15} />
                <span>
                  已安全升级至{' '}
                  <strong>{formatProjectVersion(appUpdate.postUpgradeNoticeVersion)}</strong>
                  ，内置后台服务已就绪。
                </span>
              </div>
              <div className="fc-upgrade-notice-actions">
                <button
                  type="button"
                  className="fc-btn fc-btn-ghost fc-btn-sm"
                  onClick={handleOpenUpdateDrawer}
                >
                  查看更新日志
                </button>
                <button
                  type="button"
                  className="fc-btn fc-btn-ghost fc-btn-icon"
                  aria-label="关闭升级完成提示"
                  onClick={() => void appUpdate.dismissPostUpgradeNotice()}
                >
                  <CloseIcon width={14} height={14} />
                </button>
              </div>
            </div>
          )}

          {globalError && (
            <div className="fc-alert is-error" style={{ margin: '12px 24px 0' }}>
              {globalError}
            </div>
          )}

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
              onOpenDrawer={setDrawer}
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
              externalNotice={jobsCleanupNotice}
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
              onOpenDrawer={setDrawer}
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
              onLogout={() => void handleLogout()}
            />
          )}
        </main>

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

        <JobDetailDrawer
          open={drawer.kind === 'job-detail'}
          jobId={drawer.kind === 'job-detail' ? drawer.jobId : null}
          externalJobSnapshot={
            drawer.kind === 'job-detail'
              ? ([...unresolvedReviewJobs, ...accountJobs].find((j) => j.id === drawer.jobId) ??
                null)
              : null
          }
          accounts={accounts}
          targets={targets}
          templates={templates}
          onClose={closeDrawer}
          onChanged={refresh}
        />

        <JobsCleanupDrawer
          open={drawer.kind === 'jobs-cleanup'}
          accounts={accounts}
          selectedAccount={selectedAccount}
          defaultScope={
            drawer.kind === 'jobs-cleanup'
              ? (drawer.defaultScope ?? (selectedAccount ? 'current' : 'all'))
              : (selectedAccount ? 'current' : 'all')
          }
          onClose={closeDrawer}
          onCleaned={async (summary) => {
            setJobsCleanupNotice({ id: Date.now(), text: summary })
            await refresh()
          }}
        />

        <SendAccountDrawer
          open={drawer.kind === 'send-account'}
          account={selectedAccount}
          targets={targets}
          dayMap={dayMap}
          tasks={tasks}
          onClose={closeDrawer}
        />

        <ScanReconcileDrawer
          open={drawer.kind === 'scan-reconcile'}
          account={selectedAccount}
          targets={targets}
          templates={templates}
          tasks={tasks}
          onClose={closeDrawer}
          onChanged={refresh}
        />

        <AccountManageDrawer
          open={drawer.kind === 'account-manage'}
          account={selectedAccount}
          onClose={closeDrawer}
          onChanged={refresh}
          onDeleted={refresh}
        />

        <DryRunDrawer
          open={drawer.kind === 'dry-run'}
          account={selectedAccount}
          canManageSelectors={currentUser.isSuperuser}
          onClose={closeDrawer}
          onChanged={refresh}
        />

        <CreateEntityDrawer
          mode={
            drawer.kind === 'create-account' || drawer.kind === 'create-target'
              ? drawer.kind
              : null
          }
          selectedAccount={selectedAccount}
          templates={templates}
          onClose={closeDrawer}
          onAccountCreated={async (created) => {
            await refresh()
            setSelectedAccountId(created.id)
            setView('targets')
            setDrawer({ kind: 'account-manage' })
          }}
          onTargetCreated={refresh}
        />

        <TemplateEditorDrawer
          open={drawer.kind === 'template-editor'}
          templateId={drawer.kind === 'template-editor' ? drawer.templateId : null}
          templates={templates}
          sampleTargets={accountTargets.length > 0 ? accountTargets : targets.filter((t) => t.deletedAt === null)}
          onClose={closeDrawer}
          onSaved={async (saved) => {
            await refresh()
            setDrawer({ kind: 'template-editor', templateId: saved.id })
          }}
        />

        <AppUpdateDrawer
          open={drawer.kind === 'app-update'}
          canManageWebSettings={Boolean(currentUser.isSuperuser)}
          update={appUpdate}
          onClose={closeDrawer}
        />
      </div>

      <FeedbackModal
        open={feedbackModalOpen}
        isDesktop={isDesktop}
        appVersionLabel={appVersionLabel}
        browserRuntimeLabel={schedulerStatus?.browserRuntime?.label ?? null}
        unreadFeedbackCount={unreadFeedbackCount}
        onClose={handleCloseFeedbackModal}
      />
    </div>
  )
}
