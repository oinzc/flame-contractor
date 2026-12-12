import { useMemo, useState } from 'react'
import { api, ApiError } from '../../api.ts'
import { useCardPaginationCapacity } from '../../hooks/useViewportPageSize.ts'
import { paginateItems } from '../../lib/pagination.ts'
import { extractTemplateDeleteReferences } from '../../lib/workspace.ts'
import type { DrawerState, MessageTemplate, TemplateDeleteReferences } from '../../types.ts'
import { GlassButton } from '../liquid-glass/glass-button.tsx'
import { useGlassToast } from '../liquid-glass/glass-toast.tsx'
import { PlusIcon, TrashIcon } from '../ui/Icons.tsx'
import { PaginationBar } from '../ui/PaginationBar.tsx'
import { StatusPill } from '../ui/StatusPill.tsx'
import { Switch } from '../ui/Switch.tsx'

export interface TemplatesViewProps {
  templates: MessageTemplate[]
  drawer: DrawerState
  onOpenDrawer: (drawer: DrawerState) => void
  onChanged: () => Promise<void> | void
}

const TYPE_LABELS: Record<MessageTemplate['type'], string> = {
  text: '纯文字',
  pool: '文案池轮换',
  sticker: '抖音原生表情',
  image: '本机图片',
}

function summarizeTemplate(tpl: MessageTemplate): string {
  if (tpl.type === 'text') return tpl.content || '（空文本）'
  if (tpl.type === 'image') return `本机图片路径：${tpl.imagePath ?? '—'}`
  if (tpl.type === 'sticker') {
    return `原生表情：「${tpl.stickerName ?? '—'}」${tpl.stickerCategory ? `（分类：${tpl.stickerCategory}）` : ''}`
  }
  return `候选文案池：共 ${tpl.poolItems?.length ?? 0} 条轮换规则`
}

interface ForceDeletePromptState {
  template: MessageTemplate
  detail: string
  references: TemplateDeleteReferences | null
}

