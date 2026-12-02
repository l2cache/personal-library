import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { SummaryOverview } from '../../api/client'
import { server } from '../../test/server'
import { BOOK, overview, summaryText } from './fixtures'
import { SummariesPanel, groupNodes } from './SummariesPanel'

function renderPanel() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  return render(
    <MantineProvider>
      <QueryClientProvider client={client}>
        <MemoryRouter>
          <SummariesPanel bookId={BOOK} />
        </MemoryRouter>
      </QueryClientProvider>
    </MantineProvider>,
  )
}

function overviewIs(value: SummaryOverview) {
  server.use(http.get(`/api/books/${BOOK}/summaries`, () => HttpResponse.json(value)))
}

const nothing = { book: undefined, nodes: [], summarised: 0, gaps: 0 }

describe('SummariesPanel', () => {
  afterEach(() => {
    vi.useRealTimers()
  })

  it('shows the book summary, then the chapters; a chapter opens to its summary and the summaries below it', async () => {
    overviewIs(overview)
    const requested: string[] = []
    server.use(
      http.get(`/api/books/${BOOK}/summaries/sections/ch1`, ({ request }) => {
        requested.push(new URL(request.url).search)
        return HttpResponse.json({
          sectionId: 'ch1',
          truncated: false,
          items: [
            { sectionId: 'ch1', summary: summaryText('Chapter one explains roots.', { level: 'CHAPTER' }), gapReason: null },
            {
              sectionId: 's1',
              summary: summaryText('Roots are the first idea.', { sampled: true, chunksGiven: 1, chunksTotal: 4 }),
              gapReason: null,
            },
          ],
        })
      }),
    )
    const user = userEvent.setup()
    renderPanel()

    expect(await screen.findByTestId('book-summary')).toHaveTextContent('The book is about domain models.')
    expect(screen.getByTestId('summary-part')).toHaveTextContent('The Part')
    expect(screen.queryByText('Chapter one explains roots.')).not.toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: /Chapter One/ }))

    expect(await screen.findByText('Chapter one explains roots.')).toBeInTheDocument()
    expect(screen.getByText('Roots are the first idea.')).toBeInTheDocument()
    expect(requested).toEqual(['?subtree=true'])
    const sections = screen.getAllByTestId('summary-section')
    const roots = sections.find((s) => within(s).queryByRole('heading', { name: 'Roots' }))!
    expect(within(roots).getByTestId('summary-sampled')).toHaveTextContent('a sample of 1 of 4 passages')
    expect(within(roots).getByTestId('read-section')).toHaveAttribute('href', `/books/${BOOK}/read?page=12`)
    expect(within(roots).getByTestId('summary-support')).toHaveAttribute(
      'href',
      `/books/${BOOK}/read?page=12&hl=100-200&gen=1`,
    )
    const tiny = sections.find((s) => within(s).queryByRole('heading', { name: 'Tiny' }))!
    expect(within(tiny).getByTestId('summary-absent')).toHaveTextContent('chapter above')
  })

  it('says why a chapter has no summary', async () => {
    overviewIs(overview)
    server.use(
      http.get(`/api/books/${BOOK}/summaries/sections/ch2`, () =>
        HttpResponse.json({
          sectionId: 'ch2',
          truncated: false,
          items: [{ sectionId: 'ch2', summary: null, gapReason: 'The model gave no usable summary' }],
        }),
      ),
    )
    const user = userEvent.setup()
    renderPanel()

    await user.click(await screen.findByRole('button', { name: /Chapter Two/ }))

    expect(await screen.findByTestId('summary-absent')).toHaveTextContent('The model gave no usable summary')
  })

  it.each([
    ['RUNNING', 'Summaries are being written.'],
    ['QUEUED', 'Summaries will be written soon.'],
    ['NOT_RUN', 'Summaries have not been written for this book.'],
    ['SKIPPED', 'This book has no summaries: No section has enough text to summarise'],
    ['FAILED', 'Writing the summaries failed: The model call failed'],
  ] as const)('explains the state %s', async (state, text) => {
    overviewIs({
      ...overview,
      ...nothing,
      state,
      detail:
        state === 'SKIPPED' ? 'No section has enough text to summarise' : state === 'FAILED' ? 'The model call failed' : null,
    })
    renderPanel()

    expect(await screen.findByTestId('summaries-state')).toHaveTextContent(text)
  })

  it('follows the stage while it is being written', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    let calls = 0
    server.use(
      http.get(`/api/books/${BOOK}/summaries`, () => {
        calls += 1
        return HttpResponse.json(calls === 1 ? { ...overview, ...nothing, state: 'RUNNING', detail: null } : overview)
      }),
    )
    renderPanel()
    expect(await screen.findByTestId('summaries-state')).toHaveTextContent('being written')

    await act(async () => {
      await vi.advanceTimersByTimeAsync(3500)
    })

    expect(await screen.findByTestId('book-summary')).toBeInTheDocument()
    expect(screen.queryByTestId('summaries-state')).not.toBeInTheDocument()
  })

  it('offers to load a summary the group answer did not hold', async () => {
    overviewIs(overview)
    server.use(
      http.get(`/api/books/${BOOK}/summaries/sections/ch1`, ({ request }) => {
        const subtree = new URL(request.url).searchParams.get('subtree')
        return HttpResponse.json({
          sectionId: 'ch1',
          truncated: subtree === 'true',
          items:
            subtree === 'true'
              ? [{ sectionId: 'ch1', summary: summaryText('Chapter one explains roots.', { level: 'CHAPTER' }), gapReason: null }]
              : [],
        })
      }),
      http.get(`/api/books/${BOOK}/summaries/sections/s1`, () =>
        HttpResponse.json({
          sectionId: 's1',
          truncated: false,
          items: [{ sectionId: 's1', summary: summaryText('Roots loaded alone.'), gapReason: null }],
        }),
      ),
    )
    const user = userEvent.setup()
    renderPanel()

    await user.click(await screen.findByRole('button', { name: /Chapter One/ }))
    const load = await screen.findByTestId('summary-load-alone')
    expect(screen.getByText(/longer than one answer can hold/)).toBeInTheDocument()
    await user.click(load)

    expect(await screen.findByText('Roots loaded alone.')).toBeInTheDocument()
  })

  it('reads an opened group again when the overview shows more summaries', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    let overviews = 0
    let branches = 0
    server.use(
      http.get(`/api/books/${BOOK}/summaries`, () => {
        overviews += 1
        return HttpResponse.json(
          overviews === 1
            ? { ...overview, state: 'RUNNING', detail: null, summarised: 1 }
            : { ...overview, summarised: 2 },
        )
      }),
      http.get(`/api/books/${BOOK}/summaries/sections/ch1`, () => {
        branches += 1
        return HttpResponse.json({
          sectionId: 'ch1',
          truncated: false,
          items: [{ sectionId: 'ch1', summary: summaryText(`Chapter read ${branches} times.`), gapReason: null }],
        })
      }),
    )
    const user = userEvent.setup({ advanceTimers: vi.advanceTimersByTime })
    renderPanel()

    await user.click(await screen.findByRole('button', { name: /Chapter One/ }))
    expect(await screen.findByText('Chapter read 1 times.')).toBeInTheDocument()
    await act(async () => {
      await vi.advanceTimersByTimeAsync(3500)
    })

    expect(await screen.findByText('Chapter read 2 times.')).toBeInTheDocument()
  })

  it('still shows the section when the stage is done with gaps only', async () => {
    overviewIs({ ...overview, ...nothing, gaps: 1, nodes: overview.nodes, summarised: 0 })
    renderPanel()

    expect(await screen.findByTestId('summaries-section')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: /Chapter Two/ })).toBeInTheDocument()
  })

  it('shows nothing for a finished stage that wrote nothing', async () => {
    let asked = false
    server.use(
      http.get(`/api/books/${BOOK}/summaries`, () => {
        asked = true
        return HttpResponse.json({ ...overview, ...nothing })
      }),
    )
    const { container } = renderPanel()

    await waitFor(() => expect(asked).toBe(true))
    await waitFor(() => expect(container.querySelector('[data-testid="summaries-section"]')).toBeNull())
  })
})

describe('groupNodes', () => {
  it('puts the chapters of a part under the part and the sections below a chapter in its group', () => {
    const entries = groupNodes(overview.nodes)

    expect(entries).toHaveLength(1)
    const part = entries[0] as { node: { title: string }; groups: { node: { title: string }; below: { title: string }[] }[] }
    expect(part.node.title).toBe('The Part')
    expect(part.groups.map((g) => g.node.title)).toEqual(['Chapter One', 'Chapter Two'])
    expect(part.groups[0]!.below.map((n) => n.title)).toEqual(['Roots', 'Tiny'])
  })
})
