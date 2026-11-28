import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import { booksHandler, sampleBook, sampleCard, type BookCard, uploadHandler } from '../../test/handlers'
import { server } from '../../test/server'
import { LibraryPage } from './LibraryPage'

function renderPage() {
  render(
    <MantineProvider>
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <MemoryRouter>
          <LibraryPage />
        </MemoryRouter>
      </QueryClientProvider>
    </MantineProvider>,
  )
}

describe('LibraryPage', () => {
  it('shows the new book after a successful upload without a reload', async () => {
    let stored: BookCard[] = []
    server.use(
      http.get('/api/books', () => HttpResponse.json({ items: stored, nextCursor: null })),
      uploadHandler(sampleBook),
    )
    renderPage()
    expect(await screen.findByRole('heading', { name: 'No books yet' })).toBeInTheDocument()
    const user = userEvent.setup()

    await user.click(screen.getByRole('button', { name: 'Add book' }))
    const input = document.querySelector('input[type="file"]') as HTMLInputElement
    await user.upload(input, new File(['%PDF-1.4'], 'ddd.pdf', { type: 'application/pdf' }))
    stored = [sampleCard] // what the service lists once the upload is committed
    await user.click(screen.getByRole('button', { name: 'Upload' }))
    await screen.findByTestId('upload-success')
    await user.click(screen.getByRole('button', { name: 'Close' }))

    await waitFor(() =>
      expect(within(screen.getByTestId('book-grid')).getByText('Domain-Driven Design')).toBeInTheDocument(),
    )
  })

  it('loads the next page of the catalog on demand', async () => {
    const cards: BookCard[] = Array.from({ length: 5 }, (_, i) => ({
      ...sampleCard,
      id: `0196a000-0000-7000-8000-00000000010${i}`,
      title: `Book ${i}`,
    }))
    const requests: URL[] = []
    server.use(booksHandler(cards, 2, (url) => requests.push(url)))
    renderPage()
    const user = userEvent.setup()

    await screen.findByText('Book 1')
    expect(screen.queryByText('Book 2')).not.toBeInTheDocument()
    expect(requests[0]!.searchParams.get('limit')).toBe('48')
    await user.click(screen.getByRole('button', { name: 'Load more' }))
    await screen.findByText('Book 3')
    await user.click(screen.getByRole('button', { name: 'Load more' }))
    await screen.findByText('Book 4')

    expect(screen.getAllByTestId('book-card')).toHaveLength(5)
    expect(screen.queryByRole('button', { name: 'Load more' })).not.toBeInTheDocument()
    expect(requests.map((u) => u.searchParams.get('cursor'))).toEqual([null, '2', '4'])
  })

  it('does not list a book that is not catalog-ready (the service omits it)', async () => {
    server.use(booksHandler([]))
    renderPage()

    expect(await screen.findByRole('heading', { name: 'No books yet' })).toBeInTheDocument()
    expect(screen.queryByTestId('book-grid')).not.toBeInTheDocument()
  })
})