export function TemplatesView({
  templates,
  drawer,
  onOpenDrawer,
  onChanged,
}: TemplatesViewProps) {
  const toast = useGlassToast()
  const [busyId, setBusyId] = useState<string | null>(null)
  const [forcePrompt, setForcePrompt] = useState<ForceDeletePromptState | null>(null)
  const [page, setPage] = useState(1)

  const { cardRef, pageSize, showPagination } = useCardPaginationCapacity(templates.length, {
    headerPx: 2,
    footerPx: 44,
    rowPx: 65,
    minRows: 4,
    maxRows: 20,
  })

  const paged = useMemo(
    () => paginateItems(templates, page, pageSize),
    [templates, page, pageSize],
  )

  async function handleToggle(tpl: MessageTemplate, next: boolean) {
    setBusyId(tpl.id)
    try {
      await api.patchTemplate(tpl.id, { enabled: next })
      toast.push({
        tone: 'ok',
        message: next ? `已启用模板「${tpl.name}」` : `已停用模板「${tpl.name}」`,
      })
      await onChanged()
    } catch (err) {
      toast.push({ tone: 'error', message: err instanceof ApiError ? err.message : '切换模板状态失败' })
    } finally {
      setBusyId(null)
    }
  }

  async function handleDelete(tpl: MessageTemplate) {
    if (!window.confirm(`确定删除模板「${tpl.name}」？若已被好友或历史记录引用，可进一步确认强制删除。`)) {
      return
    }
    setBusyId(tpl.id)
    setForcePrompt(null)
    try {
      await api.deleteTemplate(tpl.id)
      if (drawer.kind === 'template-editor' && drawer.templateId === tpl.id) {
        onOpenDrawer({ kind: 'closed' })
      }
      toast.push({ tone: 'ok', message: `已删除模板「${tpl.name}」` })
      await onChanged()
    } catch (err) {
      if (err instanceof ApiError && err.status === 409 && err.code === 'template_in_use') {
        setForcePrompt({
          template: tpl,
          detail: err.message,
          references: extractTemplateDeleteReferences(err.payload),
        })
      } else {
        toast.push({ tone: 'error', message: err instanceof ApiError ? err.message : '删除模板失败' })
      }
    } finally {
      setBusyId(null)
    }
  }

  async function handleForceDelete() {
    if (!forcePrompt) return
    const { template } = forcePrompt
    setBusyId(template.id)
    try {
      await api.deleteTemplate(template.id, { force: true })
      setForcePrompt(null)
      if (drawer.kind === 'template-editor' && drawer.templateId === template.id) {
        onOpenDrawer({ kind: 'closed' })
      }
      toast.push({
        tone: 'ok',
        message: `已强制删除模板「${template.name}」，关联好友已解绑，历史记录已保留`,
      })
      await onChanged()
    } catch (err) {
      toast.push({ tone: 'error', message: err instanceof ApiError ? err.message : '强制删除模板失败' })
    } finally {
      setBusyId(null)
    }
  }

  return (
    <>
      <header className="fc-page-header">
        <div>
          <div className="fc-page-title-row">
            <h1 className="fc-page-title">消息模板库</h1>
            <StatusPill tone="neutral">跨抖音号共享</StatusPill>
          </div>
          <p className="fc-page-meta">
            点击任意规则卡片即可在右侧打开分屏实时预览，支持四个安全动态变量与星期掩码轮换。
          </p>
        </div>

        <div className="fc-page-actions">
          <GlassButton
            type="button"
            material="tinted"
            className="fc-btn fc-btn-primary"
            onClick={() => onOpenDrawer({ kind: 'template-editor', templateId: null })}
          >
            <PlusIcon /> 新建模板
          </GlassButton>
        </div>
      </header>

      <div className="fc-stage" style={{ paddingTop: 14 }}>
        {forcePrompt && (
          <section className="fc-force-delete-panel" role="alertdialog" aria-label="确认强制删除模板">
            <div className="fc-force-delete-head">
              <div style={{ minWidth: 0 }}>
                <div className="fc-force-delete-title">
                  模板「{forcePrompt.template.name}」当前存在引用，是否强制删除？
                </div>
                <p className="fc-force-delete-desc">{forcePrompt.detail}</p>
              </div>
              <div className="fc-force-delete-actions">
                <button
                  type="button"
                  className="fc-btn fc-btn-secondary fc-btn-sm"
                  disabled={busyId === forcePrompt.template.id}
                  onClick={() => setForcePrompt(null)}
                >
                  取消
                </button>
                <button
                  type="button"
                  className="fc-btn fc-btn-danger fc-btn-sm"
                  disabled={busyId === forcePrompt.template.id}
                  onClick={() => void handleForceDelete()}
                >
                  <TrashIcon width={13} height={13} />
                  {busyId === forcePrompt.template.id ? '强制删除中…' : '确认强制删除'}
                </button>
              </div>
            </div>
            {forcePrompt.references && (
              <div className="fc-force-delete-stats">
                <span>活跃好友绑定：{forcePrompt.references.activeTargets}</span>
                <span>已移除好友引用：{forcePrompt.references.deletedTargets}</span>
                <span>历史发送记录引用：{forcePrompt.references.jobs}</span>
                {forcePrompt.references.inFlightJobs > 0 && (
                  <span>进行中任务：{forcePrompt.references.inFlightJobs}</span>
                )}
                {forcePrompt.references.busyAccounts > 0 && (
                  <span>发送中账号：{forcePrompt.references.busyAccounts}</span>
                )}
              </div>
            )}
            <div className="fc-hint">
              {forcePrompt.references &&
              (forcePrompt.references.inFlightJobs > 0 || forcePrompt.references.busyAccounts > 0)
                ? '当前存在正在执行或待发送的任务/账号占用，需等待本轮发送结束后再执行强制删除。'
                : '强制删除会将绑定该模板的好友解绑为「未绑定模板」，并把历史记录中的模板引用置空（显示为「模板已删除」）；不会删除历史发送记录、截图或累计火花天数。'}
            </div>
          </section>
        )}

        {templates.length === 0 ? (
          <div className="fc-empty">
            <h2 style={{ fontSize: 16, fontWeight: 600 }}>还没有消息模板</h2>
            <p className="fc-hint">新建文字、文案池、原生表情或图片模板后即可绑定给任意好友。</p>
            <GlassButton
              type="button"
              material="tinted"
              className="fc-btn fc-btn-primary"
              style={{ marginTop: 6 }}
              onClick={() => onOpenDrawer({ kind: 'template-editor', templateId: null })}
            >
              <PlusIcon /> 创建第一个模板
            </GlassButton>
          </div>
        ) : (
          <div className="fc-paged-card" ref={cardRef}>
            <div className="fc-paged-body">
              {paged.pageItems.map((tpl) => {
                const selected =
                  drawer.kind === 'template-editor' && drawer.templateId === tpl.id
                return (
                  <div
                    key={tpl.id}
                    className={`fc-rule-card${selected ? ' is-selected' : ''}`}
                    tabIndex={0}
                    onClick={() =>
                      onOpenDrawer({ kind: 'template-editor', templateId: tpl.id })
                    }
                    onKeyDown={(e) => {
                      if (e.target !== e.currentTarget) return
                      if (e.key === 'Enter' || e.key === ' ') {
                        e.preventDefault()
                        onOpenDrawer({ kind: 'template-editor', templateId: tpl.id })
                      }
                    }}
                  >
                    <div style={{ minWidth: 0 }}>
                      <div
                        style={{
                          display: 'flex',
                          alignItems: 'center',
                          gap: 8,
                          whiteSpace: 'nowrap',
                        }}
                      >
                        <span style={{ fontWeight: 600, fontSize: 14 }}>{tpl.name}</span>
                        <StatusPill tone="neutral">{TYPE_LABELS[tpl.type]}</StatusPill>
                        <span className="fc-mono" style={{ fontSize: 11.5, color: 'var(--muted)' }}>
                          v{tpl.version}
                        </span>
                        {!tpl.enabled && <StatusPill tone="warn">已停用</StatusPill>}
                      </div>
                      <div
                        style={{
                          marginTop: 3,
                          fontSize: 12.5,
                          lineHeight: '17px',
                          color: 'var(--muted)',
                          overflow: 'hidden',
                          textOverflow: 'ellipsis',
                          whiteSpace: 'nowrap',
                        }}
                      >
                        {summarizeTemplate(tpl)}
                      </div>
                    </div>

                    <div style={{ display: 'flex', alignItems: 'center', gap: 10, flexShrink: 0 }}>
                      <Switch
                        checked={tpl.enabled}
                        disabled={busyId === tpl.id}
                        stopPropagation
                        label={`启用模板 ${tpl.name}`}
                        onChange={(next) => void handleToggle(tpl, next)}
                      />
                      <button
                        type="button"
                        className="fc-btn fc-btn-ghost fc-btn-icon"
                        aria-label={`删除模板 ${tpl.name}`}
                        title="删除模板"
                        disabled={busyId === tpl.id}
                        onClick={(e) => {
                          e.stopPropagation()
                          void handleDelete(tpl)
                        }}
                      >
                        <TrashIcon />
                      </button>
                    </div>
                  </div>
                )
              })}
            </div>

            {showPagination && (
              <PaginationBar
                page={paged.safePage}
                totalPages={paged.totalPages}
                totalItems={paged.total}
                rangeStart={paged.rangeStart}
                rangeEnd={paged.rangeEnd}
                onPageChange={setPage}
              />
            )}
          </div>
        )}
      </div>
    </>
  )
}
