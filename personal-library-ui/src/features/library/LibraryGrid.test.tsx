import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, within } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import { sampleCard, type BookCard } from '../../test/handlers'
import { LibraryGrid } from './LibraryGrid'

function renderGrid(books: BookCard[]) {
  render(
    <MantineProvider>
      <QueryClientProvider client={new QueryClient()}>
        <MemoryRouter>
          <LibraryGrid books={books} />
        </MemoryRouter>
      </QueryClientProvider>
    </MantineProvider>,
  )
}

describe('LibraryGrid', () => {
  it('shows a card with cover, title, authors, readiness and the Read and Download actions', () => {
    renderGrid([sampleCard])

    const card = screen.getByTestId('book-card')
    expect(within(card).getByRole('img', { name: 'Cover of Domain-Driven Design' })).toHaveAttribute(
      'src',
      `/api/books/${sampleCard.id}/cover?size=thumb`,
    )
    expect(within(card).getByRole('link', { name: 'Domain-Driven Design' })).toHaveAttribute(
      'href',
      `/books/${sampleCard.id}`,
    )
    expect(within(card).getByTestId('book-authors')).toHaveTextContent('Eric Evans')
    expect(within(card).getByTestId('readiness-badge')).toHaveTextContent('Catalogued · processing queued')
    expect(within(card).getByRole('link', { name: 'Read Domain-Driven Design' })).toHaveAttribute(
      'href',
      `/books/${sampleCard.id}/read`,
    )
    expect(within(card).getByRole('link', { name: 'Download Domain-Driven Design' })).toHaveAttribute(
      'href',
      `/api/books/${sampleCard.id}/file?download=true`,
    )
  })

  it('shows a placeholder with the title when the book has no cover and a note for unknown authors', () => {
    renderGrid([{ ...sampleCard, hasCover: false, authors: [] }])

    const card = screen.getByTestId('book-card')
    expect(within(card).getByTestId('book-cover-placeholder')).toHaveTextContent('Domain-Driven Design')
    expect(within(card).queryByRole('img')).not.toBeInTheDocument()
    expect(within(card).getByTestId('book-authors')).toHaveTextContent('Author unknown')
  })

  it('flags a book the model could not identify', () => {
    renderGrid([{ ...sampleCard, identificationState: 'FALLBACK' }, { ...sampleCard, id: 'other' }])

    const [fallback, identified] = screen.getAllByTestId('book-card')
    expect(within(fallback!).getByTestId('identification-badge')).toHaveTextContent('Not identified')
    expect(within(identified!).queryByTestId('identification-badge')).not.toBeInTheDocument()
  })

  it('renders one card per book', () => {
    renderGrid([sampleCard, { ...sampleCard, id: '0196a000-0000-7000-8000-000000000002', title: 'Refactoring' }])

    expect(screen.getAllByTestId('book-card')).toHaveLength(2)
  })
})
