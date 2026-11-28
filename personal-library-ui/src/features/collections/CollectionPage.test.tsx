import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter, Route, Routes } from 'react-router'
import { describe, expect, it } from 'vitest'
import { noDangling, sampleCard, sampleCollection, sampleTag } from '../../test/handlers'
import { server } from '../../test/server'
import { CollectionPage } from './CollectionPage'

function renderPage(id: string) {
  render(
    <MantineProvider env="test">
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <MemoryRouter initialEntries={[`/collections/${id}`]}>
          <Routes>
            <Route path="/collections/:collectionId" element={<CollectionPage />} />
          </Routes>
        </MemoryRouter>
      </QueryClientProvider>
    </MantineProvider>,
  )
}

describe('CollectionPage', () => {
  function serve(smart: ReturnType<typeof sampleCollection>, patches: { body: unknown; ifMatch: string | null }[]) {
    server.use(
      http.get(`/api/collections/${smart.id}`, () => HttpResponse.json(smart)),
      http.get(`/api/collections/${smart.id}/books`, () =>
        HttpResponse.json({ items: [], nextCursor: null, dangling: smart.dangling }),
      ),
      http.patch(`/api/collections/${smart.id}`, async ({ request }) => {
        patches.push({ body: await request.json(), ifMatch: request.headers.get('If-Match') })
        return HttpResponse.json({ ...smart, state: 'OK', dangling: noDangling })
      }),
    )
  }

  it('shows a smart collection with its books', async () => {
    const smart = sampleCollection({
      id: 'c-ok',
      name: 'Architecture',
      kind: 'SMART',
      bookCount: 1,
      criteria: { text: null, tagIds: ['live-tag'] },
    })
    server.use(
      http.get('/api/collections/c-ok', () => HttpResponse.json(smart)),
      http.get('/api/collections/c-ok/books', () =>
        HttpResponse.json({ items: [sampleCard], nextCursor: null, dangling: noDangling }),
      ),
    )
    renderPage('c-ok')
    expect(await screen.findByTestId('collection-title')).toHaveTextContent('Architecture')
    expect(await screen.findByTestId('book-card')).toBeInTheDocument()
    expect(screen.queryByTestId('collection-dangling')).not.toBeInTheDocument()
  })

  it('holds no books while a reference is gone, and removing that criterion repairs it in one change', async () => {
    const smart = sampleCollection({
      id: 'c-two',
      version: 3,
      name: 'Architecture',
      kind: 'SMART',
      state: 'NEEDS_ATTENTION',
      criteria: { text: null, tagIds: ['gone-tag', 'live-tag'] },
      dangling: { ...noDangling, tagIds: ['gone-tag'] },
    })
    const patches: { body: unknown; ifMatch: string | null }[] = []
    serve(smart, patches)
    renderPage('c-two')

    const notice = await screen.findByTestId('collection-dangling')
    expect(notice).toHaveTextContent('needs attention')
    expect(screen.queryByTestId('book-card')).not.toBeInTheDocument()
    const user = userEvent.setup()
    expect(screen.getByRole('button', { name: 'Apply repair' })).toBeDisabled()
    await user.click(screen.getByRole('button', { name: 'Remove this criterion' }))
    await user.click(screen.getByRole('button', { name: 'Apply repair' }))
    await waitFor(() => expect(patches).toHaveLength(1))
    expect(patches.at(0)?.body).toMatchObject({ criteria: { tagIds: ['live-tag'] } })
    expect(patches.at(0)?.ifMatch).toBe('"3"')
  })

  it('replaces a deleted tag with a chosen one', async () => {
    const smart = sampleCollection({
      id: 'c-repl',
      name: 'Architecture',
      kind: 'SMART',
      state: 'NEEDS_ATTENTION',
      criteria: { text: null, tagIds: ['gone-tag', 'live-tag'] },
      dangling: { ...noDangling, tagIds: ['gone-tag'] },
    })
    const patches: { body: unknown; ifMatch: string | null }[] = []
    serve(smart, patches)
    server.use(
      http.get('/api/tags', () =>
        HttpResponse.json({ items: [{ ...sampleTag, id: 'new-tag', name: 'Patterns' }], nextCursor: null }),
      ),
    )
    renderPage('c-repl')
    const user = userEvent.setup()
    await screen.findByTestId('collection-dangling')
    await user.click(screen.getByPlaceholderText('Search tags'))
    await user.click(await screen.findByRole('option', { name: 'Patterns' }))
    await user.click(screen.getByRole('button', { name: 'Apply repair' }))
    await waitFor(() => expect(patches).toHaveLength(1))
    expect(patches.at(0)?.body).toMatchObject({ criteria: { tagIds: ['live-tag', 'new-tag'] } })
  })

  it('says so when removing the deleted criterion would leave nothing, and offers delete or edit', async () => {
    const smart = sampleCollection({
      id: 'c-only',
      name: 'Only',
      kind: 'SMART',
      state: 'NEEDS_ATTENTION',
      criteria: { text: null, tagIds: ['gone-tag'] },
      dangling: { ...noDangling, tagIds: ['gone-tag'] },
    })
    const patches: { body: unknown; ifMatch: string | null }[] = []
    serve(smart, patches)
    renderPage('c-only')
    await screen.findByTestId('collection-dangling')
    await userEvent.setup().click(screen.getByRole('button', { name: 'Remove this criterion' }))
    expect(await screen.findByTestId('repair-empty')).toHaveTextContent('at least one')
    expect(screen.getByRole('button', { name: 'Delete the collection' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Edit criteria' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Apply repair' })).not.toBeInTheDocument()
    expect(patches).toHaveLength(0)
  })

  it('shows the stored text of unreadable criteria', async () => {
    const smart = sampleCollection({
      id: 'c-raw',
      name: 'Future',
      kind: 'SMART',
      state: 'UNREADABLE',
      problem: 'criteria version 2 is newer than this version understands',
      rawCriteria: '{"version":2,"text":"x"}',
    })
    serve(smart, [])
    renderPage('c-raw')
    expect(await screen.findByTestId('collection-unreadable')).toHaveTextContent('newer')
    expect(screen.getByTestId('collection-raw-criteria')).toHaveTextContent('{"version":2,"text":"x"}')
    expect(screen.getByRole('button', { name: 'Rename' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Replace criteria' })).toBeInTheDocument()
  })

  it('shows a manual collection in order with move and remove controls', async () => {
    const manual = sampleCollection({
      id: 'c-man',
      name: 'Java',
      bookCount: 2,
    })
    const second = { ...sampleCard, id: 'b2', title: 'Second Book' }
    const calls: string[] = []
    server.use(
      http.get('/api/collections/c-man', () => HttpResponse.json(manual)),
      http.get('/api/collections/c-man/books', () =>
        HttpResponse.json({
          items: [sampleCard, second],
          nextCursor: null,
          dangling: noDangling,
        }),
      ),
      http.put('/api/collections/c-man/books/:bookId', async ({ params, request }) => {
        calls.push(`PUT ${params.bookId as string} ${JSON.stringify(await request.json())}`)
        return HttpResponse.json(manual)
      }),
      http.delete('/api/collections/c-man/books/:bookId', ({ params }) => {
        calls.push(`DELETE ${params.bookId as string}`)
        return HttpResponse.json(manual)
      }),
    )
    renderPage('c-man')
    const user = userEvent.setup()
    await screen.findAllByTestId('book-card')
    expect(screen.getByRole('button', { name: `Move ${sampleCard.title} earlier` })).toBeDisabled()
    await user.click(screen.getByRole('button', { name: 'Move Second Book earlier' }))
    await user.click(screen.getByRole('button', { name: 'Remove Second Book from Java' }))
    expect(calls).toEqual(['PUT b2 {"position":0}', 'DELETE b2'])
    expect(screen.queryByTestId('collection-dangling')).not.toBeInTheDocument()
  })
})
