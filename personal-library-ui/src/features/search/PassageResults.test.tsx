import { MantineProvider } from '@mantine/core'
import { render, screen, within } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import { PassageResults, passagePages, readerLink } from './PassageResults'
import { passage, resolutionFor, searchResult } from './fixtures'

function renderResults(result = searchResult()) {
  render(
    <MantineProvider env="test">
      <MemoryRouter>
        <PassageResults result={result} />
      </MemoryRouter>
    </MantineProvider>,
  )
}

describe('PassageResults', () => {
  it('shows the book, the place in it, both page numbers and a link that opens the reader at the page', () => {
    renderResults()

    const card = screen.getByTestId('passage')
    expect(within(card).getByTestId('passage-book')).toHaveTextContent('Domain-Driven Design')
    expect(within(card).getByTestId('passage-authors')).toHaveTextContent('Eric Evans · Second edition')
    expect(within(card).getByTestId('passage-place')).toHaveTextContent('Model-Driven Design › Aggregates')
    expect(within(card).getByTestId('passage-pages')).toHaveTextContent('p. 23 · PDF 41')
    expect(within(card).getByTestId('passage-text')).toHaveTextContent('An aggregate is a cluster')
    // the character range and the text generation travel in the link, for the highlight of the reader
    expect(within(card).getByTestId('passage-open')).toHaveAttribute(
      'href',
      '/books/b1/read?page=41&hl=1010-1500&gen=3',
    )
    expect(within(card).queryByTestId('passage-gap')).not.toBeInTheDocument()
  })

  it('says what a citation could not say instead of hiding it', () => {
    renderResults(
      searchResult({
        passages: [
          passage({
            printedPageStart: null,
            printedPageEnd: null,
            book: { id: 'b1', title: 'Domain-Driven Design', authors: [], edition: null },
            gaps: ['NO_PRINTED_PAGE', 'NO_EDITION', 'NO_AUTHOR'],
          }),
        ],
      }),
    )

    expect(screen.getByTestId('passage-pages')).toHaveTextContent(/^PDF 41$/)
    const gaps = screen.getAllByTestId('passage-gap').map((g) => g.textContent)
    expect(gaps).toEqual(['no printed page number', 'edition not recorded', 'author not recorded'])
  })

  it('writes a page range over a page break', () => {
    expect(passagePages(passage({ pdfPageEnd: 42, printedPageEnd: '24' }))).toBe('pp. 23–24 · PDF 41–42')
    expect(passagePages(passage({ pdfPageEnd: 42, printedPageStart: null, printedPageEnd: null }))).toBe('PDF 41–42')
    expect(readerLink(passage())).toBe('/books/b1/read?page=41&hl=1010-1500&gen=3')
  })

  it('lists the passages the relevance filter dropped, with their probability', () => {
    renderResults(
      searchResult({
        passages: [passage({ relevance: { probability: 0.91, status: 'RELEVANT', reason: null } })],
        dropped: [
          {
            chunkId: 'c9',
            bookId: 'b2',
            bookTitle: 'Implementing DDD',
            headingPath: 'Chapter 9',
            excerpt: 'Something else entirely',
            probability: 0.12,
          },
        ],
      }),
    )

    expect(screen.getByText('relevant 91 %')).toBeInTheDocument()
    expect(screen.getByTestId('dropped')).toHaveTextContent('1 passage judged not relevant')
  })

  it('says so when nothing matched, and shows the problem when the scope could not be used', () => {
    const { unmount } = render(
      <MantineProvider env="test">
        <MemoryRouter>
          <PassageResults result={searchResult({ outcome: 'NO_MATCHES', passages: [] })} />
        </MemoryRouter>
      </MantineProvider>,
    )
    expect(screen.getByTestId('no-matches')).toHaveTextContent('Nothing in the searched books matches')
    unmount()

    renderResults(
      searchResult({
        outcome: 'SCOPE_UNUSABLE',
        passages: [],
        scope: resolutionFor(
          { kind: 'COLLECTION', collectionId: 'c' },
          {
            usable: false,
            books: [],
            bookCount: 0,
            problem: { code: 'COLLECTION_NEEDS_ATTENTION', message: 'The collection "Old" refers to 1 tag that was deleted.' },
          },
        ),
      }),
    )
    expect(screen.getByTestId('scope-problem')).toHaveTextContent('refers to 1 tag that was deleted')
    expect(screen.queryByTestId('passage')).not.toBeInTheDocument()
  })

  it('marks a passage that could not be judged and says the filter did not run when it did not', () => {
    renderResults(
      searchResult({
        passages: [passage({ relevance: { probability: null, status: 'NOT_JUDGED', reason: 'the decision refused' } })],
        relevance: { requested: true, applied: false, reason: 'VENDOR_AUTH_FAILED: key rejected', unjudged: 0 },
        notes: ['RELEVANCE_UNAVAILABLE'],
      }),
    )

    expect(screen.getByTestId('not-judged')).toHaveTextContent('not judged')
    expect(screen.getByTestId('relevance-unavailable')).toHaveTextContent('VENDOR_AUTH_FAILED')
  })

  it('says the reranker did not run when it was asked for and could not', () => {
    renderResults(
      searchResult({
        rerank: {
          requested: true,
          applied: false,
          reason: 'MODEL_CALL_TIMEOUT: Voyage did not answer within the time allowed',
          candidates: 60,
          truncated: 0,
          model: 'rerank-2.5',
          callId: null,
          millis: 10000,
        },
        notes: ['RERANKER_UNAVAILABLE'],
      }),
    )

    expect(screen.getByTestId('rerank-unavailable')).toHaveTextContent('MODEL_CALL_TIMEOUT')
  })

  it('shows no reranker message when it ran or was not asked for', () => {
    renderResults(searchResult({}))

    expect(screen.queryByTestId('rerank-unavailable')).not.toBeInTheDocument()
  })

  it('names the books that have no relevant passage instead of padding the list', () => {
    renderResults(
      searchResult({
        booksWithoutEvidence: [{ bookId: 'b2', title: 'Power BI Cookbook' }],
        stats: { ...searchResult().stats, missingBookCount: 3 },
        notes: ['NO_RELEVANT_PASSAGE_IN_BOOKS'],
      }),
    )

    const missing = screen.getByTestId('books-without-evidence')
    expect(missing).toHaveTextContent('No relevant passage found in')
    expect(missing).toHaveTextContent('Power BI Cookbook')
    expect(missing).toHaveTextContent('and 2 more books')
  })
})
