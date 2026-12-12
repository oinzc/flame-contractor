'use client'
// MIT — https://github.com/bilalgursen/liquid-glass (lean React 19 GlassTabs without @ui-sdk / Tailwind)

import { useRef, type KeyboardEvent, type ReactNode } from 'react'
import { GlassLens } from './glass-lens.tsx'
import { resolveNextTabValue } from './policy.ts'

export interface GlassTabOption<K extends string = string> {
  key: K
  label: ReactNode
  icon?: ReactNode
  count?: number
  title?: string
  ariaLabel?: string
  disabled?: boolean
}

export interface GlassTabsProps<K extends string = string> {
  items: readonly GlassTabOption<K>[]
  value: K | null
  onChange: (key: K) => void
  ariaLabel: string
  role?: 'tablist' | 'radiogroup'
  orientation?: 'horizontal' | 'vertical'
  size?: 'compact' | 'sm' | 'md'
  fullWidth?: boolean
  className?: string
  disabled?: boolean
}

export function GlassTabs<K extends string>({
  items,
  value,
  onChange,
  ariaLabel,
  role = 'tablist',
  orientation = 'horizontal',
  size = 'md',
  fullWidth = false,
  className = '',
  disabled = false,
}: GlassTabsProps<K>) {
  const buttonRefs = useRef<Map<K, HTMLButtonElement | null>>(new Map())
  const itemRole = role === 'radiogroup' ? 'radio' : 'tab'

  function handleKeyDown(event: KeyboardEvent<HTMLButtonElement>) {
    const nextKey = resolveNextTabValue(items, value, event.key, orientation)
    if (!nextKey || nextKey === value) return
    event.preventDefault()
    onChange(nextKey)
    buttonRefs.current.get(nextKey)?.focus()
  }

  return (
    <div
      role={role}
      aria-label={ariaLabel}
      aria-orientation={orientation}
      data-glass-host=""
      className={`fc-glass-tabs is-size-${size}${orientation === 'vertical' ? ' is-vertical' : ''}${fullWidth ? ' is-full' : ''}${className ? ` ${className}` : ''}`}
    >
      <GlassLens value={value} orientation={orientation} disabled={disabled} />
      {items.map((item) => {
        const active = item.key === value
        const itemDisabled = Boolean(disabled || item.disabled)
        return (
          <button
            key={item.key}
            ref={(el) => {
              buttonRefs.current.set(item.key, el)
            }}
            type="button"
            role={itemRole}
            aria-selected={itemRole === 'tab' ? active : undefined}
            aria-checked={itemRole === 'radio' ? active : undefined}
            aria-label={item.ariaLabel}
            title={item.title}
            disabled={itemDisabled}
            tabIndex={active || value === null ? 0 : -1}
            className={`fc-glass-tab${active ? ' is-active' : ''}`}
            onClick={() => {
              if (!itemDisabled) onChange(item.key)
            }}
            onKeyDown={handleKeyDown}
          >
            {active && <span aria-hidden="true" data-glass-highlight="" className="fc-glass-tab-highlight" />}
            {item.icon && <span className="fc-glass-tab-icon">{item.icon}</span>}
            <span className="fc-glass-tab-label">{item.label}</span>
            {item.count !== undefined && (
              <span className="fc-glass-tab-count">{item.count}</span>
            )}
          </button>
        )
      })}
    </div>
  )
}

export default GlassTabs
