import { useCallback, useEffect, useMemo, useState } from 'react'
import packageMeta from '../../package.json'
import { api, ApiError, setApiRuntime } from '../api.ts'
import {
  cancelDesktopUpdateDownload,
  checkDesktopUpdates,
  dismissDesktopPostUpgradeNotice,
  downloadDesktopUpdate,
  getDesktopUpdateState,
  installDesktopUpdateNow as invokeInstallDesktopUpdateNow,
  openDesktopDataDir,
  revealDownloadedUpdate,
  safeQuitDesktop,
  setDesktopUpdateSettings,
  subscribeDesktopEvents,
  type DesktopBootstrap,
  type DesktopDistributionKind,
  type DesktopUpdateState,
} from '../lib/desktop.ts'
import {
  normalizeVersionBare,
  type DeployFlavor,
  type UpdateReleaseHistoryItem,
} from '../lib/update.ts'
import type { SystemUpdateSnapshot } from '../types.ts'

export interface AppUpdateController {
  mode: 'desktop' | 'web'
  currentVersion: string
  deployFlavor: DeployFlavor
  distributionKind: DesktopDistributionKind
  configuredImage: string | null
  configured: boolean
  autoCheckEnabled: boolean
  ignoredVersion: string | null
  barkConfigured: boolean
  barkNotifyOnUpdateEnabled: boolean
  status:
    | 'idle'
    | 'checking'
    | 'up_to_date'
    | 'update_available'
    | 'downloading'
    | 'verifying'
    | 'ready'
    | 'error'
  lastCheckedAt: string | null
  updateAvailable: boolean
  hasUnignoredUpdate: boolean
  targetVersion: string | null
  publishedAt: string | null
  releasePageUrl: string | null
  changelog: string
  recentReleases: UpdateReleaseHistoryItem[]
  dockerImage: string
  dockerStableTag: string | null
  dockerDigest: string | null
  dockerArchitectures: string[]
  desktopState: DesktopUpdateState | null
  signatureVerified: boolean
  canAutoInstall: boolean
  postUpgradeNoticeVersion: string | null
  activeTasksCount: number
  busyAction: boolean
  quitting: boolean
  installing: boolean
  errorMessage: string | null
  noticeMessage: string | null
  clearNotice: () => void
  refresh: () => Promise<void>
  checkNow: () => Promise<void>
  setAutoCheckEnabled: (enabled: boolean) => Promise<void>
  setBarkNotifyOnUpdateEnabled: (enabled: boolean) => Promise<void>
  ignoreTargetVersion: () => Promise<void>
  clearIgnoredVersion: () => Promise<void>
  startDesktopDownload: (assetKind?: 'installer' | 'portable') => Promise<void>
  cancelDesktopDownload: () => Promise<void>
  revealDownloadedFile: () => Promise<void>
  openDataDir: () => Promise<void>
  safeQuitForUpdate: (force?: boolean) => Promise<{ exiting: boolean; activeTasksCount: number; message: string | null }>
  installDesktopUpdateNow: (force?: boolean) => Promise<{ exiting: boolean; activeTasksCount: number; message: string | null }>
  dismissPostUpgradeNotice: () => Promise<void>
}

