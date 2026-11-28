import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { booksHandler, sampleBook } from '../../test/handlers'
import { server } from '../../test/server'
import { LibraryPage } from './LibraryPage'

function renderPage() {
  render(
    <MantineProvider>
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <LibraryPage />
      </QueryClientProvider>
    </MantineProvider>,
  )
}

describe('LibraryPage', () => {
  it('lists uploaded books with pages, size and a download link', async () => {
    server.use(booksHandler([sampleBook]))
    renderPage()

    const list = await screen.findByTestId('book-list')
    expect(within(list).getByText('Domain-Driven Design.pdf')).toBeInTheDocument()
    expect(within(list).getByText('560')).toBeInTheDocument()
    expect(within(list).getByText('5.2 MB')).toBeInTheDocument()
    expect(within(list).getByRole('link', { name: 'Download Domain-Driven Design.pdf' })).toHaveAttribute(
      'href',
      `/api/books/${sampleBook.id}/file?download=true`,
    )
  })
})
