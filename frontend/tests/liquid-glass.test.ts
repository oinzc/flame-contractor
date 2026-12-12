import test from 'node:test'
import assert from 'node:assert/strict'
import {
  DEFAULT_TOAST_DURATION_MS,
  FLAME_SWEEP_COLORS,
  INITIAL_SLIDE_MACHINE_STATE,
  MAX_VISIBLE_TOASTS,
  canTriggerLoginSweep,
  evaluateSendOutcome,
  evaluateSlideKeyAction,
  evaluateSlideRelease,
  reduceSlideConfirmState,
  reduceToastQueue,
  resolveGlassRenderMode,
  resolveNextTabValue,
  type GlassToastRecord,
} from '../src/components/liquid-glass/policy.ts'
import {
  deriveTargetDayMap,
  isTargetConfirmedOnBusinessDate,
  mergeAccountSendPreview,
} from '../src/lib/workspace.ts'
import { resolvePreferredAccountId } from '../src/hooks/useWorkspaceUrlState.ts'

test('flame sweep palette preserves brand ember-to-violet chromatic dispersion stops', () => {
  assert.deepEqual(FLAME_SWEEP_COLORS, ['#ff5a1f', '#ff8c2a', '#ffc46b', '#7c5cff'])
})

test('resolveGlassRenderMode degrades gracefully for reduced motion, missing WebGL2, and disabled state', () => {
  assert.equal(
    resolveGlassRenderMode({ webgl2Supported: true, reducedMotion: false }),
    'webgl',
  )
  assert.equal(
    resolveGlassRenderMode({ webgl2Supported: false, reducedMotion: false }),
    'css-fallback',
  )
  assert.equal(
    resolveGlassRenderMode({ webgl2Supported: true, reducedMotion: true }),
    'css-fallback',
  )
  assert.equal(
    resolveGlassRenderMode({ webgl2Supported: true, reducedMotion: false, disabled: true }),
    'disabled',
  )
})

test('canTriggerLoginSweep blocks sweep under reduced motion, missing WebGL2/ViewTransitions, hidden tab, or detached button', () => {
  const ready = {
    webgl2Supported: true,
    reducedMotion: false,
    supportsViewTransitions: true,
    documentHidden: false,
    hasSourceElement: true,
  }
  assert.equal(canTriggerLoginSweep(ready), true)
  assert.equal(canTriggerLoginSweep({ ...ready, reducedMotion: true }), false)
  assert.equal(canTriggerLoginSweep({ ...ready, webgl2Supported: false }), false)
  assert.equal(canTriggerLoginSweep({ ...ready, supportsViewTransitions: false }), false)
  assert.equal(canTriggerLoginSweep({ ...ready, documentHidden: true }), false)
  assert.equal(canTriggerLoginSweep({ ...ready, hasSourceElement: false }), false)
})

test('resolveNextTabValue handles horizontal, vertical, wrapping, Home/End, and disabled items', () => {
  const themeItems = [
    { key: 'light' as const },
    { key: 'dark' as const },
    { key: 'system' as const },
  ]
  assert.equal(resolveNextTabValue(themeItems, 'light', 'ArrowRight', 'horizontal'), 'dark')
  assert.equal(resolveNextTabValue(themeItems, 'system', 'ArrowRight', 'horizontal'), 'light')
  assert.equal(resolveNextTabValue(themeItems, 'light', 'ArrowLeft', 'horizontal'), 'system')
  assert.equal(resolveNextTabValue(themeItems, 'dark', 'Home', 'horizontal'), 'light')
  assert.equal(resolveNextTabValue(themeItems, 'dark', 'End', 'horizontal'), 'system')
  assert.equal(resolveNextTabValue(themeItems, 'light', 'ArrowDown', 'horizontal'), null)

  const navItems = [
    { key: 'targets' as const },
    { key: 'jobs' as const, disabled: true },
    { key: 'templates' as const },
    { key: 'settings' as const },
  ]
  assert.equal(resolveNextTabValue(navItems, 'targets', 'ArrowDown', 'vertical'), 'templates')
  assert.equal(resolveNextTabValue(navItems, 'targets', 'ArrowUp', 'vertical'), 'settings')
  assert.equal(resolveNextTabValue(navItems, null, 'ArrowDown', 'vertical'), 'targets')
  assert.equal(resolveNextTabValue([], 'targets', 'ArrowDown', 'vertical'), null)
})

