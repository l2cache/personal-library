import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import { booksHandler, sampleBook, type BookDetail, uploadHandler } from '../../test/handlers'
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
    let stored: BookDetail[] = []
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
    stored = [sampleBook] // what the service lists once the upload is committed
    await user.click(screen.getByRole('button', { name: 'Upload' }))
    await screen.findByTestId('upload-success')
    await user.click(screen.getByRole('button', { name: 'Close' }))

    await waitFor(() =>
      expect(within(screen.getByTestId('book-list')).getByText('Domain-Driven Design.pdf')).toBeInTheDocument(),
    )
  })

  it('lists uploaded books with pages, size and a download link', async () => {
    server.use(booksHandler([sampleBook]))
    renderPage()

    const list = await screen.findByTestId('book-list')
    expect(within(list).getByText('Domain-Driven Design.pdf')).toBeInTheDocument()
    expect(within(list).getByText('560')).toBeInTheDocument()
    expect(within(list).getByText('5.2 MB')).toBeInTheDocument()
    expect(within(list).getByRole('link', { name: 'Read Domain-Driven Design.pdf' })).toHaveAttribute(
      'href',
      `/books/${sampleBook.id}/read`,
    )
    expect(within(list).getByRole('link', { name: 'Download Domain-Driven Design.pdf' })).toHaveAttribute(
      'href',
      `/api/books/${sampleBook.id}/file?download=true`,
    )
  })
})
