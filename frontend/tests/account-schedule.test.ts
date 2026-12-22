import { test } from 'node:test'
import assert from 'node:assert/strict'
import { scheduleDraft, schedulePatch } from '../src/lib/accountScheduleDraft.ts'

const windowMode = scheduleDraft({ enabled: true, sendWindowStart: '08:30', sendWindowEnd: '22:30', sendTimeHhmm: null })

test('changing the account switch alone leaves scheduling fields untouched', () => {
  assert.deepEqual(schedulePatch(windowMode, { ...windowMode, enabled: false }), { enabled: false })
  assert.deepEqual(schedulePatch(windowMode, { ...windowMode, fixed: '11:00' }), {})
})

test('fixed time can be cleared explicitly without losing the previous window', () => {
  const fixed = { ...windowMode, mode: 'fixed' as const, fixed: '21:15' }
  assert.deepEqual(schedulePatch(windowMode, fixed), { sendTimeHhmm: '21:15' })
  assert.deepEqual(schedulePatch(fixed, windowMode), {
    sendTimeHhmm: null, sendWindowStart: '08:30', sendWindowEnd: '22:30',
  })
  assert.deepEqual(schedulePatch(fixed, { ...fixed, enabled: false, fixed: '09:55' }),
    { enabled: false, sendTimeHhmm: '09:55' })
})
