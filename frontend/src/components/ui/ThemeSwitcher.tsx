import { useMemo } from 'react'
import type { ThemePreference } from '../../lib/theme.ts'
import { GlassTabs, type GlassTabOption } from '../liquid-glass/glass-tabs.tsx'
import { MonitorIcon, MoonIcon, SunIcon } from './Icons.tsx'

export interface ThemeSwitcherProps {
  value: ThemePreference
  onChange: (next: ThemePreference) => void
  compact?: boolean
  fullWidth?: boolean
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

export function ThemeSwitcher({
  value,
  onChange,
  compact = false,
  fullWidth,
}: ThemeSwitcherProps) {
  const isFullWidth = fullWidth ?? compact
  const items = useMemo<GlassTabOption<ThemePreference>[]>(
    () =>
      OPTIONS.map(({ key, label, shortLabel, Icon }) => ({
        key,
        label: compact ? shortLabel : label,
        icon: <Icon width={13.5} height={13.5} />,
        title: `切换主题：${label}`,
      })),
    [compact],
  )

  return (
    <GlassTabs<ThemePreference>
      role="radiogroup"
      ariaLabel="界面主题切换"
      items={items}
      value={value}
      onChange={onChange}
      size={compact ? 'compact' : 'sm'}
      fullWidth={isFullWidth}
      className={`fc-theme-switcher-glass${compact ? ' is-compact' : ''}`}
    />
  )
}
