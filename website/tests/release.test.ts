import test from 'node:test'
import assert from 'node:assert/strict'
import { DEFAULT_RELEASE } from '../src/release.ts'
import { buildBaselinePayload } from '../worker/release.ts'

test('website and Worker use the same release and download links when offline', () => {
  const baseline = buildBaselinePayload()
  assert.equal(baseline.tag, DEFAULT_RELEASE.tag)
  assert.equal(baseline.version, DEFAULT_RELEASE.version)
  assert.equal(baseline.publishedAt, DEFAULT_RELEASE.publishedAt)
  assert.equal(baseline.releaseUrl, DEFAULT_RELEASE.releaseUrl)
  for (const platform of Object.keys(DEFAULT_RELEASE.assets) as (keyof typeof DEFAULT_RELEASE.assets)[]) {
    const asset = DEFAULT_RELEASE.assets[platform]
    const fallback = baseline.assets[platform]
    assert.equal(fallback.name, asset.name)
    assert.equal(fallback.githubUrl, asset.githubUrl)
    assert.equal(fallback.proxyUrl, asset.proxyUrl)
  }
})
