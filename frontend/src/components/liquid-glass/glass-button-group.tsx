import type { HTMLAttributes, ReactNode } from 'react'

export interface GlassButtonGroupProps extends HTMLAttributes<HTMLDivElement> {
  children: ReactNode
  /**
   * `attached`: seamless frosted crystal capsule uniting sibling actions with hairline dividers.
   * `spaced`: cohesive frosted crystal cluster with slight breathing room between capsules.
   */
  variant?: 'attached' | 'spaced'
  size?: 'sm' | 'md'
}

export function GlassButtonGroup({
  children,
  variant = 'attached',
  size = 'md',
  className = '',
  role = 'group',
  ...rest
}: GlassButtonGroupProps) {
  return (
    <div
      role={role}
      className={`fc-glass-btn-group is-${variant} is-size-${size}${className ? ` ${className}` : ''}`}
      {...rest}
    >
      {children}
    </div>
  )
}

export default GlassButtonGroup
