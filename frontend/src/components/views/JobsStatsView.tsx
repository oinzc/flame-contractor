import { useEffect, useMemo, useState } from 'react'
import { api, ApiError } from '../../api.ts'
import { useCardPaginationCapacity } from '../../hooks/useViewportPageSize.ts'
import { dateInAccountTimezone } from '../../lib/date.ts'
import {
  FAILURE_CLASS_LABELS,
  JOB_STATUS_LABELS,
  JOB_STATUS_LIGHT_TONES,
  formatDateTime,
} from '../../lib/format.ts'
import { formatSlotBadge } from '../../lib/pagination.ts'
import { evaluateJobDeleteGuard, formatJobTemplateLabel } from '../../lib/workspace.ts'
import type {
  Account,
  ContractTarget,
  JobsPageData,
  MessageTemplate,
  SendJob,
  StatsSummary,
} from '../../types.ts'
import { GlassCounter } from '../liquid-glass/glass-counter.tsx'
import { DownloadIcon, TrashIcon } from '../ui/Icons.tsx'
import { PaginationBar } from '../ui/PaginationBar.tsx'
import { PillTabs, type PillTabItem } from '../ui/PillTabs.tsx'
import { StatusPill } from '../ui/StatusPill.tsx'

export interface JobsStatsViewProps {
  accounts: Account[]
  selectedAccount: Account | null
  targets: ContractTarget[]
  templates: MessageTemplate[]
  selectedJobId: string | null
  refreshRevision?: number
  externalNotice?: { id: number; text: string } | null
  onInspectJob: (jobId: string) => void
  onOpenCleanup: (defaultScope: ScopeKey) => void
  onJobDeleted?: (jobId: string) => void
  onChanged: () => Promise<void> | void
}

type ScopeKey = 'current' | 'all'
type StatusFilterKey = '' | 'succeeded' | 'failed_retryable,failed_terminal' | 'unknown_requires_review'

