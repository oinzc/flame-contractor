import { Fragment, useMemo, type MouseEvent, type ReactNode } from 'react'
import {
  isAllowedDesktopProjectUrl,
  isTauriDesktop,
  openDesktopExternalUrl,
} from '../../lib/desktop.ts'
import {
  parseFeedbackMarkdown,
  type FeedbackInlineNode,
} from '../../lib/feedbackMarkdown.ts'

function handleMarkdownLinkClick(
  event: MouseEvent<HTMLAnchorElement>,
  url: string,
  desktopMode: boolean,
  onNotice?: (message: string) => void,
): void {
  if (!desktopMode) return
  event.preventDefault()
  void openDesktopExternalUrl(url).catch(() => {
    onNotice?.('无法打开外部链接，可手动复制链接地址在浏览器访问')
  })
}

function renderInlineNodes(
  nodes: ReadonlyArray<FeedbackInlineNode>,
  keyPrefix: string,
  desktopMode: boolean,
  onNotice?: (message: string) => void,
): ReactNode {
  return nodes.map((node, index) => {
    const key = `${keyPrefix}-${index}`
    switch (node.type) {
      case 'text':
        return <Fragment key={key}>{node.text}</Fragment>
      case 'bold':
        return <strong key={key}>{renderInlineNodes(node.children, key, desktopMode, onNotice)}</strong>
      case 'italic':
        return <em key={key}>{renderInlineNodes(node.children, key, desktopMode, onNotice)}</em>
      case 'code':
        return (
          <code key={key} className="fc-md-code">
            {node.text}
          </code>
        )
      case 'link': {
        if (desktopMode && !isAllowedDesktopProjectUrl(node.url)) {
          const sameAsUrl = node.label.trim() === node.url.trim()
          return (
            <span
              key={key}
              className="fc-md-external-text"
              title="桌面端仅自动打开官方站点链接，外部地址可手动复制"
            >
              {node.label}
              {!sameAsUrl && <span className="fc-md-external-url">（{node.url}）</span>}
            </span>
          )
        }
        return (
          <a
            key={key}
            href={node.url}
            target="_blank"
            rel="noopener noreferrer"
            className="fc-md-link"
            onClick={(e) => handleMarkdownLinkClick(e, node.url, desktopMode, onNotice)}
          >
            {node.label}
          </a>
        )
      }
    }
  })
}

export function FeedbackMarkdownView({
  text,
  className = 'fc-thread-body fc-md',
  isDesktop,
  onNotice,
}: {
  text: string
  className?: string
  isDesktop?: boolean
  onNotice?: (message: string) => void
}) {
  const desktopMode = isDesktop ?? isTauriDesktop()
  const blocks = useMemo(() => parseFeedbackMarkdown(text), [text])
  if (!blocks.length) return null

  return (
    <div className={className}>
      {blocks.map((block, index) => {
        const key = `blk-${index}`
        switch (block.type) {
          case 'heading': {
            const levelClass = block.level <= 2 ? 'fc-md-h2' : 'fc-md-h3'
            return (
              <div key={key} className={levelClass} role="heading" aria-level={Math.min(6, block.level + 2)}>
                {renderInlineNodes(block.inlines, key, desktopMode, onNotice)}
              </div>
            )
          }
          case 'paragraph':
            return (
              <p key={key} className="fc-md-p">
                {renderInlineNodes(block.inlines, key, desktopMode, onNotice)}
              </p>
            )
          case 'bullet':
            return (
              <div key={key} className="fc-md-li">
                <span className="fc-md-li-marker" aria-hidden="true">
                  •
                </span>
                <span className="fc-md-li-text">
                  {renderInlineNodes(block.inlines, key, desktopMode, onNotice)}
                </span>
              </div>
            )
          case 'ordered':
            return (
              <div key={key} className="fc-md-li">
                <span className="fc-md-li-marker is-ordered">{block.marker}</span>
                <span className="fc-md-li-text">
                  {renderInlineNodes(block.inlines, key, desktopMode, onNotice)}
                </span>
              </div>
            )
          case 'quote':
            return (
              <blockquote key={key} className="fc-md-quote">
                {block.lines.map((line, qIdx) => (
                  <p key={`${key}-q-${qIdx}`} className="fc-md-quote-line">
                    {renderInlineNodes(line, `${key}-q-${qIdx}`, desktopMode, onNotice)}
                  </p>
                ))}
              </blockquote>
            )
          case 'codeblock':
            return (
              <pre key={key} className="fc-md-pre">
                <code>{block.code}</code>
              </pre>
            )
          case 'divider':
            return <hr key={key} className="fc-md-hr" />
        }
      })}
    </div>
  )
}
