import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import { server } from '../../test/server'
import { DiscoveryPage } from './DiscoveryPage'
import { BOOK_A, BOOK_B, overlapResult, overview } from './discoveryFixtures'

function renderOverlap(url: string) {
  server.use(http.get('/api/discovery/overview', () => HttpResponse.json(overview)))
  render(
    <MantineProvider>
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <MemoryRouter initialEntries={[url]}>
          <DiscoveryPage />
        </MemoryRouter>
      </QueryClientProvider>
    </MantineProvider>,
  )
}

describe('Assess overlap', () => {
  it('shows the score, the shared topics and a passage from each side with reader links', async () => {
    server.use(http.get('/api/discovery/overlap', () => HttpResponse.json(overlapResult)))
    renderOverlap(`/discovery?tab=overlap&a=${BOOK_A}&b=${BOOK_B}`)

    expect(await screen.findByTestId('overlap-score')).toHaveTextContent('40% overlap')
    expect(screen.getByTestId('overlap-score')).toHaveTextContent('40% of "Ledgers" and 20% of "Snapshots"')
    expect(screen.getByTestId('overlap-topic')).toHaveTextContent('event sourcing (1)')
    const section = screen.getByTestId('overlap-section')
    expect(within(section).getByTestId('overlap-section-topic')).toHaveTextContent('event sourcing')
    const passages = within(section).getAllByTestId('overlap-passage')
    expect(within(passages[0]!).getByTestId('overlap-passage-text')).toHaveTextContent('Events are replayed.')
    expect(within(passages[0]!).getByTestId('overlap-passage-open')).toHaveAttribute('href', expect.stringContaining('hl=1-5'))
    // a book whose excerpt policy permits none says so and still links to the passage
    expect(within(passages[1]!).getByTestId('overlap-passage-withheld')).toBeInTheDocument()
    expect(within(passages[1]!).getByTestId('overlap-passage-open')).toBeInTheDocument()
  })

  it('says that books that are not ready have not been compared', async () => {
    server.use(
      http.get('/api/discovery/overlap', () =>
        HttpResponse.json({
          ...overlapResult,
          compared: false,
          score: null,
          sharedA: 0,
          sharedB: 0,
          topics: [],
          sections: [],
          notes: [{ code: 'BOOKS_NOT_READY', message: '"Snapshots" is not ready for discovery, so nothing can be said.' }],
        }),
      ),
    )
    renderOverlap(`/discovery?tab=overlap&a=${BOOK_A}&b=${BOOK_B}`)

    const result = await screen.findByTestId('overlap-result')
    expect(within(result).getByTestId('run-note')).toHaveAttribute('data-code', 'BOOKS_NOT_READY')
    expect(result).toHaveAttribute('data-compared', 'false')
    expect(screen.queryByTestId('overlap-score')).not.toBeInTheDocument()
  })

  it('says that books that were compared and share nothing do not overlap', async () => {
    server.use(
      http.get('/api/discovery/overlap', () =>
        HttpResponse.json({
          ...overlapResult,
          score: 0,
          sharedA: 0,
          sharedB: 0,
          topics: [],
          sections: [],
          notes: [{ code: 'NO_OVERLAP', message: 'The two books were compared and no section says much the same.' }],
        }),
      ),
    )
    renderOverlap(`/discovery?tab=overlap&a=${BOOK_A}&b=${BOOK_B}`)

    expect(await screen.findByTestId('overlap-score')).toHaveTextContent('No overlap')
    expect(within(screen.getByTestId('overlap-result')).getByTestId('run-note')).toHaveAttribute('data-code', 'NO_OVERLAP')
  })

  it('asks for two different books', async () => {
    renderOverlap(`/discovery?tab=overlap&a=${BOOK_A}&b=${BOOK_A}`)

    expect(await screen.findByTestId('overlap-same')).toBeInTheDocument()
  })
})
