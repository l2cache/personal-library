import { screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import { CitationChip } from './CitationChip'
import { citation } from './fixtures'
import { renderWithProviders } from './testRender'
import { pagesText } from './citationText'

async function open(c = citation()) {
  renderWithProviders(<CitationChip citation={c} />)
  await userEvent.setup().click(screen.getByTestId('citation-chip'))
  return screen.findByTestId('citation-card')
}

describe('CitationChip', () => {
  it('shows the ordinal, and on click the book, edition, place, both page numbers, the excerpt and a reader link', async () => {
    const card = await open()

    expect(screen.getByTestId('citation-chip')).toHaveTextContent('1')
    expect(card).toHaveTextContent('Domain-Driven Design')
    expect(card).toHaveTextContent('Eric Evans · Second edition')
    expect(screen.getByTestId('citation-place')).toHaveTextContent('Model-Driven Design › Aggregates')
    expect(screen.getByTestId('citation-pages')).toHaveTextContent('p. 23 · PDF p. 41')
    expect(screen.getByTestId('citation-excerpt')).toHaveTextContent('An aggregate is a cluster of associated objects.')
    expect(screen.queryByTestId('citation-gap')).not.toBeInTheDocument()
    expect(screen.getByTestId('citation-open')).toHaveAttribute(
      'href',
      '/books/b1/read?page=41&citation=cit-1&hl=1000-1500&gen=3',
    )
  })

  it('shows only the PDF page and says why when the book has no printed page', async () => {
    await open(citation({ printedPage: null, printedPageEnd: null, gaps: ['NO_PRINTED_PAGE'] }))

    expect(screen.getByTestId('citation-pages')).toHaveTextContent(/^PDF p\. 41$/)
    expect(screen.getByTestId('citation-gap')).toHaveTextContent('no printed page number')
  })

  it('says "excerpt not permitted" and lists every gap in words', async () => {
    await open(
      citation({
        excerpt: null,
        edition: null,
        authors: [],
        chapterTitle: null,
        gaps: ['NO_EDITION', 'NO_AUTHOR', 'NO_CHAPTER', 'SECTION_KINDS_UNKNOWN', 'EXCERPT_NOT_PERMITTED'],
      }),
    )

    expect(screen.getByTestId('citation-excerpt')).toHaveTextContent('excerpt not permitted')
    expect(screen.getByTestId('citation-authors')).toHaveTextContent('Author unknown')
    const gaps = screen.getAllByTestId('citation-gap').map((g) => g.textContent)
    expect(gaps).toHaveLength(5)
    expect(gaps.join(' ')).toMatch(/edition.*author.*chapter.*chapter, a part or an appendix.*excerpt/i)
  })

  it('names a page range over a page break', () => {
    expect(pagesText('23', '24', 41, 42)).toBe('pp. 23–24 · PDF pp. 41–42')
    expect(pagesText(null, null, 41, 42)).toBe('PDF pp. 41–42')
  })
})
