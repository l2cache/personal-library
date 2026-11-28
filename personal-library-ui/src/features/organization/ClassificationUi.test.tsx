import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import type { ReactNode } from 'react'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import type { BookTag, CategorySuggestion, Classification } from '../../api/client'
import { sampleBook } from '../../test/handlers'
import { server } from '../../test/server'
import { CategorySuggestions } from './CategorySuggestions'
import { ClassificationPanel } from './ClassificationPanel'
import { TagEditor } from './TagEditor'

const CALL = '0196a000-0000-7000-8000-0000000000c1'

function renderWith(node: ReactNode) {
  render(
    <MantineProvider>
      <MemoryRouter>
        <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
          {node}
        </QueryClientProvider>
      </MemoryRouter>
    </MantineProvider>,
  )
}

describe('model tag provenance', () => {
  const modelTag: BookTag = {
    id: '0196a000-0000-7000-8000-0000000000b2',
    name: 'domain modelling',
    source: 'MODEL',
    confidence: 0.83,
    llmCallId: CALL,
  }

  it('links a model tag to the call that decided it and lets the owner keep it as their own', async () => {
    const posts: unknown[] = []
    let tags: BookTag[] = [modelTag]
    server.use(
      http.get(`/api/books/${sampleBook.id}/tags`, () => HttpResponse.json({ tags, rejected: [] })),
      http.post(`/api/books/${sampleBook.id}/tags`, async ({ request }) => {
        posts.push(await request.json())
        tags = [{ ...modelTag, source: 'USER', confidence: null }]
        return HttpResponse.json({ tags, rejected: [] })
      }),
    )
    renderWith(<TagEditor bookId={sampleBook.id} />)
    const user = userEvent.setup()

    const why = await screen.findByRole('link', { name: 'Why tag domain modelling' })
    expect(why).toHaveAttribute('href', `/system/llm-calls/${CALL}`)
    await user.click(screen.getByRole('button', { name: 'Keep tag domain modelling' }))

    expect(await screen.findByText('domain modelling · you')).toBeInTheDocument()
    expect(posts).toEqual([{ name: 'domain modelling' }])
    expect(screen.queryByRole('button', { name: /Keep tag/ })).not.toBeInTheDocument()
  })
})

describe('CategorySuggestions', () => {
  const suggestion: CategorySuggestion = {
    id: '0196a000-0000-7000-8000-0000000000d1',
    bookId: sampleBook.id,
    parentName: 'Gardening',
    name: 'Herbs',
    status: 'OPEN',
    llmCallId: CALL,
    categoryId: null,
    createdAt: '2026-11-29T10:00:00Z',
  }

  it('lets the owner never suggest a category again', async () => {
    const calls: string[] = []
    server.use(
      http.get('/api/category-suggestions', () => HttpResponse.json({ items: [suggestion] })),
      http.post(`/api/category-suggestions/${suggestion.id}/never`, () => {
        calls.push(suggestion.id)
        return HttpResponse.json({ ...suggestion, status: 'DISMISSED' })
      }),
    )
    renderWith(<CategorySuggestions bookId={sampleBook.id} />)
    const user = userEvent.setup()

    await user.click(await screen.findByRole('button', { name: 'Never suggest category Gardening / Herbs' }))

    await waitFor(() => expect(calls).toEqual([suggestion.id]))
  })

  it('shows nothing when the model proposed no shelf', async () => {
    let asked = false
    server.use(
      http.get('/api/category-suggestions', () => {
        asked = true
        return HttpResponse.json({ items: [] })
      }),
    )
    renderWith(<CategorySuggestions bookId={sampleBook.id} />)

    await waitFor(() => expect(asked).toBe(true))
    expect(screen.queryByTestId('category-suggestions')).not.toBeInTheDocument()
  })

  it('offers the proposed shelf and accepts it on request', async () => {
    let items = [suggestion]
    const calls: string[] = []
    server.use(
      http.get('/api/category-suggestions', () => HttpResponse.json({ items })),
      http.post('/api/category-suggestions/:id/accept', ({ params }) => {
        calls.push(params.id as string)
        items = []
        return HttpResponse.json({ ...suggestion, status: 'ACCEPTED' })
      }),
    )
    renderWith(<CategorySuggestions bookId={sampleBook.id} />)
    const user = userEvent.setup()

    const row = await screen.findByTestId('category-suggestion')
    expect(within(row).getByTestId('category-suggestion-path')).toHaveTextContent('Gardening / Herbs · model')
    expect(within(row).getByRole('link', { name: 'why' })).toHaveAttribute('href', `/system/llm-calls/${CALL}`)
    await user.click(within(row).getByRole('button', { name: 'Accept category Gardening / Herbs' }))

    await waitFor(() => expect(screen.queryByTestId('category-suggestions')).not.toBeInTheDocument())
    expect(calls).toEqual([suggestion.id])
  })

  it('dismisses a suggestion', async () => {
    const calls: string[] = []
    server.use(
      http.get('/api/category-suggestions', () => HttpResponse.json({ items: [suggestion] })),
      http.post('/api/category-suggestions/:id/dismiss', ({ params }) => {
        calls.push(params.id as string)
        return HttpResponse.json({ ...suggestion, status: 'DISMISSED' })
      }),
    )
    renderWith(<CategorySuggestions bookId={sampleBook.id} />)
    const user = userEvent.setup()

    await user.click(await screen.findByRole('button', { name: 'Dismiss category Gardening / Herbs' }))

    await waitFor(() => expect(calls).toEqual([suggestion.id]))
  })
})

