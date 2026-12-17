import { GlassLens } from '../liquid-glass/glass-lens.tsx'

export type FeedbackTab = 'compose' | 'threads'

interface FeedbackTabsProps {
  value: FeedbackTab
  onChange: (value: FeedbackTab) => void
  unread: number
  embedded?: boolean
}

export function FeedbackTabs({ value, onChange, unread, embedded = false }: FeedbackTabsProps) {
  return (
    <div
      className={embedded ? 'fc-feedback-tabs-bar is-embedded' : 'fc-feedback-tabs-bar'}
      role="tablist"
      aria-label={embedded ? '设置页反馈切换' : '反馈功能切换'}
      data-glass-host=""
    >
      <GlassLens value={value} />
      {(['compose', 'threads'] as const).map((tab) => (
        <button
          key={tab}
          type="button"
          role="tab"
          aria-selected={value === tab}
          data-value={tab}
          className={value === tab ? 'fc-feedback-tab-btn is-active' : 'fc-feedback-tab-btn'}
          onClick={() => onChange(tab)}
        >
          {value === tab && <span data-glass-highlight="" className="fc-glass-highlight" />}
          <span className="fc-glass-tab-label">
            {tab === 'compose' ? '提交新反馈' : '我的反馈'}
            {tab === 'threads' && unread > 0 && (
              <span className="fc-feedback-tab-badge">{unread > 99 ? '99+' : unread}</span>
            )}
          </span>
        </button>
      ))}
    </div>
  )
}
