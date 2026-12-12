import { GlassTabs } from '../liquid-glass/glass-tabs.tsx'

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
    <GlassTabs<K>
      role="tablist"
      items={items}
      value={value}
      onChange={onChange}
      ariaLabel={ariaLabel}
      size="md"
    />
  )
}
