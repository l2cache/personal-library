import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { HighlightOverlay, rectToPixels } from './HighlightOverlay'

const rect = { x: 0.1, y: 0.2, width: 0.3, height: 0.05 }

type Box = { left: number; top: number; width: number; height: number }

function expectClose(actual: Box, expected: Box) {
  expect(actual.left).toBeCloseTo(expected.left)
  expect(actual.top).toBeCloseTo(expected.top)
  expect(actual.width).toBeCloseTo(expected.width)
  expect(actual.height).toBeCloseTo(expected.height)
}

describe('rectToPixels', () => {
  it('scales an upright page', () => {
    expectClose(rectToPixels(rect, 600, 800, 0), { left: 60, top: 160, width: 180, height: 40 })
  })

  it('follows zoom: doubling the display size doubles the pixels', () => {
    expectClose(rectToPixels(rect, 1200, 1600, 0), { left: 120, top: 320, width: 360, height: 80 })
  })

  it('maps a rectangle on a page rotated 90 degrees clockwise (display 800 x 600)', () => {
    expectClose(rectToPixels(rect, 800, 600, 90), { left: 600, top: 60, width: 40, height: 180 })
  })

  it('maps a rectangle on a page rotated 180 degrees', () => {
    expectClose(rectToPixels(rect, 600, 800, 180), { left: 360, top: 600, width: 180, height: 40 })
  })

  it('maps a rectangle on a page rotated 270 degrees (display 800 x 600)', () => {
    expectClose(rectToPixels(rect, 800, 600, 270), { left: 160, top: 360, width: 40, height: 180 })
  })

  it('keeps a full-page rectangle covering the whole display at every rotation', () => {
    const full = { x: 0, y: 0, width: 1, height: 1 }
    for (const rotation of [0, 90, 180, 270] as const) {
      expectClose(rectToPixels(full, 500, 700, rotation), { left: 0, top: 0, width: 500, height: 700 })
    }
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
