import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import { server } from '../../test/server'
import { BOOK, overview, summaryText } from './fixtures'
import { ReaderSummaryPanel } from './ReaderSummaryPanel'

function renderPanel(page: number) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <MantineProvider>
      <QueryClientProvider client={client}>
        <MemoryRouter>
          <ReaderSummaryPanel bookId={BOOK} page={page} onClose={() => undefined} />
        </MemoryRouter>
      </QueryClientProvider>
    </MantineProvider>,
  )
}

function branch(sectionId: string, text: string) {
  return http.get(`/api/books/${BOOK}/summaries/sections/${sectionId}`, () =>
    HttpResponse.json({
      sectionId,
      truncated: false,
      items: [{ sectionId, summary: summaryText(text), gapReason: null }],
    }),
  )
}

describe('ReaderSummaryPanel', () => {
  it('shows the summary of the section that holds the page', async () => {
    server.use(http.get(`/api/books/${BOOK}/summaries`, () => HttpResponse.json(overview)), branch('s1', 'Roots summary.'))
    renderPanel(13)

    expect(await screen.findByText('Roots summary.')).toBeInTheDocument()
    expect(screen.getByTestId('reader-summary-title')).toHaveTextContent('Roots')
    expect(screen.getByTestId('summary-support')).toHaveAttribute('href', `/books/${BOOK}/read?page=12&hl=100-200&gen=1`)
  })

  it('shows the chapter summary on a page of a section too small for its own', async () => {
    server.use(http.get(`/api/books/${BOOK}/summaries`, () => HttpResponse.json(overview)), branch('ch1', 'Chapter summary.'))
    renderPanel(20)

    expect(await screen.findByText('Chapter summary.')).toBeInTheDocument()
    expect(screen.getByTestId('reader-summary-covering')).toHaveTextContent('Tiny is read in the summary of Chapter One')
  })

  it('shows the chapter summary on a page that only the chapter holds', async () => {
    server.use(http.get(`/api/books/${BOOK}/summaries`, () => HttpResponse.json(overview)), branch('ch1', 'Chapter summary.'))
    renderPanel(16)

    expect(await screen.findByText('Chapter summary.')).toBeInTheDocument()
  })

  it('has no summary for a page after the last section that reaches it, such as the back matter', async () => {
    server.use(http.get(`/api/books/${BOOK}/summaries`, () => HttpResponse.json(overview)))
    renderPanel(45)

    expect(await screen.findByTestId('reader-summary-none')).toHaveTextContent('This part of the book has no summary.')
    expect(screen.queryByTestId('reader-summary-title')).not.toBeInTheDocument()
  })

  it('says so when the model could not summarise the section', async () => {
    server.use(http.get(`/api/books/${BOOK}/summaries`, () => HttpResponse.json(overview)))
    renderPanel(31)

    expect(await screen.findByTestId('reader-summary-none')).toHaveTextContent('The model gave no usable summary')
  })

  it('explains an absence by the state of the stage', async () => {
    server.use(
      http.get(`/api/books/${BOOK}/summaries`, () =>
        HttpResponse.json({ ...overview, state: 'RUNNING', detail: null, book: null, nodes: [], summarised: 0 }),
      ),
    )
    renderPanel(5)

    expect(await screen.findByTestId('reader-summary-state')).toHaveTextContent('Summaries are being written.')
  })
})
