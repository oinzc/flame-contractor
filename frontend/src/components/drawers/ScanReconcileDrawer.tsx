import { useEffect, useMemo, useRef, useState } from 'react'
import { api, ApiError } from '../../api.ts'
import type { BackgroundTasksController } from '../../hooks/useBackgroundTasks.ts'
import { useDrawerLifetime } from '../../hooks/useDrawerLifetime.ts'
import { formatDateTime } from '../../lib/format.ts'
import { paginateItems } from '../../lib/pagination.ts'
import { sparkLabelForSnapshot } from '../../lib/spark.ts'
import {
  filterScanReconciliationItems,
  isScanEntryImportable,
  selectAutoImportSparkTitles,
  sortScanReconciliationItems,
} from '../../lib/workspace.ts'
import type {
  Account,
  ContractTarget,
  MessageTemplate,
  ScanChatEntry,
  ScanHistoryItem,
  ScanProgress,
  ScanReconciliationCategory,
  TargetBatchResult,
} from '../../types.ts'
import { GlassButtonGroup } from '../liquid-glass/glass-button-group.tsx'
import { DrawerShell } from '../ui/DrawerShell.tsx'
import { PaginationBar } from '../ui/PaginationBar.tsx'
import { PillTabs, type PillTabItem } from '../ui/PillTabs.tsx'
import { SparkChip } from '../ui/SparkChip.tsx'
import { StatusPill } from '../ui/StatusPill.tsx'

export interface ScanReconcileDrawerProps {
  open: boolean
  account: Account | null
  targets: ContractTarget[]
  templates: MessageTemplate[]
  tasks: BackgroundTasksController
  onClose: () => void
  onChanged: () => Promise<void> | void
}

export function ScanReconcileDrawer(props: ScanReconcileDrawerProps) {
  if (!props.open || !props.account) return null
  return <ScanReconcileContent {...props} key={props.account.id} account={props.account} />
}

