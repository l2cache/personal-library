import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { fireEvent, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import type { SuggestedShelf } from '../../api/client'
import { server } from '../../test/server'
import type { CategoryNode } from '../../test/handlers'
import { SuggestedShelvesPage } from './SuggestedShelves'

const big: SuggestedShelf = {
  path: 'computing/software engineering',
  parentName: 'Computing',
  name: 'Software engineering',
  bookCount: 7,
  sampleTitles: ['Alpha', 'Beta', 'Gamma'],
  existingCategoryId: null,
}
const small: SuggestedShelf = {
  path: 'management/leadership',
  parentName: 'Management',
  name: 'Leadership',
  bookCount: 1,
  sampleTitles: ['Lead'],
  existingCategoryId: null,
}
const ai: CategoryNode = {
  id: '0196a000-0000-7000-8000-0000000000a2',
  parentId: '0196a000-0000-7000-8000-0000000000a1',
  name: 'Artificial intelligence',
  ordinal: 0,
  bookCount: 0,
  children: [],
}
const computing: CategoryNode = {
  id: '0196a000-0000-7000-8000-0000000000a1',
  parentId: null,
  name: 'Computing',
  ordinal: 0,
  bookCount: 0,
  children: [ai],
}

function setup(shelves: SuggestedShelf[]) {
  const posts: { url: string; body: unknown }[] = []
  let current = shelves
  server.use(
    http.get('/api/category-suggestions/shelves', () =>
      HttpResponse.json({
        items: current,
        totalShelves: current.length,
        totalBooks: current.reduce((n, s) => n + s.bookCount, 0),
      }),
    ),
    http.get('/api/category-suggestions/shelves/books', () =>
      HttpResponse.json({
        items: ['Alpha', 'Beta', 'Gamma', 'Delta', 'Epsilon', 'Zeta', 'Eta'].map((title, i) => ({
          bookId: `0196a000-0000-7000-8000-00000000010${i}`,
          title,
        })),
        total: 7,
      }),
    ),
    http.get('/api/categories', () => HttpResponse.json({ items: [computing] })),
    http.post('/api/category-suggestions/shelves/:action', async ({ request, params }) => {
      const body = (await request.json()) as { paths: string[] }
      posts.push({ url: String(params.action), body })
      current = current.filter((s) => !body.paths.includes(s.path))
      return HttpResponse.json({ results: body.paths.map((path) => ({ path, categoryId: null, books: 1 })) })
    }),
  )
  render(
    <MantineProvider>
      <MemoryRouter>
        <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
          <SuggestedShelvesPage />
        </QueryClientProvider>
      </MemoryRouter>
    </MantineProvider>,
  )
  return posts
}

describe('suggested shelves', () => {
  it('lists the shelves with counts and titles, and shows every book on request', async () => {
    setup([big, small])
    const [first, second] = (await screen.findAllByTestId('suggested-shelf')) as [HTMLElement, HTMLElement]
    const rows = [first, second]
    expect(rows.map((r) => within(r).getByTestId('shelf-name').textContent)).toEqual([
      'Computing / Software engineering',
      'Management / Leadership',
    ])
    expect(within(first).getByTestId('shelf-count')).toHaveTextContent('7 books')
    expect(within(first).getByTestId('shelf-titles')).toHaveTextContent('Alpha · Beta · Gamma · and 4 more')
    expect(screen.getByTestId('shelves-total')).toHaveTextContent('2 shelves, 8 books')

    await userEvent.setup().click(within(first).getByRole('button', { name: 'Show all 7 books' }))
    expect(await within(first).findByText(/Delta/)).toBeInTheDocument()
    expect(within(second).queryByRole('button', { name: /Show all/ })).not.toBeInTheDocument()
  })

  it('accepts one shelf by its path and drops it from the list', async () => {
    const posts = setup([big, small])
    const user = userEvent.setup()
    await user.click(await screen.findByRole('button', { name: 'Accept shelf Computing / Software engineering' }))
    await screen.findByText('1 shelves, 1 books')
    expect(posts).toEqual([{ url: 'accept', body: { paths: [big.path] } }])
    expect(screen.queryByText('Computing / Software engineering')).not.toBeInTheDocument()
  })

  it('renames before accepting', async () => {
    const posts = setup([big])
    const user = userEvent.setup()
    await user.click(await screen.findByRole('button', { name: 'Rename shelf Computing / Software engineering' }))
    const form = screen.getByTestId('shelf-rename')
    await user.clear(within(form).getByLabelText('Subcategory'))
    await user.type(within(form).getByLabelText('Subcategory'), 'Engineering')
    await user.click(within(form).getByRole('button', { name: /under the new name/ }))
    await screen.findByText('No suggested categories to review.')
    expect(posts[0]?.body).toEqual({ paths: [big.path], parentName: 'Computing', name: 'Engineering' })
  })

  it('accepts into an existing category', async () => {
    const posts = setup([big])
    const user = userEvent.setup()
    await user.click(await screen.findByRole('button', { name: /into an existing category/ }))
    const merge = screen.getByTestId('shelf-merge')
    await user.click(within(merge).getByLabelText('Existing category', { selector: 'input' }))
    await user.click(await screen.findByRole('option', { name: 'Computing / Artificial intelligence', hidden: true }))
    await user.click(within(merge).getByRole('button', { name: /into the chosen category/ }))
    await screen.findByText('No suggested categories to review.')
    expect(posts[0]?.body).toEqual({ paths: [big.path], categoryId: ai.id })
  })

  it('dismisses and never suggests a shelf', async () => {
    const posts = setup([big, small])
    const user = userEvent.setup()
    await user.click(await screen.findByRole('button', { name: 'Dismiss shelf Management / Leadership' }))
    await screen.findByText('1 shelves, 7 books')
    await user.click(screen.getByRole('button', { name: 'Never suggest shelf Computing / Software engineering' }))
    await screen.findByText('No suggested categories to review.')
    expect(posts.map((p) => p.url)).toEqual(['dismiss', 'never'])
  })

  it('accepts the selected shelves in one request', async () => {
    const posts = setup([big, small])
    const user = userEvent.setup()
    await user.click(await screen.findByLabelText('Select shelf Computing / Software engineering'))
    await user.click(screen.getByLabelText('Select shelf Management / Leadership'))
    await user.click(screen.getByRole('button', { name: 'Accept 2 selected' }))
    await screen.findByText('No suggested categories to review.')
    expect(posts).toEqual([{ url: 'accept', body: { paths: [big.path, small.path] } }])
  })

  it('sends a selection of more than 50 shelves in batches of 50', async () => {
    const many: SuggestedShelf[] = Array.from({ length: 51 }, (_, i) => ({
      ...small,
      path: `topic/shelf ${i}`,
      parentName: 'Topic',
      name: `Shelf ${i}`,
    }))
    const posts = setup(many)
    const user = userEvent.setup()
    for (let i = 0; i < 51; i++) {
      fireEvent.click(await screen.findByLabelText(`Select shelf Topic / Shelf ${i}`))
    }
    await user.click(screen.getByRole('button', { name: 'Accept 51 selected' }))
    await screen.findByText('No suggested categories to review.')
    expect(posts.map((p) => (p.body as { paths: string[] }).paths.length)).toEqual([50, 1])
  }, 20_000)

  it('lists the books of a large shelf a page at a time, up to the 1000 the service returns', async () => {
    const total = 1200
    setup([{ ...big, bookCount: total, sampleTitles: ['Alpha'] }])
    const limits: number[] = []
    server.use(
      http.get('/api/category-suggestions/shelves/books', ({ request }) => {
        const limit = Number(new URL(request.url).searchParams.get('limit'))
        limits.push(limit)
        // the service refuses a limit above 1000
        if (limit > 1000) return HttpResponse.json({ code: 'LIMIT_INVALID', detail: 'limit' }, { status: 400 })
        return HttpResponse.json({
          items: Array.from({ length: Math.min(limit, total) }, (_, i) => ({
            bookId: `0196a000-0000-7000-8000-${String(i).padStart(12, '0')}`,
            title: `Book ${i}`,
          })),
          total,
        })
      }),
    )
    const user = userEvent.setup()
    await user.click(await screen.findByRole('button', { name: `Show all ${total} books` }))
    for (const shown of [200, 400, 600, 800]) {
      await user.click(await screen.findByRole('button', { name: `Show more (${shown} of ${total} shown)` }))
    }
    expect(await screen.findByText(`first 1000 of ${total} shown`)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Show more/ })).not.toBeInTheDocument()
    expect(limits).toEqual([200, 400, 600, 800, 1000])
    expect(screen.queryByText('The books could not be loaded.')).not.toBeInTheDocument()
  })

  it('keeps the shelves of finished batches when a later batch fails', async () => {
    const many: SuggestedShelf[] = Array.from({ length: 51 }, (_, i) => ({
      ...small,
      path: `topic/shelf ${i}`,
      parentName: 'Topic',
      name: `Shelf ${i}`,
    }))
    setup(many)
    let calls = 0
    server.use(
      http.post('/api/category-suggestions/shelves/accept', async ({ request }) => {
        const body = (await request.json()) as { paths: string[] }
        calls++
        if (calls === 2) return HttpResponse.json({ code: 'BOOM', detail: 'The store is down' }, { status: 500 })
        return HttpResponse.json({ results: body.paths.map((path) => ({ path, categoryId: null, books: 1, error: null })) })
      }),
    )
    for (let i = 0; i < 51; i++) {
      fireEvent.click(await screen.findByLabelText(`Select shelf Topic / Shelf ${i}`))
    }
    await userEvent.setup().click(screen.getByRole('button', { name: 'Accept 51 selected' }))
    const alert = await screen.findByTestId('shelves-failed')
    expect(alert).toHaveTextContent('50 of 51 shelves accepted')
    expect(alert).toHaveTextContent('topic/shelf 50')
    expect(alert).toHaveTextContent('The store is down')
  }, 20_000)

  it('says which shelf stopped early and reloads the list', async () => {
    setup([big, small])
    server.use(
      http.post('/api/category-suggestions/shelves/accept', () =>
        HttpResponse.json({
          results: [
            { path: big.path, categoryId: null, books: 3, error: 'A category with this name exists already' },
            { path: small.path, categoryId: null, books: 1, error: null },
          ],
        }),
      ),
    )
    const user = userEvent.setup()
    await user.click(await screen.findByLabelText('Select shelf Computing / Software engineering'))
    await user.click(screen.getByLabelText('Select shelf Management / Leadership'))
    await user.click(screen.getByRole('button', { name: 'Accept 2 selected' }))
    expect(await screen.findByTestId('shelves-failed')).toHaveTextContent(
      `${big.path}: A category with this name exists already`,
    )
  })
})
