import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter, useLocation } from 'react-router'
import { describe, expect, it } from 'vitest'
import { App } from '../../app/App'
import { noDangling, sampleCollection } from '../../test/handlers'
import { server } from '../../test/server'

function Where() {
  return <div data-testid="where">{useLocation().pathname}</div>
}

function renderAt(path: string) {
  render(
    <MantineProvider env="test">
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <MemoryRouter initialEntries={[path]}>
          <App />
          <Where />
        </MemoryRouter>
      </QueryClientProvider>
    </MantineProvider>,
  )
}

const java = sampleCollection({ id: 'c-java', name: 'Java', bookCount: 3 })
const cafe = sampleCollection({ id: 'c-cafe', name: 'Café Reading', kind: 'SMART', bookCount: 2 })
const broken = sampleCollection({
  id: 'c-broken',
  name: 'Broken',
  kind: 'SMART',
  state: 'NEEDS_ATTENTION',
  bookCount: 0,
  dangling: { ...noDangling, tagIds: ['gone'] },
})

function serve(items = [java, cafe, broken]) {
  server.use(
    http.get('/api/collections', () => HttpResponse.json({ items })),
    http.get('/api/collections/:id', ({ params }) => {
      const found = items.find((c) => c.id === params.id)
      return found ? HttpResponse.json(found) : HttpResponse.json({}, { status: 404 })
    }),
    http.get('/api/collections/:id/books', () =>
      HttpResponse.json({ items: [], nextCursor: null, dangling: noDangling }),
    ),
  )
}

const list = () => screen.findByRole('navigation', { name: 'Collections' })

describe('collections page', () => {
  it('lists the collections with kind, count and attention marker, and a hint when none is selected', async () => {
    serve()
    renderAt('/collections')
    const nav = await list()
    expect(await within(nav).findAllByTestId('collection-link')).toHaveLength(3)
    expect(within(nav).getByRole('link', { name: /Café Reading/ })).toHaveTextContent('Smart')
    expect(within(nav).getByRole('link', { name: /Java/ })).toHaveTextContent('3')
    expect(within(nav).getByRole('link', { name: /Broken/ })).toHaveTextContent('! 0')
    expect(screen.getByText('Select a collection to see its books.')).toBeInTheDocument()
  })

  it('keeps the collections out of the navbar and offers one Collections item', async () => {
    serve()
    renderAt('/')
    const main = await screen.findByRole('navigation', { name: 'Main' })
    expect(within(main).getByRole('link', { name: 'Collections' })).toHaveAttribute('href', '/collections')
    expect(within(main).queryByText('Java')).not.toBeInTheDocument()
    expect(screen.queryByRole('navigation', { name: 'Collections' })).not.toBeInTheDocument()
  })

  it('highlights the selected collection and shows its page beside the list', async () => {
    serve()
    renderAt('/collections/c-cafe')
    expect(await screen.findByTestId('collection-title')).toHaveTextContent('Café Reading')
    const nav = await list()
    const link = await within(nav).findByRole('link', { name: /Café Reading/ })
    expect(link).toHaveAttribute('aria-current', 'page')
    expect(within(nav).getByRole('link', { name: /Java/ })).not.toHaveAttribute('aria-current')
  })

  it('selecting another collection keeps the list mounted', async () => {
    serve()
    const user = userEvent.setup()
    renderAt('/collections/c-java')
    const nav = await list()
    const javaLink = await within(nav).findByRole('link', { name: /Java/ })
    await user.click(within(nav).getByRole('link', { name: /Café Reading/ }))
    expect(await screen.findByTestId('where')).toHaveTextContent('/collections/c-cafe')
    expect(javaLink).toBeInTheDocument()
    await waitFor(() => expect(screen.getByTestId('collection-title')).toHaveTextContent('Café Reading'))
  })

  it('filters by name ignoring case and accents, and says when nothing matches', async () => {
    serve()
    const user = userEvent.setup()
    renderAt('/collections')
    const nav = await list()
    await within(nav).findAllByTestId('collection-link')
    await user.type(screen.getByLabelText('Filter collections'), 'CAFE')
    expect(within(nav).getAllByTestId('collection-link')).toHaveLength(1)
    expect(within(nav).getByRole('link', { name: /Café Reading/ })).toBeInTheDocument()
    await user.clear(screen.getByLabelText('Filter collections'))
    await user.type(screen.getByLabelText('Filter collections'), 'zzz')
    expect(within(nav).queryAllByTestId('collection-link')).toHaveLength(0)
    expect(screen.getByText('No collection matches the filter.')).toBeInTheDocument()
  })

  it('says so when there are no collections', async () => {
    serve([])
    renderAt('/collections')
    expect(await screen.findByText('No collections yet.')).toBeInTheDocument()
  })

  it('creates a manual collection and opens it', async () => {
    serve()
    const created = sampleCollection({ id: 'c-new', name: 'Fresh' })
    server.use(
      http.post('/api/collections', async ({ request }) => {
        expect(await request.json()).toMatchObject({ name: 'Fresh', kind: 'MANUAL' })
        return HttpResponse.json(created, { status: 201 })
      }),
      http.get('/api/collections/c-new', () => HttpResponse.json(created)),
    )
    const user = userEvent.setup()
    renderAt('/collections')
    await list()
    await user.click(screen.getByRole('button', { name: '+ New collection' }))
    await user.type(screen.getByLabelText('Collection name'), 'Fresh{Enter}')
    await waitFor(() => expect(screen.getByTestId('where')).toHaveTextContent('/collections/c-new'))
  })

  it('shows the refusal when the name is taken', async () => {
    serve()
    server.use(
      http.post('/api/collections', () =>
        HttpResponse.json({ title: 'Conflict', detail: 'A collection with this name exists.' }, { status: 409 }),
      ),
    )
    const user = userEvent.setup()
    renderAt('/collections')
    await list()
    await user.click(screen.getByRole('button', { name: '+ New collection' }))
    await user.type(screen.getByLabelText('Collection name'), 'Java{Enter}')
    expect(await screen.findByText(/exists|could not be created/)).toBeInTheDocument()
  })

  it('goes back to the list after deleting the selected collection', async () => {
    serve()
    server.use(http.delete('/api/collections/c-java', () => new HttpResponse(null, { status: 204 })))
    const user = userEvent.setup()
    renderAt('/collections/c-java')
    await screen.findByTestId('collection-title')
    await user.click(screen.getByRole('button', { name: 'Delete' }))
    await user.click(await screen.findByRole('button', { name: 'Delete collection' }))
    await waitFor(() => expect(screen.getByTestId('where')).toHaveTextContent(/^\/collections$/))
  })
})
