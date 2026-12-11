import { useEffect, useState } from 'react'
import {
  resolveCardPageCapacity,
  type CardCapacityOptions,
} from '../lib/pagination.ts'

const RESIZE_SETTLE_MS = 120

export function observeCardHeight(card: HTMLDivElement, onHeight: (height: number) => void) {
  let frame: number | undefined
  let timer: number | undefined
  let observedHeight: number | undefined

  function scheduleMeasurement(height?: number) {
    observedHeight = height
    window.clearTimeout(timer)
    if (frame !== undefined) return
    frame = window.requestAnimationFrame(() => {
      frame = undefined
      const height = Math.floor(
        observedHeight ?? (card.clientHeight || card.getBoundingClientRect().height),
      )
      timer = window.setTimeout(() => onHeight(height), RESIZE_SETTLE_MS)
    })
  }

  const resizeObserver = typeof ResizeObserver === 'undefined'
    ? null
    : new ResizeObserver(([entry]) => scheduleMeasurement(entry?.contentRect?.height))
  const onWindowResize = () => scheduleMeasurement()
  if (resizeObserver) {
    resizeObserver.observe(card)
  } else {
    scheduleMeasurement()
    window.addEventListener('resize', onWindowResize)
  }

  return () => {
    if (frame !== undefined) window.cancelAnimationFrame(frame)
    window.clearTimeout(timer)
    if (resizeObserver) resizeObserver.disconnect()
    else window.removeEventListener('resize', onWindowResize)
  }
}

export function useCardPaginationCapacity(
  totalItems: number | null,
  options: CardCapacityOptions,
) {
  const [cardEl, setCardEl] = useState<HTMLDivElement | null>(null)
  const [cardHeight, setCardHeight] = useState(0)

  useEffect(() => {
    if (!cardEl) return undefined
    return observeCardHeight(cardEl, setCardHeight)
  }, [cardEl])

  const { pageSize, showPagination } = resolveCardPageCapacity(
    cardHeight,
    totalItems,
    options,
  )

  return {
    cardRef: setCardEl,
    pageSize,
    showPagination,
    measured: cardHeight > 0,
  }
}