describe('ClassificationPanel', () => {
  const report: Classification = {
    running: false,
    completedAt: '2026-11-29T10:00:00Z',
    report: {
      proposals: [
        { label: 'Domain modelling', description: 'd', outcome: 'NEW', tag: '' },
        { label: 'DDD', description: 'd', outcome: 'EXISTING', tag: 'Domain-driven design' },
      ],
      tags: [{ name: 'Domain modelling', probability: 0.9, isNew: true }],
      tagsAsked: 4,
      category: { state: 'NONE', category: '', subcategory: '', probability: 0, suggestion: ['Gardening'] },
      calls: { propose: CALL, canonical: CALL, applies: CALL, category: CALL, subcategory: '' },
    },
  }

  it('explains the last run with links to the calls and queues a new run on request', async () => {
    let reruns = 0
    server.use(
      http.get(`/api/books/${sampleBook.id}/classification`, () => HttpResponse.json(report)),
      http.post(`/api/books/${sampleBook.id}/classification/rerun`, () => {
        reruns += 1
        return HttpResponse.json({ queued: true })
      }),
    )
    renderWith(<ClassificationPanel bookId={sampleBook.id} />)
    const user = userEvent.setup()

    const proposals = await screen.findAllByTestId('classification-proposal')
    expect(proposals[0]).toHaveTextContent('Domain modelling: a new tag')
    expect(proposals[1]).toHaveTextContent('DDD: same as an existing tag (Domain-driven design)')
    expect(screen.getByTestId('classification-category')).toHaveTextContent('None of your categories fits')
    expect(screen.getByText('call: proposal').closest('a')).toHaveAttribute('href', `/system/llm-calls/${CALL}`)
    expect(screen.queryByText('call: subcategory')).not.toBeInTheDocument()
    await user.click(screen.getByTestId('reclassify'))

    expect(await screen.findByTestId('reclassify-queued')).toHaveTextContent('Classification queued.')
    expect(reruns).toBe(1)
  })

  it('says that asking the model again is paid, sends force, and keeps the last run visible while a new one runs', async () => {
    const urls: string[] = []
    server.use(
      http.get(`/api/books/${sampleBook.id}/classification`, () => HttpResponse.json({ ...report, running: true })),
      http.post(`/api/books/${sampleBook.id}/classification/rerun`, ({ request }) => {
        urls.push(request.url)
        return HttpResponse.json({ queued: true })
      }),
    )
    renderWith(<ClassificationPanel bookId={sampleBook.id} />)

    expect(await screen.findByTestId('reclassify-force-note')).toHaveTextContent('paid calls')
    expect(await screen.findByTestId('classification-completed')).toHaveTextContent('Last completed run')
    expect(screen.getByTestId('classification-completed')).toHaveTextContent('a new run is in progress')
    expect(screen.getAllByTestId('classification-proposal')).toHaveLength(2)
    // while a run is queued or running neither button asks anything
    expect(screen.getByTestId('reclassify-force')).toBeDisabled()
    expect(screen.getByTestId('reclassify')).toBeDisabled()
    expect(urls).toEqual([])
  })

  it('sends force=true only from the explicit button', async () => {
    const urls: string[] = []
    server.use(
      http.get(`/api/books/${sampleBook.id}/classification`, () => HttpResponse.json(report)),
      http.post(`/api/books/${sampleBook.id}/classification/rerun`, ({ request }) => {
        urls.push(new URL(request.url).search)
        return HttpResponse.json({ queued: true })
      }),
    )
    renderWith(<ClassificationPanel bookId={sampleBook.id} />)
    const user = userEvent.setup()

    await user.click(await screen.findByTestId('reclassify'))
    await waitFor(() => expect(urls).toEqual(['']))
    await user.click(screen.getByTestId('reclassify-force'))
    await waitFor(() => expect(urls).toEqual(['', '?force=true']))
  })

  it('offers re-classify before any run has finished', async () => {
    server.use(http.get(`/api/books/${sampleBook.id}/classification`, () => HttpResponse.json({ running: false })))
    renderWith(<ClassificationPanel bookId={sampleBook.id} />)

    expect(await screen.findByTestId('reclassify')).toBeInTheDocument()
    expect(screen.queryByTestId('classification-details')).not.toBeInTheDocument()
  })
})
