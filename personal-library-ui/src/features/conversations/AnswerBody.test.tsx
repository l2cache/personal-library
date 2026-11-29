import { screen, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { AnswerBody } from './AnswerBody'
import { citation, passageView } from './fixtures'
import { renderWithProviders } from './testRender'

describe('AnswerBody', () => {
  it('shows the n-th marker as the chip of citation ordinal n, whatever label the marker has', () => {
    const citations = [
      citation({ id: 'c1', ordinal: 1, label: 'P2', title: 'Second Book' }),
      citation({ id: 'c2', ordinal: 2, label: 'P1', title: 'First Book' }),
      citation({ id: 'c3', ordinal: 3, label: 'P2', title: 'Second Book' }),
    ]
    renderWithProviders(<AnswerBody content={'Claim [P2]. Other [P1] and again [P2].'} citations={citations} />)

    const chips = screen.getAllByTestId('citation-chip')
    expect(chips.map((c) => c.textContent)).toEqual(['1', '2', '3'])
    expect(chips[1]).toHaveAttribute('aria-label', expect.stringContaining('First Book'))
  })

  it('leaves a marker without a citation as plain text and does not fail', () => {
    renderWithProviders(<AnswerBody content="Claim [P1] and [P7]." citations={[citation()]} />)

    expect(screen.getAllByTestId('citation-chip')).toHaveLength(1)
    expect(screen.getByTestId('answer-body')).toHaveTextContent('Claim 1 and [P7].')
  })

  it('renders paragraphs, headings, lists, bold, italic and inline code without injecting HTML', () => {
    const { container } = renderWithProviders(
      <AnswerBody
        content={'## Title\n\nA **bold** and *italic* and `code` <img src=x onerror=alert(1)>.\n\n- one\n- two\n\n1. first'}
        citations={[]}
      />,
    )

    expect(screen.getByRole('heading', { name: 'Title' })).toBeInTheDocument()
    expect(screen.getByText('bold').tagName).toBe('STRONG')
    expect(screen.getByText('italic').tagName).toBe('EM')
    expect(screen.getByText('code').tagName).toBe('CODE')
    expect(screen.getAllByRole('listitem').map((li) => li.textContent)).toEqual(['one', 'two', 'first'])
    expect(container.querySelector('img')).toBeNull()
    expect(screen.getByTestId('answer-body')).toHaveTextContent('<img src=x onerror=alert(1)>')
  })

  it('labels general knowledge', () => {
    renderWithProviders(<AnswerBody content={'From the book [P1]. <gk>From my own knowledge.</gk>'} citations={[citation()]} />)

    const span = screen.getByTestId('gk-span')
    expect(within(span).getByText('General knowledge')).toBeInTheDocument()
    expect(span).toHaveTextContent('From my own knowledge.')
    expect(screen.getByTestId('answer-body')).toHaveTextContent('From the book')
  })

  it('shows provisional chips by label from the passages while the answer is written', () => {
    renderWithProviders(
      <AnswerBody
        content={'Claim [P2], and [P1, P9].'}
        citations={[]}
        passages={[passageView({ label: 'P1' }), passageView({ label: 'P2', book: { id: 'b2', title: 'Other', authors: [] } })]}
        provisional
      />,
    )

    const chips = screen.getAllByTestId('provisional-chip')
    expect(chips.map((c) => c.textContent)).toEqual(['P2', 'P1'])
    expect(chips[0]).toHaveAttribute('title', expect.stringContaining('Other'))
    expect(screen.queryByTestId('citation-chip')).not.toBeInTheDocument()
  })
})