export function JobsStatsView({
  accounts,
  selectedAccount,
  targets,
  templates,
  selectedJobId,
  refreshRevision = 0,
  externalNotice = null,
  onInspectJob,
  onOpenCleanup,
  onJobDeleted,
  onChanged,
}: JobsStatsViewProps) {
  const [scope, setScope] = useState<ScopeKey>(selectedAccount ? 'current' : 'all')
  const [statusFilter, setStatusFilter] = useState<StatusFilterKey>('')
  const effectiveAccountId =
    scope === 'current' && selectedAccount ? selectedAccount.id : undefined
  const [pagination, setPagination] = useState({ accountId: effectiveAccountId, page: 1 })
  const page = pagination.accountId === effectiveAccountId ? pagination.page : 1

  const [jobsResult, setJobsResult] = useState<{
    accountId: string | undefined
    status: StatusFilterKey
    data: JobsPageData
  } | null>(null)
  const accountResult = jobsResult?.accountId === effectiveAccountId ? jobsResult : null
  const jobsData = accountResult?.status === statusFilter ? accountResult.data : null
  const [summary, setSummary] = useState<{
    accountId: string | undefined
    data: StatsSummary | null
    error?: string
  } | null>(null)
  const [retry, setRetry] = useState(0)
  const scopedSummary = summary?.accountId === effectiveAccountId ? summary : null
  const stats = scopedSummary?.data
  const scopeLabel = effectiveAccountId ? '本号' : '全部账号'
  const waiting = scopedSummary?.error ? '加载失败' : '统计加载中…'
  const [loading, setLoading] = useState(true)
  const [exporting, setExporting] = useState(false)
  const [deletingJobId, setDeletingJobId] = useState<string | null>(null)
  const [notice, setNotice] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    if (externalNotice) {
      setError(null)
      setNotice(externalNotice.text)
    }
  }, [externalNotice])

  const { cardRef, pageSize, showPagination, measured } = useCardPaginationCapacity(
    jobsData?.total ?? null,
    {
      headerPx: 38,
      footerPx: 44,
      rowPx: 47,
      minRows: 5,
      maxRows: 20,
    },
  )

  useEffect(() => {
    const controller = new AbortController()
    api
      .statsSummary(effectiveAccountId, { signal: controller.signal })
      .then((data) => {
        if (!controller.signal.aborted) setSummary({ accountId: effectiveAccountId, data })
      })
      .catch((err) => {
        if (!controller.signal.aborted) {
          setSummary({
            accountId: effectiveAccountId,
            data: null,
            error: err instanceof ApiError ? err.message : '加载统计失败',
          })
        }
      })
    return () => controller.abort()
  }, [effectiveAccountId, refreshRevision, retry])

  const totalItems = jobsData?.total ?? 0
  const totalPages = Math.max(1, Math.ceil(totalItems / pageSize))
  const safePage = jobsData ? Math.min(totalPages, Math.max(1, page)) : Math.max(1, page)
  const offset = (safePage - 1) * pageSize

  useEffect(() => {
    if (pagination.accountId !== effectiveAccountId || (jobsData && page !== safePage)) {
      setPagination({ accountId: effectiveAccountId, page: safePage })
    }
  }, [effectiveAccountId, jobsData, page, pagination.accountId, safePage])

  useEffect(() => {
    if (!measured) return undefined
    const controller = new AbortController()
    setLoading(true)
    setError(null)
    api
      .listJobs({
        limit: pageSize,
        offset,
        accountId: effectiveAccountId,
        status: statusFilter || undefined,
      }, { signal: controller.signal })
      .then((data) => {
        if (!controller.signal.aborted) {
          setJobsResult({ accountId: effectiveAccountId, status: statusFilter, data })
        }
      })
      .catch((err) => {
        if (!controller.signal.aborted) {
          setError(err instanceof ApiError ? err.message : '加载任务记录失败')
        }
      })
      .finally(() => {
        if (!controller.signal.aborted) setLoading(false)
      })
    return () => controller.abort()
  }, [effectiveAccountId, measured, offset, pageSize, refreshRevision, statusFilter])

  const accountsById = useMemo(() => new Map(accounts.map((a) => [a.id, a])), [accounts])
  const targetsById = useMemo(() => new Map(targets.map((t) => [t.id, t])), [targets])
  const templatesById = useMemo(() => new Map(templates.map((t) => [t.id, t])), [templates])
  const accountTodayById = useMemo(() => {
    const now = new Date()
    return new Map(
      accounts.map((acct) => [acct.id, dateInAccountTimezone(now, acct.timezone || 'Asia/Shanghai')]),
    )
  }, [accounts, refreshRevision])
  const fallbackTodayIso = useMemo(
    () => dateInAccountTimezone(new Date(), selectedAccount?.timezone ?? 'Asia/Shanghai'),
    [selectedAccount?.timezone, refreshRevision],
  )

  const statusCounts = accountResult?.data.statusCounts ?? {}
  const failedCount =
    (statusCounts.failed_retryable ?? 0) + (statusCounts.failed_terminal ?? 0)
  const allCount = Object.values(statusCounts).reduce((sum, n) => sum + n, 0)

  const statusTabs: PillTabItem<StatusFilterKey>[] = [
    { key: '', label: '全部', count: allCount },
    { key: 'succeeded', label: '已续焰', count: statusCounts.succeeded ?? 0 },
    { key: 'failed_retryable,failed_terminal', label: '失败', count: failedCount },
    {
      key: 'unknown_requires_review',
      label: '待复核',
      count: statusCounts.unknown_requires_review ?? 0,
    },
  ]

  async function handleExportCsv() {
    setExporting(true)
    setError(null)
    setNotice(null)
    try {
      await api.downloadStatsCsv(effectiveAccountId)
    } catch (err) {
      setError(err instanceof ApiError ? err.message : '导出 CSV 失败')
    } finally {
      setExporting(false)
    }
  }

  async function handleDeleteJob(job: SendJob, targetName: string) {
    if (
      !window.confirm(
        `确定删除「${targetName}」在 ${job.businessDate.slice(0, 10)} 的历史发送记录？删除后不可恢复，关联现场截图将一并清理。`,
      )
    ) {
      return
    }
    setDeletingJobId(job.id)
    setError(null)
    setNotice(null)
    try {
      await api.deleteJob(job.id)
      onJobDeleted?.(job.id)
      setNotice(`已删除 ${job.businessDate.slice(0, 10)} 的历史记录`)
      await onChanged()
    } catch (err) {
      setError(err instanceof ApiError ? err.message : '删除历史记录失败')
    } finally {
      setDeletingJobId(null)
    }
  }

  const dailySlice = stats?.daily.slice(-14) ?? []
  const maxDailyTotal = Math.max(1, ...dailySlice.map((d) => d.total))

  return (
    <>
      <header className="fc-page-header">
        <div>
          <div className="fc-page-title-row">
            <h1 className="fc-page-title">记录与统计</h1>
            {selectedAccount && scope === 'current' && (
              <StatusPill tone="neutral">{selectedAccount.displayName}</StatusPill>
            )}
          </div>
          <p className="fc-page-meta">
            统计和 CSV 跟随账号范围，状态筛选只影响下方记录。
          </p>
        </div>

        <div className="fc-page-actions">
          <button
            type="button"
            className="fc-btn fc-btn-secondary"
            onClick={() => {
              setError(null)
              setNotice(null)
              onOpenCleanup(scope)
            }}
          >
            <TrashIcon width={14} height={14} /> 清理历史记录
          </button>
          <button
            type="button"
            className="fc-btn fc-btn-secondary"
            disabled={exporting}
            onClick={() => void handleExportCsv()}
          >
            <DownloadIcon /> {exporting ? '导出中…' : `导出${scopeLabel} CSV`}
          </button>
        </div>
      </header>

      <div className="fc-toolbar">
        <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap', alignItems: 'center' }}>
          {selectedAccount && (
            <PillTabs<ScopeKey>
              items={[
                { key: 'current', label: `仅看「${selectedAccount.displayName}」` },
                { key: 'all', label: '全部账号汇总' },
              ]}
              value={scope}
              onChange={setScope}
              ariaLabel="切换任务记录账号范围"
            />
          )}
          <PillTabs<StatusFilterKey>
            items={statusTabs}
            value={statusFilter}
            onChange={(next) => {
              setStatusFilter(next)
              setPagination({ accountId: effectiveAccountId, page: 1 })
            }}
            ariaLabel="按任务状态筛选"
          />
        </div>
      </div>

      <div className="fc-stage">
        {error && <div className="fc-alert is-error">{error}</div>}
        {notice && <div className="fc-alert is-ok">{notice}</div>}

        {scopedSummary?.error && (
          <div className="fc-alert is-error" role="alert">
            {scopedSummary.error}{' '}
            <button
              type="button"
              className="fc-btn fc-btn-secondary"
              onClick={() => { setSummary(null); setRetry((current) => current + 1) }}
            >重新加载统计</button>
          </div>
        )}
        <div className="fc-stats-grid" aria-busy={!scopedSummary}>
          <div className="fc-stat-card">
            <div className="fc-stat-label">{scopeLabel}近 {stats?.windowDays ?? 30} 日成功率</div>
            <div className="fc-stat-value">
              {stats && stats.successRate !== null
                ? `${(stats.successRate * 100).toFixed(1)}%`
                : '—'}
            </div>
            <div className="fc-hint">
              {stats ? `成功 ${stats.succeededJobs} / ${stats.totalJobs} 次` : waiting}
            </div>
          </div>

          <div className="fc-stat-card">
            <div className="fc-stat-label">{scopeLabel}累计成功续火</div>
            <div className="fc-stat-value">
              <span hidden={stats?.cumulativeSuccesses == null}>
                <GlassCounter value={summary?.data?.cumulativeSuccesses ?? 0} follow /> 次
              </span>
              {stats?.cumulativeSuccesses == null && '—'}
            </div>
            <div className="fc-hint">{stats ? '按保留的历史记录计算' : waiting}</div>
          </div>

          <div className="fc-stat-card">
            <div className="fc-stat-label">{scopeLabel}连续成功天数</div>
            <div className="fc-stat-value">
              {stats ? (
                <>
                  <GlassCounter value={stats.currentSuccessStreak} /> 天
                </>
              ) : (
                '—'
              )}
            </div>
            <div className="fc-hint">
              {stats ? `近 ${stats.windowDays} 日最佳 ${stats.bestSuccessStreak} 天` : waiting}
            </div>
          </div>

          <div className="fc-stat-card">
            <div className="fc-stat-label">
              {scopeLabel}待人工复核
            </div>
            <div
              className="fc-stat-value"
              style={{
                color:
                  (statusCounts.unknown_requires_review ?? 0) > 0
                    ? 'var(--warn)'
                    : 'var(--ink)',
              }}
            >
              {accountResult ? <GlassCounter value={statusCounts.unknown_requires_review ?? 0} /> : '—'}
            </div>
            <div className="fc-hint">未确认前绝不自动重发</div>
          </div>

          <div className="fc-stat-card">
            <div className="fc-stat-label">{scopeLabel}每日投递趋势</div>
            {dailySlice.length === 0 ? (
              <div className="fc-mini-bars" style={{ alignItems: 'center' }}>
                <span className="fc-hint">{stats ? '暂无按日统计数据' : waiting}</span>
              </div>
            ) : (
              <div className="fc-mini-bars" aria-label="近期每日投递柱状分布">
                {dailySlice.map((row) => {
                  const heightPct = Math.max(14, Math.round((row.total / maxDailyTotal) * 100))
                  const hasIssue = row.failed > 0 || row.unknown > 0
                  return (
                    <div
                      key={row.date}
                      className={`fc-mini-bar${hasIssue ? ' has-issue' : ''}`}
                      style={{ height: `${heightPct}%` }}
                      title={`${row.date}：成功 ${row.succeeded} / 失败 ${row.failed} / 待复核 ${row.unknown}`}
                    />
                  )
                })}
              </div>
            )}
          </div>
        </div>

        <div className="fc-paged-card" ref={cardRef}>
          {loading && !jobsData ? (
            <div className="fc-paged-body" style={{ padding: 20 }}>
              <div className="fc-hint">正在加载发送记录…</div>
            </div>
          ) : !jobsData || jobsData.items.length === 0 ? (
            <div className="fc-paged-body" style={{ justifyContent: 'center', padding: 24 }}>
              <div style={{ textAlign: 'center' }}>
                <div style={{ fontWeight: 600 }}>当前筛选条件下暂无任务记录</div>
                <p className="fc-hint" style={{ marginTop: 4 }}>
                  切换状态胶囊或账号范围可查看其他流水。
                </p>
              </div>
            </div>
          ) : (
            <>
              <div className="fc-paged-body">
                <table className="fc-table" aria-label="发送任务流水表">
                  <thead>
                    <tr>
                      <th>业务日期 · 更新时间</th>
                      {scope === 'all' && <th>所属账号</th>}
                      <th>发送对象</th>
                      <th>模板 · 触发方式</th>
                      <th>状态与原因</th>
                      <th style={{ textAlign: 'right' }}>操作</th>
                    </tr>
                  </thead>
                  <tbody>
                    {jobsData.items.slice(0, pageSize).map((job) => {
                      const acctName = accountsById.get(job.accountId)?.displayName ?? '已删账号'
                      const targetName =
                        targetsById.get(job.targetId)?.nicknameSnapshot ?? '已移除会话'
                      const tplName = formatJobTemplateLabel(job, templatesById)
                      const isReview = job.status === 'unknown_requires_review'
                      const isSelected = selectedJobId === job.id
                      const deleteGuard = evaluateJobDeleteGuard(
                        job,
                        accountTodayById.get(job.accountId) ?? fallbackTodayIso,
                      )
                      const isDeleting = deletingJobId === job.id

                      return (
                        <tr
                          key={job.id}
                          className={`fc-row-clickable${isSelected ? ' is-selected' : ''}`}
                          tabIndex={0}
                          onClick={() => onInspectJob(job.id)}
                          onKeyDown={(e) => {
                            if (e.target !== e.currentTarget) return
                            if (e.key === 'Enter' || e.key === ' ') {
                              e.preventDefault()
                              onInspectJob(job.id)
                            }
                          }}
                        >
                          <td className="fc-mono">
                            <div style={{ fontWeight: 600, lineHeight: '17px' }}>
                              {job.businessDate.slice(0, 10)}
                            </div>
                            <div style={{ fontSize: 11.5, lineHeight: '15px', color: 'var(--muted)' }}>
                              {formatDateTime(job.updatedAt)}
                            </div>
                          </td>
                          {scope === 'all' && <td>{acctName}</td>}
                          <td style={{ fontWeight: 600 }}>{targetName}</td>
                          <td title={job.messageSlotId}>
                            <div style={{ lineHeight: '17px' }}>{tplName}</div>
                            <div
                              className="fc-mono"
                              style={{ fontSize: 11.5, lineHeight: '15px', color: 'var(--muted)' }}
                            >
                              {formatSlotBadge(job.messageSlotId)}
                            </div>
                          </td>
                          <td>
                            <div style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}>
                              <StatusPill tone={JOB_STATUS_LIGHT_TONES[job.status]}>
                                {JOB_STATUS_LABELS[job.status]}
                              </StatusPill>
                              {job.failureClass && (
                                <span style={{ fontSize: 11.5, color: 'var(--warn)' }}>
                                  {FAILURE_CLASS_LABELS[job.failureClass]}
                                </span>
                              )}
                            </div>
                          </td>
                          <td
                            style={{ textAlign: 'right', whiteSpace: 'nowrap' }}
                            onClick={(e) => e.stopPropagation()}
                          >
                            <div style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                              {isReview ? (
                                <button
                                  type="button"
                                  className="fc-btn fc-btn-secondary fc-btn-sm"
                                  onClick={() => onInspectJob(job.id)}
                                >
                                  查看现场
                                </button>
                              ) : (
                                <button
                                  type="button"
                                  className="fc-btn fc-btn-ghost fc-btn-sm"
                                  onClick={() => onInspectJob(job.id)}
                                >
                                  详情
                                </button>
                              )}
                              <button
                                type="button"
                                className="fc-btn fc-btn-ghost fc-btn-icon"
                                aria-label={`删除 ${targetName} ${job.businessDate.slice(0, 10)} 历史记录`}
                                title={deleteGuard.deletable ? '删除该条历史记录' : deleteGuard.reason}
                                disabled={!deleteGuard.deletable || isDeleting}
                                onClick={() => void handleDeleteJob(job, targetName)}
                              >
                                <TrashIcon width={14} height={14} />
                              </button>
                            </div>
                          </td>
                        </tr>
                      )
                    })}
                  </tbody>
                </table>
              </div>

              {(showPagination || jobsData.total > pageSize) && (
                <PaginationBar
                  page={safePage}
                  totalPages={totalPages}
                  totalItems={jobsData.total}
                  rangeStart={offset + 1}
                  rangeEnd={offset + Math.min(jobsData.items.length, pageSize)}
                  onPageChange={(next) => setPagination({ accountId: effectiveAccountId, page: next })}
                />
              )}
            </>
          )}
        </div>
      </div>
    </>
  )
}
