import { useCallback, useEffect, useMemo, useState } from 'react'
import { api, ApiError } from '../../api.ts'
import { useDrawerLifetime } from '../../hooks/useDrawerLifetime.ts'
import { dateInAccountTimezone } from '../../lib/date.ts'
import {
  DELETABLE_HISTORY_JOB_STATUSES,
  resolveCleanupBeforeDate,
  shiftIsoDateDays,
  type HistoryCleanupPreset,
} from '../../lib/workspace.ts'
import type {
  Account,
  DeletableHistoryJobStatus,
  JobsCleanupInput,
  JobsCleanupResult,
} from '../../types.ts'
import { GlassCounter } from '../liquid-glass/glass-counter.tsx'
import { GlassSlideToConfirm } from '../liquid-glass/glass-slide-to-confirm.tsx'
import { DrawerShell } from '../ui/DrawerShell.tsx'
import { PillTabs, type PillTabItem } from '../ui/PillTabs.tsx'

export interface JobsCleanupDrawerProps {
  open: boolean
  accounts: Account[]
  selectedAccount: Account | null
  defaultScope: 'current' | 'all'
  onClose: () => void
  onCleaned: (summary: string) => Promise<void> | void
}

const STATUS_OPTIONS: { key: DeletableHistoryJobStatus; label: string; desc: string }[] = [
  { key: 'succeeded', label: '已续焰', desc: '已完成发送的历史成功记录' },
  { key: 'failed_terminal', label: '失败', desc: '终态失败的历史记录（含对应现场截图）' },
  { key: 'cancelled', label: '已取消', desc: '已取消的历史记录' },
]

const PRESET_TABS: PillTabItem<HistoryCleanupPreset>[] = [
  { key: 'all_before_today', label: '今天之前全部' },
  { key: 'older_than_7d', label: '7 天前' },
  { key: 'older_than_30d', label: '30 天前' },
  { key: 'custom', label: '自定义日期' },
]

export function JobsCleanupDrawer(props: JobsCleanupDrawerProps) {
  if (!props.open) return null
  return <JobsCleanupForm {...props} key={props.selectedAccount?.id ?? ''} />
}

