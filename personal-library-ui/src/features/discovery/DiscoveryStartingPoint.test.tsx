import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import { server } from '../../test/server'
import { DiscoveryPage } from './DiscoveryPage'
import { BOOK_A, BOOK_B, nextReadsRun, overview, prerequisitesRun, subjectRun } from './discoveryFixtures'

function renderPage(url = '/discovery') {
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

describe('DiscoveryStartingPoint', () => {
  it('says how many books discovery can use and that the ready books share no concept', async () => {
    renderPage()

    expect(await screen.findByTestId('coverage-line')).toHaveTextContent('2 of 3 books are ready for discovery')
    expect(screen.getByTestId('coverage-line')).toHaveTextContent('4 concepts, 0 of them in more than one book')
    expect(screen.getByTestId('coverage-sparse')).toBeInTheDocument()
    expect(screen.getByText(/not ready for discovery and are not used/)).toBeInTheDocument()
  })

  it('ranks the books of a subject with chips, places, the partly read mark and the books without evidence', async () => {
    server.use(http.post('/api/discovery/subject-books', () => HttpResponse.json(subjectRun, { status: 201 })))
    renderPage()
    await userEvent.type(await screen.findByTestId('discovery-text'), 'aggregates')
    await userEvent.click(screen.getByTestId('discovery-submit'))

    const books = await screen.findAllByTestId('subject-book')
    expect(books).toHaveLength(2)
    expect(within(books[0]!).getByTestId('discovery-book')).toHaveAttribute('href', `/books/${BOOK_A}`)
    expect(within(books[0]!).getByTestId('subject-score')).toHaveTextContent('0.81')
    expect(within(books[0]!).getByTestId('citation-chip')).toHaveTextContent('1')
    expect(within(books[0]!).getByTestId('place-link')).toHaveAttribute('href', `/books/${BOOK_A}/read?page=1&hl=0-20&gen=1`)
    expect(within(books[1]!).getByTestId('partial-badge')).toHaveTextContent('Read in part')
    expect(within(books[1]!).getByTestId('subject-evidence')).toHaveTextContent('No passage found')
    expect(screen.getByTestId('without-evidence')).toHaveTextContent('Gardens')
    expect(within(screen.getByTestId('discovery-run')).getByTestId('run-note')).toHaveAttribute('data-code', 'BOOKS_PARTLY_READ')
  })

  it('marks an explanation the passage does not support and keeps it visible', async () => {
    server.use(http.post('/api/discovery/prerequisites', () => HttpResponse.json(prerequisitesRun, { status: 201 })))
    renderPage()
    await userEvent.click(await screen.findByText('What to understand first'))
    await userEvent.type(screen.getByTestId('discovery-text'), 'aggregate root')
    await userEvent.click(screen.getByTestId('discovery-submit'))

    const step = await screen.findByTestId('prerequisite-step')
    expect(within(step).getByTestId('step-concept')).toHaveTextContent('domain events')
    expect(within(step).getByTestId('step-explanation')).toHaveTextContent('Domain events are needed')
    expect(within(step).getByTestId('step-unsupported')).toHaveTextContent('not supported by the passage')
    expect(screen.getByTestId('prerequisites-overview')).toHaveTextContent('Learn events first.')
  })

  it('says why a single prerequisite has no overview', async () => {
    const run = {
      ...prerequisitesRun,
      prerequisites: { ...prerequisitesRun.prerequisites!, overview: null, overviewCitations: [], overviewSupport: 'NONE', overviewStatus: 'NOT_NEEDED' },
    }
    server.use(http.post('/api/discovery/prerequisites', () => HttpResponse.json(run, { status: 201 })))
    renderPage()
    await userEvent.click(await screen.findByText('What to understand first'))
    await userEvent.type(screen.getByTestId('discovery-text'), 'aggregate root')
    await userEvent.click(screen.getByTestId('discovery-submit'))
    expect(await screen.findByTestId('overview-not-needed')).toHaveTextContent('single prerequisite')
  })

  it('marks a statement that could not be checked neutrally, not as supported and not as unsupported', async () => {
    const unchecked = {
      ...prerequisitesRun,
      prerequisites: {
        ...prerequisitesRun.prerequisites!,
        overviewSupport: 'UNCHECKED',
        steps: prerequisitesRun.prerequisites!.steps.map((step) => ({ ...step, support: 'UNCHECKED' })),
      },
    }
    server.use(http.post('/api/discovery/prerequisites', () => HttpResponse.json(unchecked, { status: 201 })))
    renderPage()
    await userEvent.click(await screen.findByText('What to understand first'))
    await userEvent.type(screen.getByTestId('discovery-text'), 'aggregate root')
    await userEvent.click(screen.getByTestId('discovery-submit'))

    const step = await screen.findByTestId('prerequisite-step')
    expect(within(step).getByTestId('step-unsupported-unchecked')).toHaveTextContent('not checked')
    expect(within(step).queryByTestId('step-unsupported')).toBeNull()
    expect(within(screen.getByTestId('prerequisites-overview')).getByTestId('overview-support-unchecked')).toHaveTextContent(
      'not checked',
    )
  })

  it('says no reason was written for a book without one, and marks an unchecked reason', async () => {
    const run = {
      ...nextReadsRun,
      nextReads: {
        ...nextReadsRun.nextReads!,
        reads: [
          { ...nextReadsRun.nextReads!.reads[0]!, support: 'UNCHECKED' },
          { ...nextReadsRun.nextReads!.reads[0]!, book: { ...nextReadsRun.nextReads!.reads[0]!.book, id: BOOK_B }, rank: 2, reason: null, support: 'NONE', reasonStatus: 'NO_PASSAGE' },
        ],
        withoutEvidence: [{ ...nextReadsRun.nextReads!.reads[0]!.book, id: 'x1', title: 'Silent book' }],
        withoutEvidenceTotal: 53,
      },
    }
    server.use(http.post('/api/discovery/next-reads', () => HttpResponse.json(run, { status: 201 })))
    renderPage('/discovery?mode=next&question=how%20do%20roots%20work')

    const reads = await screen.findAllByTestId('next-read')
    expect(within(reads[0]!).getByTestId('reason-unsupported-unchecked')).toHaveTextContent('not checked')
    expect(reads[1]).toHaveTextContent('No passage of this book bears on your question')
    expect(screen.getByTestId('next-without-evidence')).toHaveTextContent('Silent book')
    expect(screen.getByTestId('next-without-evidence')).toHaveTextContent('(53)')
    expect(screen.getByTestId('next-without-evidence-more')).toHaveTextContent('and 52 more')
  })

  it('opens with the question of a conversation asked at once, showing reasons, cautions and finished books', async () => {
    let asked: string | null = null
    server.use(
      http.post('/api/discovery/next-reads', async ({ request }) => {
        asked = ((await request.json()) as { question: string }).question
        return HttpResponse.json(nextReadsRun, { status: 201 })
      }),
    )
    renderPage('/discovery?mode=next&question=how%20do%20roots%20work')

    const read = await screen.findByTestId('next-read')
    expect(asked).toBe('how do roots work')
    expect(within(read).getByTestId('next-read-reason')).toHaveTextContent('For how roots work')
    expect(within(read).getByTestId('next-read-caution')).toHaveTextContent('which you finished')
    expect(screen.getByTestId('finished-books')).toHaveTextContent('Finished')
    expect(screen.getByTestId('discovery-text')).toHaveValue('how do roots work')
  })

  it('shows the problem of the service instead of an empty result', async () => {
    server.use(
      http.post('/api/discovery/subject-books', () =>
        HttpResponse.json({ code: 'DISCOVERY_INPUT_INVALID', detail: 'The subject is empty', status: 400 }, { status: 400 }),
      ),
    )
    renderPage()
    await userEvent.type(await screen.findByTestId('discovery-text'), 'x')
    await userEvent.click(screen.getByTestId('discovery-submit'))

    expect(await screen.findByTestId('discovery-error')).toHaveTextContent('The subject is empty')
  })
})
