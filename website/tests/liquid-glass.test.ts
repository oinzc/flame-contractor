import test from 'node:test'
import assert from 'node:assert/strict'
import {
  FLAME_SWEEP_COLORS,
  GLASS_SURFACE_PRESETS,
  INTRO_SESSION_KEY,
  clearIntroSeen,
  markIntroSeen,
  parseHostGlassOptions,
  parseIntroQueryOverride,
  resolveGlassCapability,
  resolveIntroGlobalKeyAction,
  resolveIntroSweepConfig,
  shouldAutoShowIntro,
  type StorageLike,
} from '../src/liquid-glass/presets.ts'

function createMemoryStorage(): StorageLike {
  const map = new Map<string, string>()
  return {
    getItem(key: string) {
      return map.get(key) ?? null
    },
    setItem(key: string, value: string) {
      map.set(key, value)
    },
    removeItem(key: string) {
      map.delete(key)
    },
  }
}

test('intro session policy shows once per session, skips on reload, and supports replay/reset', () => {
  const storage = createMemoryStorage()

  // 首次进入自动展示开场幕布
  assert.equal(shouldAutoShowIntro({ storage, reducedMotion: false, search: '' }), true)

  // 标记已播后同会话刷新/回退不再自动阻塞
  markIntroSeen(storage)
  assert.equal(storage.getItem(INTRO_SESSION_KEY), '1')
  assert.equal(shouldAutoShowIntro({ storage, reducedMotion: false, search: '' }), false)

  // 查询参数覆盖：?intro=1 强制重播，?intro=0 跳过
  assert.equal(parseIntroQueryOverride('?intro=1'), 'force')
  assert.equal(parseIntroQueryOverride('?foo=bar&intro=0'), 'skip')
  assert.equal(shouldAutoShowIntro({ storage, reducedMotion: false, search: '?intro=1' }), true)
  assert.equal(shouldAutoShowIntro({ storage: createMemoryStorage(), reducedMotion: false, search: '?intro=0' }), false)

  // 清除记录后允许重新自动播放
  clearIntroSeen(storage)
  assert.equal(shouldAutoShowIntro({ storage, reducedMotion: false, search: '' }), true)
})

test('intro session policy always respects prefers-reduced-motion and tolerates restricted storage', () => {
  const freshStorage = createMemoryStorage()
  assert.equal(shouldAutoShowIntro({ storage: freshStorage, reducedMotion: true, search: '' }), false)
  assert.equal(shouldAutoShowIntro({ storage: freshStorage, reducedMotion: true, search: '?intro=1' }), false)

  const throwingStorage: StorageLike = {
    getItem() {
      throw new Error('SecurityError')
    },
    setItem() {
      throw new Error('QuotaExceededError')
    },
    removeItem() {
      throw new Error('SecurityError')
    },
  }
  assert.equal(shouldAutoShowIntro({ storage: throwingStorage, reducedMotion: false }), true)
  assert.doesNotThrow(() => markIntroSeen(throwingStorage))
  assert.doesNotThrow(() => clearIntroSeen(throwingStorage))
})