function JobsCleanupForm({
  accounts,
  selectedAccount,
  defaultScope,
  onClose,
  onCleaned,
}: JobsCleanupDrawerProps) {
  const lifetime = useDrawerLifetime()
  const [scope, setScope] = useState<'current' | 'all'>(
    selectedAccount ? defaultScope : 'all',
  )
  const [preset, setPreset] = useState<HistoryCleanupPreset>('all_before_today')
  const referenceTimeZone = selectedAccount?.timezone ?? accounts[0]?.timezone ?? 'Asia/Shanghai'
  const todayIso = useMemo(
    () => dateInAccountTimezone(new Date(), referenceTimeZone),
    [referenceTimeZone],
  )
  const yesterdayIso = shiftIsoDateDays(todayIso, -1) ?? todayIso
  const [customDate, setCustomDate] = useState(() => shiftIsoDateDays(todayIso, -7) ?? yesterdayIso)
  const [selectedStatuses, setSelectedStatuses] = useState<DeletableHistoryJobStatus[]>([
    ...DELETABLE_HISTORY_JOB_STATUSES,
  ])
  const [previewOutcome, setPreviewOutcome] = useState<{
    query: JobsCleanupInput
    result: JobsCleanupResult | null
  } | null>(null)
  const [executing, setExecuting] = useState(false)
  const [error, setError] = useState<string | null>(null)

  const selectedAccountId = selectedAccount?.id ?? null
  const effectiveAccountId =
    scope === 'current' && selectedAccountId ? selectedAccountId : null
  const beforeDate = resolveCleanupBeforeDate(todayIso, preset, customDate)
  const customDateInvalid =
    preset === 'custom' && (!beforeDate || beforeDate >= todayIso)
  const previewQuery = useMemo<JobsCleanupInput | null>(
    () => selectedStatuses.length > 0 && !customDateInvalid
      ? { accountId: effectiveAccountId, beforeDate, statuses: selectedStatuses, dryRun: true }
      : null,
    [beforeDate, customDateInvalid, effectiveAccountId, selectedStatuses],
  )
  const preview = previewOutcome?.query === previewQuery ? previewOutcome.result : null
  const loadingPreview = Boolean(previewQuery && previewOutcome?.query !== previewQuery)

  useEffect(() => {
    if (!previewQuery) return
    const controller = new AbortController()
    const signal = controller.signal
    const drawerSignal = lifetime.current
    setError(null)
    const timer = window.setTimeout(async () => {
      try {
        const result = await api.cleanupJobs(previewQuery, { signal })
        if (signal.aborted || drawerSignal?.aborted) return
        setPreviewOutcome({ query: previewQuery, result })
      } catch (err) {
        if (signal.aborted || drawerSignal?.aborted) return
        setPreviewOutcome({ query: previewQuery, result: null })
        setError(err instanceof ApiError ? err.message : '预览可清理历史数量失败')
      }
    }, 200)
    return () => {
      window.clearTimeout(timer)
      controller.abort()
    }
  }, [lifetime, previewQuery])

  function toggleStatus(status: DeletableHistoryJobStatus) {
    if (executing) return
    setSelectedStatuses((prev) =>
      prev.includes(status) ? prev.filter((item) => item !== status) : [...prev, status],
    )
  }

  const handleSafeClose = useCallback(() => {
    if (executing) return
    onClose()
  }, [executing, onClose])

  async function handleConfirmCleanup() {
    const signal = lifetime.current
    if (!signal || signal.aborted || !previewQuery || !canExecute) return
    setExecuting(true)
    setError(null)
    try {
      const result = await api.cleanupJobs({
        ...previewQuery,
        dryRun: false,
      })
      if (signal.aborted) return
      const parts = [`已清理 ${result.deletedCount} 条历史记录`]
      if (result.cleanedScreenshots > 0) {
        parts.push(`释放 ${result.cleanedScreenshots} 张关联诊断截图`)
      }
      await onCleaned(parts.join('，'))
      if (!signal.aborted) onClose()
    } catch (err) {
      if (!signal.aborted) setError(err instanceof ApiError ? err.message : '批量清理历史记录失败')
      throw err
    } finally {
      if (!signal.aborted) setExecuting(false)
    }
  }

  const protectedTotal = preview
    ? preview.protectedTodayCount +
      preview.protectedReviewCount +
      preview.protectedActiveCount
    : 0

  const canExecute =
    !loadingPreview &&
    !executing &&
    !customDateInvalid &&
    selectedStatuses.length > 0 &&
    Boolean(preview && preview.matchedCount > 0)

  const footer = (
    <div className="fc-drawer-footer-row">
      <button
        type="button"
        className="fc-btn fc-btn-secondary"
        disabled={executing}
        onClick={onClose}
      >
        取消
      </button>
      <div style={{ flex: 1, minWidth: 0 }}>
        <GlassSlideToConfirm
          key={`${scope}-${preset}-${customDate}-${selectedStatuses.join(',')}-${preview?.matchedCount ?? 0}`}
          size="sm"
          fillClassName="bg-danger-fill text-white"
          disabled={!canExecute}
          pendingLabel="正在清理终态历史与截图…"
          successLabel="历史清理完成"
          errorLabel="清理失败，右滑重试"
          onConfirm={handleConfirmCleanup}
        >
          {preview && preview.matchedCount > 0
            ? `右滑不可逆清理 ${preview.matchedCount} 条历史`
            : '无可清理记录'}
        </GlassSlideToConfirm>
      </div>
    </div>
  )

  return (
    <DrawerShell
      open
      title="批量清理历史记录"
      subtitle="只清理早于账号今日的终态历史，严格保护当日防重发与待人工复核记录"
      footer={footer}
      onClose={handleSafeClose}
    >
      {error && <div className="fc-alert is-error">{error}</div>}

      <div className="fc-alert is-warn">
        清理历史记录不会倒扣好友的本地累计火花天数，但「记录与统计」中的成功率、累计成功次数与连续成功天数会按剩余记录重算。
      </div>

      {selectedAccount && (
        <div className="fc-field">
          <div className="fc-label">
            <span>清理账号范围</span>
          </div>
          <PillTabs<'current' | 'all'>
            items={[
              { key: 'current', label: `仅「${selectedAccount.displayName}」` },
              { key: 'all', label: '全部账号' },
            ]}
            value={scope}
            onChange={(next) => {
              if (!executing) setScope(next)
            }}
            ariaLabel="选择批量清理的账号范围"
          />
        </div>
      )}

      <div className="fc-field">
        <div className="fc-label">
          <span>清理时间范围</span>
          <span className="fc-hint">自动保护所属账号今日（{todayIso}）及未来记录</span>
        </div>
        <PillTabs<HistoryCleanupPreset>
          items={PRESET_TABS}
          value={preset}
          onChange={(next) => {
            if (!executing) setPreset(next)
          }}
          ariaLabel="选择历史清理时间范围"
        />

        {preset === 'custom' && (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 4, marginTop: 4 }}>
            <label className="fc-hint" htmlFor="fc-cleanup-before-date">
              清理该业务日期及之前的终态历史（最晚可选择 {yesterdayIso}）：
            </label>
            <input
              id="fc-cleanup-before-date"
              type="date"
              className="fc-input fc-mono"
              max={yesterdayIso}
              disabled={executing}
              value={customDate}
              onChange={(e) => setCustomDate(e.target.value)}
            />
            {customDateInvalid && (
              <span style={{ fontSize: 12, color: 'var(--err)' }}>
                请选择早于今日（{todayIso}）的有效日期。
              </span>
            )}
          </div>
        )}
      </div>

      <div className="fc-field">
        <div className="fc-label">
          <span>包含的任务终态</span>
          <span className="fc-hint">待人工复核与进行中/待重试始终受保护</span>
        </div>
        <div className="fc-cleanup-status-list">
          {STATUS_OPTIONS.map((opt) => {
            const checked = selectedStatuses.includes(opt.key)
            return (
              <label
                key={opt.key}
                className={`fc-cleanup-status-item${checked ? ' is-checked' : ''}`}
              >
                <input
                  type="checkbox"
                  checked={checked}
                  disabled={executing}
                  onChange={() => toggleStatus(opt.key)}
                />
                <div style={{ minWidth: 0 }}>
                  <div style={{ fontWeight: 600, fontSize: 13 }}>{opt.label}</div>
                  <div className="fc-hint">{opt.desc}</div>
                </div>
              </label>
            )
          })}
        </div>
        {selectedStatuses.length === 0 && (
          <span style={{ fontSize: 12, color: 'var(--err)' }}>请至少勾选一种终态状态。</span>
        )}
      </div>

      <section className="fc-card" aria-label="清理影响预览" style={{ padding: 14, gap: 10 }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
          <span style={{ fontWeight: 600, fontSize: 13.5 }}>清理前预览</span>
          {loadingPreview && <span className="fc-hint">正在统计…</span>}
        </div>

        {!preview ? (
          <div className="fc-hint">
            {loadingPreview
              ? '正在按所选条件核对可清理与受保护记录…'
              : '调整上方筛选条件后将实时显示可清理数量。'}
          </div>
        ) : (
          <div className="fc-kv-list">
            <div className="fc-kv-row">
              <span>预计可清理历史</span>
              <strong
                className="fc-mono"
                style={{
                  color: preview.matchedCount > 0 ? 'var(--err)' : 'var(--muted)',
                  fontSize: 14,
                }}
              >
                <GlassCounter value={preview.matchedCount} /> 条
              </strong>
            </div>
            <div className="fc-kv-row">
              <span>预计释放关联截图</span>
              <span className="fc-mono">
                {preview.estimatedScreenshots == null ? '—' : <><GlassCounter value={preview.estimatedScreenshots} follow /> 张</>}
              </span>
            </div>
            <div className="fc-kv-row">
              <span style={{ color: 'var(--muted)' }}>受保护自动保留（总计）</span>
              <span className="fc-mono">
                <GlassCounter value={protectedTotal} /> 条
              </span>
            </div>
            {preview.protectedTodayCount > 0 && (
              <div className="fc-kv-row">
                <span style={{ color: 'var(--muted)' }}>· 当日 / 未来防重发保护</span>
                <span className="fc-mono">{preview.protectedTodayCount} 条</span>
              </div>
            )}
            {preview.protectedReviewCount > 0 && (
              <div className="fc-kv-row">
                <span style={{ color: 'var(--warn)' }}>· 待人工复核（需先终裁）</span>
                <span className="fc-mono" style={{ color: 'var(--warn)' }}>
                  {preview.protectedReviewCount} 条
                </span>
              </div>
            )}
            {preview.protectedActiveCount > 0 && (
              <div className="fc-kv-row">
                <span style={{ color: 'var(--muted)' }}>· 进行中 / 待重试任务</span>
                <span className="fc-mono">{preview.protectedActiveCount} 条</span>
              </div>
            )}
          </div>
        )}
      </section>
    </DrawerShell>
  )
}
