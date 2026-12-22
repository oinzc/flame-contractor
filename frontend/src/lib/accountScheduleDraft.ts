import type { Account } from '../types.ts'
import { normalizeAccountWindowRange, type AccountScheduleMode } from './workspace.ts'

type Values = Pick<Account, 'enabled' | 'sendWindowStart' | 'sendWindowEnd' | 'sendTimeHhmm'>
export interface ScheduleDraft {
  enabled: boolean
  mode: AccountScheduleMode
  start: string
  end: string
  fixed: string
}

export function scheduleDraft(account: Values): ScheduleDraft {
  return {
    enabled: account.enabled,
    mode: account.sendTimeHhmm ? 'fixed' : 'window',
    start: account.sendWindowStart,
    end: account.sendWindowEnd,
    fixed: account.sendTimeHhmm || '20:30',
  }
}

export function schedulePatch(base: ScheduleDraft, draft: ScheduleDraft): Partial<Values> {
  const patch: Partial<Values> = {}
  if (base.enabled !== draft.enabled) patch.enabled = draft.enabled
  if (draft.mode === 'fixed') {
    if (base.mode !== 'fixed' || base.fixed !== draft.fixed) patch.sendTimeHhmm = draft.fixed
  } else {
    if (base.mode === 'fixed') patch.sendTimeHhmm = null
    if (base.start !== draft.start || base.end !== draft.end || base.mode === 'fixed') {
      const range = normalizeAccountWindowRange(draft.start, draft.end, 'start')
      patch.sendWindowStart = range.start
      patch.sendWindowEnd = range.end
    }
  }
  return patch
}
