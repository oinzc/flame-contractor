import assert from 'node:assert/strict'
import test from 'node:test'
import { shouldSyncDrawerDraft } from '../src/lib/drawerState.ts'

test('identical polling revisions keep the current drawer draft', () => {
  assert.equal(shouldSyncDrawerDraft('template-v1', 'template-v1', false), false)
})

test('new server revisions refresh pristine drawer forms and preserve edited ones', () => {
  assert.equal(shouldSyncDrawerDraft('template-v1', 'template-v2', false), true)
  assert.equal(shouldSyncDrawerDraft('template-v1', 'template-v2', true), false)
})