test('evaluateSlideRelease confirms past threshold or fast flick and springs back on mid-track or cancel', () => {
  assert.equal(
    evaluateSlideRelease({ progress: 0.92, eventType: 'pointerup' }),
    'confirm',
  )
  assert.equal(
    evaluateSlideRelease({ progress: 0.45, velocityPxPerMs: 0.1, eventType: 'pointerup' }),
    'spring-back',
  )
  assert.equal(
    evaluateSlideRelease({ progress: 0.62, velocityPxPerMs: 0.75, eventType: 'pointerup' }),
    'confirm',
  )
  assert.equal(
    evaluateSlideRelease({ progress: 0.98, velocityPxPerMs: 1.0, eventType: 'pointercancel' }),
    'spring-back',
  )
})

test('evaluateSlideKeyAction steps, holds, resets, confirms, and blocks repeat confirmations', () => {
  assert.deepEqual(evaluateSlideKeyAction('ArrowRight', 0), { mode: 'keys', nextProgress: 0.1 })
  assert.deepEqual(evaluateSlideKeyAction('PageUp', 0.8), { mode: 'confirm', nextProgress: 1 })
  assert.deepEqual(evaluateSlideKeyAction('ArrowLeft', 0.1), { mode: 'reset', nextProgress: 0 })
  assert.deepEqual(evaluateSlideKeyAction('Home', 0.5), { mode: 'reset', nextProgress: 0 })
  assert.deepEqual(evaluateSlideKeyAction('End', 0.2), { mode: 'confirm', nextProgress: 1 })
  assert.deepEqual(evaluateSlideKeyAction(' ', 0.3), { mode: 'hold', nextProgress: 0.3 })
  assert.deepEqual(evaluateSlideKeyAction('Enter', 0.3), { mode: 'hold', nextProgress: 0.3 })
  assert.deepEqual(evaluateSlideKeyAction('Tab', 0.3), { mode: 'ignore', nextProgress: 0.3 })
  // Key-repeat events must never auto-confirm after an auto-reset or held key
  assert.deepEqual(evaluateSlideKeyAction('End', 0, true), { mode: 'ignore', nextProgress: 0 })
  assert.deepEqual(evaluateSlideKeyAction(' ', 0, true), { mode: 'ignore', nextProgress: 0 })
  assert.deepEqual(evaluateSlideKeyAction('Enter', 0, true), { mode: 'ignore', nextProgress: 0 })
  assert.deepEqual(evaluateSlideKeyAction('ArrowRight', 0.95, true), { mode: 'ignore', nextProgress: 0.95 })
  assert.deepEqual(evaluateSlideKeyAction('ArrowRight', 0.2, true), { mode: 'keys', nextProgress: 0.3 })
})

test('resolvePreferredAccountId respects URL query account before localStorage and first account fallback', () => {
  const accounts = [{ id: 'acc-a' }, { id: 'acc-b' }]
  assert.equal(resolvePreferredAccountId(accounts, '?account=acc-b&view=targets', 'acc-a'), 'acc-b')
  assert.equal(resolvePreferredAccountId(accounts, '?account=missing', 'acc-b'), 'acc-b')
  assert.equal(resolvePreferredAccountId(accounts, '', 'missing'), 'acc-a')
  assert.equal(resolvePreferredAccountId([], '?account=acc-b', 'acc-a'), '')
})

