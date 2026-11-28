import type { CSSProperties } from 'react'
import type { NormalizedRect } from './pdfTypes'

export type Rotation = 0 | 90 | 180 | 270

export interface PixelRect {
  left: number
  top: number
  width: number
  height: number
}

/**
 * Converts a rectangle normalised against the upright page into pixels of the displayed page.
 *
 * `displayWidth` and `displayHeight` are the size of the page as displayed, that is after rotation and zoom;
 * `rotation` is the clockwise rotation applied to the page. Because the rectangle is a fraction of the page, zooming
 * only changes the display size.
 */
export function rectToPixels(
  rect: NormalizedRect,
  displayWidth: number,
  displayHeight: number,
  rotation: Rotation,
): PixelRect {
  const { x, y, width, height } = rect
  switch (rotation) {
    case 0:
      return { left: x * displayWidth, top: y * displayHeight, width: width * displayWidth, height: height * displayHeight }
    case 90:
      return {
        left: (1 - y - height) * displayWidth,
        top: x * displayHeight,
        width: height * displayWidth,
        height: width * displayHeight,
      }
    case 180:
      return {
        left: (1 - x - width) * displayWidth,
        top: (1 - y - height) * displayHeight,
        width: width * displayWidth,
        height: height * displayHeight,
      }
    case 270:
      return {
        left: y * displayWidth,
        top: (1 - x - width) * displayHeight,
        width: height * displayWidth,
        height: width * displayHeight,
      }
  }
}

interface Props {
  rects: NormalizedRect[]
  displayWidth: number
  displayHeight: number
  rotation?: Rotation
}

/** Marks passages on a page; it is positioned over the page and lets clicks through to the text layer. */
export function HighlightOverlay({ rects, displayWidth, displayHeight, rotation = 0 }: Props) {
  return (
    <div data-testid="highlight-overlay" style={{ position: 'absolute', inset: 0, pointerEvents: 'none', zIndex: 3 }}>
      {rects.map((rect, index) => {
        const box = rectToPixels(rect, displayWidth, displayHeight, rotation)
        const style: CSSProperties = {
          position: 'absolute',
          left: box.left,
          top: box.top,
          width: box.width,
          height: box.height,
          background: 'rgba(255, 213, 0, 0.35)',
          mixBlendMode: 'multiply',
        }
        return <div key={index} data-testid="highlight-rect" style={style} />
      })}
    </div>
  )
}
