import { useEffect, useEffectEvent, useMemo, useState } from 'react'
import { api, ApiError } from '../../api.ts'
import type { BackgroundTasksController } from '../../hooks/useBackgroundTasks.ts'
import { useDrawerLifetime } from '../../hooks/useDrawerLifetime.ts'
import { shouldSyncDrawerDraft } from '../../lib/drawerState.ts'
import {
  FAILURE_CLASS_LABELS,
  JOB_STATUS_LABELS,
  JOB_STATUS_LIGHT_TONES,
  formatDateTime,
} from '../../lib/format.ts'
import { dateInAccountTimezone } from '../../lib/date.ts'
import { paginateItems } from '../../lib/pagination.ts'
import { previewTemplateForTarget, renderTemplateVariables } from '../../lib/preview.ts'
import {
  formatJobTemplateLabel,
  isTargetConfirmedOnBusinessDate,
  type TargetDaySummary,
} from '../../lib/workspace.ts'
import type { Account, ContractTarget, MessageTemplate, SendJob } from '../../types.ts'
import { GlassButton } from '../liquid-glass/glass-button.tsx'
import { GlassSlideToConfirm } from '../liquid-glass/glass-slide-to-confirm.tsx'
import { useGlassToast } from '../liquid-glass/glass-toast.tsx'
import { evaluateSendOutcome } from '../liquid-glass/policy.ts'
import { DrawerShell } from '../ui/DrawerShell.tsx'
import { TrashIcon } from '../ui/Icons.tsx'
import { PaginationBar } from '../ui/PaginationBar.tsx'
import { PillTabs } from '../ui/PillTabs.tsx'
import { TargetScheduleTimeField } from '../ui/ScheduleTimeControl.tsx'
import { SlashVariableInput } from '../ui/SlashVariableInput.tsx'
import { SparkChip } from '../ui/SparkChip.tsx'
import { StatusPill } from '../ui/StatusPill.tsx'

export interface TargetDetailDrawerProps {
  open: boolean
  account: Account
  target: ContractTarget | null
  templates: MessageTemplate[]
  daySummary: TargetDaySummary | undefined
  accountJobs: SendJob[]
  unresolvedReviewJobs: SendJob[]
  jobsReady?: boolean
  activeTab: 'config' | 'history'
  tasks: BackgroundTasksController
  onTabChange: (tab: 'config' | 'history') => void
  onInspectJob: (jobId: string) => void
  onClose: () => void
  onChanged: () => Promise<void> | void
}

const HHMM_RE = /^([01]\d|2[0-3]):[0-5]\d$/

export function TargetDetailDrawer(props: TargetDetailDrawerProps) {
  if (!props.open || !props.target) return null
  return (
    <TargetDetailForm
      {...props}
      key={JSON.stringify([props.account.id, props.target.id])}
      target={props.target}
    />
  )
}

