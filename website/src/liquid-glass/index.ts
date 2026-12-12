// Flame Contractor Website — Zero-framework Liquid Glass entry exports
// Core engine & wave sweep MIT — https://github.com/bilalgursen/liquid-glass

export { getGlassEngine, setGlassTempo, glassTempo, type GlassEngine, type GlassView } from './engine.ts'
export { SWEEP, SWEEP_CSS, pullPage, sweepFrom, sweepPage, warmSweep, type SweepFrom, type SweepOptions } from './glass-sweep.ts'
export { GATHER, gatherPage, leanPage, warmLean, type PageLean } from './glass-gather.ts'
export {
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
  type GlassCapability,
  type GlassCapabilityInput,
  type GlassHostConfig,
  type GlassMaterial,
  type GlassOpticsConfig,
  type GlassPresetName,
  type IntroGlobalKeyAction,
  type IntroGlobalKeyInput,
  type IntroPolicyInput,
  type StorageLike,
} from './presets.ts'
export {
  NATIVE_GLASS_CSS,
  ensureLiquidGlassStyles,
  mountAllGlassHosts,
  mountGlassSurface,
  type GlassRegistry,
  type GlassSurfaceHandle,
  type GlassSurfaceOptions,
} from './mount.ts'
export { mountGlassLensTabs, type GlassLensTabsHandle } from './lens-tabs.ts'
export {
  mountGlassSlideToConfirm,
  type GlassSlideHandle,
  type GlassSlideState,
  type GlassSlideToConfirmOptions,
} from './slide-to-confirm.ts'
