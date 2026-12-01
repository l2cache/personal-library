import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { Link, MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import type { PassageSearchRequest, ScopeDocument } from '../../api/client'
import { server } from '../../test/server'
import { resolutionFor, searchResult } from './fixtures'
import { SearchPage } from './SearchPage'

function renderPage(url = '/search') {
  server.use(
    http.post('/api/scopes/resolve', async ({ request }) =>
      HttpResponse.json(resolutionFor((await request.json()) as ScopeDocument)),
    ),
  )
  render(
    <MantineProvider env="test">
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <MemoryRouter initialEntries={[url]}>
          <Link to="/search?book=b7">to a book</Link>
          <SearchPage />
        </MemoryRouter>
      </QueryClientProvider>
    </MantineProvider>,
  )
}

describe('SearchPage', () => {
  it('searches the chosen scope and shows the passages', async () => {
    const user = userEvent.setup()
    const requests: PassageSearchRequest[] = []
    server.use(
      http.post('/api/search/passages', async ({ request }) => {
        requests.push((await request.json()) as PassageSearchRequest)
        return HttpResponse.json(searchResult())
      }),
    )
    renderPage()

    expect(screen.getByTestId('search-submit')).toBeDisabled()
    await user.type(screen.getByTestId('search-query'), '  aggregates  ')
    await user.click(screen.getByTestId('search-submit'))

    expect(await screen.findByTestId('passage')).toHaveTextContent('Aggregates')
    expect(requests).toHaveLength(1)
    expect(requests[0]!.query).toBe('aggregates')
    expect(requests[0]!.scope).toEqual({ kind: 'LIBRARY' })
    expect(requests[0]!.retrieval).toMatchObject({ mode: 'HYBRID', limit: 10, relevance: { enabled: false } })
  })

  it('opens already scoped to a book and sends the search settings the owner changed', async () => {
    const user = userEvent.setup()
    const requests: PassageSearchRequest[] = []
    server.use(
      http.get('/api/books', () => HttpResponse.json({ items: [], nextCursor: null, dangling: { authorIds: [], tagIds: [], categoryIds: [] } })),
      http.post('/api/search/passages', async ({ request }) => {
        requests.push((await request.json()) as PassageSearchRequest)
        return HttpResponse.json(searchResult({ outcome: 'NO_MATCHES', passages: [] }))
      }),
    )
    renderPage('/search?book=b1')

    expect(await screen.findByTestId('scope-summary')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Search settings' }))
    await user.click(await screen.findByRole('switch', { name: /Judge relevance/ }))
    await user.type(screen.getByTestId('search-query'), 'zebra')
    await user.click(screen.getByTestId('search-submit'))

    expect(await screen.findByTestId('no-matches')).toBeInTheDocument()
    expect(requests[0]!.scope).toEqual({ kind: 'BOOK', bookId: 'b1' })
    expect(requests[0]!.retrieval?.relevance?.enabled).toBe(true)
  })

  it('shows the problem of a refused search', async () => {
    const user = userEvent.setup()
    server.use(
      http.post('/api/search/passages', () =>
        HttpResponse.json(
          { status: 400, code: 'QUERY_TOO_LONG', detail: 'The question has more than 20000 characters' },
          { status: 400, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    )
    renderPage()

    await user.type(screen.getByTestId('search-query'), 'x')
    await user.click(screen.getByTestId('search-submit'))

    await waitFor(() => expect(screen.getByTestId('search-error')).toHaveTextContent('more than 20000'))
  })

  it('marks the shown passages as the answer to an earlier search once the question changes', async () => {
    const user = userEvent.setup()
    server.use(http.post('/api/search/passages', () => HttpResponse.json(searchResult())))
    renderPage()

    await user.type(screen.getByTestId('search-query'), 'aggregates')
    await user.click(screen.getByTestId('search-submit'))
    expect(await screen.findByTestId('fresh-results')).toBeInTheDocument()

    await user.type(screen.getByTestId('search-query'), ' and entities')
    expect(screen.getByTestId('stale-results')).toHaveTextContent('Earlier search')

    await user.click(screen.getByTestId('search-submit'))
    expect(await screen.findByTestId('fresh-results')).toBeInTheDocument()
  })

  it('follows a link that scopes the page while it is open', async () => {
    const user = userEvent.setup()
    const requests: PassageSearchRequest[] = []
    server.use(
      http.get('/api/books', () => HttpResponse.json({ items: [], nextCursor: null, dangling: { authorIds: [], tagIds: [], categoryIds: [] } })),
      http.post('/api/search/passages', async ({ request }) => {
        requests.push((await request.json()) as PassageSearchRequest)
        return HttpResponse.json(searchResult())
      }),
    )
    renderPage()

    await user.click(screen.getByRole('link', { name: 'to a book' }))
    await user.type(screen.getByTestId('search-query'), 'x')
    await user.click(screen.getByTestId('search-submit'))

    await waitFor(() => expect(requests).toHaveLength(1))
    expect(requests[0]!.scope).toEqual({ kind: 'BOOK', bookId: 'b7' })
  })
})