test('flame sweep palette and slide/skip transition configs match brand specification', () => {
  assert.deepEqual([...FLAME_SWEEP_COLORS], ['#ff5a1f', '#ff8c2a', '#ffc46b', '#7c5cff'])
  for (const hex of FLAME_SWEEP_COLORS) {
    assert.match(hex, /^#[0-9a-f]{6}$/i)
  }

  const slideCfg = resolveIntroSweepConfig('slide')
  assert.equal(slideCfg.from, 'center')
  assert.deepEqual([...slideCfg.colors], ['#ff5a1f', '#ff8c2a', '#ffc46b', '#7c5cff'])
  assert.ok(slideCfg.tune.gather > 0)
  assert.equal(slideCfg.tune.sink, 1)
  assert.ok(slideCfg.tune.wave.travel <= 1.5)
  assert.ok(slideCfg.tune.wave.aberration > 0.5)

  const skipCfg = resolveIntroSweepConfig('skip')
  assert.equal(skipCfg.from, 'center')
  assert.equal(skipCfg.tune.gather, 0)
  assert.equal(skipCfg.tune.snap, 0)
  assert.equal(skipCfg.tune.beat, 0)
  assert.equal(skipCfg.tune.sink, 0)
  assert.ok(skipCfg.tune.wave.travel <= 0.9)
})

test('glass capability degrades gracefully without WebGL2, under reduced motion, or when disabled', () => {
  assert.deepEqual(resolveGlassCapability({ hasWebGL2: true, reducedMotion: false }), {
    mode: 'webgl2',
    animate: true,
    allowSweep: true,
  })
  assert.deepEqual(resolveGlassCapability({ hasWebGL2: false, reducedMotion: false }), {
    mode: 'css-fallback',
    animate: true,
    allowSweep: false,
  })
  assert.deepEqual(resolveGlassCapability({ hasWebGL2: true, reducedMotion: true }), {
    mode: 'css-fallback',
    animate: false,
    allowSweep: false,
  })
  assert.deepEqual(resolveGlassCapability({ hasWebGL2: true, reducedMotion: false, disabled: true }), {
    mode: 'css-fallback',
    animate: false,
    allowSweep: false,
  })
})

test('parseHostGlassOptions resolves presets and explicit data attribute overrides safely', () => {
  const headerCfg = parseHostGlassOptions({ glassPreset: 'header' })
  assert.equal(headerCfg.material, 'clear')
  assert.equal(headerCfg.swell, false)
  assert.equal(headerCfg.pull, false)
  assert.ok(headerCfg.blur > 0)
  assert.ok(headerCfg.optics?.dark?.tintColor)

  const ctaCfg = parseHostGlassOptions({ glassPreset: 'cta-primary' })
  assert.equal(ctaCfg.material, 'tinted')
  assert.equal(ctaCfg.swell, true)
  assert.equal(ctaCfg.pull, true)
  assert.equal(ctaCfg.blur, GLASS_SURFACE_PRESETS['cta-primary'].blur)

  const customCfg = parseHostGlassOptions({
    glassPreset: 'pill',
    glassMaterial: 'tinted',
    glassTint: '0.72',
    glassBlur: 'not-a-number',
    glassSwell: 'false',
    glassPull: 'true',
    glassLive: '1',
  })
  assert.equal(customCfg.material, 'tinted')
  assert.equal(customCfg.tint, 0.72)
  assert.equal(customCfg.blur, GLASS_SURFACE_PRESETS.pill.blur)
  assert.equal(customCfg.swell, false)
  assert.equal(customCfg.pull, true)
  assert.equal(customCfg.live, true)
})

test('intro global keyboard handler blocks held Enter repeat and respects skip/slider focus', () => {
  assert.equal(
    resolveIntroGlobalKeyAction({
      key: 'Enter',
      repeat: true,
      isOpen: true,
      closing: false,
      targetIsSkip: false,
      targetInsideSlide: false,
    }),
    'ignore',
  )
  assert.equal(
    resolveIntroGlobalKeyAction({
      key: 'Escape',
      repeat: true,
      isOpen: true,
      closing: false,
      targetIsSkip: false,
      targetInsideSlide: false,
    }),
    'ignore',
  )
  assert.equal(
    resolveIntroGlobalKeyAction({
      key: 'Enter',
      repeat: false,
      isOpen: true,
      closing: false,
      targetIsSkip: false,
      targetInsideSlide: false,
    }),
    'confirm',
  )
  assert.equal(
    resolveIntroGlobalKeyAction({
      key: 'Enter',
      repeat: false,
      isOpen: true,
      closing: false,
      targetIsSkip: true,
      targetInsideSlide: false,
    }),
    'ignore',
  )
  assert.equal(
    resolveIntroGlobalKeyAction({
      key: 'Enter',
      repeat: false,
      isOpen: true,
      closing: false,
      targetIsSkip: false,
      targetInsideSlide: true,
    }),
    'ignore',
  )
  assert.equal(
    resolveIntroGlobalKeyAction({
      key: 'Escape',
      repeat: false,
      isOpen: true,
      closing: false,
      targetIsSkip: false,
      targetInsideSlide: false,
    }),
    'skip',
  )
})
