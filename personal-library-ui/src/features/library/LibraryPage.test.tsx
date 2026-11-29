import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter, useLocation, useNavigate } from 'react-router'
import { describe, expect, it } from 'vitest'
import { booksHandler, sampleBook, sampleCard, type BookCard, uploadHandler } from '../../test/handlers'
import { server } from '../../test/server'
import { LibraryPage } from './LibraryPage'

function Location() {
  const location = useLocation()
  const navigate = useNavigate()
  return (
    <>
      <span data-testid="location">{location.search}</span>
      <button onClick={() => void navigate(-1)}>history back</button>
    </>
  )
}

function renderPage(path = '/') {
  render(
    <MantineProvider>
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <MemoryRouter initialEntries={[path]}>
          <LibraryPage />
          <Location />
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

  it('searches while typing and puts the search in the address bar', async () => {
    const requests: URL[] = []
    server.use(booksHandler([sampleCard], 10, (url) => requests.push(url)))
    renderPage('/?tag=t1&favorite=true')
    const user = userEvent.setup()

    await screen.findByText('Domain-Driven Design')
    expect(requests[0]!.searchParams.getAll('tag')).toEqual(['t1'])
    expect(requests[0]!.searchParams.get('favorite')).toBe('true')
    expect(screen.getByRole('button', { name: 'Filters (2)' })).toBeInTheDocument()

    await user.type(screen.getByLabelText('Search books'), 'domain')
    await waitFor(() => expect(requests.at(-1)!.searchParams.get('q')).toBe('domain'))
    expect(requests.at(-1)!.searchParams.getAll('tag')).toEqual(['t1'])
    expect(screen.getByTestId('location')).toHaveTextContent('q=domain')
  })

  it('says nothing matches when a search finds no book, and Clear brings the library back', async () => {
    server.use(
      http.get('/api/books', ({ request }) =>
        HttpResponse.json({
          items: new URL(request.url).searchParams.has('q') ? [] : [sampleCard],
          nextCursor: null,
        }),
      ),
    )
    renderPage('/?q=zzz')
    const user = userEvent.setup()

    expect(await screen.findByRole('heading', { name: 'No books match' })).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Clear' }))
    expect(await screen.findByText('Domain-Driven Design')).toBeInTheDocument()
    expect(screen.getByLabelText('Search books')).toHaveValue('')
  })

  it('marks a favorite and sets the reading status from the card', async () => {
    const sent: unknown[] = []
    server.use(
      booksHandler([sampleCard]),
      http.put(`/api/books/${sampleCard.id}/reading-state`, async ({ request }) => {
        const body = await request.json()
        sent.push(body)
        return HttpResponse.json({
          favorite: true,
          readingStatus: 'READING',
        })
      }),
    )
    renderPage()
    const user = userEvent.setup()

    await user.click(
      await screen.findByRole('button', {
        name: 'Add Domain-Driven Design to favorites',
      }),
    )
    await user.selectOptions(screen.getByLabelText('Reading status of Domain-Driven Design'), 'READING')

    await waitFor(() => expect(sent).toEqual([{ favorite: true }, { readingStatus: 'READING' }]))
  })

  it('adds a history entry for a filter change, so the back button returns to the previous search', async () => {
    server.use(booksHandler([sampleCard]))
    renderPage('/?favorite=true')
    const user = userEvent.setup()
    await screen.findByText('Domain-Driven Design')

    await user.click(screen.getByRole('button', { name: 'Filters (1)' }))
    await user.selectOptions(await screen.findByLabelText('Favorites'), 'false')
    expect(screen.getByTestId('location')).toHaveTextContent('favorite=false')
    await user.click(screen.getByRole('button', { name: 'history back' }))

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('favorite=true'))
  })

  it('tells the owner that deleted tags, authors or categories in the search are ignored', async () => {
    server.use(
      http.get('/api/books', () =>
        HttpResponse.json({
          items: [sampleCard],
          nextCursor: null,
          dangling: { authorIds: [], tagIds: ['gone'], categoryIds: [] },
        }),
      ),
    )
    renderPage('/?tag=gone')

    expect(await screen.findByTestId('dangling-filters')).toHaveTextContent('1 tag no longer exist')
  })

  it('updates the card in the cached grid when the favourite is toggled, without reloading the pages', async () => {
    let listRequests = 0
    server.use(
      http.get('/api/books', () => {
        listRequests++
        return HttpResponse.json({
          items: [sampleCard],
          nextCursor: null,
          dangling: { authorIds: [], tagIds: [], categoryIds: [] },
        })
      }),
      http.put(`/api/books/${sampleCard.id}/reading-state`, () =>
        HttpResponse.json({ favorite: true, readingStatus: 'UNREAD' }),
      ),
    )
    renderPage()
    const user = userEvent.setup()

    await user.click(
      await screen.findByRole('button', {
        name: 'Add Domain-Driven Design to favorites',
      }),
    )

    expect(
      await screen.findByRole('button', {
        name: 'Remove Domain-Driven Design from favorites',
      }),
    ).toBeInTheDocument()
    expect(listRequests).toBe(1)
  })

  it('selects books and asks about them in a new conversation', async () => {
    const cards: BookCard[] = ['A', 'B', 'C'].map((name, i) => ({ ...sampleCard, id: `book-${i}`, title: `Book ${name}` }))
    server.use(booksHandler(cards))
    renderPage()
    const user = userEvent.setup()
    await screen.findByText('Book A')

    expect(screen.queryByTestId('book-select-box')).not.toBeInTheDocument()
    await user.click(screen.getByTestId('select-books-toggle'))
    expect(screen.getByTestId('ask-about-books')).toBeDisabled()
    await user.click(screen.getByRole('checkbox', { name: 'Select Book A' }))
    await user.click(screen.getByRole('checkbox', { name: 'Select Book C' }))
    expect(screen.getByTestId('ask-about-books')).toHaveTextContent('Ask about these books (2)')
    await user.click(screen.getByRole('checkbox', { name: 'Select Book C' }))
    await user.click(screen.getByRole('checkbox', { name: 'Select Book B' }))
    await user.click(screen.getByTestId('ask-about-books'))

    expect(screen.getByTestId('location')).toHaveTextContent('?books=book-0&books=book-1')
  })
})
