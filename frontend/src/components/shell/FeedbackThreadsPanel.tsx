import {
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
  type ChangeEvent,
  type ClipboardEvent as ReactClipboardEvent,
  type DragEvent,
  type FormEvent,
  type MouseEvent,
} from 'react'
import { createPortal } from 'react-dom'
import { isTauriDesktop, openDesktopExternalUrl } from '../../lib/desktop.ts'
import {
  FEEDBACK_LIMITS,
  applyFeedbackSyncSummaries,
  applyFeedbackThreadDetailToStore,
  feedbackAuthorRoleLabel,
  fetchFeedbackThread,
  getConfiguredFeedbackEndpoint,
  isFeedbackThreadUnread,
  loadLocalFeedbackThreads,
  markLocalFeedbackThreadRead,
  postFeedbackComment,
  recordFeedbackSyncAttemptAt,
  removeLocalFeedbackThread,
  syncFeedbackThreads,
  type FeedbackThreadDetail,
  type LocalFeedbackThread,
} from '../../lib/feedback.ts'
import {
  extractClipboardImageFiles,
  formatImageByteSize,
  prepareFeedbackImageBatch,
  revokeFeedbackImagePreviews,
  type PreparedFeedbackImage,
} from '../../lib/feedbackImages.ts'
import { stripMarkdownForPreview } from '../../lib/feedbackMarkdown.ts'
import { FeedbackMarkdownView } from './FeedbackMarkdownView.tsx'
import {
  CloseIcon,
  ExternalLinkIcon,
  FeedbackIcon,
  ImageIcon,
  SendIcon,
  TrashIcon,
} from '../ui/Icons.tsx'
import { StatusPill } from '../ui/StatusPill.tsx'

export interface FeedbackThreadsPanelProps {
  isDesktop: boolean
  appVersionLabel: string
  selectedIssueNumber: number | null
  onSelectIssueNumber: (issueNumber: number | null) => void
  onSwitchToSubmit: () => void
  onNotice?: (message: string) => void
}

function formatIsoTime(rawIso: string | null | undefined): string {
  const clean = (rawIso ?? '').trim()
  if (!clean) return ''
  const parsed = new Date(clean)
  if (!Number.isFinite(parsed.getTime())) return clean.slice(0, 16)
  return parsed.toLocaleString('zh-CN', {
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    hour12: false,
  })
}