function ScanReconcileContent({
  account,
  targets,
  templates,
  tasks,
  onClose,
  onChanged,
}: Omit<ScanReconcileDrawerProps, 'account'> & { account: Account }) {
  const lifetime = useDrawerLifetime()
  const [history, setHistory] = useState<ScanHistoryItem[]>([])
  const [accountLatestScan, setAccountLatestScan] = useState<ScanProgress | null>(null)
  const [selectedTaskId, setSelectedTaskId] = useState<string>('latest')
  const [category, setCategory] = useState<ScanReconciliationCategory>('new')
  const [search, setSearch] = useState('')
  const [page, setPage] = useState(1)
  const [selectedNewTitles, setSelectedNewTitles] = useState<Set<string>>(new Set())
  const [defaultTemplateId, setDefaultTemplateId] = useState('')
  const [batchSubmitting, setBatchSubmitting] = useState(false)
  const [deletingNoSpark, setDeletingNoSpark] = useState(false)
  const [batchResult, setBatchResult] = useState<TargetBatchResult | null>(null)
  const [error, setError] = useState<string | null>(null)
  const autoSelectedKeyRef = useRef<string | null>(null)

  const accountId = account.id
  const liveTask = tasks.scanTask?.accountId === accountId ? tasks.scanTask : null

  useEffect(() => {
    const controller = new AbortController()
    const signal = controller.signal
    const drawerSignal = lifetime.current
    void Promise.all([
      api.scanChatsHistory(accountId, 10, { signal }).catch(() => []),
      api.latestScanChats(accountId, { signal }).catch(() => null),
    ]).then(([items, latest]) => {
      if (signal.aborted || drawerSignal?.aborted) return
      setHistory(items)
      setAccountLatestScan(latest)
    })
    return () => controller.abort()
  }, [accountId, lifetime, liveTask?.status, liveTask?.taskId])

  const accountTargets = useMemo(
    () => targets.filter((t) => t.accountId === accountId && t.deletedAt === null),
    [accountId, targets],
  )

  const existingTitleSet = useMemo(
    () => new Set(accountTargets.map((t) => t.nicknameSnapshot)),
    [accountTargets],
  )

  const unboundUserTargetIds = useMemo(
    () =>
      accountTargets
        .filter((t) => t.conversationType !== 'group' && !t.platformUserId)
        .map((t) => t.id),
    [accountTargets],
  )

  const currentLiveTask =
    liveTask ?? (accountLatestScan?.accountId === accountId ? accountLatestScan : null)

  const viewedSnapshot = useMemo(() => {
    if (selectedTaskId === 'latest' && currentLiveTask) return currentLiveTask
    const found = history.find((h) => h.taskId === selectedTaskId)
    return found ?? currentLiveTask ?? history[0] ?? null
  }, [currentLiveTask, history, selectedTaskId])

  const isViewingLatestLive = Boolean(
    currentLiveTask && viewedSnapshot?.taskId === currentLiveTask.taskId,
  )

  const entriesByTitle = useMemo(() => {
    const m = new Map<string, ScanChatEntry>()
    for (const e of currentLiveTask?.entries ?? []) {
      m.set(e.title, e)
    }
    return m
  }, [currentLiveTask?.entries])

  // Auto-pick most actionable non-empty category when snapshot changes
  useEffect(() => {
    if (!viewedSnapshot?.reconciliation) return
    const c = viewedSnapshot.reconciliation.counts
    if (c.new > 0) setCategory('new')
    else if (c.changed > 0) setCategory('changed')
    else if (c.noSpark > 0) setCategory('no_spark')
    else if (c.notObserved > 0) setCategory('not_observed')
    else setCategory('unchanged')
  }, [viewedSnapshot?.taskId])

  const recon = viewedSnapshot?.reconciliation
  const noSparkTargets = useMemo(() => {
    const byId = new Map(accountTargets.map((t) => [t.id, t]))
    return (recon?.entries ?? [])
      .filter((item) => item.category === 'no_spark' && item.targetId)
      .map((item) => byId.get(item.targetId!))
      .filter((t): t is ContractTarget => Boolean(t))
  }, [accountTargets, recon?.entries])

  const autoSparkTitles = useMemo(() => {
    if (
      !isViewingLatestLive ||
      currentLiveTask?.status !== 'completed' ||
      recon?.schemaVersion !== 1
    ) {
      return []
    }
    return selectAutoImportSparkTitles(recon.entries, entriesByTitle, existingTitleSet)
  }, [
    currentLiveTask?.status,
    entriesByTitle,
    existingTitleSet,
    isViewingLatestLive,
    recon,
  ])

  const autoSelectSnapshotKey =
    isViewingLatestLive &&
    currentLiveTask?.status === 'completed' &&
    recon?.schemaVersion === 1
      ? `${currentLiveTask.taskId}:${currentLiveTask.finishedAt ?? ''}`
      : null

  useEffect(() => {
    if (!autoSelectSnapshotKey) return
    if (autoSelectedKeyRef.current === autoSelectSnapshotKey) return
    autoSelectedKeyRef.current = autoSelectSnapshotKey
    setSelectedNewTitles(new Set(autoSparkTitles))
  }, [autoSelectSnapshotKey, autoSparkTitles])

  const categoryItems = useMemo(
    () => (recon?.entries ?? []).filter((item) => item.category === category),
    [category, recon?.entries],
  )

  const sortedItems = useMemo(
    () => sortScanReconciliationItems(categoryItems, category, existingTitleSet),
    [category, categoryItems, existingTitleSet],
  )

  const filteredItems = useMemo(
    () => filterScanReconciliationItems(sortedItems, search, entriesByTitle),
    [entriesByTitle, search, sortedItems],
  )

  const scanRunning = tasks.scanTask?.status === 'running'
  const canStartScan = account.status === 'healthy' && !scanRunning

  const counts = recon?.counts ?? {
    changed: 0,
    noSpark: 0,
    new: 0,
    notObserved: 0,
    unchanged: 0,
  }
  const paged = paginateItems(filteredItems, page, 7)

  function toggleSelectTitle(title: string) {
    setSelectedNewTitles((prev) => {
      const next = new Set(prev)
      if (next.has(title)) next.delete(title)
      else next.add(title)
      return next
    })
  }

  async function handleStartScan() {
    const signal = lifetime.current
    if (!signal || signal.aborted) return
    setError(null)
    setBatchResult(null)
    setSelectedNewTitles(new Set())
    autoSelectedKeyRef.current = null
    try {
      await tasks.startManualScan(account.id)
      if (signal.aborted) return
      setSelectedTaskId('latest')
      setPage(1)
    } catch (err) {
      if (!signal.aborted) setError(err instanceof ApiError ? err.message : '发起扫描失败')
    }
  }

  async function handleCancelScan() {
    const signal = lifetime.current
    if (!signal || signal.aborted) return
    try {
      await tasks.cancelManualScan()
    } catch (err) {
      if (!signal.aborted) setError(err instanceof ApiError ? err.message : '取消扫描失败')
    }
  }

  async function handleBatchImport() {
    const signal = lifetime.current
    if (!signal || signal.aborted || !isViewingLatestLive || !selectedNewTitles.size || batchSubmitting) return
    const picked = (currentLiveTask?.entries ?? []).filter(
      (e) =>
        selectedNewTitles.has(e.title) &&
        !existingTitleSet.has(e.title) &&
        isScanEntryImportable(e),
    )
    if (picked.length === 0) return
    setBatchSubmitting(true)
    setError(null)
    try {
      const res = await api.createTargetsBatch({
        accountId: account.id,
        templateId: defaultTemplateId || undefined,
        items: picked.map((entry) => ({
          nickname: entry.title,
          platformUserId: entry.platformUserId,
          platformHandle: entry.platformHandle,
          platformConversationId: entry.platformConversationId,
          conversationType: entry.conversationType,
          identityStatus: entry.identityStatus,
          conversationStatus: entry.conversationStatus,
          streakDays:
            entry.streakDays != null && entry.streakDays > 0 ? entry.streakDays : undefined,
          sparkDays: entry.streakDays != null && entry.streakDays > 0 ? entry.streakDays : null,
          sparkKind: entry.streakKind,
          sparkLabel: sparkLabelForSnapshot(entry),
        })),
      })
      if (signal.aborted) return
      setBatchResult(res)
      setSelectedNewTitles(new Set())
      await onChanged()
    } catch (err) {
      if (!signal.aborted) setError(err instanceof ApiError ? err.message : '批量导入失败')
    } finally {
      if (!signal.aborted) setBatchSubmitting(false)
    }
  }

  async function handleDeleteNoSpark() {
    const signal = lifetime.current
    if (!signal || signal.aborted || noSparkTargets.length === 0 || deletingNoSpark) return
    const names = noSparkTargets.map((t) => t.nicknameSnapshot).join('、')
    if (
      !window.confirm(
        `确定移除本次扫描确认无火花的 ${noSparkTargets.length} 位好友？\n\n${names}\n\n移除后停止续火并从列表隐藏，历史任务保留审计。`,
      )
    ) {
      return
    }
    setDeletingNoSpark(true)
    setError(null)
    try {
      const results = await Promise.allSettled(
        noSparkTargets.map((t) => api.deleteTarget(t.id)),
      )
      if (signal.aborted) return
      const failed = noSparkTargets.filter((_, idx) => results[idx].status === 'rejected')
      await onChanged()
      if (!signal.aborted && failed.length > 0) {
        setError(`部分好友移除失败：${failed.map((f) => f.nicknameSnapshot).join('、')}`)
      }
    } catch (err) {
      if (!signal.aborted) setError(err instanceof ApiError ? err.message : '移除无火花好友失败')
    } finally {
      if (!signal.aborted) setDeletingNoSpark(false)
    }
  }

  async function handleStartHydration() {
    const signal = lifetime.current
    if (!signal || signal.aborted || unboundUserTargetIds.length === 0) return
    if (
      !window.confirm(
        `将逐个打开 ${unboundUserTargetIds.length} 个尚未绑定稳定 ID 的单人会话以补采官方身份（只读不发消息，可能标记会话已读）。是否继续？`,
      )
    ) {
      return
    }
    setError(null)
    try {
      await tasks.startIdentityHydration(account.id, unboundUserTargetIds)
    } catch (err) {
      if (!signal.aborted) setError(err instanceof ApiError ? err.message : '启动身份补采失败')
    }
  }

  const tabs: PillTabItem<ScanReconciliationCategory>[] = [
    { key: 'new', label: '新会话', count: counts.new },
    { key: 'changed', label: '状态变化', count: counts.changed },
    { key: 'no_spark', label: '无火花', count: counts.noSpark },
    { key: 'not_observed', label: '未观察到', count: counts.notObserved },
    { key: 'unchanged', label: '无变化', count: counts.unchanged },
  ]

  return (
    <DrawerShell
      open
      wide
      title={`${account.displayName} · 会话扫描与对账`}
      subtitle="只读扫描抖音会话列表，刷新官方火花快照并勾选导入新会话"
      onClose={onClose}
    >
      {error && <div className="fc-alert is-error">{error}</div>}
      {batchResult && (
        <div className="fc-alert is-ok">
          已成功导入 {batchResult.created.length} 人，刷新 {batchResult.refreshed.length} 人。
        </div>
      )}

      <div className="fc-card" style={{ padding: 14, gap: 10 }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
          <div>
            <div style={{ fontWeight: 600, fontSize: 13.5 }}>
              {liveTask?.status === 'running'
                ? `正在扫描：${liveTask.stage ?? '读取中'}`
                : viewedSnapshot
                  ? `快照时间：${formatDateTime(viewedSnapshot.finishedAt ?? viewedSnapshot.startedAt)}`
                  : '尚无扫描快照'}
            </div>
            <div className="fc-hint">
              {account.status !== 'healthy'
                ? '账号需处于健康在线状态才可发起扫描'
                : '扫描完成后仅自动同步已有好友快照，陌生会话需在下方手动勾选导入'}
            </div>
          </div>

          <div style={{ display: 'flex', gap: 6 }}>
            {unboundUserTargetIds.length > 0 && account.status === 'healthy' && (
              <button
                type="button"
                className="fc-btn fc-btn-secondary fc-btn-sm"
                disabled={tasks.identityTask?.status === 'running'}
                onClick={() => void handleStartHydration()}
              >
                身份补采 ({unboundUserTargetIds.length})
              </button>
            )}
            {scanRunning && tasks.scanTask?.accountId === account.id ? (
              <button
                type="button"
                className="fc-btn fc-btn-secondary fc-btn-sm"
                onClick={() => void handleCancelScan()}
              >
                取消扫描
              </button>
            ) : (
              <button
                type="button"
                className="fc-btn fc-btn-primary fc-btn-sm"
                disabled={!canStartScan}
                onClick={() => void handleStartScan()}
              >
                开始扫描会话
              </button>
            )}
          </div>
        </div>

        {history.length > 1 && (
          <select
            className="fc-select"
            aria-label="切换查看历史扫描记录"
            value={selectedTaskId}
            onChange={(e) => {
              setSelectedTaskId(e.target.value)
              setPage(1)
            }}
          >
            <option value="latest">最新扫描快照</option>
            {history.map((item) => (
              <option key={item.taskId} value={item.taskId}>
                {formatDateTime(item.finishedAt ?? item.startedAt)} ·{' '}
                {item.source === 'automatic' ? '自动同步' : '手动扫描'}（{item.status}）
              </option>
            ))}
          </select>
        )}
      </div>

      {viewedSnapshot && recon?.schemaVersion === 1 ? (
        <>
          <PillTabs
            items={tabs}
            value={category}
            onChange={(next) => {
              setCategory(next)
              setPage(1)
            }}
            ariaLabel="扫描对账分类"
          />

          <div className="fc-scan-search-row">
            <input
              type="search"
              className="fc-input fc-scan-search-input"
              aria-label="搜索扫描会话"
              placeholder="搜索好友昵称、群名、抖音号或火花状态…"
              value={search}
              onChange={(e) => {
                setSearch(e.target.value)
                setPage(1)
              }}
            />
            {search && (
              <button
                type="button"
                className="fc-btn fc-btn-secondary fc-btn-sm"
                onClick={() => {
                  setSearch('')
                  setPage(1)
                }}
              >
                清空
              </button>
            )}
          </div>

          {category === 'new' && isViewingLatestLive && counts.new > 0 && (
            <div className="fc-preview-stage" style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap' }}>
              <select
                className="fc-select"
                style={{ width: 190, height: 32, fontSize: 12.5 }}
                aria-label="导入时默认绑定模板"
                value={defaultTemplateId}
                onChange={(e) => setDefaultTemplateId(e.target.value)}
              >
                <option value="">导入后暂不绑模板</option>
                {templates.map((t) => (
                  <option key={t.id} value={t.id}>
                    默认绑：{t.name}
                  </option>
                ))}
              </select>

              <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
                <GlassButtonGroup variant="attached" size="sm" aria-label="快捷勾选">
                  <button
                    type="button"
                    className="fc-btn fc-btn-secondary fc-btn-sm"
                    disabled={autoSparkTitles.length === 0 || batchSubmitting}
                    onClick={() => setSelectedNewTitles(new Set(autoSparkTitles))}
                  >
                    仅选有火花 ({autoSparkTitles.length})
                  </button>
                  <button
                    type="button"
                    className="fc-btn fc-btn-secondary fc-btn-sm"
                    disabled={selectedNewTitles.size === 0 || batchSubmitting}
                    onClick={() => setSelectedNewTitles(new Set())}
                  >
                    清空勾选
                  </button>
                </GlassButtonGroup>
                <button
                  type="button"
                  className="fc-btn fc-btn-primary fc-btn-sm"
                  disabled={selectedNewTitles.size === 0 || batchSubmitting}
                  onClick={() => void handleBatchImport()}
                >
                  {batchSubmitting ? '导入中…' : `导入勾选会话 (${selectedNewTitles.size})`}
                </button>
              </div>
            </div>
          )}

          {category === 'no_spark' && isViewingLatestLive && noSparkTargets.length > 0 && (
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8 }}>
              <span className="fc-hint">以下已建档好友在本次扫描中确认为无火花：</span>
              <button
                type="button"
                className="fc-btn fc-btn-danger fc-btn-sm"
                disabled={deletingNoSpark}
                onClick={() => void handleDeleteNoSpark()}
              >
                {deletingNoSpark ? '移除中…' : `一键移除无火花好友 (${noSparkTargets.length})`}
              </button>
            </div>
          )}

          {filteredItems.length === 0 ? (
            <div className="fc-empty" style={{ padding: '24px 16px' }}>
              <span className="fc-hint">
                {categoryItems.length === 0
                  ? '该分类下没有会话条目'
                  : '没有匹配当前搜索关键词的会话条目'}
              </span>
            </div>
          ) : (
            <>
              <div className="fc-kv-list">
                {paged.pageItems.map((item, idx) => {
                  const entry = entriesByTitle.get(item.title)
                  const alreadyExists = existingTitleSet.has(item.title)
                  const selectable =
                    category === 'new' &&
                    isViewingLatestLive &&
                    !alreadyExists &&
                    isScanEntryImportable(entry)

                  return (
                    <div key={`${item.title}-${idx}`} className="fc-kv-row">
                      <label
                        style={{
                          display: 'flex',
                          alignItems: 'center',
                          gap: 8,
                          minWidth: 0,
                          cursor: selectable ? 'pointer' : 'default',
                        }}
                      >
                        {category === 'new' && (
                          <input
                            type="checkbox"
                            className="fc-checkbox"
                            checked={selectable && selectedNewTitles.has(item.title)}
                            disabled={!selectable}
                            onChange={() => toggleSelectTitle(item.title)}
                          />
                        )}
                        <div style={{ minWidth: 0 }}>
                          <div style={{ fontWeight: 600 }}>
                            {item.title}{' '}
                            {item.conversationType === 'group' && (
                              <span className="fc-nav-badge">群</span>
                            )}
                          </div>
                          {category === 'new' && (
                            <div className="fc-hint">
                              {alreadyExists
                                ? '已在当前账号好友列表中'
                                : !isViewingLatestLive
                                  ? '历史快照仅供查看，重新扫描后可勾选导入'
                                  : isScanEntryImportable(entry)
                                    ? '可安全导入'
                                    : '存在同名冲突，暂不可直接批量导入'}
                            </div>
                          )}
                        </div>
                      </label>

                      <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexShrink: 0 }}>
                        {category === 'changed' ? (
                          <>
                            <SparkChip
                              officialDays={item.previous.days}
                              kind={item.previous.kind}
                              label={item.previous.label}
                            />
                            <span style={{ color: 'var(--muted)' }}>→</span>
                            <SparkChip
                              officialDays={item.current.days}
                              kind={item.current.kind}
                              label={item.current.label}
                            />
                          </>
                        ) : (
                          <SparkChip
                            officialDays={item.current.days}
                            kind={item.current.kind}
                            label={item.current.label}
                          />
                        )}
                        {alreadyExists && category === 'new' && (
                          <StatusPill tone="ok">已导入</StatusPill>
                        )}
                      </div>
                    </div>
                  )
                })}
              </div>
              {filteredItems.length > 7 && (
                <PaginationBar
                  compact
                  page={paged.safePage}
                  totalPages={paged.totalPages}
                  totalItems={paged.total}
                  rangeStart={paged.rangeStart}
                  rangeEnd={paged.rangeEnd}
                  onPageChange={setPage}
                />
              )}
            </>
          )}
        </>
      ) : (
        <div className="fc-empty">
          <div style={{ fontWeight: 600 }}>暂无对账明细</div>
          <p className="fc-hint">点击上方「开始扫描会话」，读取完成后在此展示新会话与火花变化。</p>
        </div>
      )}
    </DrawerShell>
  )
}
