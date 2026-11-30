import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import type { BookCitedBy, BookReferences } from '../../api/client'
import { server } from '../../test/server'
import { ReferencesTab } from './ReferencesTab'

const BOOK = '0196a000-0000-7000-8000-000000000001'
const OWNED = '0196a000-0000-7000-8000-000000000002'

const references: BookReferences = {
  references: [
    {
      id: 'r1',
      title: 'Domain-Driven Design',
      authors: ['Eric Evans'],
      year: 2003,
      resolution: 'RESOLVED',
      resolvedBook: { id: OWNED, title: 'Domain-Driven Design', authors: ['Eric Evans'] },
      confidence: 0.93,
      mentions: [
        {
          pdfPage: 41,
          quote: 'see "Domain-Driven Design" by Eric Evans (2003)',
          exact: true,
          sectionTitle: 'Aggregates',
          headingPath: 'Aggregates',
          readerPath: `/books/${BOOK}/read?page=41&hl=1000-1050&gen=3`,
        },
        {
          pdfPage: 77,
          quote: 'Evans',
          exact: false,
          sectionTitle: 'Repositories',
          headingPath: 'Repositories',
          readerPath: `/books/${BOOK}/read?page=77`,
        },
      ],
    },
    {
      id: 'r2',
      title: 'Quantum Bakery Almanac',
      authors: [],
      year: null,
      resolution: 'NONE',
      confidence: null,
      mentions: [
        {
          pdfPage: 9,
          quote: 'see "Quantum Bakery Almanac"',
          exact: true,
          sectionTitle: 'Intro',
          headingPath: 'Intro',
          readerPath: `/books/${BOOK}/read?page=9&hl=5-30&gen=3`,
        },
      ],
    },
  ],
}

const citedBy: BookCitedBy = {
  citedBy: [
    {
      citingBook: { id: OWNED, title: 'Implementing DDD', authors: ['Vaughn Vernon'] },
      title: 'Domain Driven Design',
      authors: ['Evans'],
      year: null,
      mentions: [
        {
          pdfPage: 12,
          quote: 'see "Domain Driven Design"',
          exact: true,
          sectionTitle: 'Intro',
          headingPath: 'Intro',
          readerPath: `/books/${OWNED}/read?page=12&hl=10-40&gen=1`,
        },
      ],
    },
  ],
}

function renderTab() {
  render(
    <MantineProvider>
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <MemoryRouter>
          <ReferencesTab bookId={BOOK} />
        </MemoryRouter>
      </QueryClientProvider>
    </MantineProvider>,
  )
}

describe('ReferencesTab', () => {
  it('lists the works with the owned ones linked and each mention opening the reader at the words', async () => {
    server.use(http.get(`/api/books/${BOOK}/references`, () => HttpResponse.json(references)))
    renderTab()

    const entries = await screen.findAllByTestId('reference')
    expect(entries).toHaveLength(2)
    const [owned, unknown] = entries as [HTMLElement, HTMLElement]
    expect(within(owned).getByTestId('reference-owned')).toHaveTextContent('In your library')
    expect(within(owned).getByTestId('reference-book')).toHaveAttribute('href', `/books/${OWNED}`)
    const mentions = within(owned).getAllByTestId('reference-mention')
    expect(mentions[0]).toHaveAttribute('href', `/books/${BOOK}/read?page=41&hl=1000-1050&gen=3`)
    expect(mentions[0]).toHaveTextContent('PDF p. 41')
    expect(mentions[1]).toHaveTextContent('PDF p. 77 (passage)')
    expect(within(unknown).getByTestId('reference-not-owned')).toHaveTextContent('Not in your library')
    expect(within(unknown).queryByTestId('reference-book')).toBeNull()
    expect(screen.getByTestId('references-tab')).toHaveTextContent('Works referenced (2)')
  })

  it('says so when the book refers to no work', async () => {
    renderTab()

    expect(await screen.findByTestId('references-empty')).toBeInTheDocument()
  })

  it('shows the books of the library that refer to this one, each opening where it names the book', async () => {
    server.use(http.get(`/api/books/${BOOK}/cited-by`, () => HttpResponse.json(citedBy)))
    renderTab()
    await userEvent.click(await screen.findByRole('tab', { name: /Cited by/ }))

    const entry = await screen.findByTestId('cited-by-entry')
    expect(within(entry).getByTestId('cited-by-book')).toHaveAttribute('href', `/books/${OWNED}`)
    expect(within(entry).getByTestId('reference-mention')).toHaveAttribute(
      'href',
      `/books/${OWNED}/read?page=12&hl=10-40&gen=1`,
    )
  })

  it('shows a problem instead of an empty list when the references cannot be loaded', async () => {
    server.use(http.get(`/api/books/${BOOK}/references`, () => new HttpResponse(null, { status: 500 })))
    renderTab()

    expect(await screen.findByTestId('references-error')).toBeInTheDocument()
    expect(screen.queryByTestId('references-empty')).toBeNull()
  })
})
