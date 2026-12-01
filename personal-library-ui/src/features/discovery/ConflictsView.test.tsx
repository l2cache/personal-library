import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import { server } from '../../test/server'
import { DiscoveryPage } from './DiscoveryPage'
import { alternativesRun, conflictsRun, overview } from './discoveryFixtures'

async function renderCompare() {
  server.use(http.get('/api/discovery/overview', () => HttpResponse.json(overview)))
  render(
    <MantineProvider>
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <MemoryRouter initialEntries={['/discovery?tab=compare']}>
          <DiscoveryPage />
        </MemoryRouter>
      </QueryClientProvider>
    </MantineProvider>,
  )
  await screen.findByTestId('compare-approaches')
}

async function ask(text: string) {
  await userEvent.type(screen.getByTestId('compare-text'), text)
  await userEvent.click(screen.getByTestId('compare-submit'))
}

describe('Compare approaches', () => {
  it('shows each author of a conflict with the position, assumptions and passages of that author', async () => {
    server.use(http.post('/api/discovery/conflicts', () => HttpResponse.json(conflictsRun, { status: 201 })))
    await renderCompare()
    await ask('event sourcing')

    const item = await screen.findByTestId('approach-item')
    const sides = within(item).getAllByTestId('approach-side')
    expect(sides).toHaveLength(2)
    expect(sides[0]).toHaveAttribute('data-voice', 'Alice Author')
    expect(within(sides[0]!).getByTestId('approach-position')).toHaveTextContent('Alice Author holds a position')
    expect(within(sides[0]!).getByTestId('approach-assumption')).toHaveTextContent('assumes an audit trail')
    // the statement of the author whose position the passage does not support stays visible and marked
    expect(within(sides[1]!).getByTestId('position-unsupported')).toHaveTextContent('not supported by the passage')
    expect(within(sides[1]!).getByTestId('approach-statement')).toHaveTextContent('Bob Writer states that replay is honest.')
    expect(within(sides[1]!).getByTestId('approach-open')).toHaveAttribute('href', expect.stringContaining('/read?page=1&hl=0-20'))
    expect(within(sides[0]!).getAllByTestId('citation-chip').length).toBeGreaterThan(0)
    expect(screen.getByTestId('approach-summary')).toHaveTextContent('2 pairs of statements')
  })

  it('lists the pairs that were judged and are not shown as conflicts, with what they were judged to be', async () => {
    server.use(http.post('/api/discovery/conflicts', () => HttpResponse.json(conflictsRun, { status: 201 })))
    await renderCompare()
    await ask('event sourcing')

    const rejected = await screen.findByTestId('rejected-pair')
    expect(rejected).toHaveTextContent('judged agreeing')
    expect(rejected).toHaveAttribute('data-reason', 'OTHER_STANCE')
    expect(screen.getByTestId('rejected-pairs')).toHaveTextContent('not shown as conflicts')
  })

  it('asks for alternatives when that kind is chosen and says why a result is empty', async () => {
    const empty = {
      ...alternativesRun,
      notes: [{ code: 'NO_ALTERNATIVES', message: 'Of 1 pairs of statements by different authors none was confirmed.' }],
      approaches: { ...alternativesRun.approaches!, items: [], pairsJudged: 1 },
    }
    let asked = ''
    server.use(
      http.post('/api/discovery/alternatives', async ({ request }) => {
        asked = ((await request.json()) as { topic: string }).topic
        return HttpResponse.json(empty, { status: 201 })
      }),
    )
    await renderCompare()
    await userEvent.click(screen.getByText('Alternative solutions'))
    await ask('keeping history')

    const run = await screen.findByTestId('discovery-run')
    expect(within(run).getByTestId('run-note')).toHaveAttribute('data-code', 'NO_ALTERNATIVES')
    expect(asked).toBe('keeping history')
    expect(screen.queryByTestId('approach-item')).not.toBeInTheDocument()
  })

  it('shows the problem of the service instead of an empty result', async () => {
    server.use(
      http.post('/api/discovery/conflicts', () =>
        HttpResponse.json({ code: 'DISCOVERY_INPUT_INVALID', message: 'The topic is empty' }, { status: 400 }),
      ),
    )
    await renderCompare()
    await ask('x')

    expect(await screen.findByTestId('compare-error')).toBeInTheDocument()
  })
})