function TargetDetailForm({
  account,
  target,
  templates,
  daySummary,
  accountJobs,
  unresolvedReviewJobs,
  jobsReady = true,
  activeTab,
  tasks,
  onTabChange,
  onInspectJob,
  onClose,
  onChanged,
}: Omit<TargetDetailDrawerProps, 'target'> & { target: ContractTarget }) {
  const toast = useGlassToast()
  const lifetime = useDrawerLifetime()
  const serverTemplateId = target.templateId ?? ''
  const serverSendTime = target.sendTimeHhmm ?? ''
  const [templateId, setTemplateId] = useState(serverTemplateId)
  const [sendTimeHhmm, setSendTimeHhmm] = useState(serverSendTime)
  const [savedRule, setSavedRule] = useState(() =>
    JSON.stringify([serverTemplateId, serverSendTime]),
  )
  const [savingRule, setSavingRule] = useState(false)

  const [sendMode, setSendMode] = useState<'template' | 'text'>('template')
  const [selectedSendTemplateId, setSendTemplateId] = useState<string | null>(null)
  const [customText, setCustomText] = useState('')
  const [sendingNow, setSendingNow] = useState(false)
  const [busyJobId, setBusyJobId] = useState<string | null>(null)
  const [historyPage, setHistoryPage] = useState(1)
  const [notice, setNotice] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)

  const syncRule = useEffectEvent((nextTemplateId: string, nextSendTime: string) => {
    const current = JSON.stringify([templateId, sendTimeHhmm])
    const incoming = JSON.stringify([nextTemplateId, nextSendTime])
    if (!shouldSyncDrawerDraft(savedRule, incoming, current !== savedRule)) return
    setTemplateId(nextTemplateId)
    setSendTimeHhmm(nextSendTime)
    setSavedRule(incoming)
  })
  useEffect(() => {
    syncRule(serverTemplateId, serverSendTime)
  }, [serverTemplateId, serverSendTime])

  const targetId = target.id
  const targetJobs = useMemo(() => {
    const byId = new Map<string, SendJob>()
    for (const j of [...unresolvedReviewJobs, ...accountJobs]) {
      if (j.targetId === targetId) byId.set(j.id, j)
    }
    return Array.from(byId.values()).sort((a, b) => {
      const ta = Date.parse(a.updatedAt || a.createdAt) || 0
      const tb = Date.parse(b.updatedAt || b.createdAt) || 0
      return tb - ta
    })
  }, [accountJobs, unresolvedReviewJobs, targetId])
  const history = useMemo(() => paginateItems(targetJobs, historyPage, 6), [targetJobs, historyPage])

  const sendTemplateId =
    selectedSendTemplateId ?? target.templateId ?? templates.find((t) => t.enabled)?.id ?? ''
  const templatesById = new Map(templates.map((t) => [t.id, t]))
  const previewTpl = sendTemplateId ? templatesById.get(sendTemplateId) ?? null : null
  const preview =
    sendMode === 'template'
      ? previewTpl
        ? previewTemplateForTarget(previewTpl, target)
        : null
      : {
          kind: 'text' as const,
          primaryText:
            renderTemplateVariables(customText, {
              targetName: target.nicknameSnapshot,
              streakDays: target.streakDays,
            }) || '（请在上方输入临时发送文案）',
          candidates: [],
          mutedNote: null,
        }

  const pausedBlocked = !account.enabled || !target.enabled
  const reviewBlocked = Boolean(daySummary?.hasUnresolvedReview)
  const todayBusinessDate = dateInAccountTimezone(new Date(), account.timezone)
  const confirmedToday = Boolean(
    daySummary?.todaySucceeded ||
      isTargetConfirmedOnBusinessDate(target, todayBusinessDate, account.timezone),
  )
  const repeatToday = Boolean(jobsReady && confirmedToday && !reviewBlocked && !pausedBlocked)
  const canSend =
    jobsReady &&
    !pausedBlocked &&
    !reviewBlocked &&
    !sendingNow &&
    (sendMode === 'template' ? Boolean(previewTpl) : customText.trim().length > 0)

  async function handleSaveRule() {
    const signal = lifetime.current
    if (!signal || signal.aborted || savingRule) return
    const cleanTime = sendTimeHhmm.trim()
    if (cleanTime !== '' && !HHMM_RE.test(cleanTime)) {
      setError('精确发送时刻格式需为 HH:MM（例如 20:30）')
      return
    }
    setSavingRule(true)
    setError(null)
    setNotice(null)
    try {
      await api.patchTarget(targetId, {
        templateId: templateId || null,
        sendTimeHhmm: cleanTime === '' ? null : cleanTime,
      })
      if (signal.aborted) return
      setSavedRule(JSON.stringify([templateId, cleanTime]))
      setSendTimeHhmm((draft) => draft === sendTimeHhmm ? cleanTime : draft)
      setNotice(null)
      toast.push({ tone: 'ok', message: `已保存「${target.nicknameSnapshot}」的续火规则` })
      await onChanged()
    } catch (err) {
      if (!signal.aborted) setError(err instanceof ApiError ? err.message : '保存规则失败')
    } finally {
      if (!signal.aborted) setSavingRule(false)
    }
  }

  async function handleDeleteTarget() {
    const signal = lifetime.current
    if (!signal || signal.aborted) return
    if (
      !window.confirm(
        `确定移除好友「${target.nicknameSnapshot}」？\n移除后停止自动续火并隐藏该好友，历史发送记录仍保留备查。`,
      )
    ) {
      return
    }
    try {
      await api.deleteTarget(targetId)
      if (signal.aborted) return
      onClose()
      await onChanged()
    } catch (err) {
      if (!signal.aborted) setError(err instanceof ApiError ? err.message : '删除好友失败')
    }
  }

  async function handleSingleSend(skipConfirm = false, throwOnNonOk = false) {
    const signal = lifetime.current
    if (!signal || signal.aborted || !canSend) {
      if (throwOnNonOk) throw new Error('当前状态暂不可发送')
      return
    }
    if (
      !skipConfirm &&
      repeatToday &&
      !window.confirm(
        `「${target.nicknameSnapshot}」今日已有成功发送记录，确定要再次额外发送一条消息吗？`,
      )
    ) {
      return
    }
    setSendingNow(true)
    setError(null)
    setNotice(null)
    const payload =
      sendMode === 'template'
        ? { templateId: sendTemplateId }
        : { content: customText.trim() }
    try {
      const res = await tasks.runTargetSend(account.id, target, payload)
      if (signal.aborted) return
      const outcome = evaluateSendOutcome(res, 'single', target.nicknameSnapshot)
      if (outcome.delivered) {
        toast.push({ tone: 'ok', message: outcome.message })
        return
      }
      setError(outcome.message)
      toast.push({ tone: outcome.tone, message: outcome.message })
      if (throwOnNonOk) throw new Error(outcome.message)
    } catch (err) {
      if (!signal.aborted) {
        const msg = err instanceof ApiError || err instanceof Error ? err.message : '投递失败'
        setError(msg)
        toast.push({ tone: 'error', message: msg })
      }
      if (throwOnNonOk) throw err
    } finally {
      if (!signal.aborted) setSendingNow(false)
    }
  }

  async function handleJobAction(jobId: string, action: 'confirm' | 'release') {
    const signal = lifetime.current
    if (!signal || signal.aborted || busyJobId) return
    setBusyJobId(jobId)
    setError(null)
    try {
      if (action === 'confirm') await api.confirmJobSent(jobId)
      else await api.releaseJob(jobId)
      if (!signal.aborted) await onChanged()
    } catch (err) {
      if (!signal.aborted) setError(err instanceof ApiError ? err.message : '任务状态更新失败')
    } finally {
      if (!signal.aborted) setBusyJobId(null)
    }
  }

  const footer =
    activeTab === 'config' ? (
      repeatToday ? (
        <div className="fc-drawer-footer-stack">
          <span style={{ fontSize: 12, color: 'var(--warn)' }}>
            今日已成功发送过，右滑确认再次额外发送一条消息
          </span>
          <GlassSlideToConfirm
            size="sm"
            tone="ember"
            disabled={!canSend}
            resetAfter={1800}
            pendingLabel="正在投递…"
            successLabel="已再次投递"
            errorLabel="投递失败，请重试"
            onConfirm={() => handleSingleSend(true, true)}
          >
            右滑确认今日再次发送
          </GlassSlideToConfirm>
        </div>
      ) : (
        <>
          <span style={{ fontSize: 12, color: reviewBlocked ? 'var(--warn)' : 'var(--muted)' }}>
            {!jobsReady
              ? '正在同步今日发送与复核记录…'
              : reviewBlocked
                ? '存在待人工复核任务，禁止盲目重发'
                : pausedBlocked
                  ? '请先启用当前账号与该好友'
                  : '发送结果将写入今日幂等记录'}
          </span>
          <GlassButton
            type="button"
            material="tinted"
            className="fc-btn fc-btn-primary"
            disabled={!canSend}
            onClick={() => void handleSingleSend(false)}
          >
            {sendingNow ? '发送中…' : '立即发给 TA'}
          </GlassButton>
        </>
      )
    ) : undefined

  return (
    <DrawerShell
      open
      title={target.nicknameSnapshot}
      subtitle={`${target.platformHandle ? `@${target.platformHandle} · ` : ''}本地累计 ${target.streakDays} 天`}
      headerActions={
        <button
          type="button"
          className="fc-btn fc-btn-ghost fc-btn-icon"
          title="移除此好友"
          aria-label="移除此好友"
          onClick={() => void handleDeleteTarget()}
        >
          <TrashIcon />
        </button>
      }
      tabs={[
        { key: 'config', label: '规则与直发' },
        { key: 'history', label: `发送记录 (${targetJobs.length})` },
      ]}
      activeTab={activeTab}
      onTabChange={onTabChange}
      footer={footer}
      onClose={onClose}
    >
      {error && <div className="fc-alert is-error">{error}</div>}
      {notice && <div className="fc-alert is-ok">{notice}</div>}

      {activeTab === 'config' ? (
        <>
          <div className="fc-kv-list">
            <div className="fc-kv-row">
              <span style={{ color: 'var(--muted)' }}>官方火花快照（只读）</span>
              <SparkChip
                officialDays={target.sparkDays}
                kind={target.sparkKind}
                label={target.sparkLabel}
                scannedAt={target.sparkScannedAt}
              />
            </div>
            <div className="fc-kv-row">
              <span style={{ color: 'var(--muted)' }}>身份核验状态</span>
              <span>
                {target.platformUserId || target.platformConversationId
                  ? '稳定会话身份已绑定'
                  : '仅昵称匹配（可在扫描对账中补采）'}
              </span>
            </div>
          </div>

          <div className="fc-card" style={{ padding: 14, gap: 12 }}>
            <div style={{ fontWeight: 600, fontSize: 13.5 }}>日常续火规则配置</div>

            <div className="fc-field">
              <label className="fc-label" htmlFor="td-template">
                默认绑定模板
              </label>
              <select
                id="td-template"
                className="fc-select"
                value={templateId}
                onChange={(e) => setTemplateId(e.target.value)}
              >
                <option value="">— 未绑定模板 —</option>
                {templates.map((tpl) => (
                  <option key={tpl.id} value={tpl.id}>
                    {tpl.name}
                    {!tpl.enabled ? '（已停用）' : ''}
                  </option>
                ))}
              </select>
            </div>

            <TargetScheduleTimeField
              idPrefix="td"
              account={account}
              value={sendTimeHhmm}
              onChange={setSendTimeHhmm}
            />

            <div style={{ display: 'flex', justifyContent: 'flex-end' }}>
              <button
                type="button"
                className="fc-btn fc-btn-secondary fc-btn-sm"
                disabled={savingRule}
                onClick={() => void handleSaveRule()}
              >
                {savingRule ? '保存中…' : '保存规则修改'}
              </button>
            </div>
          </div>

          <div className="fc-field">
            <div className="fc-label">
              <span>即时单发与效果预览</span>
              <PillTabs
                items={[
                  { key: 'template', label: '按模板' },
                  { key: 'text', label: '临时文字' },
                ]}
                value={sendMode}
                onChange={setSendMode}
                ariaLabel="选择单发消息来源"
              />
            </div>

            {sendMode === 'template' ? (
              <select
                className="fc-select"
                aria-label="本次单发使用的模板"
                value={sendTemplateId}
                onChange={(e) => setSendTemplateId(e.target.value)}
              >
                <option value="">请选择要发送的模板…</option>
                {templates
                  .filter((t) => t.enabled)
                  .map((tpl) => (
                    <option key={tpl.id} value={tpl.id}>
                      {tpl.name}
                    </option>
                  ))}
              </select>
            ) : (
              <SlashVariableInput
                value={customText}
                onChange={setCustomText}
                ariaLabel="临时发送文案"
              />
            )}
          </div>

          <div className="fc-preview-stage">
            <div className="fc-preview-head">
              <span>按「{target.nicknameSnapshot}」真实数据渲染今日效果</span>
              <span className="fc-mono">{preview?.kind.toUpperCase() ?? 'PREVIEW'}</span>
            </div>
            <div className="fc-chat-bubble">
              {preview ? preview.primaryText : '请先选择一条启用中的消息模板'}
            </div>
            {preview?.mutedNote && <div className="fc-hint">{preview.mutedNote}</div>}
          </div>
        </>
      ) : targetJobs.length === 0 ? (
        <div className="fc-empty" style={{ padding: '28px 16px' }}>
          <div style={{ fontWeight: 600 }}>暂无该好友的近期发送记录</div>
          <p className="fc-hint">自动排程或手动单发后，状态与回执时间会记录在此处。</p>
        </div>
      ) : (
        <>
          <div className="fc-kv-list">
            {history.pageItems.map((job) => {
              const tplName = formatJobTemplateLabel(job, templatesById)
              const isReview = job.status === 'unknown_requires_review'
              const busy = busyJobId === job.id
              return (
                <div
                  key={job.id}
                  className="fc-kv-row"
                  style={{ flexDirection: 'column', alignItems: 'stretch', gap: 6 }}
                >
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                    <span className="fc-mono" style={{ fontWeight: 600 }}>
                      {job.businessDate.slice(0, 10)} · {formatDateTime(job.updatedAt)}
                    </span>
                    <StatusPill tone={JOB_STATUS_LIGHT_TONES[job.status]}>
                      {JOB_STATUS_LABELS[job.status]}
                    </StatusPill>
                  </div>
                  <div style={{ color: 'var(--muted)', display: 'flex', justifyContent: 'space-between', gap: 8 }}>
                    <span>{tplName}</span>
                    {job.failureClass && (
                      <span style={{ color: 'var(--warn)' }}>
                        原因：{FAILURE_CLASS_LABELS[job.failureClass]}
                      </span>
                    )}
                  </div>
                  <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 6, marginTop: 2 }}>
                    <button
                      type="button"
                      className="fc-btn fc-btn-ghost fc-btn-sm"
                      onClick={() => onInspectJob(job.id)}
                    >
                      查看诊断
                    </button>
                    {isReview && (
                      <>
                        <button
                          type="button"
                          className="fc-btn fc-btn-secondary fc-btn-sm"
                          disabled={busy}
                          onClick={() => void handleJobAction(job.id, 'release')}
                        >
                          释放重算
                        </button>
                        <button
                          type="button"
                          className="fc-btn fc-btn-primary fc-btn-sm"
                          disabled={busy}
                          onClick={() => void handleJobAction(job.id, 'confirm')}
                        >
                          确认已发
                        </button>
                      </>
                    )}
                  </div>
                </div>
              )
            })}
          </div>
          {targetJobs.length > 6 && (
            <PaginationBar
              compact
              page={history.safePage}
              totalPages={history.totalPages}
              totalItems={targetJobs.length}
              rangeStart={history.rangeStart}
              rangeEnd={history.rangeEnd}
              onPageChange={setHistoryPage}
            />
          )}
        </>
      )}
    </DrawerShell>
  )
}
