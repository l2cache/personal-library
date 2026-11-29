import { screen, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { AnswerBody } from './AnswerBody'
import { citation, passageView } from './fixtures'
import { renderWithProviders } from './testRender'

describe('AnswerBody', () => {
  /** The citation the service would make for the marker of `label` found after `from` in the content. */
  function made(content: string, label: string, over: Partial<ReturnType<typeof citation>> = {}, from = 0) {
    return citation({ label, markerStart: content.indexOf(`[${label}]`, from), ...over })
  }

  it('shows a chip where a citation says its marker stands, numbered as the service numbered it', () => {
    const content = 'Claim [P2]. Other [P1] and again [P2].'
    const citations = [
      made(content, 'P2', { id: 'c1', ordinal: 1, title: 'Second Book' }),
      made(content, 'P1', { id: 'c2', ordinal: 2, title: 'First Book' }),
      made(content, 'P2', { id: 'c3', ordinal: 3, title: 'Second Book' }, content.indexOf('[P2]') + 1),
    ]
    renderWithProviders(<AnswerBody content={content} citations={citations} />)

    const chips = screen.getAllByTestId('citation-chip')
    expect(chips.map((c) => c.textContent)).toEqual(['1', '2', '3'])
    expect(chips[1]).toHaveAttribute('aria-label', expect.stringContaining('First Book'))
  })

  it('leaves a marker without a citation as plain text and does not fail', () => {
    const content = 'Claim [P1] and [P7].'
    renderWithProviders(<AnswerBody content={content} citations={[made(content, 'P1')]} />)

    expect(screen.getAllByTestId('citation-chip')).toHaveLength(1)
    expect(screen.getByTestId('answer-body')).toHaveTextContent('Claim 1 and [P7].')
  })

  it('never attaches a source by position in the list: more markers than citations leaves the others as text', () => {
    const content = 'A [P1]. B [P2]. C [P3].'
    // the service made citations for the first and the third marker only
    const citations = [made(content, 'P1', { ordinal: 1 }), made(content, 'P3', { id: 'c3', ordinal: 2, title: 'Third' })]
    renderWithProviders(<AnswerBody content={content} citations={citations} />)

    expect(screen.getAllByTestId('citation-chip').map((c) => c.getAttribute('aria-label'))).toEqual([
      expect.stringContaining('Domain-Driven Design'),
      expect.stringContaining('Third'),
    ])
    expect(screen.getByTestId('answer-body')).toHaveTextContent('A 1. B [P2]. C 2.')
  })

  it('does not attach a citation whose label differs from the marker at its position', () => {
    const content = 'A [P1]. B [P2].'
    const citations = [citation({ label: 'P2', markerStart: content.indexOf('[P1]'), title: 'Wrong' })]
    renderWithProviders(<AnswerBody content={content} citations={citations} />)

    expect(screen.queryByTestId('citation-chip')).not.toBeInTheDocument()
    expect(screen.getByTestId('answer-body')).toHaveTextContent('A [P1]. B [P2].')
  })

  it('finds the position after characters that take two UTF-16 units', () => {
    const content = 'Caf\u00e9 \u{1F600}\u{1F600} says so [P1]. Then \u{1F4DA} again [P1].'
    const second = content.lastIndexOf('[P1]')
    const citations = [citation({ id: 'c2', ordinal: 1, label: 'P1', markerStart: second })]
    renderWithProviders(<AnswerBody content={content} citations={citations} />)

    // only the second marker has a citation: the first, at the earlier position, stays as text
    expect(screen.getAllByTestId('citation-chip')).toHaveLength(1)
    expect(screen.getByTestId('answer-body')).toHaveTextContent('says so [P1]. Then')
    expect(screen.getByTestId('answer-body')).toHaveTextContent('again 1.')
  })

  it('counts markers inside code without giving them a chip, so the markers after them still find their citation', () => {
    const content = 'Code `[P1]` then [P2].\n\n```\n[P1]\n```\n\nLast [P3].'
    const citations = [made(content, 'P2', { id: 'c2' }), made(content, 'P3', { id: 'c3', ordinal: 2 })]
    renderWithProviders(<AnswerBody content={content} citations={citations} />)

    expect(screen.getAllByTestId('citation-chip')).toHaveLength(2)
    expect(screen.getByText('[P1]', { selector: 'code' })).toBeInTheDocument()
  })

  it('matches a citation stored without a position by the number and the label of its marker', () => {
    const content = 'A [P2]. B [P1].'
    const citations = [
      citation({ id: 'l1', ordinal: 1, label: 'P2', markerStart: -1 }),
      citation({ id: 'l2', ordinal: 2, label: 'P3', markerStart: -1 }),
    ]
    renderWithProviders(<AnswerBody content={content} citations={citations} />)

    // the second marker is [P1] but its citation says P3: no chip
    expect(screen.getAllByTestId('citation-chip')).toHaveLength(1)
    expect(screen.getByTestId('answer-body')).toHaveTextContent('A 1. B [P1].')
  })

  it('shows only the sentences the service reports as having no stated source', () => {
    const content = 'The book says this [P1]. This sentence names nothing at all. <gk>My own remark.</gk>'
    const start = content.indexOf('This sentence')
    renderWithProviders(
      <AnswerBody
        content={content}
        citations={[made(content, 'P1')]}
        unsourced={[{ start, end: start + 'This sentence names nothing at all.'.length }]}
      />,
    )

    const spans = screen.getAllByTestId('unsourced-span')
    expect(spans).toHaveLength(1)
    expect(spans[0]).toHaveTextContent('This sentence names nothing at all.')
    expect(within(spans[0]!).getByText('source not stated')).toBeInTheDocument()
    expect(screen.getByTestId('answer-body')).toHaveTextContent('The book says this 1.')
    expect(screen.getByTestId('answer-body')).toHaveTextContent('General knowledge')
  })

  it('marks an unsourced sentence in a list item or a heading without breaking the markdown', () => {
    const content = '## Heading with no source stated here\n\n- A bullet that names nothing at all\n- Another bullet [P1]'
    const heading = content.indexOf('Heading')
    const bullet = content.indexOf('A bullet')
    renderWithProviders(
      <AnswerBody
        content={content}
        citations={[]}
        unsourced={[
          { start: heading - 3, end: heading + 'Heading with no source stated here'.length },
          { start: bullet - 2, end: bullet + 'A bullet that names nothing at all'.length },
        ]}
      />,
    )

    expect(screen.getByRole('heading')).toHaveTextContent('Heading with no source stated here')
    expect(screen.getAllByRole('listitem')).toHaveLength(2)
    expect(screen.getAllByTestId('unsourced-span')).toHaveLength(2)
  })

  it('ignores ranges that do not fit the content', () => {
    renderWithProviders(<AnswerBody content="Short." citations={[]} unsourced={[{ start: 10, end: 40 }, { start: 3, end: 3 }]} />)

    expect(screen.queryByTestId('unsourced-span')).not.toBeInTheDocument()
    expect(screen.getByTestId('answer-body')).toHaveTextContent('Short.')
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

  it('shows an application to the problem as not from the book, apart from what the book states', () => {
    renderWithProviders(
      <AnswerBody
        content={'The book says tests belong at the bottom of the pyramid [P1]. <app>For your shop, start with unit tests.</app>'}
        citations={[citation()]}
      />,
    )

    const span = screen.getByTestId('app-span')
    expect(within(span).getByText('Applied to your problem: not from the book')).toBeInTheDocument()
    expect(span).toHaveTextContent('For your shop, start with unit tests.')
    expect(span).not.toHaveTextContent('The book says')
    expect(screen.queryByTestId('gk-span')).toBeNull()
  })

  it('shows the application badge while an APPLY answer is written, with half a tag held back', () => {
    renderWithProviders(
      <AnswerBody content={'The book says so [P1]. <app>For your shop, start small.</ap'} citations={[]} provisional allowApplication />,
    )

    expect(within(screen.getByTestId('app-span')).getByText('Applied to your problem: not from the book')).toBeInTheDocument()
    expect(screen.getByTestId('answer-body')).not.toHaveTextContent('</ap')
  })

  it('shows no application badge while the answer of another intent is written', () => {
    renderWithProviders(
      <AnswerBody content={'The book says so [P1]. <app>For your shop, start small.</app> <app>More'} citations={[]} provisional />,
    )

    expect(screen.queryByTestId('app-span')).toBeNull()
    expect(screen.getByTestId('answer-body')).toHaveTextContent('For your shop, start small.')
    expect(screen.getByTestId('answer-body')).not.toHaveTextContent('<app>')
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

  it('does not show half a tag at the end of an answer that is being written', () => {
    renderWithProviders(<AnswerBody content="A claim <gk>and a remark</g" citations={[]} provisional />)

    expect(screen.getByTestId('answer-body')).toHaveTextContent('and a remark')
    expect(screen.getByTestId('answer-body')).not.toHaveTextContent('</g')
  })

  it('does not show half a marker at the end of an answer that is being written', () => {
    renderWithProviders(<AnswerBody content="A claim [P1, P" citations={[]} passages={[passageView()]} provisional />)

    expect(screen.getByTestId('answer-body')).toHaveTextContent('A claim')
    expect(screen.getByTestId('answer-body')).not.toHaveTextContent('[P1, P')
    expect(screen.queryByTestId('provisional-chip')).not.toBeInTheDocument()
  })
})
