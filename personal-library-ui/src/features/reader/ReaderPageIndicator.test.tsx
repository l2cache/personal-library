import { MantineProvider } from '@mantine/core'
import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { ReaderPageIndicator } from './ReaderPageIndicator'
import { parsePageParam } from './pageLabel'

function renderIndicator(pdfPage: number, label: string | null) {
  render(
    <MantineProvider>
      <ReaderPageIndicator pdfPage={pdfPage} label={label} />
    </MantineProvider>,
  )
}

describe('ReaderPageIndicator', () => {
  it('shows the printed label and the PDF page', () => {
    renderIndicator(14, 'xii')
    expect(screen.getByTestId('page-indicator')).toHaveTextContent('p. xii · PDF 14')
  })

  it('shows only the PDF page when the page has no label', () => {
    renderIndicator(14, null)
    expect(screen.getByTestId('page-indicator')).toHaveTextContent(/^PDF 14$/)
  })
})

describe('parsePageParam', () => {
  it.each([
    ['5', 20, 5],
    [null, 20, 1],
    ['0', 20, 1],
    ['21', 20, 1],
    ['abc', 20, 1],
    ['-3', 20, 1],
    ['2.5', 20, 1],
  ])('%s of %i pages gives page %i', (value, count, expected) => {
    expect(parsePageParam(value, count)).toBe(expected)
  })
})
