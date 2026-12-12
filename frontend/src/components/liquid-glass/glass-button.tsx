'use client'
// MIT — https://github.com/bilalgursen/liquid-glass (adapted without @ui-sdk / Tailwind)

import type { ButtonHTMLAttributes, ReactNode, Ref } from 'react'
import { GlassLayer, type GlassMaterial, type GlassOptics } from './glass-layer.tsx'

export interface GlassButtonProps extends ButtonHTMLAttributes<HTMLButtonElement> {
  ref?: Ref<HTMLButtonElement>
  children?: ReactNode
  material?: GlassMaterial
  tint?: number
  blur?: number
  swell?: boolean
  pull?: boolean
  optics?: GlassOptics
  glassDisabled?: boolean
}

const PRIMARY_TINTED_OPTICS: GlassOptics = {
  rim: 1.05,
  reflection: 0.75,
  caustic: 0.45,
  shadow: 0.65,
  shadowOffset: 0.65,
}

export function GlassButton({
  ref,
  children,
  material = 'tinted',
  tint = 0.6,
  blur = 0,
  swell = true,
  pull = true,
  optics,
  glassDisabled = false,
  className = '',
  type = 'button',
  disabled = false,
  ...rest
}: GlassButtonProps) {
  const effectiveDisabled = disabled || glassDisabled
  const resolvedOptics = optics ?? (material === 'tinted' ? PRIMARY_TINTED_OPTICS : undefined)

  return (
    <button
      ref={ref}
      type={type}
      disabled={disabled}
      data-glass-host=""
      className={`fc-glass-btn${className ? ` ${className}` : ''}`}
      {...rest}
    >
      <GlassLayer
        material={material}
        tint={tint}
        blur={blur}
        swell={swell}
        pull={pull}
        optics={resolvedOptics}
        disabled={effectiveDisabled}
      />
      <span className="fc-glass-btn-content">{children}</span>
    </button>
  )
}

export default GlassButton
