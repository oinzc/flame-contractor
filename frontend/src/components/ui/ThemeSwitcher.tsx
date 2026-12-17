import type { MouseEvent } from 'react'
import { flushSync } from 'react-dom'
import {
  applyResolvedThemeToDocument,
  resolveEffectiveTheme,
  type ThemePreference,
} from '../../lib/theme.ts'
import { GlassLens } from '../liquid-glass/glass-lens.tsx'
import { sweepFrom, sweepPage } from '../liquid-glass/glass-sweep.ts'
import { MonitorIcon, MoonIcon, SunIcon } from './Icons.tsx'

export interface ThemeSwitcherProps {
  value: ThemePreference
  onChange: (next: ThemePreference) => void
  compact?: boolean
}

const OPTIONS: {
  key: ThemePreference
  label: string
  shortLabel: string
  Icon: typeof SunIcon
}[] = [
  { key: 'light', label: '浅色', shortLabel: '浅色', Icon: SunIcon },
  { key: 'dark', label: '深色', shortLabel: '深色', Icon: MoonIcon },
  { key: 'system', label: '跟随系统', shortLabel: '系统', Icon: MonitorIcon },
]

function readSystemDark(): boolean {
  if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') {
    return false
  }
  return window.matchMedia('(prefers-color-scheme: dark)').matches
}

let activeThemeSwitchSeq = 0

export function ThemeSwitcher({ value, onChange, compact = false }: ThemeSwitcherProps) {
  function handleSelect(next: ThemePreference, event: MouseEvent<HTMLButtonElement>) {
    const seq = ++activeThemeSwitchSeq
    if (next === value) {
      applyResolvedThemeToDocument(resolveEffectiveTheme(next, readSystemDark()))
      return
    }
    const currentResolved =
      typeof document !== 'undefined' && document.documentElement.dataset.theme === 'dark'
        ? 'dark'
        : 'light'
    const nextResolved = resolveEffectiveTheme(next, readSystemDark())
    if (nextResolved === currentResolved) {
      onChange(next)
      return
    }
    const anchor = event.currentTarget
    const played = (!event.nativeEvent.isTrusted || event.detail > 0) && sweepPage({
      ...sweepFrom(anchor, 'center'),
      from: 'center',
      colors: ['#9a3412', '#ea580c', '#fb923c', '#ffedd5'],
      tune: { gather: 250 },
      work: Promise.resolve(),
      change: () => {
        if (seq !== activeThemeSwitchSeq) return
        flushSync(() => {
          applyResolvedThemeToDocument(nextResolved)
          onChange(next)
        })
      },
    })
    if (!played && seq === activeThemeSwitchSeq) {
      applyResolvedThemeToDocument(nextResolved)
      onChange(next)
    }
  }

  return (
    <div
      className={`fc-theme-switcher${compact ? ' is-compact' : ''}`}
      role="radiogroup"
      aria-label="界面主题切换"
      data-glass-host=""
    >
      <GlassLens value={value} />
      {OPTIONS.map(({ key, label, shortLabel, Icon }) => {
        const active = value === key
        return (
          <button
            key={key}
            type="button"
            role="radio"
            aria-checked={active}
            data-value={key}
            title={`切换主题：${label}`}
            className={`fc-theme-btn${active ? ' is-active' : ''}`}
            onClick={(e) => handleSelect(key, e)}
          >
            {active && <span data-glass-highlight="" className="fc-glass-highlight" />}
            <span className="fc-glass-tab-label">
              <Icon width={13.5} height={13.5} />
              <span>{compact ? shortLabel : label}</span>
            </span>
          </button>
        )
      })}
    </div>
  )
}
