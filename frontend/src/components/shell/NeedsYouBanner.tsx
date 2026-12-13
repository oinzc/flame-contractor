import { useState } from 'react'
import { api, ApiError } from '../../api.ts'
import { paginateItems } from '../../lib/pagination.ts'
import type { AccountAttentionItem } from '../../lib/workspace.ts'
import type { DrawerState } from '../../types.ts'
import { GlassButton } from '../liquid-glass/glass-button.tsx'
import { GlassButtonGroup } from '../liquid-glass/glass-button-group.tsx'
import { useGlassToast } from '../liquid-glass/glass-toast.tsx'
import { PaginationBar } from '../ui/PaginationBar.tsx'

export interface NeedsYouBannerProps {
  items: AccountAttentionItem[]
  onOpenDrawer: (drawer: DrawerState) => void
  onChanged: () => Promise<void> | void
}

export function NeedsYouBanner({ items, onOpenDrawer, onChanged }: NeedsYouBannerProps) {
  const toast = useGlassToast()
  const [busyJobId, setBusyJobId] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [page, setPage] = useState(1)

  if (items.length === 0) return null

  const paged = paginateItems(items, page, 2)

  async function handleConfirm(jobId: string) {
    setBusyJobId(jobId)
    setError(null)
    try {
      await api.confirmJobSent(jobId)
      toast.push({ tone: 'ok', message: '已人工确认该条续火任务发送成功' })
      await onChanged()
    } catch (err) {
      const msg = err instanceof ApiError ? err.message : '确认失败，请重试'
      setError(msg)
      toast.push({ tone: 'error', message: msg })
    } finally {
      setBusyJobId(null)
    }
  }

  async function handleRelease(jobId: string) {
    setBusyJobId(jobId)
    setError(null)
    try {
      await api.releaseJob(jobId)
      toast.push({ tone: 'info', message: '已释放复核锁定，可重新评估今日发送' })
      await onChanged()
    } catch (err) {
      const msg = err instanceof ApiError ? err.message : '放行失败，请重试'
      setError(msg)
      toast.push({ tone: 'error', message: msg })
    } finally {
      setBusyJobId(null)
    }
  }

  return (
    <section className="fc-needs-you" aria-label="待你确认事项">
      {error && <div className="fc-alert is-error">{error}</div>}
      {paged.pageItems.map((item) => {
        if (item.kind === 'account_status') {
          return (
            <div key={item.id} className="fc-needs-you-row">
              <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                <span className="fc-nav-badge is-warn">账号需处理</span>
                <span>{item.message}</span>
              </div>
              <GlassButton
                type="button"
                material="tinted"
                className="fc-btn fc-btn-primary fc-btn-sm"
                onClick={() => onOpenDrawer({ kind: 'account-manage' })}
              >
                去扫码处理
              </GlassButton>
            </div>
          )
        }

        const busy = busyJobId === item.job.id
        return (
          <div key={item.id} className="fc-needs-you-row">
            <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
              <span className="fc-nav-badge is-warn">待人工复核</span>
              <span>{item.message}</span>
            </div>
            <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
              <GlassButtonGroup variant="attached" size="sm" aria-label="人工复核操作">
                <button
                  type="button"
                  className="fc-btn fc-btn-secondary fc-btn-sm"
                  onClick={() =>
                    onOpenDrawer({
                      kind: 'job-detail',
                      jobId: item.job.id,
                    })
                  }
                >
                  核对记录
                </button>
                <button
                  type="button"
                  className="fc-btn fc-btn-secondary fc-btn-sm"
                  disabled={busy}
                  onClick={() => void handleRelease(item.job.id)}
                >
                  释放重算
                </button>
              </GlassButtonGroup>
              <GlassButton
                type="button"
                material="tinted"
                className="fc-btn fc-btn-primary fc-btn-sm"
                disabled={busy}
                onClick={() => void handleConfirm(item.job.id)}
              >
                确认已发
              </GlassButton>
            </div>
          </div>
        )
      })}
      {paged.totalPages > 1 && (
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
    </section>
  )
}
