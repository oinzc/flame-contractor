import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { api, ApiError } from '../api.ts'
import { startForegroundPolling } from '../lib/foregroundPolling.ts'
import { sparkLabelForSnapshot } from '../lib/spark.ts'
import { shouldFinalizeRecoveredScan } from '../lib/workspace.ts'
import type {
  Account,
  ContractTarget,
  IdentityHydrationTaskState,
  ScanTaskState,
  SchedulerStatus,
  SendProgress,
  SendRead,
  SendTargetInput,
  TargetBatchResult,
} from '../types.ts'

const SYNCED_SCAN_IDS_KEY = 'flame_synced_scan_task_ids'
const MAX_SYNCED_IDS = 50

function isUnauthorized(error: unknown): boolean {
  return error instanceof ApiError && error.status === 401
}

function readSyncedScanIds(): Set<string> {
  try {
    const raw = localStorage.getItem(SYNCED_SCAN_IDS_KEY)
    if (!raw) return new Set()
    const parsed = JSON.parse(raw) as unknown
    if (Array.isArray(parsed)) {
      return new Set(parsed.filter((id): id is string => typeof id === 'string'))
    }
  } catch {
    // ignore malformed storage
  }
  return new Set()
}

function recordSyncedScanId(taskId: string): void {
  const current = Array.from(readSyncedScanIds())
  const next = [...current.filter((id) => id !== taskId), taskId].slice(-MAX_SYNCED_IDS)
  try {
    localStorage.setItem(SYNCED_SCAN_IDS_KEY, JSON.stringify(next))
  } catch {
    // ignore storage quota errors
  }
}

export interface ActiveSendTaskState {
  accountId: string
  mode: 'account' | 'target'
  force: boolean
  targetName: string | null
  status: 'running' | 'completed' | 'failed'
  progress: SendProgress | null
  result: SendRead | null
  error: string | null
}

export interface BackgroundTasksController {
  scanTask: ScanTaskState | null
  scanVisible: boolean
  autoScanTask: ScanTaskState | null
  autoScanVisible: boolean
  identityTask: IdentityHydrationTaskState | null
  identityVisible: boolean
  sendTask: ActiveSendTaskState | null
  sendVisible: boolean
  startManualScan: (accountId: string) => Promise<void>
  cancelManualScan: () => Promise<void>
  startIdentityHydration: (accountId: string, targetIds: string[]) => Promise<void>
  cancelIdentityHydration: () => Promise<void>
  runAccountSend: (accountId: string, force: boolean) => Promise<SendRead | null>
  runTargetSend: (
    accountId: string,
    target: ContractTarget,
    input: SendTargetInput,
  ) => Promise<SendRead | null>
  dismissTask: (kind: 'scan' | 'autoScan' | 'identity' | 'send') => void
}

