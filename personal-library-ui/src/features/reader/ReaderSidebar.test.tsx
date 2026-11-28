import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen } from '@testing-library/react'
import { delay, http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'
import { server } from '../../test/server'
import { ReaderSidebar } from './ReaderSidebar'
import type { PDFDocumentProxy } from './pdfTypes'

const pdf = {
  getOutline: () => Promise.resolve([{ title: 'Bookmark', dest: [3], items: [] }]),
  getDestination: () => Promise.resolve(null),
  getPageIndex: () => Promise.resolve(2),
} as unknown as PDFDocumentProxy

function renderSidebar() {
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MantineProvider>
        <ReaderSidebar bookId="b1" pdf={pdf} onNavigate={vi.fn()} />
      </MantineProvider>
    </QueryClientProvider>,
  )
}

describe('ReaderSidebar', () => {
  it('does not show the PDF outline while the sections are on their way', async () => {
    server.use(
      http.get('/api/books/b1/sections', async () => {
        await delay(150)
        return HttpResponse.json({ source: 'TOC', sections: [] })
      }),
    )
    renderSidebar()

    expect(screen.getByTestId('sidebar-loading')).toBeInTheDocument()
    expect(screen.queryByText('Bookmark')).not.toBeInTheDocument()
    // no sections: the PDF outline is what the book has
    expect(await screen.findByText('Bookmark')).toBeInTheDocument()
    expect(screen.queryByTestId('sidebar-loading')).not.toBeInTheDocument()
  })
})
