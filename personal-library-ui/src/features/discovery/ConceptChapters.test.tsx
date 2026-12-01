import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import { server } from '../../test/server'
import { TraceConnections } from './ConceptChapters'
import { BOOK_A, chapters } from './discoveryFixtures'

function renderTrace() {
  render(
    <MantineProvider>
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <MemoryRouter>
          <TraceConnections />
        </MemoryRouter>
      </QueryClientProvider>
    </MantineProvider>,
  )
}

describe('ConceptChapters', () => {
  it('lists the shared concepts and, for the one chosen, the chapters by book each opening the reader', async () => {
    let shared: string | null = null
    server.use(
      http.get('/api/concepts', ({ request }) => {
        shared = new URL(request.url).searchParams.get('shared')
        return HttpResponse.json({ concepts: [{ id: 'c1', name: 'data type', description: null, books: 2, mentions: 5 }] })
      }),
      http.get('/api/concepts/c1/chapters', () => HttpResponse.json(chapters)),
    )
    renderTrace()

    await userEvent.click(await screen.findByTestId('concept-option'))

    const book = await screen.findByTestId('chapters-book')
    expect(shared).toBe('true')
    expect(within(book).getByTestId('discovery-book')).toHaveAttribute('href', `/books/${BOOK_A}`)
    expect(within(book).getByTestId('chapter-link')).toHaveAttribute('href', `/books/${BOOK_A}/read?page=4&hl=10-40&gen=1`)
    expect(within(book).getByTestId('chapter')).toHaveTextContent('Defined in the first chapter')
    expect(screen.getByTestId('concept-chapters')).toHaveTextContent('Also called: type of data')
    expect(screen.getByTestId('run-note')).toHaveAttribute('data-code', 'ONE_BOOK_ONLY')
    expect(screen.getByTestId('chapters-not-ready')).toHaveTextContent('Pending')
  })

  it('explains an empty list of shared concepts instead of showing nothing', async () => {
    server.use(http.get('/api/concepts', () => HttpResponse.json({ concepts: [] })))
    renderTrace()

    expect(await screen.findByTestId('concepts-empty')).toHaveTextContent('no links between books to trace')
  })

  it('shows a problem when the chapters cannot be loaded', async () => {
    server.use(
      http.get('/api/concepts', () => HttpResponse.json({ concepts: [{ id: 'c1', name: 'x', description: null, books: 1, mentions: 1 }] })),
      http.get('/api/concepts/c1/chapters', () => new HttpResponse(null, { status: 500 })),
    )
    renderTrace()
    await userEvent.click(await screen.findByTestId('concept-option'))

    expect(await screen.findByTestId('chapters-error')).toBeInTheDocument()
  })
})
