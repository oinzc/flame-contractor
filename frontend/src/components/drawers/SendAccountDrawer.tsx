import { useEffect, useMemo, useState } from 'react'
import { api, ApiError } from '../../api.ts'
import type { BackgroundTasksController } from '../../hooks/useBackgroundTasks.ts'
import { useDrawerLifetime } from '../../hooks/useDrawerLifetime.ts'
import { paginateItems } from '../../lib/pagination.ts'
import { mergeAccountSendPreview, type TargetDaySummary } from '../../lib/workspace.ts'
import type { Account, ContractTarget, SendPreviewRead } from '../../types.ts'
import { GlassButton } from '../liquid-glass/glass-button.tsx'
import { GlassSlideToConfirm } from '../liquid-glass/glass-slide-to-confirm.tsx'
import { useGlassToast } from '../liquid-glass/glass-toast.tsx'
import { DrawerShell } from '../ui/DrawerShell.tsx'
import { PaginationBar } from '../ui/PaginationBar.tsx'
import { StatusPill } from '../ui/StatusPill.tsx'

export interface SendAccountDrawerProps {
  open: boolean
  account: Account | null
  targets: ContractTarget[]
  dayMap: Map<string, TargetDaySummary>
  tasks: BackgroundTasksController
  onClose: () => void
}

export function SendAccountDrawer(props: SendAccountDrawerProps) {
  if (!props.open || !props.account) return null
  return <SendAccountContent {...props} key={props.account.id} account={props.account} />
}