export function FeedbackThreadsPanel({
  isDesktop,
  appVersionLabel,
  selectedIssueNumber,
  onSelectIssueNumber,
  onSwitchToSubmit,
  onNotice,
}: FeedbackThreadsPanelProps) {
  const endpoint = getConfiguredFeedbackEndpoint()
  const [threads, setThreads] = useState<LocalFeedbackThread[]>(() => loadLocalFeedbackThreads())
  const [syncing, setSyncing] = useState(false)
  const [showLookup, setShowLookup] = useState(false)
  const [lookupInput, setLookupInput] = useState('')
  const [lookupBusy, setLookupBusy] = useState(false)
  const [lookupError, setLookupError] = useState<string | null>(null)

  const [detail, setDetail] = useState<FeedbackThreadDetail | null>(null)
  const [detailLoading, setDetailLoading] = useState(false)
  const [detailError, setDetailError] = useState<string | null>(null)
  const [refreshTick, setRefreshTick] = useState(0)
  const [lightboxUrl, setLightboxUrl] = useState<string | null>(null)

  const [replyText, setReplyText] = useState('')
  const [replyImages, setReplyImages] = useState<PreparedFeedbackImage[]>([])
  const [processingImages, setProcessingImages] = useState(false)
  const [replyError, setReplyError] = useState<string | null>(null)
  const [replyBusy, setReplyBusy] = useState(false)
  const [isDragOver, setIsDragOver] = useState(false)

  const replyImagesRef = useRef(replyImages)
  const imageBatchRef = useRef<number | null>(null)
  const replyRequestRef = useRef<number | null>(null)
  const issueGenerationRef = useRef(0)
  const detailGenerationRef = useRef(0)
  const lookupRequestRef = useRef<AbortController | null>(null)
  const fileInputRef = useRef<HTMLInputElement | null>(null)
  const mountedRef = useRef(true)

  useEffect(() => {
    mountedRef.current = true
    return () => {
      mountedRef.current = false
    }
  }, [])

  useEffect(() => {
    const syncLocal = () => setThreads(loadLocalFeedbackThreads())
    window.addEventListener('flame-feedback-threads-changed', syncLocal)
    return () => window.removeEventListener('flame-feedback-threads-changed', syncLocal)
  }, [])

  useLayoutEffect(() => {
    setDetail((previous) => previous?.issue.issueNumber === selectedIssueNumber ? previous : null)
    setDetailError(null)
    setDetailLoading(selectedIssueNumber !== null)
    setLightboxUrl(null)
    setReplyText('')
    setReplyImages(replyImagesRef.current)
    setReplyError(null)
    setReplyBusy(false)
    setProcessingImages(false)
    setIsDragOver(false)
    setLookupBusy(false)
    return () => {
      issueGenerationRef.current += 1
      lookupRequestRef.current?.abort()
      lookupRequestRef.current = null
      imageBatchRef.current = null
      replyRequestRef.current = null
      if (replyImagesRef.current.length > 0) {
        revokeFeedbackImagePreviews(replyImagesRef.current)
        replyImagesRef.current = []
      }
    }
  }, [selectedIssueNumber])

  useEffect(() => {
    if (selectedIssueNumber === null) return undefined
    const issueNum = selectedIssueNumber
    const controller = new AbortController()
    const generation = ++detailGenerationRef.current
    const issueGeneration = issueGenerationRef.current
    const isCurrent = () =>
      !controller.signal.aborted &&
      generation === detailGenerationRef.current &&
      issueGeneration === issueGenerationRef.current

    async function loadDetail() {
      setDetailLoading(true)
      setDetailError(null)
      try {
        const local = loadLocalFeedbackThreads().find((t) => t.issueNumber === issueNum)
        const outcome = await fetchFeedbackThread(issueNum, {
          endpoint,
          threadToken: local?.threadToken ?? null,
          readonly: !local?.threadToken,
          signal: controller.signal,
        })
        if (!isCurrent()) return
        if (!outcome.ok) {
          setDetailError(outcome.error)
          return
        }
        setDetail(outcome.detail)
        setThreads(applyFeedbackThreadDetailToStore(outcome.detail, {
          markAsRead: true,
          followIfMissing: true,
        }))
        markLocalFeedbackThreadRead(issueNum)
      } catch {
        if (isCurrent()) setDetailError('加载反馈详情失败，请稍后重试')
      } finally {
        if (isCurrent()) setDetailLoading(false)
      }
    }

    void loadDetail()
    return () => controller.abort()
  }, [endpoint, selectedIssueNumber, refreshTick])

  useEffect(() => {
    if (!lightboxUrl) return undefined
    function closeLightboxOnEscape(event: KeyboardEvent) {
      if (event.key !== 'Escape') return
      event.preventDefault()
      event.stopImmediatePropagation()
      setLightboxUrl(null)
    }
    document.addEventListener('keydown', closeLightboxOnEscape, true)
    return () => document.removeEventListener('keydown', closeLightboxOnEscape, true)
  }, [lightboxUrl])

  async function handleManualSync() {
    if (syncing) return
    if (!endpoint) {
      onNotice?.('当前构建未绑定直连反馈中转地址，无法同步云端回复')
      return
    }
    const list = loadLocalFeedbackThreads()
    const trackable = list.filter((t) => Boolean(t.threadToken))
    if (trackable.length === 0) {
      onNotice?.('暂无含回复凭证的反馈工单，可通过「按编号查看」手动打开')
      return
    }
    setSyncing(true)
    recordFeedbackSyncAttemptAt(Date.now())
    const outcome = await syncFeedbackThreads(list, { endpoint })
    if (!mountedRef.current) return
    setSyncing(false)
    if (!outcome.ok) {
      onNotice?.(outcome.error)
      return
    }
    const updated = applyFeedbackSyncSummaries(outcome.items, Date.now())
    setThreads(updated)
    onNotice?.(`已同步 ${outcome.items.length} 条反馈进度`)
  }

  async function handleLookupSubmit(event: FormEvent) {
    event.preventDefault()
    if (lookupRequestRef.current) return
    const num = Number.parseInt(lookupInput.trim().replace(/^#/, ''), 10)
    if (!Number.isInteger(num) || num <= 0) {
      setLookupError('请输入有效的正整数工单编号（如 29）')
      return
    }
    const controller = new AbortController()
    lookupRequestRef.current = controller
    setLookupBusy(true)
    setLookupError(null)
    try {
      const local = loadLocalFeedbackThreads().find((t) => t.issueNumber === num)
      const outcome = await fetchFeedbackThread(num, {
        endpoint,
        threadToken: local?.threadToken ?? null,
        readonly: !local?.threadToken,
        signal: controller.signal,
      })
      if (controller.signal.aborted) return
      if (!outcome.ok) {
        setLookupError(outcome.error)
        return
      }
      applyFeedbackThreadDetailToStore(outcome.detail, {
        markAsRead: true,
        followIfMissing: true,
      })
      setShowLookup(false)
      setLookupInput('')
      setDetail(outcome.detail)
      onSelectIssueNumber(num)
    } catch {
      if (!controller.signal.aborted) setLookupError('查询反馈工单失败，请稍后重试')
    } finally {
      if (lookupRequestRef.current === controller) {
        lookupRequestRef.current = null
        setLookupBusy(false)
      }
    }
  }

  async function handleAddReplyFiles(files: File[]) {
    if (files.length === 0 || imageBatchRef.current !== null || replyRequestRef.current !== null) return
    const currentCount = replyImagesRef.current.length
    if (currentCount >= FEEDBACK_LIMITS.maxImages) {
      setReplyError(`最多只能附带 ${FEEDBACK_LIMITS.maxImages} 张截图`)
      return
    }
    const generation = issueGenerationRef.current
    imageBatchRef.current = generation
    setProcessingImages(true)
    setReplyError(null)
    try {
      const { added, errors } = await prepareFeedbackImageBatch(files, currentCount)
      if (imageBatchRef.current !== generation) {
        revokeFeedbackImagePreviews(added)
        return
      }
      if (added.length > 0) {
        const next = [...replyImagesRef.current, ...added]
        replyImagesRef.current = next
        setReplyImages(next)
      }
      if (errors.length > 0) {
        setReplyError(errors.join('；'))
      }
    } catch {
      if (imageBatchRef.current === generation) setReplyError('处理追评截图失败，请重试')
    } finally {
      if (imageBatchRef.current === generation) {
        imageBatchRef.current = null
        setProcessingImages(false)
      }
    }
  }

  function removeReplyImage(id: string) {
    const prev = replyImagesRef.current
    const target = prev.find((img) => img.id === id)
    if (target) revokeFeedbackImagePreviews([target])
    const next = prev.filter((img) => img.id !== id)
    replyImagesRef.current = next
    setReplyImages(next)
  }

  function handleFileChange(event: ChangeEvent<HTMLInputElement>) {
    const files = event.target.files ? Array.from(event.target.files) : []
    event.target.value = ''
    if (files.length > 0) void handleAddReplyFiles(files)
  }

  function handleReplyPaste(event: ReactClipboardEvent<HTMLTextAreaElement>) {
    const files = extractClipboardImageFiles(event.clipboardData)
    if (files.length > 0) {
      event.preventDefault()
      void handleAddReplyFiles(files)
    }
  }

  function handleDrop(event: DragEvent<HTMLDivElement>) {
    event.preventDefault()
    setIsDragOver(false)
    const files = event.dataTransfer?.files ? Array.from(event.dataTransfer.files) : []
    if (files.length > 0) void handleAddReplyFiles(files)
  }

  async function handlePostReply(event: FormEvent) {
    event.preventDefault()
    if (replyRequestRef.current !== null || imageBatchRef.current !== null || selectedIssueNumber === null) return
    const local = threads.find((t) => t.issueNumber === selectedIssueNumber)
    const token = local?.threadToken?.trim() ?? ''
    if (!token) {
      setReplyError('当前工单为只读模式，无法在此发送追评')
      return
    }
    const clean = replyText.trim()
    if (clean.length < 2) {
      setReplyError('追评内容请至少填写 2 个字')
      return
    }
    const generation = issueGenerationRef.current
    replyRequestRef.current = generation
    setReplyBusy(true)
    setReplyError(null)
    try {
      const outcome = await postFeedbackComment(selectedIssueNumber, {
        endpoint,
        threadToken: token,
        content: clean,
        version: appVersionLabel,
        client: isDesktop ? 'desktop' : 'web',
        images: replyImagesRef.current.map((img) => ({
          name: img.name,
          mimeType: img.mimeType,
          dataBase64: img.dataBase64,
        })),
      })
      if (replyRequestRef.current !== generation) return
      if (!outcome.ok) {
        setReplyError(outcome.error)
        return
      }
      setReplyText('')
      revokeFeedbackImagePreviews(replyImagesRef.current)
      replyImagesRef.current = []
      setReplyImages(replyImagesRef.current)
      onNotice?.('追评已发送')
      setRefreshTick((n) => n + 1)
    } catch {
      if (replyRequestRef.current === generation) setReplyError('发送追评失败，请稍后重试')
    } finally {
      if (replyRequestRef.current === generation) {
        replyRequestRef.current = null
        setReplyBusy(false)
      }
    }
  }

  function handleExternalClick(event: MouseEvent<HTMLAnchorElement>, url: string) {
    if (!isTauriDesktop()) return
    event.preventDefault()
    void openDesktopExternalUrl(url).catch(() => {
      window.open(url, '_blank', 'noopener,noreferrer')
    })
  }

  if (selectedIssueNumber === null) {
    return (
      <div className="fc-threads-root">
        <div className="fc-threads-toolbar">
          <button
            type="button"
            className="fc-btn fc-btn-secondary fc-btn-sm"
            disabled={syncing || !endpoint}
            onClick={() => void handleManualSync()}
          >
            {syncing ? '同步中…' : '刷新进度'}
          </button>
          <button
            type="button"
            className="fc-btn fc-btn-secondary fc-btn-sm"
            disabled={!endpoint}
            onClick={() => {
              setShowLookup((prev) => !prev)
              setLookupError(null)
            }}
          >
            按编号查看
          </button>
          {!endpoint && (
            <span className="fc-hint">当前构建未绑定中转地址，仅支持查看历史本地记录</span>
          )}
        </div>

        {showLookup && (
          <form className="fc-threads-lookup" onSubmit={(e) => void handleLookupSubmit(e)}>
            <div className="fc-hint">输入 GitHub 反馈编号（如 29 或 #29）只读追踪历史工单</div>
            <div className="fc-threads-lookup-row">
              <input
                type="text"
                inputMode="numeric"
                className="fc-input"
                placeholder="例如：29"
                value={lookupInput}
                disabled={lookupBusy}
                onChange={(e) => {
                  setLookupInput(e.target.value)
                  if (lookupError) setLookupError(null)
                }}
              />
              <button
                type="submit"
                className="fc-btn fc-btn-primary fc-btn-sm"
                disabled={lookupBusy}
              >
                {lookupBusy ? '查询中…' : '查看'}
              </button>
            </div>
            {lookupError && (
              <div className="fc-feedback-field-error" role="alert">
                {lookupError}
              </div>
            )}
          </form>
        )}

        {threads.length === 0 ? (
          <div className="fc-threads-empty">
            <FeedbackIcon width={22} height={22} />
            <div className="fc-threads-empty-title">暂无本机提交的反馈记录</div>
            <p className="fc-hint">
              在「提交新反馈」提交问题后会自动保存对话凭证，作者回复时会显示未读红点。如你在旧版本提交过，可点击上方「按编号查看」。
            </p>
            <button
              type="button"
              className="fc-btn fc-btn-secondary fc-btn-sm"
              onClick={onSwitchToSubmit}
            >
              去提交一条新反馈
            </button>
          </div>
        ) : (
          <ul className="fc-threads-list">
            {threads.map((thread) => {
              const unread = isFeedbackThreadUnread(thread)
              const open = thread.state === 'open'
              const cleanPreview = thread.latestOtherCommentPreview
                ? stripMarkdownForPreview(thread.latestOtherCommentPreview)
                : ''
              const preview = cleanPreview
                ? `${thread.latestOtherCommentRole ? feedbackAuthorRoleLabel(thread.latestOtherCommentRole) : '回复'}：${cleanPreview}`
                : thread.commentCount > 0
                  ? `共 ${thread.commentCount} 条讨论，点击查看`
                  : '已创建 GitHub Issue，等待作者处理'
              return (
                <li
                  key={thread.issueNumber}
                  className={`fc-thread-card${unread ? ' is-unread' : ''}`}
                >
                  <button
                    type="button"
                    className="fc-thread-card-main"
                    onClick={() => onSelectIssueNumber(thread.issueNumber)}
                  >
                    <div className="fc-thread-card-top">
                      <span className="fc-thread-num fc-mono">#{thread.issueNumber}</span>
                      {unread && <span className="fc-thread-unread-dot" aria-label="有新回复" />}
                      <span className="fc-thread-title">{thread.title}</span>
                      <StatusPill tone={open ? 'ok' : 'neutral'}>
                        {open ? '处理中' : '已关闭'}
                      </StatusPill>
                    </div>
                    <div className="fc-thread-preview">{preview}</div>
                    <div className="fc-thread-meta">
                      <span>{!thread.threadToken ? '只读关注' : '支持追评'}</span>
                      <span>
                        {formatIsoTime(
                          thread.latestOtherCommentAt || thread.updatedAt || thread.createdAt,
                        )}
                      </span>
                    </div>
                  </button>
                  <button
                    type="button"
                    className="fc-btn fc-btn-ghost fc-btn-icon fc-thread-remove"
                    aria-label={`从本机列表移除 #${thread.issueNumber}`}
                    title="仅从本机移除，不会删除 GitHub 工单"
                    onClick={() => {
                      removeLocalFeedbackThread(thread.issueNumber)
                      onNotice?.(`已从本机列表移除 #${thread.issueNumber}`)
                    }}
                  >
                    <TrashIcon width={14} height={14} />
                  </button>
                </li>
              )
            })}
          </ul>
        )}
      </div>
    )
  }

  const localThread = threads.find((t) => t.issueNumber === selectedIssueNumber) ?? null
  const activeDetail =
    detail && detail.issue.issueNumber === selectedIssueNumber ? detail : null
  const isOpen = (activeDetail?.issue.state ?? localThread?.state ?? 'open') === 'open'
  const isLocked = Boolean(activeDetail?.issue.locked ?? localThread?.locked)
  const canReply = Boolean(localThread?.threadToken && activeDetail?.issue.canReply && isOpen && !isLocked)
  const issueUrl = activeDetail?.issue.issueUrl ?? localThread?.issueUrl ?? null

  return (
    <div className="fc-threads-root">
      <div className="fc-thread-detail-head">
        <button
          type="button"
          className="fc-btn fc-btn-secondary fc-btn-sm"
          onClick={() => onSelectIssueNumber(null)}
        >
          ← 返回列表
        </button>
        <div className="fc-thread-detail-titlewrap">
          <span className="fc-thread-num fc-mono">#{selectedIssueNumber}</span>
          <span className="fc-thread-detail-title">
            {activeDetail?.issue.title ?? localThread?.title ?? `反馈 #${selectedIssueNumber}`}
          </span>
        </div>
        <div className="fc-thread-detail-actions">
          <StatusPill tone={isOpen ? 'ok' : 'neutral'}>
            {isOpen ? '处理中' : '已关闭'}
          </StatusPill>
          {issueUrl && (
            <a
              href={issueUrl}
              target="_blank"
              rel="noopener noreferrer"
              className="fc-btn fc-btn-ghost fc-btn-sm"
              onClick={(e) => handleExternalClick(e, issueUrl)}
            >
              <span>GitHub</span>
              <ExternalLinkIcon width={12} height={12} />
            </a>
          )}
          <button
            type="button"
            className="fc-btn fc-btn-secondary fc-btn-sm"
            disabled={detailLoading}
            onClick={() => setRefreshTick((n) => n + 1)}
          >
            {detailLoading ? '加载中…' : '刷新'}
          </button>
        </div>
      </div>

      {detailError && (
        <div className="fc-feedback-status is-err" role="alert">
          <div>{detailError}</div>
          <button
            type="button"
            className="fc-feedback-inline-link"
            onClick={() => setRefreshTick((n) => n + 1)}
          >
            重试加载
          </button>
        </div>
      )}

      {detailLoading && !activeDetail && (
        <div className="fc-thread-loading">正在加载反馈正文与讨论记录…</div>
      )}

      {activeDetail && (
        <>
          <article className="fc-thread-origin-card">
            <div className="fc-thread-origin-meta">
              <StatusPill tone="neutral">{activeDetail.issue.kind}</StatusPill>
              {activeDetail.issue.hasDiagnosticLog && (
                <StatusPill tone="ok">已附脱敏诊断日志</StatusPill>
              )}
              {!localThread?.threadToken && <StatusPill tone="neutral">只读关注</StatusPill>}
              <span className="fc-hint" style={{ marginLeft: 'auto' }}>
                {formatIsoTime(activeDetail.issue.createdAt)}
              </span>
            </div>
            {activeDetail.issue.bodyText && (
              <FeedbackMarkdownView
                text={activeDetail.issue.bodyText}
                isDesktop={isDesktop}
                onNotice={onNotice}
              />
            )}
            {activeDetail.issue.images.length > 0 && (
              <div className="fc-thread-image-row">
                {activeDetail.issue.images.map((url) => (
                  <button
                    key={url}
                    type="button"
                    className="fc-thread-remote-thumb"
                    onClick={() => setLightboxUrl(url)}
                    title="点击查看大图"
                  >
                    <img src={url} alt="反馈附带图片" loading="lazy" />
                  </button>
                ))}
              </div>
            )}
          </article>

          <div className="fc-thread-comments-head">
            讨论记录（{activeDetail.comments.length}）
          </div>

          {activeDetail.comments.length === 0 ? (
            <div className="fc-thread-empty-comments">
              暂无回复；作者回复后会在右上角/侧边栏展示未读提醒。
            </div>
          ) : (
            <ul className="fc-thread-comments">
              {activeDetail.comments.map((comment) => (
                <li
                  key={comment.id}
                  className={`fc-thread-comment role-${comment.authorRole}`}
                >
                  <div className="fc-thread-comment-head">
                    <StatusPill
                      tone={
                        comment.authorRole === 'maintainer'
                          ? 'warn'
                          : comment.authorRole === 'user'
                            ? 'ok'
                            : 'neutral'
                      }
                    >
                      {comment.authorLabel || feedbackAuthorRoleLabel(comment.authorRole)}
                    </StatusPill>
                    <span className="fc-hint">{formatIsoTime(comment.createdAt)}</span>
                  </div>
                  {comment.bodyText && (
                    <FeedbackMarkdownView
                      text={comment.bodyText}
                      isDesktop={isDesktop}
                      onNotice={onNotice}
                    />
                  )}
                  {comment.images.length > 0 && (
                    <div className="fc-thread-image-row">
                      {comment.images.map((url) => (
                        <button
                          key={url}
                          type="button"
                          className="fc-thread-remote-thumb"
                          onClick={() => setLightboxUrl(url)}
                        >
                          <img src={url} alt="评论图片" loading="lazy" />
                        </button>
                      ))}
                    </div>
                  )}
                </li>
              ))}
            </ul>
          )}

          {canReply ? (
            <form className="fc-thread-reply-form" onSubmit={(e) => void handlePostReply(e)}>
              <textarea
                rows={3}
                className="fc-textarea"
                placeholder="继续补充细节、回复作者的问题（支持 Ctrl+V 粘贴最多 3 张截图）…"
                value={replyText}
                disabled={replyBusy}
                maxLength={FEEDBACK_LIMITS.maxContent}
                onPaste={handleReplyPaste}
                onChange={(e) => {
                  setReplyText(e.target.value)
                  if (replyError) setReplyError(null)
                }}
              />
              <div
                className={`fc-feedback-dropzone is-compact${isDragOver ? ' is-dragover' : ''}${replyImages.length >= FEEDBACK_LIMITS.maxImages ? ' is-full' : ''}`}
                onDragOver={(e) => {
                  e.preventDefault()
                  if (replyImages.length < FEEDBACK_LIMITS.maxImages) setIsDragOver(true)
                }}
                onDragLeave={() => setIsDragOver(false)}
                onDrop={handleDrop}
              >
                <input
                  ref={fileInputRef}
                  type="file"
                  accept="image/jpeg,image/png,image/webp"
                  multiple
                  hidden
                  onChange={handleFileChange}
                />
                <button
                  type="button"
                  className="fc-feedback-dropzone-trigger"
                  disabled={replyBusy || processingImages || replyImages.length >= FEEDBACK_LIMITS.maxImages}
                  onClick={() => fileInputRef.current?.click()}
                >
                  <span className="fc-feedback-dropzone-icon">
                    <ImageIcon width={15} height={15} />
                  </span>
                  <span className="fc-feedback-dropzone-copy">
                    <span className="fc-feedback-dropzone-title">
                      {processingImages
                        ? '正在压缩图片…'
                        : `添加追评截图（${replyImages.length}/${FEEDBACK_LIMITS.maxImages}）`}
                    </span>
                    <span className="fc-feedback-dropzone-sub">支持拖拽或粘贴截图</span>
                  </span>
                </button>
              </div>
              {replyImages.length > 0 && (
                <div className="fc-feedback-thumbs">
                  {replyImages.map((img) => (
                    <div key={img.id} className="fc-feedback-thumb">
                      <div className="fc-feedback-thumb-frame">
                        <img src={img.previewUrl} alt={img.name} className="fc-feedback-thumb-img" />
                        <button
                          type="button"
                          className="fc-feedback-thumb-remove"
                          aria-label={`移除 ${img.name}`}
                          disabled={replyBusy}
                          onClick={() => removeReplyImage(img.id)}
                        >
                          <CloseIcon width={12} height={12} />
                        </button>
                      </div>
                      <div className="fc-feedback-thumb-meta">
                        <span className="fc-feedback-thumb-name">{img.name}</span>
                        <span className="fc-feedback-thumb-size">{formatImageByteSize(img.sizeBytes)}</span>
                      </div>
                    </div>
                  ))}
                </div>
              )}
              {replyError && (
                <div className="fc-feedback-field-error" role="alert">
                  {replyError}
                </div>
              )}
              <div className="fc-thread-reply-actions">
                <button
                  type="submit"
                  className="fc-btn fc-btn-primary fc-btn-sm"
                  disabled={replyBusy || processingImages || replyText.trim().length < 2}
                >
                  <SendIcon width={14} height={14} />
                  {replyBusy ? '发送中…' : '发送回复'}
                </button>
              </div>
            </form>
          ) : (
            <div className="fc-thread-readonly-note">
              {!localThread?.threadToken
                ? '历史或按编号关注的工单处于只读模式，不支持在页面内发送追评；如需回复可点击上方「GitHub」前往页面回复。'
                : isLocked
                  ? '该反馈已被锁定，无法继续追加回复。'
                  : '该反馈已关闭解决，如仍有新问题可切换到「提交新反馈」。'}
            </div>
          )}
        </>
      )}

      {lightboxUrl &&
        typeof document !== 'undefined' &&
        createPortal(
          <div
            className="fc-thread-lightbox"
            data-feedback-lightbox
            role="dialog"
            aria-modal="true"
            aria-label="图片大图预览"
            onClick={() => setLightboxUrl(null)}
          >
            <button
              type="button"
              className="fc-btn fc-btn-secondary fc-btn-icon fc-thread-lightbox-close"
              aria-label="关闭大图"
              onClick={() => setLightboxUrl(null)}
            >
              <CloseIcon width={16} height={16} />
            </button>
            <img
              src={lightboxUrl}
              alt="放大预览"
              onClick={(e) => e.stopPropagation()}
            />
          </div>,
          document.body,
        )}
    </div>
  )
}
