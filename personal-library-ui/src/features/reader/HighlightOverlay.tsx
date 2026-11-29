import type { CSSProperties } from 'react'
import type { NormalizedRect } from './pdfTypes'

export interface PixelRect {
  left: number
  top: number
  width: number
  height: number
}

/**
 * Converts a rectangle normalised to the displayed page into pixels.
 *
 * Highlight rectangles are fractions (0..1) of the page crop box as it is displayed, that is with the page's own
 * `/Rotate` already applied, origin at the top-left corner, y growing downwards (see documentation/features/reader.md).
 * The displayed size is the rendered viewport, which pdf.js already reports after rotation and zoom, so the
 * conversion is a plain scale: no rotation is applied here.
 */
export function rectToPixels(rect: NormalizedRect, displayWidth: number, displayHeight: number): PixelRect {
  return {
    left: rect.x * displayWidth,
    top: rect.y * displayHeight,
    width: rect.width * displayWidth,
    height: rect.height * displayHeight,
  }
}

interface Props {
  rects: NormalizedRect[]
  displayWidth: number
  displayHeight: number
}

/** Marks passages on a page; it is positioned over the page and lets clicks through to the text layer. */
export function HighlightOverlay({ rects, displayWidth, displayHeight }: Props) {
  return (
    // The tint is on the layer, not on each rectangle: where two rectangles overlap the layer is still one tint, not two.
    <div
      data-testid="highlight-overlay"
      style={{ position: 'absolute', inset: 0, pointerEvents: 'none', zIndex: 3, opacity: 0.35, mixBlendMode: 'multiply' }}
    >
      {rects.map((rect, index) => {
        const box = rectToPixels(rect, displayWidth, displayHeight)
        const style: CSSProperties = {
          position: 'absolute',
          left: box.left,
          top: box.top,
          width: box.width,
          height: box.height,
          background: 'rgb(255, 213, 0)',
        }
        return <div key={index} data-testid="highlight-rect" style={style} />
      })}
    </div>
  )
}
