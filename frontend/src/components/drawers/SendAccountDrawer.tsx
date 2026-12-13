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
import { evaluateSendOutcome } from '../liquid-glass/policy.ts'
import { DrawerShell } from '../ui/DrawerShell.tsx'
import { PaginationBar } from '../ui/PaginationBar.tsx'
import { StatusPill } from '../ui/StatusPill.tsx'
import { Switch } from '../ui/Switch.tsx'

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

  async function handleStartSend(throwOnNonOk = false) {
    const signal = lifetime.current
    if (!signal || signal.aborted || !canStart) {
      if (throwOnNonOk) throw new Error('当前不可发起发送')
      return
    }
    setSubmitting(true)
    setError(null)
    toast.push({
      tone: force ? 'warn' : 'info',
      message: force
        ? `已受理「${account.displayName}」全量强制重发（${willSendCount} 位），正在执行…`
        : `已发起「${account.displayName}」今日群发（${willSendCount} 位）`,
    })
    if (!force) {
      void tasks.runAccountSend(accountId, false)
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
      onClose()
      return
    }
    try {
      const res = await tasks.runAccountSend(accountId, true)
      if (signal.aborted) return
      const outcome = evaluateSendOutcome(res, 'account', account.displayName)
      if (outcome.delivered) {
        toast.push({ tone: 'ok', message: outcome.message })
        window.setTimeout(() => {
          if (!signal.aborted) onClose()
        }, 520)
        return
      }
      setError(outcome.message)
      toast.push({ tone: outcome.tone, message: outcome.message })
      if (throwOnNonOk) throw new Error(outcome.message)
    } catch (err) {
      if (!signal.aborted) {
        const msg = err instanceof ApiError || err instanceof Error ? err.message : '发起强制重发失败'
        setError(msg)
        toast.push({ tone: 'error', message: msg })
      }
      if (throwOnNonOk) throw err
    } finally {
      if (!signal.aborted) setSubmitting(false)
    }
  }

  const footer = force ? (
    <div className="fc-drawer-footer-stack">
      <div className="fc-drawer-footer-row">
        <label
          htmlFor="fc-force-resend-switch"
          style={{
            display: 'inline-flex',
            alignItems: 'center',
            gap: 8,
            fontSize: 12.5,
            cursor: submitting ? 'default' : 'pointer',
          }}
        >
          <Switch
            id="fc-force-resend-switch"
            checked={force}
            disabled={submitting}
            label="强制重发（忽略今日已成功记录）"
            onChange={setForce}
          />
          <span>强制重发（忽略今日已成功记录）</span>
        </label>
        <span className="fc-hint fc-tabular">本次 {willSendCount} 位</span>
      </div>
      <GlassSlideToConfirm
        size="sm"
        tone="ember"
        disabled={!canStart && !submitting}
        pendingLabel="正在执行强制重发…"
        successLabel="强制重发已完成"
        errorLabel="发送未全部成功，请核对"
        onConfirm={() => handleStartSend(true)}
      >
        {canStart ? `右滑确认全量强制重发 (${willSendCount} 位)` : '当前无可强制重发好友'}
      </GlassSlideToConfirm>
    </div>
  ) : (
    <>
      <label
        htmlFor="fc-force-resend-switch"
        style={{
          display: 'inline-flex',
          alignItems: 'center',
          gap: 8,
          fontSize: 12.5,
          cursor: submitting ? 'default' : 'pointer',
        }}
      >
        <Switch
          id="fc-force-resend-switch"
          checked={force}
          disabled={submitting}
          label="强制重发（忽略今日已成功记录）"
          onChange={setForce}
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