export function useAppUpdate(options: {
  authenticated: boolean
  canManageWebSettings: boolean
  desktopBootstrap: DesktopBootstrap | null
  onOpenDrawer: () => void
  onBackendReconnected?: (payload: { apiBaseUrl: string; desktopToken: string }) => void
}): AppUpdateController {
  const { authenticated, canManageWebSettings, desktopBootstrap, onOpenDrawer, onBackendReconnected } = options
  const isDesktop = Boolean(desktopBootstrap?.desktopMode)

  const [webSnapshot, setWebSnapshot] = useState<SystemUpdateSnapshot | null>(null)
  const [desktopState, setDesktopState] = useState<DesktopUpdateState | null>(null)
  const [busyAction, setBusyAction] = useState(false)
  const [quitting, setQuitting] = useState(false)
  const [installing, setInstalling] = useState(false)
  const [actionError, setActionError] = useState<string | null>(null)
  const [noticeMessage, setNoticeMessage] = useState<string | null>(null)

  const refresh = useCallback(async () => {
    if (!authenticated) return
    try {
      if (isDesktop) {
        const [dState, webSnap] = await Promise.all([
          getDesktopUpdateState().catch(() => null),
          api.systemUpdate().catch(() => null),
        ])
        if (dState) setDesktopState(dState)
        if (webSnap) setWebSnapshot(webSnap)
      } else {
        const snap = await api.systemUpdate()
        setWebSnapshot(snap)
      }
    } catch {
      // Keep previous cached update snapshot silently on transient refresh error
    }
  }, [authenticated, isDesktop])

  useEffect(() => {
    if (!authenticated) {
      setWebSnapshot(null)
      return
    }
    void refresh()
    const timer = window.setInterval(() => {
      void refresh()
    }, 5 * 60 * 1000)
    return () => window.clearInterval(timer)
  }, [authenticated, refresh])

  useEffect(() => {
    if (!isDesktop) return undefined
    return subscribeDesktopEvents((evt) => {
      if (evt.type === 'update-state' && evt.payload) {
        setDesktopState(evt.payload)
      } else if (evt.type === 'open-update-drawer') {
        onOpenDrawer()
      } else if (evt.type === 'backend-reconnected' && evt.payload?.apiBaseUrl) {
        setApiRuntime({
          apiBaseUrl: evt.payload.apiBaseUrl,
          desktopToken: evt.payload.desktopToken,
        })
        onBackendReconnected?.(evt.payload)
      }
    })
  }, [isDesktop, onOpenDrawer, onBackendReconnected])

  const checkNow = useCallback(async () => {
    setBusyAction(true)
    setActionError(null)
    setNoticeMessage(null)
    try {
      if (isDesktop) {
        const next = await checkDesktopUpdates(true)
        if (next) {
          setDesktopState(next)
          if (next.status === 'up_to_date') {
            setNoticeMessage(`当前已是最新版本（v${normalizeVersionBare(next.currentVersion)}）`)
          } else if (next.updateAvailable && next.latestRelease) {
            setNoticeMessage(`发现新版本 v${normalizeVersionBare(next.latestRelease.versionName)}`)
          } else if (next.errorMessage) {
            setActionError(next.errorMessage)
          }
        }
      } else {
        if (!canManageWebSettings) {
          setActionError('仅管理员可手动触发检查更新')
          return
        }
        const next = await api.systemUpdateCheck()
        setWebSnapshot(next)
        if (next.status === 'up_to_date') {
          setNoticeMessage(`当前已是最新版本（v${normalizeVersionBare(next.currentVersion)}）`)
        } else if (next.updateAvailable && next.latestRelease) {
          setNoticeMessage(`发现新版本 v${normalizeVersionBare(next.latestRelease.versionName)}`)
        } else if (next.errorMessage) {
          setActionError(next.errorMessage)
        }
      }
    } catch (err) {
      setActionError(err instanceof ApiError ? err.message : err instanceof Error ? err.message : '检查更新失败')
    } finally {
      setBusyAction(false)
    }
  }, [canManageWebSettings, isDesktop])

  const setAutoCheckEnabled = useCallback(
    async (enabled: boolean) => {
      setBusyAction(true)
      setActionError(null)
      try {
        if (isDesktop) {
          const next = await setDesktopUpdateSettings({ autoCheck: enabled })
          if (next) setDesktopState(next)
        } else {
          const next = await api.systemUpdatePatchSettings({ autoCheckEnabled: enabled })
          setWebSnapshot(next)
        }
      } catch (err) {
        setActionError(err instanceof ApiError ? err.message : '保存自动检查设置失败')
      } finally {
        setBusyAction(false)
      }
    },
    [isDesktop],
  )

  const setBarkNotifyOnUpdateEnabled = useCallback(
    async (enabled: boolean) => {
      if (isDesktop) return
      setBusyAction(true)
      setActionError(null)
      setNoticeMessage(null)
      try {
        const next = await api.systemUpdatePatchSettings({
          barkNotifyOnUpdateEnabled: enabled,
        })
        setWebSnapshot(next)
        setNoticeMessage(
          enabled
            ? '已开启新版本发布 Bark 静默提醒（同一版本仅推送一次）'
            : '已关闭新版本发布 Bark 提醒',
        )
      } catch (err) {
        setActionError(err instanceof ApiError ? err.message : '保存发版 Bark 提醒设置失败')
      } finally {
        setBusyAction(false)
      }
    },
    [isDesktop],
  )

  const targetVersion = isDesktop
    ? desktopState?.latestRelease?.versionName ?? null
    : webSnapshot?.latestRelease?.versionName ?? null

  const ignoreTargetVersion = useCallback(async () => {
    if (!targetVersion) return
    setBusyAction(true)
    setActionError(null)
    try {
      if (isDesktop) {
        const next = await setDesktopUpdateSettings({ ignoredVersion: targetVersion })
        if (next) setDesktopState(next)
      } else {
        const next = await api.systemUpdatePatchSettings({ ignoredVersion: targetVersion })
        setWebSnapshot(next)
      }
      setNoticeMessage(`已忽略 v${normalizeVersionBare(targetVersion)} 的提醒`)
    } catch (err) {
      setActionError(err instanceof ApiError ? err.message : '忽略版本失败')
    } finally {
      setBusyAction(false)
    }
  }, [isDesktop, targetVersion])

  const clearIgnoredVersion = useCallback(async () => {
    setBusyAction(true)
    setActionError(null)
    try {
      if (isDesktop) {
        const next = await setDesktopUpdateSettings({ clearIgnoredVersion: true })
        if (next) setDesktopState(next)
      } else {
        const next = await api.systemUpdatePatchSettings({ ignoredVersion: null })
        setWebSnapshot(next)
      }
    } catch (err) {
      setActionError(err instanceof ApiError ? err.message : '恢复版本提醒失败')
    } finally {
      setBusyAction(false)
    }
  }, [isDesktop])

  const startDesktopDownload = useCallback(async (assetKind?: 'installer' | 'portable') => {
    setBusyAction(true)
    setActionError(null)
    setNoticeMessage(null)
    try {
      const next = await downloadDesktopUpdate(assetKind)
      if (next) setDesktopState(next)
    } catch (err) {
      setActionError(err instanceof Error ? err.message : '启动下载失败')
    } finally {
      setBusyAction(false)
    }
  }, [])

  const cancelDesktopDownload = useCallback(async () => {
    try {
      const next = await cancelDesktopUpdateDownload()
      if (next) setDesktopState(next)
    } catch (err) {
      setActionError(err instanceof Error ? err.message : '取消下载失败')
    }
  }, [])

  const revealDownloadedFile = useCallback(async () => {
    try {
      await revealDownloadedUpdate()
    } catch (err) {
      setActionError(err instanceof Error ? err.message : '打开文件所在目录失败')
    }
  }, [])

  const openDataDir = useCallback(async () => {
    try {
      await openDesktopDataDir()
    } catch (err) {
      setActionError(err instanceof Error ? err.message : '打开数据目录失败')
    }
  }, [])

  const safeQuitForUpdate = useCallback(async (force = false) => {
    setQuitting(true)
    setActionError(null)
    try {
      const res = await safeQuitDesktop(force)
      if (!res) {
        return { exiting: false, activeTasksCount: 0, message: '当前非桌面端环境' }
      }
      if (!res.exiting && res.message) {
        setActionError(res.message)
      }
      return res
    } catch (err) {
      const msg = err instanceof Error ? err.message : '安全退出失败'
      setActionError(msg)
      return { exiting: false, activeTasksCount: 0, message: msg }
    } finally {
      setQuitting(false)
    }
  }, [])

  const installDesktopUpdateNow = useCallback(async (force = false) => {
    setInstalling(true)
    setActionError(null)
    setNoticeMessage(null)
    try {
      const res = await invokeInstallDesktopUpdateNow(force)
      if (!res) {
        return { exiting: false, activeTasksCount: 0, message: '当前非桌面端环境' }
      }
      if (!res.exiting && res.message) {
        setActionError(res.message)
      }
      return res
    } catch (err) {
      const msg = err instanceof Error ? err.message : '原地安装启动失败'
      setActionError(msg)
      return { exiting: false, activeTasksCount: 0, message: msg }
    } finally {
      setInstalling(false)
    }
  }, [])

  const dismissPostUpgradeNotice = useCallback(async () => {
    if (!isDesktop) return
    try {
      const next = await dismissDesktopPostUpgradeNotice()
      if (next) setDesktopState(next)
    } catch {
      setDesktopState((prev) => (prev ? { ...prev, postUpgradeNoticeVersion: null } : prev))
    }
  }, [isDesktop])

  return useMemo<AppUpdateController>(() => {
    const currentVersion = isDesktop
      ? desktopState?.currentVersion ?? desktopBootstrap?.version ?? packageMeta.version
      : webSnapshot?.currentVersion ?? packageMeta.version
    const configured = isDesktop
      ? Boolean(desktopState?.configured ?? desktopBootstrap?.updateConfigured)
      : Boolean(webSnapshot?.configured)
    const autoCheckEnabled = isDesktop
      ? desktopState?.autoCheckEnabled ?? true
      : webSnapshot?.autoCheckEnabled ?? true
    const ignoredVersion = isDesktop
      ? desktopState?.ignoredVersion ?? null
      : webSnapshot?.ignoredVersion ?? null
    const updateAvailable = isDesktop
      ? Boolean(desktopState?.updateAvailable)
      : Boolean(webSnapshot?.updateAvailable)
    const hasUnignoredUpdate =
      updateAvailable &&
      Boolean(targetVersion) &&
      normalizeVersionBare(ignoredVersion ?? '') !== normalizeVersionBare(targetVersion ?? '')

    const status = isDesktop ? desktopState?.status ?? 'idle' : webSnapshot?.status ?? 'idle'
    const lastCheckedAt = isDesktop ? desktopState?.lastCheckedAt ?? null : webSnapshot?.lastCheckedAt ?? null
    const publishedAt = isDesktop
      ? desktopState?.latestRelease?.publishedAt ?? null
      : webSnapshot?.latestRelease?.publishedAt ?? null
    const releasePageUrl = isDesktop
      ? desktopState?.latestRelease?.releasePageUrl ?? null
      : webSnapshot?.latestRelease?.releasePageUrl ?? null
    const changelog = isDesktop
      ? desktopState?.latestRelease?.changelog ?? ''
      : webSnapshot?.latestRelease?.changelog ?? ''
    const recentReleases = isDesktop
      ? desktopState?.latestRelease?.recentReleases ?? []
      : webSnapshot?.latestRelease?.recentReleases ?? []

    return {
      mode: isDesktop ? 'desktop' : 'web',
      currentVersion,
      deployFlavor: isDesktop ? 'desktop' : webSnapshot?.deployFlavor ?? 'self-hosted',
      distributionKind: desktopState?.distributionKind ?? desktopBootstrap?.distributionKind ?? 'unknown',
      configuredImage: webSnapshot?.configuredImage ?? null,
      configured,
      autoCheckEnabled,
      ignoredVersion,
      barkConfigured: Boolean(webSnapshot?.barkConfigured),
      barkNotifyOnUpdateEnabled: Boolean(webSnapshot?.barkNotifyOnUpdateEnabled),
      status,
      lastCheckedAt,
      updateAvailable,
      hasUnignoredUpdate,
      targetVersion,
      publishedAt,
      releasePageUrl,
      changelog,
      recentReleases,
      dockerImage: webSnapshot?.latestRelease?.image ?? 'ghcr.io/oinzc/flame-contractor',
      dockerStableTag: webSnapshot?.latestRelease?.stableTag ?? (targetVersion ? `v${normalizeVersionBare(targetVersion)}` : null),
      dockerDigest: webSnapshot?.latestRelease?.digest ?? null,
      dockerArchitectures: webSnapshot?.latestRelease?.architectures ?? [],
      desktopState,
      signatureVerified: Boolean(desktopState?.signatureVerified),
      canAutoInstall: Boolean(desktopState?.canAutoInstall),
      postUpgradeNoticeVersion: isDesktop ? desktopState?.postUpgradeNoticeVersion ?? null : null,
      activeTasksCount: webSnapshot?.activeTasksCount ?? 0,
      busyAction,
      quitting,
      installing,
      errorMessage: actionError ?? (isDesktop ? desktopState?.errorMessage ?? null : webSnapshot?.errorMessage ?? null),
      noticeMessage,
      clearNotice: () => setNoticeMessage(null),
      refresh,
      checkNow,
      setAutoCheckEnabled,
      setBarkNotifyOnUpdateEnabled,
      ignoreTargetVersion,
      clearIgnoredVersion,
      startDesktopDownload,
      cancelDesktopDownload,
      revealDownloadedFile,
      openDataDir,
      safeQuitForUpdate,
      installDesktopUpdateNow,
      dismissPostUpgradeNotice,
    }
  }, [
    actionError,
    busyAction,
    cancelDesktopDownload,
    checkNow,
    clearIgnoredVersion,
    desktopBootstrap,
    desktopState,
    dismissPostUpgradeNotice,
    ignoreTargetVersion,
    installDesktopUpdateNow,
    installing,
    isDesktop,
    noticeMessage,
    openDataDir,
    quitting,
    refresh,
    revealDownloadedFile,
    safeQuitForUpdate,
    setAutoCheckEnabled,
    setBarkNotifyOnUpdateEnabled,
    startDesktopDownload,
    targetVersion,
    webSnapshot,
  ])
}
