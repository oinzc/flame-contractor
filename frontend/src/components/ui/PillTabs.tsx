import { GlassLens } from '../liquid-glass/glass-lens.tsx'

export interface PillTabItem<K extends string> {
  key: K
  label: string
  count?: number
}

export interface PillTabsProps<K extends string> {
  items: PillTabItem<K>[]
  value: K
  onChange: (key: K) => void
  ariaLabel: string
}

export function PillTabs<K extends string>({
  items,
  value,
  onChange,
  ariaLabel,
}: PillTabsProps<K>) {
  return (
    <div className="fc-pill-group" role="tablist" aria-label={ariaLabel} data-glass-host="">
      <GlassLens value={value} />
      {items.map((item) => {
        const active = item.key === value
        return (
          <button
            key={item.key}
            type="button"
            role="tab"
            aria-selected={active}
            data-value={item.key}
            className={`fc-pill-tab${active ? ' is-active' : ''}`}
            onClick={() => onChange(item.key)}
          >
            {active && <span data-glass-highlight="" className="fc-glass-highlight" />}
            <span className="fc-glass-tab-label">
              <span>{item.label}</span>
              {item.count !== undefined && (
                <span style={{ opacity: active ? 0.85 : 0.65 }}>{item.count}</span>
              )}
            </span>
          </button>
        )
      })}
    </div>
  )
}
