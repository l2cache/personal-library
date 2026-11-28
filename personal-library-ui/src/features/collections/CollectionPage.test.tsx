import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter, Route, Routes } from 'react-router'
import { describe, expect, it } from 'vitest'
import { noDangling, sampleCard, sampleCollection } from '../../test/handlers'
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
  it('shows a smart collection with its books and tells which references of its criteria are gone', async () => {
    const dangling = { ...noDangling, tagIds: ['gone-tag'] }
    const smart = sampleCollection({
      id: 'c-smart',
      name: 'Architecture',
      kind: 'SMART',
      bookCount: 1,
      criteria: { text: null, tagIds: ['gone-tag', 'live-tag'] },
      dangling,
    })
    const patches: unknown[] = []
    server.use(
      http.get('/api/collections/c-smart', () => HttpResponse.json(smart)),
      http.get('/api/collections/c-smart/books', () =>
        HttpResponse.json({ items: [sampleCard], nextCursor: null, dangling }),
      ),
      http.patch('/api/collections/c-smart', async ({ request }) => {
        patches.push(await request.json())
        return HttpResponse.json({ ...smart, dangling: noDangling })
      }),
    )
    renderPage('c-smart')

    expect(await screen.findByTestId('collection-title')).toHaveTextContent('Architecture')
    expect(await screen.findByTestId('book-card')).toBeInTheDocument()
    const notice = await screen.findByTestId('collection-dangling')
    expect(notice).toHaveTextContent('1 tag')
    await userEvent.setup().click(screen.getByRole('button', { name: 'Remove from criteria' }))
    expect(patches[0]).toMatchObject({ criteria: { tagIds: ['live-tag'] } })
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
