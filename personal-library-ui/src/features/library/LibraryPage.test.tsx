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
      http.get('/api/books', () => HttpResponse.json(stored)),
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

  it('does not list a book that is not catalog-ready (the service omits it)', async () => {
    server.use(booksHandler([]))
    renderPage()

    expect(await screen.findByRole('heading', { name: 'No books yet' })).toBeInTheDocument()
    expect(screen.queryByTestId('book-grid')).not.toBeInTheDocument()
  })
})
