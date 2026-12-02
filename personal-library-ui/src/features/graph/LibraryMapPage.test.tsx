import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { server } from '../../test/server'
import { renderWithProviders } from '../conversations/testRender'
import { A, B, C, CAT_MATH, COLLECTION, D, libraryMap, noReadyMap } from './graphFixtures'
import LibraryMapPage from './LibraryMapPage'

vi.mock('./GraphCanvas', async () => await import('./fakeCanvas'))

let requests: URL[] = []

beforeEach(() => {
  requests = []
  server.use(
    http.get('/api/collections', () => HttpResponse.json({ items: [{ id: COLLECTION, name: 'Linear things', kind: 'MANUAL' }] })),
    http.get('/api/categories', () => HttpResponse.json({ items: [{ id: CAT_MATH, name: 'Mathematics', children: [] }] })),
    http.get('/api/graph/books', ({ request }) => {
      const url = new URL(request.url)
      requests.push(url)
      return HttpResponse.json(libraryMap)
    }),
  )
})

const kinds = () => screen.getAllByTestId('canvas-edge').map((e) => e.getAttribute('data-kind'))

describe('LibraryMapPage', () => {
  it('draws the books and all four kinds of link and says what the service cut', async () => {
    renderWithProviders(<LibraryMapPage />, '/graph')

    expect(await screen.findAllByTestId('canvas-node')).toHaveLength(4)
    expect(screen.getAllByTestId('canvas-edge')).toHaveLength(6)
    expect(new Set(kinds())).toEqual(new Set(['OVERLAP', 'SHARED_CONCEPTS', 'CITES', 'BUILDS_ON']))
    expect(screen.getByTestId('graph-cut')).toHaveTextContent('2 of 6,200 builds on links shown')
    const notes = screen.getAllByTestId('run-note')
    expect(notes.map((n) => n.getAttribute('data-code'))).toEqual(['BOOKS_NOT_READY', 'EDGES_LIMITED'])
    expect(screen.getByTestId('map-counts')).toHaveTextContent('4 books · 6 of 6 links shown')
    expect(screen.getAllByTestId('legend-item').length).toBeGreaterThan(5)
  })

  it('switches a kind of link off and on', async () => {
    const user = userEvent.setup()
    renderWithProviders(<LibraryMapPage />, '/graph')
    await screen.findAllByTestId('canvas-node')

    await user.click(screen.getByTestId('kind-BUILDS_ON'))
    expect(kinds()).not.toContain('BUILDS_ON')
    expect(screen.getAllByTestId('canvas-edge')).toHaveLength(4)

    await user.click(screen.getByTestId('kind-BUILDS_ON'))
    expect(kinds()).toContain('BUILDS_ON')
  })

  it('shows only the strongest share of each kind when asked', async () => {
    const user = userEvent.setup()
    renderWithProviders(<LibraryMapPage />, '/graph')
    await screen.findAllByTestId('canvas-node')

    await user.click(screen.getByText('Strongest half'))

    expect(screen.getAllByTestId('canvas-edge')).toHaveLength(4)
    expect(screen.getByTestId('map-counts')).toHaveTextContent('4 of 6 links shown')
  })

  it('keeps the earlier map under a new filter but says that it is updating', async () => {
    const user = userEvent.setup()
    let release: () => void = () => undefined
    const gate = new Promise<void>((resolve) => {
      release = resolve
    })
    server.use(
      http.get('/api/graph/books', async ({ request }) => {
        requests.push(new URL(request.url))
        if (new URL(request.url).searchParams.has('collectionId')) await gate
        return HttpResponse.json(libraryMap)
      }),
    )
    renderWithProviders(<LibraryMapPage />, '/graph')
    await screen.findAllByTestId('canvas-node')
    expect(screen.queryByTestId('map-updating')).not.toBeInTheDocument()

    await user.click(screen.getByTestId('map-collection'))
    await user.click(await screen.findByRole('option', { name: 'Linear things' }))

    expect(await screen.findByTestId('map-updating')).toBeInTheDocument()
    expect(screen.getAllByTestId('canvas-node')).toHaveLength(4)
    release()
    await waitFor(() => expect(screen.queryByTestId('map-updating')).not.toBeInTheDocument())
  })

  it('says in the legend when no book has a category or a collection', async () => {
    server.use(
      http.get('/api/graph/books', () => HttpResponse.json({ ...libraryMap, nodes: libraryMap.nodes.map((b) => ({ ...b, categories: [] })) })),
    )
    renderWithProviders(<LibraryMapPage />, '/graph')
    await screen.findAllByTestId('canvas-node')

    expect(screen.getByText('No book has a category or a collection: one colour')).toBeInTheDocument()
  })

  it('asks the service for a collection and a category when they are chosen', async () => {
    const user = userEvent.setup()
    renderWithProviders(<LibraryMapPage />, '/graph')
    await screen.findAllByTestId('canvas-node')
    expect(requests[0]!.search).toBe('?perBook=8')

    await user.click(screen.getByTestId('map-collection'))
    await user.click(await screen.findByRole('option', { name: 'Linear things' }))
    await waitFor(() => expect(requests.at(-1)!.searchParams.get('collectionId')).toBe(COLLECTION))

    await user.click(screen.getByTestId('map-category'))
    await user.click(await screen.findByRole('option', { name: 'Mathematics' }))
    await waitFor(() => expect(requests.at(-1)!.searchParams.get('categoryId')).toBe(CAT_MATH))
    expect(requests.at(-1)!.searchParams.get('collectionId')).toBe(COLLECTION)
  })

  it('opens a panel for a selected book with its strongest links and the ways to its reading order and concept map', async () => {
    const user = userEvent.setup()
    renderWithProviders(<LibraryMapPage />, '/graph')
    const nodes = await screen.findAllByTestId('canvas-node')
    expect(screen.getByTestId('map-panel-empty')).toBeInTheDocument()

    await user.click(nodes.find((n) => n.getAttribute('data-id') === A)!)

    const panel = await screen.findByTestId('book-panel')
    expect(within(panel).getByTestId('panel-book-link')).toHaveAttribute('href', `/books/${A}`)
    expect(within(panel).getByTestId('show-reading-order')).toHaveAttribute('href', `/books/${A}/graph?view=order`)
    expect(within(panel).getByTestId('show-concept-map')).toHaveAttribute('href', `/books/${A}/graph?view=concepts`)
    const links = within(panel).getAllByTestId('panel-link')
    expect(links[0]).toHaveAttribute('data-kind', 'CITES')
    expect(links[0]).toHaveTextContent('is cited by')
    expect(links[0]).toHaveTextContent('Programming Pearls')
    expect(screen.getByTestId('graph-canvas')).toHaveAttribute('data-selected', A)
    // a link of the panel selects the other book
    await user.click(within(links[0]!).getByTestId('panel-link-open'))
    expect(screen.getByTestId('graph-canvas')).toHaveAttribute('data-selected', C)
  })

  it('marks a book read in part in the panel', async () => {
    const user = userEvent.setup()
    renderWithProviders(<LibraryMapPage />, '/graph')
    const nodes = await screen.findAllByTestId('canvas-node')
    const partial = nodes.find((n) => n.getAttribute('data-id') === D)!
    expect(partial).toHaveAttribute('data-border', 'dashed')

    await user.click(partial)

    expect(await screen.findByTestId('panel-partial')).toHaveTextContent('Read in part')
  })

  it('finds a book with the search box and selects it', async () => {
    const user = userEvent.setup()
    renderWithProviders(<LibraryMapPage />, '/graph')
    await screen.findAllByTestId('canvas-node')

    await user.type(screen.getByTestId('map-search'), 'matrix')
    await user.click(await screen.findByRole('option', { name: 'Matrix Analysis' }))

    expect(screen.getByTestId('graph-canvas')).toHaveAttribute('data-selected', B)
    expect(await screen.findByTestId('book-panel')).toHaveTextContent('Matrix Analysis')
    expect(document.body.dataset.focused).toBe(B)
  })

  it('lists the same books and links in tables for keyboard users', async () => {
    const user = userEvent.setup()
    renderWithProviders(<LibraryMapPage />, '/graph')
    await screen.findAllByTestId('canvas-node')

    await user.click(screen.getByTestId('map-table-tab'))

    expect(await screen.findAllByTestId('graph-node-row')).toHaveLength(4)
    expect(screen.getAllByTestId('graph-node-row')[0]).toHaveTextContent('Mathematics')
    expect(screen.getAllByTestId('graph-node-row')[3]).toHaveTextContent('No category')
    expect(screen.getAllByTestId('graph-edge-row')).toHaveLength(6)
    await user.click(within(screen.getAllByTestId('graph-node-row')[1]!).getByRole('button'))
    expect(await screen.findByTestId('book-panel')).toHaveTextContent('Matrix Analysis')
  })

  it('preselects the book named in the address', async () => {
    renderWithProviders(<LibraryMapPage />, `/graph?book=${B}`)

    expect(await screen.findByTestId('book-panel')).toHaveTextContent('Matrix Analysis')
  })

  it('says that no book is ready for discovery', async () => {
    server.use(http.get('/api/graph/books', () => HttpResponse.json(noReadyMap)))
    renderWithProviders(<LibraryMapPage />, '/graph')

    expect(await screen.findByTestId('map-empty')).toHaveTextContent('No book is ready for discovery yet')
    expect(screen.queryByTestId('graph-canvas')).not.toBeInTheDocument()
  })

  it('says when the collection and category hold no ready book', async () => {
    server.use(http.get('/api/graph/books', () => HttpResponse.json({ ...libraryMap, inScope: 0, nodes: [], edges: [] })))
    renderWithProviders(<LibraryMapPage />, '/graph')

    expect(await screen.findByTestId('map-no-books')).toBeInTheDocument()
  })

  it('shows the problem when the map cannot be read, with a way to try again', async () => {
    const user = userEvent.setup()
    let failing = true
    server.use(
      http.get('/api/graph/books', () =>
        failing ? HttpResponse.json({ code: 'DISCOVERY_INPUT_INVALID', detail: 'perBook is between 1 and 50' }, { status: 400 }) : HttpResponse.json(libraryMap),
      ),
    )
    renderWithProviders(<LibraryMapPage />, '/graph')

    expect(await screen.findByTestId('graph-error')).toHaveTextContent('perBook is between 1 and 50')
    failing = false
    await user.click(screen.getByRole('button', { name: 'Try again' }))
    expect(await screen.findAllByTestId('canvas-node')).toHaveLength(4)
  })
})