test('reduceSlideConfirmState policy enforces idle -> pending -> success/reject lifecycle', () => {
  const pending = reduceSlideConfirmState(INITIAL_SLIDE_MACHINE_STATE, { type: 'commit' })
  assert.deepEqual(pending, { phase: 'pending', failed: false, locked: true })

  // Duplicate commits while pending are ignored
  assert.equal(reduceSlideConfirmState(pending, { type: 'commit' }), pending)

  const succeeded = reduceSlideConfirmState(pending, { type: 'resolve' })
  assert.deepEqual(succeeded, { phase: 'success', failed: false, locked: true })

  const failed = reduceSlideConfirmState(pending, { type: 'reject' })
  assert.deepEqual(failed, { phase: 'idle', failed: true, locked: false })

  const reset = reduceSlideConfirmState(failed, { type: 'reset' })
  assert.deepEqual(reset, INITIAL_SLIDE_MACHINE_STATE)
})

test('reduceToastQueue deduplicates, caps stack size, and dismisses by id or dedupeKey', () => {
  const mk = (id: string, dedupeKey?: string): GlassToastRecord => ({
    id,
    dedupeKey,
    tone: 'ok',
    message: `msg-${id}`,
    durationMs: DEFAULT_TOAST_DURATION_MS,
    dismissible: true,
  })

  let queue: GlassToastRecord[] = []
  queue = reduceToastQueue(queue, { type: 'push', toast: mk('1', 'upgrade') })
  queue = reduceToastQueue(queue, { type: 'push', toast: mk('2', 'upgrade') })
  assert.equal(queue.length, 1)
  assert.equal(queue[0].id, '2')

  queue = reduceToastQueue(queue, { type: 'push', toast: mk('3') })
  queue = reduceToastQueue(queue, { type: 'push', toast: mk('4') })
  queue = reduceToastQueue(queue, { type: 'push', toast: mk('5') })
  assert.equal(queue.length, MAX_VISIBLE_TOASTS)
  assert.deepEqual(queue.map((t) => t.id), ['3', '4', '5'])

  queue = reduceToastQueue(queue, { type: 'dismiss', id: '4' })
  assert.deepEqual(queue.map((t) => t.id), ['3', '5'])

  queue = reduceToastQueue(queue, { type: 'push', toast: mk('6', 'err') })
  queue = reduceToastQueue(queue, { type: 'dismissByKey', dedupeKey: 'err' })
  assert.deepEqual(queue.map((t) => t.id), ['3', '5'])

  assert.deepEqual(reduceToastQueue(queue, { type: 'clear' }), [])
})

test('mergeAccountSendPreview keeps unknown_requires_review targets skipped during force-resend', () => {
  const mkTarget = (id: string, name: string) => ({
    id,
    accountId: 'a1',
    nicknameSnapshot: name,
    platformUserId: `u-${id}`,
    platformHandle: null,
    platformConversationId: null,
    conversationType: 'user' as const,
    templateId: 'tpl1',
    sendTimeHhmm: null,
    streakDays: 88,
    sparkDays: 88,
    sparkKind: 'normal' as const,
    sparkLabel: null,
    sparkScannedAt: null,
    lastSentAt: null,
    lastConfirmedAt: null,
    enabled: true,
    deletedAt: null,
    createdAt: '2026-01-01T00:00:00Z',
    updatedAt: '2026-01-01T00:00:00Z',
  })

  const targets = [mkTarget('t-ok', '小满'), mkTarget('t-review', '阿哲')]
  const succeededJob = {
    id: 'j-ok',
    accountId: 'a1',
    targetId: 't-ok',
    templateId: 'tpl1',
    businessDate: '2026-12-13',
    messageSlotId: 'slot-1',
    status: 'succeeded' as const,
    scheduledAt: null,
    attemptCount: 1,
    failureClass: null,
    confirmedAt: null,
    createdAt: '2026-12-13T01:00:00Z',
    updatedAt: '2026-12-13T01:00:00Z',
  }
  const reviewJob = {
    id: 'j-review',
    accountId: 'a1',
    targetId: 't-review',
    templateId: 'tpl1',
    businessDate: '2026-12-13',
    messageSlotId: 'slot-2',
    status: 'unknown_requires_review' as const,
    scheduledAt: null,
    attemptCount: 1,
    failureClass: 'unknown_outcome' as const,
    confirmedAt: null,
    createdAt: '2026-12-13T01:05:00Z',
    updatedAt: '2026-12-13T01:05:00Z',
  }
  const dayMap = deriveTargetDayMap(targets, [succeededJob], [reviewJob], '2026-12-13')
  const preview = {
    accountId: 'a1',
    businessDate: '2026-12-13',
    items: [
      { targetId: 't-ok', targetName: '小满', templateId: 'tpl1', message: '晚安', reason: null },
      { targetId: 't-review', targetName: '阿哲', templateId: 'tpl1', message: '晚安', reason: null },
    ],
  }

  const previewRows = mergeAccountSendPreview(targets, dayMap, preview, true)
  const okRow = previewRows.find((r) => r.target.id === 't-ok')
  const reviewRow = previewRows.find((r) => r.target.id === 't-review')

  assert.equal(okRow?.willSend, true)
  assert.equal(reviewRow?.willSend, false)
  assert.match(reviewRow?.skipReason ?? '', /复核/)
})

