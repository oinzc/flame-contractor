import test from 'node:test'
import assert from 'node:assert/strict'
import {
  createRequestSequence,
  createWorkspaceSnapshot,
  getAccountJobs,
  getWorkspacePollIntervals,
  mergeWorkspaceSnapshot,
} from '../src/lib/workspaceRefresh.ts'

test('new requests and session teardown invalidate older responses', () => {
  const sequence = createRequestSequence()
  const first = sequence.start()
  const second = sequence.start()
  assert.equal(first.signal.aborted, true)
  assert.equal(first.isCurrent(), false)
  assert.equal(second.isCurrent(), true)
  sequence.cancel()
  assert.equal(second.signal.aborted, true)
  assert.equal(second.isCurrent(), false)
})

test('job snapshots are visible only for the account that loaded them', () => {
  const initial = createWorkspaceSnapshot()
  const accountJobs = [{ id: 'old', accountId: 'a' }]
  const snapshot = mergeWorkspaceSnapshot(initial, { jobsAccountId: 'a', accountJobs })
  assert.strictEqual(getAccountJobs(snapshot, 'a').accountJobs, accountJobs)
  assert.deepEqual(getAccountJobs(snapshot, 'b').accountJobs, [])
  assert.deepEqual(getAccountJobs(createWorkspaceSnapshot(), 'a').unresolvedReviewJobs, [])
})

test('identical polling payloads preserve the snapshot and nested references', () => {
  const initial = createWorkspaceSnapshot()
  const first = mergeWorkspaceSnapshot(initial, {
    schedulerStatus: { enabled: true, autoScans: [{ accountId: 'a', status: 'running' }] },
  })
  const second = mergeWorkspaceSnapshot(first, {
    schedulerStatus: { autoScans: [{ status: 'running', accountId: 'a' }], enabled: true },
  })
  assert.strictEqual(second, first)
  const third = mergeWorkspaceSnapshot(second, { jobsAccountId: 'b' })
  assert.notStrictEqual(third, second)
  assert.strictEqual(third.schedulerStatus, first.schedulerStatus)
})

test('active polling expires and idle scheduling uses a 30-second cadence', () => {
  assert.deepEqual(getWorkspacePollIntervals(false, 30_000, 31_000), {
    scheduler: 3_000,
    workspace: 15_000,
  })
  assert.deepEqual(getWorkspacePollIntervals(false, 30_000, 60_000), {
    scheduler: 30_000,
    workspace: 90_000,
  })
  assert.equal(getWorkspacePollIntervals(true, null, 60_000).scheduler, 3_000)
})
