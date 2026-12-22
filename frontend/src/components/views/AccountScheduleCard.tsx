import { useState, type FormEvent } from 'react'
import { api, ApiError } from '../../api.ts'
import { scheduleDraft, schedulePatch, type ScheduleDraft } from '../../lib/accountScheduleDraft.ts'
import type { Account } from '../../types.ts'
import { GlassSwitch } from '../liquid-glass/controls/GlassSwitch.tsx'
import { AccountScheduleTimeField } from '../ui/ScheduleTimeControl.tsx'

interface Props {
  account: Account
  paused: boolean
  onChanged: () => Promise<void> | void
}

export function AccountScheduleCard({ account, paused, onChanged }: Props) {
  const server = scheduleDraft(account)
  const [edit, setEdit] = useState<{ base: ScheduleDraft; draft: ScheduleDraft } | null>(null)
  const [saving, setSaving] = useState(false)
  const [saved, setSaved] = useState(false)
  const [error, setError] = useState('')
  const draft = edit?.draft ?? server
  const patch = schedulePatch(edit?.base ?? server, draft)
  const dirty = Object.keys(patch).length > 0
  const conflict = edit && Object.keys(schedulePatch(edit.base, server)).length > 0

  function change(fields: Partial<ScheduleDraft>) {
    if (saving) return
    setEdit((prev) => ({
      base: prev?.base ?? server,
      draft: { ...(prev?.draft ?? server), ...fields },
    }))
    setSaved(false)
    setError('')
  }

  async function save(event: FormEvent) {
    event.preventDefault()
    if (!dirty || saving || conflict) return
    setSaving(true)
    setError('')
    try {
      await api.patchAccount(account.id, patch)
      setEdit(null)
      setSaved(true)
      await onChanged()
    } catch (err) {
      setError(err instanceof ApiError ? err.message : '保存失败，请检查当前设置后再试。')
    } finally {
      setSaving(false)
    }
  }

  return (
    <form className="fc-card fc-account-schedule" onSubmit={save} aria-label="当前账号排程">
      <div className="fc-settings-row">
        <div>
          <h2>账号自动续火</h2>
          <p className="fc-hint">{account.displayName} · {account.timezone}</p>
        </div>
        <GlassSwitch
          ariaLabel={`自动续火 · ${account.displayName}`}
          checked={draft.enabled}
          disabled={saving}
          size="sm"
          onChange={(enabled) => change({ enabled })}
        />
      </div>
      {paused && <div className="fc-hint">全局调度已暂停，恢复后才会自动执行。</div>}
      <fieldset disabled={saving} inert={saving}>
        <AccountScheduleTimeField
          idPrefix="settings-account"
          mode={draft.mode}
          windowStart={draft.start}
          windowEnd={draft.end}
          fixedTime={draft.fixed}
          onModeChange={(mode) => change({ mode })}
          onWindowChange={(start, end) => change({ start, end })}
          onFixedTimeChange={(fixed) => change({ fixed })}
        />
      </fieldset>
      {error && <div className="fc-alert is-error" role="alert">{error}</div>}
      {conflict && <div className="fc-alert is-warn" role="alert">账号排程已在其他地方修改，请先载入最新设置。</div>}
      <div className="fc-account-schedule-actions">
        <span className="fc-hint" role="status">
          {saving ? '保存中…' : dirty ? '有未保存的更改' : saved ? '排程已保存' : draft.enabled ? '账号已开启' : '账号已暂停'}
        </span>
        {(dirty || conflict) && (
          <button type="button" className="fc-btn fc-btn-ghost fc-btn-sm" disabled={saving}
            onClick={() => { setEdit(null); setError('') }}>
            {conflict ? '载入最新设置' : '撤销'}
          </button>
        )}
        <button type="submit" className="fc-btn fc-btn-primary fc-btn-sm" disabled={!dirty || saving || !!conflict}>
          保存账号排程
        </button>
      </div>
    </form>
  )
}
