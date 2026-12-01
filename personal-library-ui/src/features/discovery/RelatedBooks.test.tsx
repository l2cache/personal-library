import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import { server } from '../../test/server'
import { BookOverlapSection } from './BookOverlapSection'
import { BOOK_A, BOOK_B, relatedBooks } from './discoveryFixtures'
import { RelatedBooks } from './RelatedBooks'

function renderWith(node: React.ReactNode) {
  render(
    <MantineProvider>
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <MemoryRouter>{node}</MemoryRouter>
      </QueryClientProvider>
    </MantineProvider>,
  )
}

describe('RelatedBooks', () => {
  it('lists related books, each with its reasons', async () => {
    server.use(http.get('/api/books/:id/related', () => HttpResponse.json(relatedBooks)))
    renderWith(<RelatedBooks bookId={BOOK_A} ready />)

    const related = await screen.findByTestId('related-book')
    expect(within(related).getByTestId('related-book-link')).toHaveAttribute('href', `/books/${BOOK_B}`)
    const reasons = within(related).getAllByTestId('related-reason')
    expect(reasons[0]).toHaveAttribute('data-kind', 'OVERLAP')
    expect(reasons[0]).toHaveTextContent('40% of this book and 20% of the other overlap')
    expect(reasons[1]).toHaveTextContent('Also by Bob Writer')
  })

  it('says that before discovery readiness only author and category relate books, and when nothing is related', async () => {
    server.use(
      http.get('/api/books/:id/related', () =>
        HttpResponse.json({
          bookId: BOOK_A,
          discoveryReady: false,
          related: [],
          notes: [
            { code: 'BOOK_NOT_READY', message: 'This book is not ready for discovery yet, so only the books that share its author or category are shown.' },
            { code: 'NOTHING_RELATED', message: 'No other book shares an author or a category with this book.' },
          ],
        }),
      ),
    )
    renderWith(<RelatedBooks bookId={BOOK_A} ready={false} />)

    const notes = await screen.findAllByTestId('run-note')
    expect(notes[0]).toHaveAttribute('data-code', 'BOOK_NOT_READY')
    expect(notes[1]).toHaveAttribute('data-code', 'NOTHING_RELATED')
    expect(screen.queryByTestId('related-book')).not.toBeInTheDocument()
  })
})

describe('BookOverlapSection', () => {
  it('lists the overlapping books with a link to compare the pair in detail', async () => {
    server.use(
      http.get('/api/books/:id/overlaps', () =>
        HttpResponse.json({
          overlaps: [
            {
              other: { id: BOOK_B, title: 'Snapshots', authors: ['Bob Writer'] },
              score: 0.4,
              sharedMine: 0.4,
              sharedTheirs: 0.2,
              sections: [
                {
                  mine: { sectionId: 's1', title: 'Replay', headingPath: 'Replay', pdfPage: 3, readerPath: `/books/${BOOK_A}/read?page=3` },
                  theirs: { sectionId: 's2', title: 'Rebuild', headingPath: 'Rebuild', pdfPage: 3, readerPath: `/books/${BOOK_B}/read?page=3` },
                  level: 'overlapping',
                  score: 0.8,
                  similarity: 0.9,
                  topic: 'event sourcing',
                  topicConceptId: null,
                },
              ],
            },
          ],
        }),
      ),
    )
    renderWith(<BookOverlapSection bookId={BOOK_A} ready />)

    const entry = await screen.findByTestId('book-overlap')
    expect(within(entry).getByTestId('book-overlap-score')).toHaveTextContent('40% of this book · 20% of it')
    expect(within(entry).getByTestId('book-overlap-section-pair')).toHaveTextContent('event sourcing')
    expect(within(entry).getByTestId('book-overlap-compare')).toHaveAttribute(
      'href',
      `/discovery?tab=overlap&a=${BOOK_A}&b=${BOOK_B}`,
    )
  })

  it('does not call a book that is not ready overlap-free', async () => {
    renderWith(<BookOverlapSection bookId={BOOK_A} ready={false} />)

    expect(await screen.findByTestId('overlap-not-ready')).toBeInTheDocument()
    expect(screen.queryByTestId('overlap-none')).not.toBeInTheDocument()
  })

  it('says when no other book overlaps a book that is ready', async () => {
    renderWith(<BookOverlapSection bookId={BOOK_A} ready />)

    expect(await screen.findByTestId('overlap-none')).toBeInTheDocument()
  })
})
