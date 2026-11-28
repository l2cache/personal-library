import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { HighlightOverlay, rectToPixels } from './HighlightOverlay'

const rect = { x: 0.1, y: 0.2, width: 0.3, height: 0.05 }

describe('rectToPixels', () => {
  it('scales a rectangle normalised to the displayed page', () => {
    expect(rectToPixels(rect, 600, 800)).toEqual({ left: 60, top: 160, width: 180, height: 40 })
  })

  it('follows zoom: doubling the displayed size doubles the pixels', () => {
    expect(rectToPixels(rect, 1200, 1600)).toEqual({ left: 120, top: 320, width: 360, height: 80 })
  })

  it('does not rotate again for a page with /Rotate 90: the displayed size is already rotated', () => {
    // A 300 x 450 pt page with /Rotate 90 is displayed 450 x 300 (at 72 dpi). The rectangle is already expressed in
    // that displayed orientation, so the conversion is the same plain scale.
    const pixels = rectToPixels(rect, 450, 300)
    expect(pixels.left).toBeCloseTo(45)
    expect(pixels.top).toBeCloseTo(60)
    expect(pixels.width).toBeCloseTo(135)
    expect(pixels.height).toBeCloseTo(15)
  })

  it('maps the full page onto the whole display', () => {
    expect(rectToPixels({ x: 0, y: 0, width: 1, height: 1 }, 500, 700)).toEqual({
      left: 0,
      top: 0,
      width: 500,
      height: 700,
    })
  })
})

describe('HighlightOverlay', () => {
  it('draws one box per rectangle at the scaled position', () => {
    render(
      <HighlightOverlay rects={[rect, { x: 0, y: 0, width: 1, height: 0.5 }]} displayWidth={600} displayHeight={800} />,
    )

    const boxes = screen.getAllByTestId('highlight-rect')
    expect(boxes).toHaveLength(2)
    expect(boxes[0]).toHaveStyle({ left: '60px', top: '160px', width: '180px', height: '40px' })
    expect(boxes[1]).toHaveStyle({ left: '0px', top: '0px', width: '600px', height: '400px' })
  })

  it('does not capture pointer events, so text stays selectable', () => {
    render(<HighlightOverlay rects={[rect]} displayWidth={600} displayHeight={800} />)
    expect(screen.getByTestId('highlight-overlay')).toHaveStyle({ pointerEvents: 'none' })
  })
})