test('isTargetConfirmedOnBusinessDate catches same-day confirmed targets beyond 100-job pagination cap', () => {
  assert.equal(
    isTargetConfirmedOnBusinessDate(
      { lastConfirmedAt: '2026-12-12T16:30:00' }, // UTC 16:30 -> Asia/Shanghai 2026-12-13 00:30
      '2026-12-13',
      'Asia/Shanghai',
    ),
    true,
  )
  assert.equal(
    isTargetConfirmedOnBusinessDate(
      { lastConfirmedAt: '2026-12-12T15:30:00' }, // UTC 15:30 -> Asia/Shanghai 2026-12-12 23:30
      '2026-12-13',
      'Asia/Shanghai',
    ),
    false,
  )
  assert.equal(
    isTargetConfirmedOnBusinessDate({ lastConfirmedAt: null }, '2026-12-13', 'Asia/Shanghai'),
    false,
  )
})

test('evaluateSendOutcome distinguishes delivered vs skipped vs partial results for slide-confirm feedback', () => {
  const singleDelivered = evaluateSendOutcome(
    { overall: 'ok', detail: null, results: [{ status: 'succeeded', detail: null }] },
    'single',
    '小满',
  )
  assert.equal(singleDelivered.delivered, true)
  assert.equal(singleDelivered.tone, 'ok')

  const singleSkipped = evaluateSendOutcome(
    {
      overall: 'ok',
      detail: null,
      results: [{ status: 'skipped', detail: '文案池今日无可用候选' }],
    },
    'single',
    '小满',
  )
  assert.equal(singleSkipped.delivered, false)
  assert.equal(singleSkipped.tone, 'warn')
  assert.match(singleSkipped.message, /文案池/)

  const accountMixed = evaluateSendOutcome(
    {
      overall: 'ok',
      detail: null,
      results: [
        { status: 'succeeded', detail: null },
        { status: 'skipped', detail: '今日无候选' },
      ],
    },
    'account',
    '测试号',
  )
  assert.equal(accountMixed.delivered, false)
  assert.equal(accountMixed.tone, 'warn')
  assert.equal(accountMixed.deliveredCount, 1)
  assert.equal(accountMixed.skippedCount, 1)

  const accountAllDelivered = evaluateSendOutcome(
    {
      overall: 'ok',
      detail: null,
      results: [
        { status: 'succeeded', detail: null },
        { status: 'duplicate_succeeded', detail: null },
      ],
    },
    'account',
    '测试号',
  )
  assert.equal(accountAllDelivered.delivered, true)
  assert.equal(accountAllDelivered.deliveredCount, 2)
})