export function useBackgroundTasks(params: {
  accounts: Account[]
  targets: ContractTarget[]
  schedulerStatus: SchedulerStatus | null
  onDataChanged: () => Promise<void> | void
}): BackgroundTasksController {
  const { accounts, targets, schedulerStatus, onDataChanged } = params

  const [scanTask, setScanTask] = useState<ScanTaskState | null>(null)
  const [scanVisible, setScanVisible] = useState(false)
  const [autoScanTask, setAutoScanTask] = useState<ScanTaskState | null>(null)
  const [autoScanVisible, setAutoScanVisible] = useState(false)
  const [identityTask, setIdentityTask] = useState<IdentityHydrationTaskState | null>(null)
  const [identityVisible, setIdentityVisible] = useState(false)
  const [sendTask, setSendTask] = useState<(ActiveSendTaskState & { generation: number }) | null>(null)
  const [sendVisible, setSendVisible] = useState(false)

  const sessionGenRef = useRef(0)
  const scanStartGenRef = useRef(0)
  const identityStartGenRef = useRef(0)
  const sendGenRef = useRef(0)
  const scanRecoveryRef = useRef(false)
  const identityRecoveryRef = useRef(false)
  const finalizedScanRef = useRef<string | null>(null)
  const autoScanShownRef = useRef<string | null>(null)
  const autoScanHandledRef = useRef<string | null>(null)
  const identityHandledRef = useRef<string | null>(null)
  const targetsRef = useRef(targets)
  const onDataChangedRef = useRef(onDataChanged)

  useLayoutEffect(() => {
    targetsRef.current = targets
    onDataChangedRef.current = onDataChanged
  }, [targets, onDataChanged])

  // The authenticated workspace owns this hook; unmount invalidates unfinished actions.
  useLayoutEffect(() => () => {
    sessionGenRef.current += 1
    scanRecoveryRef.current = false
    identityRecoveryRef.current = false
  }, [])

  const notifyDataChanged = useCallback(async () => {
    try {
      await onDataChangedRef.current()
    } catch {
      // The workspace reports refresh errors independently of task execution.
    }
  }, [])

  const scanTaskId = scanTask?.taskId ?? null
  const scanStatus = scanTask?.status ?? null
  const scanAccountId = scanTask?.accountId ?? null

  // Recover latest scan snapshot once accounts load.
  useEffect(() => {
    if (scanRecoveryRef.current || accounts.length === 0 || scanTaskId !== null) return
    const startGeneration = scanStartGenRef.current
    return startForegroundPolling(async (signal) => {
      const snapshots = await Promise.all(
        accounts.map(async (acct) => {
          try {
            return await api.latestScanChats(acct.id, { signal })
          } catch (err) {
            if (isUnauthorized(err)) throw err
            return null
          }
        }),
      )
      if (signal.aborted) return false
      scanRecoveryRef.current = true
      const valid = snapshots
        .filter((s): s is NonNullable<typeof s> => s !== null)
        .sort((a, b) => {
          const ta = Date.parse(a.finishedAt ?? a.startedAt ?? '') || 0
          const tb = Date.parse(b.finishedAt ?? b.startedAt ?? '') || 0
          return tb - ta
        })

      const syncedIds = readSyncedScanIds()
      const manual = valid.find((s) => s.source !== 'automatic')
      if (manual && scanStartGenRef.current === startGeneration) {
        const needsFinalize = shouldFinalizeRecoveredScan(manual, syncedIds)
        setScanTask({
          ...manual,
          syncStatus: needsFinalize ? 'pending' : 'done',
          batchResult: null,
          syncError: null,
          pollError: null,
        })
        if (manual.status === 'running') setScanVisible(true)
      }

      const automatic = valid.find((s) => s.source === 'automatic')
      if (!autoScanShownRef.current && automatic &&
          (automatic.status === 'running' || automatic.status === 'interrupted')) {
        autoScanShownRef.current = automatic.taskId
        setAutoScanTask({
          ...automatic,
          syncStatus: 'done',
          batchResult: null,
          syncError: null,
          pollError: null,
        })
        setAutoScanVisible(true)
      }
      return false
    }, { intervalMs: 800, onError: () => false })
  }, [accounts, scanTaskId])

  const idTaskId = identityTask?.taskId ?? null
  const idStatus = identityTask?.status ?? null
  const idAccountId = identityTask?.accountId ?? null

  // Recover latest identity hydration once.
  useEffect(() => {
    if (identityRecoveryRef.current || accounts.length === 0 || idTaskId !== null) return
    const startGeneration = identityStartGenRef.current
    return startForegroundPolling(async (signal) => {
      const snapshots = await Promise.all(
        accounts.map(async (acct) => {
          try {
            return await api.latestIdentityHydration(acct.id, { signal })
          } catch (err) {
            if (isUnauthorized(err)) throw err
            return null
          }
        }),
      )
      if (signal.aborted) return false
      identityRecoveryRef.current = true
      const latest = snapshots
        .filter((s): s is NonNullable<typeof s> => s !== null)
        .sort((a, b) => {
          const ta = Date.parse(a.finishedAt ?? a.startedAt ?? '') || 0
          const tb = Date.parse(b.finishedAt ?? b.startedAt ?? '') || 0
          return tb - ta
        })[0]
      if (latest?.status === 'running' && identityStartGenRef.current === startGeneration) {
        setIdentityTask({ ...latest, pollError: null })
        setIdentityVisible(true)
      }
      return false
    }, { intervalMs: 800, onError: () => false })
  }, [accounts, idTaskId])

  useEffect(() => {
    if (!scanTaskId || !scanAccountId || scanStatus !== 'running') return
    return startForegroundPolling(async (signal) => {
      const next = await api.scanChatsProgress(scanAccountId, scanTaskId, { signal })
      if (signal.aborted) return false
      setScanTask((prev) =>
        prev?.taskId === scanTaskId && prev.status === 'running'
          ? {
              ...prev,
              ...next,
              syncStatus: next.status === 'completed' ? 'pending' : prev.syncStatus,
              pollError: null,
            }
          : prev,
      )
      return next.status === 'running'
    }, {
      intervalMs: 800,
      retryBaseMs: 1200,
      onError: (err) => {
        if (isUnauthorized(err)) return false
        const missing = err instanceof ApiError && err.status === 404
        setScanTask((prev) =>
          prev?.taskId === scanTaskId && prev.status === 'running'
            ? missing
              ? {
                  ...prev,
                  status: 'failed',
                  stage: '扫描任务失效',
                  overall: 'error',
                  detail: '后端扫描任务已失效，请重新发起扫描',
                  currentItem: null,
                  pollError: null,
                }
              : { ...prev, pollError: '进度读取暂时失败，自动重试中…' }
            : prev,
        )
        return !missing
      },
    })
  }, [scanTaskId, scanAccountId, scanStatus])

  // Finalize manual scan ONLY once per taskId and ONLY for already-existing targets
  useEffect(() => {
    if (!scanTask || scanTask.status !== 'completed' || scanTask.syncStatus !== 'pending') return
    if (finalizedScanRef.current === scanTask.taskId) return
    const syncedIds = readSyncedScanIds()
    if (!shouldFinalizeRecoveredScan(scanTask, syncedIds)) {
      setScanTask((prev) => (prev ? { ...prev, syncStatus: 'done' } : prev))
      return
    }
    finalizedScanRef.current = scanTask.taskId

    const sessionGeneration = sessionGenRef.current
    const isCurrentSession = () => sessionGenRef.current === sessionGeneration

    async function finalize(task: ScanTaskState) {
      const acctTargets = targetsRef.current.filter(
        (t) => t.accountId === task.accountId && t.deletedAt === null,
      )
      const existingNames = new Set(acctTargets.map((t) => t.nicknameSnapshot))
      const existingUserIds = new Set(
        acctTargets.map((t) => t.platformUserId).filter((v): v is string => Boolean(v)),
      )
      const existingConvIds = new Set(
        acctTargets.map((t) => t.platformConversationId).filter((v): v is string => Boolean(v)),
      )
      const matchedEntries = task.entries.filter(
        (e) =>
          existingNames.has(e.title) ||
          (e.platformUserId != null && existingUserIds.has(e.platformUserId)) ||
          (e.platformConversationId != null && existingConvIds.has(e.platformConversationId)),
      )

      let batchResult: TargetBatchResult | null = null
      try {
        if (matchedEntries.length > 0) {
          batchResult = await api.createTargetsBatch({
            accountId: task.accountId,
            items: matchedEntries.map((entry) => ({
              nickname: entry.title,
              platformUserId: entry.platformUserId,
              platformHandle: entry.platformHandle,
              platformConversationId: entry.platformConversationId,
              conversationType: entry.conversationType,
              identityStatus: entry.identityStatus,
              conversationStatus: entry.conversationStatus,
              streakDays:
                entry.streakDays != null && entry.streakDays > 0 ? entry.streakDays : undefined,
              sparkDays:
                entry.streakDays != null && entry.streakDays > 0 ? entry.streakDays : null,
              sparkKind: entry.streakKind,
              sparkLabel: sparkLabelForSnapshot(entry),
            })),
          })
        }
        recordSyncedScanId(task.taskId)
        if (!isCurrentSession()) return
        await notifyDataChanged()
        if (!isCurrentSession()) return
        setScanTask((prev) =>
          prev && prev.taskId === task.taskId
            ? { ...prev, syncStatus: 'done', batchResult, syncError: null }
            : prev,
        )
      } catch (err) {
        if (!isCurrentSession()) return
        const msg =
          err instanceof ApiError
            ? `扫描完成，但同步官方快照失败：${err.message}`
            : '扫描完成，但同步官方快照失败'
        setScanTask((prev) =>
          prev && prev.taskId === task.taskId
            ? { ...prev, syncStatus: 'failed', syncError: msg }
            : prev,
        )
      }
    }

    void finalize(scanTask)
  }, [scanTask, notifyDataChanged])

  // Discovery and progress share one loop so the first result doesn't restart polling.
  const scheduledAuto = schedulerStatus?.autoScans.find(
    (scan) => scan.status === 'running' && scan.taskId && scan.taskId !== autoScanTask?.taskId,
  )
  const autoTaskId = autoScanTask?.status === 'running' ? autoScanTask.taskId : scheduledAuto?.taskId
  const autoAccountId = autoScanTask?.status === 'running' ? autoScanTask.accountId : scheduledAuto?.accountId
  useEffect(() => {
    if (!autoTaskId || !autoAccountId) return
    return startForegroundPolling(async (signal) => {
      const next = await api.scanChatsProgress(autoAccountId, autoTaskId, { signal })
      if (signal.aborted || next.source !== 'automatic') return false
      setAutoScanTask({
        ...next,
        syncStatus: 'done',
        batchResult: null,
        syncError: null,
        pollError: null,
      })
      if (autoScanShownRef.current !== next.taskId) {
        autoScanShownRef.current = next.taskId
        setAutoScanVisible(true)
      }
      return next.status === 'running'
    }, {
      intervalMs: 800,
      retryBaseMs: 1500,
      onError: (err) => {
        if (isUnauthorized(err)) return false
        const missing = err instanceof ApiError && err.status === 404
        setAutoScanTask((prev) =>
          prev?.taskId === autoTaskId
            ? missing
              ? { ...prev, status: 'failed', stage: '自动同步任务已失效', pollError: null }
              : { ...prev, pollError: '进度读取暂时失败，自动重试中…' }
            : prev,
        )
        return !missing
      },
    })
  }, [autoTaskId, autoAccountId])

  useEffect(() => {
    if (!autoScanTask || autoScanTask.status === 'running') return
    if (autoScanHandledRef.current === autoScanTask.taskId) return
    autoScanHandledRef.current = autoScanTask.taskId
    void notifyDataChanged()
  }, [autoScanTask, notifyDataChanged])

  useEffect(() => {
    if (!idTaskId || !idAccountId || idStatus !== 'running') return
    return startForegroundPolling(async (signal) => {
      const next = await api.identityHydrationProgress(idAccountId, idTaskId, { signal })
      if (signal.aborted) return false
      setIdentityTask((prev) =>
        prev?.taskId === idTaskId && prev.status === 'running'
          ? { ...prev, ...next, pollError: null }
          : prev,
      )
      return next.status === 'running'
    }, {
      intervalMs: 800,
      retryBaseMs: 1200,
      onError: (err) => {
        if (isUnauthorized(err)) return false
        const missing = err instanceof ApiError && err.status === 404
        setIdentityTask((prev) =>
          prev?.taskId === idTaskId && prev.status === 'running'
            ? missing
              ? { ...prev, status: 'failed', stage: '任务失效', detail: '身份补采任务已结束', pollError: null }
              : { ...prev, pollError: '进度读取暂时失败，自动重试中…' }
            : prev,
        )
        return !missing
      },
    })
  }, [idTaskId, idAccountId, idStatus])

  useEffect(() => {
    if (!identityTask || identityTask.status === 'running') return
    if (identityHandledRef.current === identityTask.taskId) return
    identityHandledRef.current = identityTask.taskId
    void notifyDataChanged()
  }, [identityTask, notifyDataChanged])

  // Auto-hide clean completions after 4.5s
  useEffect(() => {
    if (!scanVisible || !scanTask || scanTask.status !== 'completed' || scanTask.syncStatus !== 'done') {
      return undefined
    }
    const t = window.setTimeout(() => setScanVisible(false), 4500)
    return () => window.clearTimeout(t)
  }, [scanVisible, scanTask])

  useEffect(() => {
    if (!autoScanVisible || !autoScanTask || autoScanTask.status !== 'completed') return undefined
    const t = window.setTimeout(() => setAutoScanVisible(false), 4500)
    return () => window.clearTimeout(t)
  }, [autoScanVisible, autoScanTask])

  useEffect(() => {
    if (!identityVisible || !identityTask || identityTask.status !== 'completed') return undefined
    const t = window.setTimeout(() => setIdentityVisible(false), 4500)
    return () => window.clearTimeout(t)
  }, [identityVisible, identityTask])

  useEffect(() => {
    if (!sendVisible || !sendTask || sendTask.status !== 'completed') return undefined
    const t = window.setTimeout(() => setSendVisible(false), 4500)
    return () => window.clearTimeout(t)
  }, [sendVisible, sendTask])

  const sendRunningAccount = sendTask?.status === 'running' ? sendTask.accountId : null
  const sendGeneration = sendTask?.generation
  useEffect(() => {
    if (!sendRunningAccount || sendGeneration === undefined) return
    return startForegroundPolling(async (signal) => {
      const progress = await api.sendProgress(sendRunningAccount, { signal })
      if (signal.aborted) return false
      setSendTask((prev) =>
        prev?.generation === sendGeneration && prev.status === 'running' ? { ...prev, progress } : prev,
      )
      return true
    }, {
      intervalMs: 800,
      retryBaseMs: 1200,
      onError: (err) => !isUnauthorized(err),
    })
  }, [sendRunningAccount, sendGeneration])

  const startManualScan = useCallback(async (accountId: string) => {
    const sessionGeneration = sessionGenRef.current
    const startGeneration = ++scanStartGenRef.current
    const started = await api.startScanChats(accountId)
    if (sessionGeneration !== sessionGenRef.current || startGeneration !== scanStartGenRef.current) return
    finalizedScanRef.current = null
    setScanTask({
      ...started,
      syncStatus: started.status === 'completed' ? 'pending' : 'done',
      batchResult: null,
      syncError: null,
      pollError: null,
    })
    setScanVisible(true)
  }, [])

  const cancelManualScan = useCallback(async () => {
    if (!scanTaskId || !scanAccountId || scanStatus !== 'running') return
    const sessionGeneration = sessionGenRef.current
    try {
      const next = await api.cancelScanChats(scanAccountId, scanTaskId)
      if (sessionGeneration !== sessionGenRef.current) return
      setScanTask((prev) =>
        prev?.taskId === scanTaskId && prev.status === 'running'
          ? { ...prev, ...next, syncStatus: next.status === 'completed' ? 'pending' : 'done', pollError: null }
          : prev,
      )
    } catch (err) {
      if (sessionGeneration === sessionGenRef.current) {
        setScanTask((prev) =>
          prev?.taskId === scanTaskId && prev.status === 'running'
            ? { ...prev, pollError: err instanceof ApiError ? err.message : '取消扫描失败' }
            : prev,
        )
      }
      throw err
    }
  }, [scanTaskId, scanAccountId, scanStatus])

  const startIdentityHydration = useCallback(async (accountId: string, targetIds: string[]) => {
    const sessionGeneration = sessionGenRef.current
    const startGeneration = ++identityStartGenRef.current
    const started = await api.startIdentityHydration(accountId, targetIds)
    if (sessionGeneration !== sessionGenRef.current || startGeneration !== identityStartGenRef.current) return
    identityHandledRef.current = null
    setIdentityTask({ ...started, pollError: null })
    setIdentityVisible(true)
  }, [])

  const cancelIdentityHydration = useCallback(async () => {
    if (!idTaskId || !idAccountId || idStatus !== 'running') return
    const sessionGeneration = sessionGenRef.current
    try {
      const next = await api.cancelIdentityHydration(idAccountId, idTaskId)
      if (sessionGeneration !== sessionGenRef.current) return
      setIdentityTask((prev) =>
        prev?.taskId === idTaskId && prev.status === 'running'
          ? { ...prev, ...next, pollError: null }
          : prev,
      )
    } catch (err) {
      if (sessionGeneration === sessionGenRef.current) {
        setIdentityTask((prev) =>
          prev?.taskId === idTaskId && prev.status === 'running'
            ? { ...prev, pollError: err instanceof ApiError ? err.message : '取消身份补采失败' }
            : prev,
        )
      }
      throw err
    }
  }, [idTaskId, idAccountId, idStatus])

  const runSend = useCallback(async (
    input: Pick<ActiveSendTaskState, 'accountId' | 'mode' | 'force' | 'targetName'>,
    request: () => Promise<SendRead>,
  ): Promise<SendRead | null> => {
    const sessionGeneration = sessionGenRef.current
    const generation = ++sendGenRef.current
    setSendTask({ ...input, generation, status: 'running', progress: null, result: null, error: null })
    setSendVisible(true)
    let result: SendRead | null = null
    let error: string | null
    try {
      result = await request()
      error = result.overall === 'ok' ? null : (result.detail ?? (
        input.mode === 'account' ? '部分或全部发送需查看明细' : '发送结果需人工确认'
      ))
    } catch (err) {
      error = err instanceof ApiError ? err.message : input.mode === 'account' ? '群发执行失败' : '单人发送失败'
    }
    if (sessionGeneration !== sessionGenRef.current) return null
    setSendTask((prev) =>
      prev?.generation === generation
        ? { ...prev, status: error === null ? 'completed' : 'failed', result, error }
        : prev,
    )
    await notifyDataChanged()
    return sessionGeneration === sessionGenRef.current ? result : null
  }, [notifyDataChanged])

  const runAccountSend = useCallback((accountId: string, force: boolean) => runSend(
    { accountId, mode: 'account', force, targetName: null },
    () => api.sendNow(accountId, { force }),
  ), [runSend])

  const runTargetSend = useCallback((accountId: string, target: ContractTarget, input: SendTargetInput) => runSend(
    { accountId, mode: 'target', force: false, targetName: target.nicknameSnapshot },
    () => api.sendTarget(accountId, target.id, input),
  ), [runSend])

  const dismissTask = useCallback((kind: 'scan' | 'autoScan' | 'identity' | 'send') => {
    if (kind === 'scan') setScanVisible(false)
    else if (kind === 'autoScan') setAutoScanVisible(false)
    else if (kind === 'identity') setIdentityVisible(false)
    else setSendVisible(false)
  }, [])

  return useMemo(() => ({
    scanTask,
    scanVisible,
    autoScanTask,
    autoScanVisible,
    identityTask,
    identityVisible,
    sendTask,
    sendVisible,
    startManualScan,
    cancelManualScan,
    startIdentityHydration,
    cancelIdentityHydration,
    runAccountSend,
    runTargetSend,
    dismissTask,
  }), [
    scanTask,
    scanVisible,
    autoScanTask,
    autoScanVisible,
    identityTask,
    identityVisible,
    sendTask,
    sendVisible,
    startManualScan,
    cancelManualScan,
    startIdentityHydration,
    cancelIdentityHydration,
    runAccountSend,
    runTargetSend,
    dismissTask,
  ])
}