function SendAccountContent({
  account,
  targets,
  dayMap,
  tasks,
  onClose,
}: Omit<SendAccountDrawerProps, 'account'> & { account: Account }) {
  const toast = useGlassToast()
  const lifetime = useDrawerLifetime()
  const [preview, setPreview] = useState<SendPreviewRead | null>(null)
  const [loading, setLoading] = useState(true)
  const [force, setForce] = useState(false)
  const [page, setPage] = useState(1)
  const [submitting, setSubmitting] = useState(false)
  const [error, setError] = useState<string | null>(null)

  const accountId = account.id
  useEffect(() => {
    const controller = new AbortController()
    const signal = controller.signal
    const drawerSignal = lifetime.current
    const isCurrent = () => !signal.aborted && !drawerSignal?.aborted
    api
      .sendPreview(accountId, { signal })
      .then((res) => {
        if (isCurrent()) setPreview(res)
      })
      .catch((err) => {
        if (isCurrent()) {
          setError(err instanceof ApiError ? err.message : '读取整号发送预览失败')
        }
      })
      .finally(() => {
        if (isCurrent()) setLoading(false)
      })
    return () => controller.abort()
  }, [accountId, lifetime])

  const accountTargets = useMemo(
    () => targets.filter((t) => t.accountId === accountId && t.deletedAt === null),
    [accountId, targets],
  )

  const rows = useMemo(
    () => mergeAccountSendPreview(accountTargets, dayMap, preview, force),
    [accountTargets, dayMap, preview, force],
  )

  const paged = useMemo(() => paginateItems(rows, page, 7), [rows, page])
  const willSendCount = rows.filter((r) => r.willSend).length
  const canStart =
    account.enabled && account.status === 'healthy' && !loading && willSendCount > 0 && !submitting

  function handleStartSend() {
    const signal = lifetime.current
    if (!signal || signal.aborted || !canStart) return
    setSubmitting(true)
    toast.push({
      tone: force ? 'warn' : 'info',
      message: force
        ? `已发起「${account.displayName}」全量强制重发（${willSendCount} 位）`
        : `已发起「${account.displayName}」今日群发（${willSendCount} 位）`,
    })
    // Start root-level send task; user may keep drawer open or close it freely
    void tasks.runAccountSend(accountId, force)
      .catch((err) => {
        if (!signal.aborted) {
          const msg = err instanceof ApiError ? err.message : '发起发送失败'
          setError(msg)
          toast.push({ tone: 'error', message: msg })
        }
      })
      .finally(() => {
        if (!signal.aborted) setSubmitting(false)
      })
    if (force) {
      window.setTimeout(() => {
        if (!signal.aborted) onClose()
      }, 360)
    } else {
      onClose()
    }
  }

  const footer = force ? (
    <div className="fc-drawer-footer-stack">
      <div className="fc-drawer-footer-row">
        <label style={{ display: 'inline-flex', alignItems: 'center', gap: 6, fontSize: 12.5, cursor: 'pointer' }}>
          <input
            type="checkbox"
            checked={force}
            disabled={submitting}
            onChange={(e) => setForce(e.target.checked)}
          />
          <span>强制重发（忽略今日已成功记录）</span>
        </label>
        <span className="fc-hint fc-tabular">本次 {willSendCount} 位</span>
      </div>
      <GlassSlideToConfirm
        size="sm"
        tone="ember"
        disabled={!canStart}
        pendingLabel="正在加入发送队列…"
        successLabel="已发起强制重发"
        errorLabel="发起失败，请重试"
        onConfirm={handleStartSend}
      >
        {canStart ? `右滑确认全量强制重发 (${willSendCount} 位)` : '当前无可强制重发好友'}
      </GlassSlideToConfirm>
    </div>
  ) : (
    <>
      <label style={{ display: 'inline-flex', alignItems: 'center', gap: 6, fontSize: 12.5, cursor: 'pointer' }}>
        <input
          type="checkbox"
          checked={force}
          disabled={submitting}
          onChange={(e) => setForce(e.target.checked)}
        />
        <span>强制重发（忽略今日已成功记录）</span>
      </label>
      <GlassButton
        type="button"
        material="tinted"
        className="fc-btn fc-btn-primary"
        disabled={!canStart}
        onClick={() => handleStartSend()}
      >
        确认发送 ({willSendCount})
      </GlassButton>
    </>
  )

  return (
    <DrawerShell
      open
      title={`${account.displayName} · 今日群发预览`}
      subtitle="发送前逐位核对今日命中内容与幂等跳过原因"
      onClose={onClose}
      footer={footer}
    >
      {!account.enabled && (
        <div className="fc-alert is-warn">当前抖音账号处于暂停状态，请先在顶部开关启用后再群发。</div>
      )}
      {account.status !== 'healthy' && (
        <div className="fc-alert is-error">当前抖音账号未处于健康在线态，请先完成扫码授权。</div>
      )}
      {force && (
        <div className="fc-alert is-warn">
          已开启强制重发：今日已成功发送过的好友也会重新收到一条消息；但存在待人工复核（unknown_requires_review）的好友仍受安全保护绝不重发。
        </div>
      )}
      {error && <div className="fc-alert is-error">{error}</div>}

      {loading ? (
        <div className="fc-hint">正在计算今日每位好友的渲染文案…</div>
      ) : rows.length === 0 ? (
        <div className="fc-empty">
          <div>当前账号暂无好友</div>
        </div>
      ) : (
        <>
          <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
            {paged.pageItems.map((row) => (
              <div key={row.target.id} className="fc-preview-stage" style={{ padding: '9px 12px', gap: 4 }}>
                <div className="fc-preview-head">
                  <span style={{ color: 'var(--ink)', fontWeight: 600, fontSize: 13 }}>
                    {row.target.nicknameSnapshot}
                  </span>
                  <StatusPill tone={row.willSend ? 'ok' : row.tone}>
                    {row.willSend ? '本次将发送' : row.skipReason ?? '跳过'}
                  </StatusPill>
                </div>
                {row.renderedMessage && (
                  <div
                    style={{
                      fontSize: 12.5,
                      color: row.willSend ? 'var(--body)' : 'var(--muted)',
                      overflow: 'hidden',
                      textOverflow: 'ellipsis',
                      whiteSpace: 'nowrap',
                    }}
                  >
                    {row.renderedMessage}
                  </div>
                )}
              </div>
            ))}
          </div>
          {rows.length > 7 && (
            <PaginationBar
              compact
              page={paged.safePage}
              totalPages={paged.totalPages}
              totalItems={rows.length}
              rangeStart={paged.rangeStart}
              rangeEnd={paged.rangeEnd}
              onPageChange={setPage}
            />
          )}
        </>
      )}
    </DrawerShell>
  )
}
