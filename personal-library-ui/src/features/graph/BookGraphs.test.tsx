import { screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'
import { server } from '../../test/server'
import { renderWithProviders } from '../conversations/testRender'
import { BookConceptMap } from './BookConceptMap'
import { BookGraphSection } from './BookGraphSection'
import {
  A,
  B,
  CONCEPT_VECTOR,
  conceptGraph,
  dependencies,
  noDependencies,
  notReadyDependencies,
} from './graphFixtures'
import { ReadingOrder } from './ReadingOrder'

vi.mock('./GraphCanvas', async () => await import('./fakeCanvas'))

describe('ReadingOrder', () => {
  it('lays the layers out from the foundations on the left to the builders on the right', async () => {
    server.use(http.get('/api/books/:id/dependencies', () => HttpResponse.json(dependencies)))
    renderWithProviders(<ReadingOrder bookId={B} />)

    const nodes = await screen.findAllByTestId('canvas-node')
    const x = (id: string) => Number(nodes.find((n) => n.getAttribute('data-id') === id)!.getAttribute('data-x'))
    expect(screen.getByTestId('graph-canvas')).toHaveAttribute('data-layout', 'preset')
    expect(x(A)).toBeLessThan(x(B))
    expect(nodes).toHaveLength(3)
    // the two edges of the 2-cycle are both there
    const builds = screen.getAllByTestId('canvas-edge').filter((e) => e.getAttribute('data-kind') === 'BUILDS_ON')
    expect(builds).toHaveLength(3)
    expect(screen.getByTestId('run-note')).toHaveAttribute('data-code', 'BOOKS_PARTLY_READ')
  })

  it('asks for two steps when the reader wants them', async () => {
    const depths: string[] = []
    server.use(
      http.get('/api/books/:id/dependencies', ({ request }) => {
        depths.push(new URL(request.url).searchParams.get('depth') ?? '')
        return HttpResponse.json(dependencies)
      }),
    )
    const user = userEvent.setup()
    renderWithProviders(<ReadingOrder bookId={B} />)
    await screen.findAllByTestId('canvas-node')

    await user.click(screen.getByText('Two steps'))

    await screen.findAllByTestId('canvas-node')
    expect(depths).toEqual(['1', '2'])
  })

  it('shows the evidence of a builds-on edge: the prerequisite, what it is needed for and where it is taught and needed', async () => {
    server.use(http.get('/api/books/:id/dependencies', () => HttpResponse.json(dependencies)))
    const user = userEvent.setup()
    renderWithProviders(<ReadingOrder bookId={B} />)
    const edges = await screen.findAllByTestId('canvas-edge')

    await user.click(edges.find((e) => e.getAttribute('data-id') === `BUILDS_ON:${B}>${A}`)!)

    const panel = await screen.findByTestId('evidence-panel')
    expect(panel).toHaveTextContent('“Matrix Analysis” builds on “Linear Algebra Done Right”')
    expect(panel).toHaveTextContent('7 prerequisite concepts')
    expect(panel).toHaveTextContent('the 1 that more books state are listed')
    expect(within(panel).getByTestId('evidence-prerequisite')).toHaveAttribute('href', expect.stringMatching(/\/concepts\/.*51\/graph$/))
    expect(within(panel).getByTestId('evidence-needed-for')).toHaveTextContent('Eigenvalue')
    expect(within(panel).getByTestId('evidence-taught-in')).toHaveTextContent('Linear Algebra Done Right')
    const links = within(panel).getAllByTestId('evidence-reader-link')
    expect(links[0]).toHaveAttribute('href', `/books/${A}/read?page=12`)
    expect(links[1]).toHaveAttribute('href', `/books/${B}/read?page=40`)
    expect(within(panel).getByTestId('evidence-mutual')).toBeInTheDocument()
  })

  it('lists the cited works of a citation edge with the link to where the book names them', async () => {
    server.use(http.get('/api/books/:id/dependencies', () => HttpResponse.json(dependencies)))
    const user = userEvent.setup()
    renderWithProviders(<ReadingOrder bookId={B} />)
    const edges = await screen.findAllByTestId('canvas-edge')

    await user.click(edges.find((e) => e.getAttribute('data-kind') === 'CITES')!)

    const work = await screen.findByTestId('evidence-work')
    expect(work).toHaveTextContent('Linear Algebra (1996) · named 3 times')
    expect(within(work).getByTestId('evidence-reader-link')).toHaveAttribute('href', `/books/${B}/read?page=77`)
  })

  it('says that an edge without evidence carries none', async () => {
    server.use(http.get('/api/books/:id/dependencies', () => HttpResponse.json(dependencies)))
    const user = userEvent.setup()
    renderWithProviders(<ReadingOrder bookId={B} />)
    const edges = await screen.findAllByTestId('canvas-edge')

    await user.click(edges.find((e) => e.getAttribute('data-id') === `BUILDS_ON:${A}>${B}`)!)

    expect(await screen.findByTestId('evidence-none')).toBeInTheDocument()
  })

  it('selects a book and offers its own reading order', async () => {
    server.use(http.get('/api/books/:id/dependencies', () => HttpResponse.json(dependencies)))
    const user = userEvent.setup()
    renderWithProviders(<ReadingOrder bookId={B} />)
    const nodes = await screen.findAllByTestId('canvas-node')

    await user.click(nodes.find((n) => n.getAttribute('data-id') === A)!)

    const panel = await screen.findByTestId('order-node-panel')
    expect(within(panel).getByTestId('order-node-link')).toHaveAttribute('href', `/books/${A}`)
    expect(within(panel).getByTestId('order-from-here')).toHaveAttribute('href', `/books/${A}/graph?view=order`)
  })

  it('lists the books and edges in a table, with a way to open the evidence', async () => {
    server.use(http.get('/api/books/:id/dependencies', () => HttpResponse.json(dependencies)))
    const user = userEvent.setup()
    renderWithProviders(<ReadingOrder bookId={B} />)
    await screen.findAllByTestId('canvas-node')

    await user.click(screen.getByTestId('order-table-tab'))
    const rows = await screen.findAllByTestId('graph-edge-row')
    expect(rows).toHaveLength(4)
    await user.click(within(rows[0]!).getByRole('button', { name: 'Show evidence' }))

    expect(await screen.findByTestId('evidence-panel')).toBeInTheDocument()
  })

  it('says when the book is linked to no other', async () => {
    server.use(http.get('/api/books/:id/dependencies', () => HttpResponse.json(noDependencies)))
    renderWithProviders(<ReadingOrder bookId={B} />)

    expect(await screen.findByTestId('order-empty')).toHaveTextContent('No other book teaches what this book needs')
    expect(screen.queryByTestId('graph-canvas')).not.toBeInTheDocument()
  })

  it('says when the book is not ready for discovery', async () => {
    server.use(http.get('/api/books/:id/dependencies', () => HttpResponse.json(notReadyDependencies)))
    renderWithProviders(<ReadingOrder bookId={B} />)

    expect(await screen.findByTestId('order-not-ready')).toHaveTextContent('not ready for discovery')
  })

  it('shows a failed read as an error', async () => {
    server.use(http.get('/api/books/:id/dependencies', () => HttpResponse.json({ code: 'BOOK_NOT_FOUND', detail: 'There is no book' }, { status: 404 })))
    renderWithProviders(<ReadingOrder bookId={B} />)

    expect(await screen.findByTestId('graph-error')).toHaveTextContent('There is no book')
  })
})

describe('BookConceptMap', () => {
  it('draws the concepts and relations, marks the shared ones and says what is outside', async () => {
    server.use(http.get('/api/books/:id/concept-graph', () => HttpResponse.json(conceptGraph)))
    renderWithProviders(<BookConceptMap bookId={B} />)

    const nodes = await screen.findAllByTestId('canvas-node')
    expect(nodes).toHaveLength(3)
    expect(screen.getAllByTestId('canvas-edge').map((e) => e.getAttribute('data-kind')).sort()).toEqual(['CONTRASTS_WITH', 'PART_OF', 'PREREQUISITE_OF'])
    expect(screen.getByTestId('concept-counts')).toHaveTextContent('3 of 900 concepts · 3 of 3 relations shown')
    expect(screen.getByTestId('run-note')).toHaveAttribute('data-code', 'CONCEPTS_LIMITED')
    expect(screen.getAllByTestId('legend-item').length).toBeGreaterThanOrEqual(7)
  })

  it('switches a type of relation off', async () => {
    server.use(http.get('/api/books/:id/concept-graph', () => HttpResponse.json(conceptGraph)))
    const user = userEvent.setup()
    renderWithProviders(<BookConceptMap bookId={B} />)
    await screen.findAllByTestId('canvas-node')

    await user.click(screen.getByTestId('relation-PART_OF'))

    expect(screen.getAllByTestId('canvas-edge').map((e) => e.getAttribute('data-kind'))).not.toContain('PART_OF')
    expect(screen.getByTestId('concept-counts')).toHaveTextContent('2 of 3 relations shown')
  })

  it('shows the place of a concept in the reader and a way to explore it', async () => {
    server.use(http.get('/api/books/:id/concept-graph', () => HttpResponse.json(conceptGraph)))
    const user = userEvent.setup()
    renderWithProviders(<BookConceptMap bookId={B} />)
    const nodes = await screen.findAllByTestId('canvas-node')

    await user.click(nodes.find((n) => n.getAttribute('data-id') === CONCEPT_VECTOR)!)

    const panel = await screen.findByTestId('concept-panel')
    expect(within(panel).getByTestId('concept-panel-name')).toHaveTextContent('Vector space')
    expect(within(panel).getByTestId('concept-reader-link')).toHaveAttribute('href', `/books/${B}/read?page=12`)
    expect(within(panel).getByTestId('explore-concept')).toHaveAttribute('href', `/concepts/${CONCEPT_VECTOR}/graph`)
    expect(within(panel).getByTestId('concept-other-books')).toHaveTextContent('also in 3 other books')
  })

  it('asks for the number of concepts chosen', async () => {
    const limits: string[] = []
    server.use(
      http.get('/api/books/:id/concept-graph', ({ request }) => {
        limits.push(new URL(request.url).searchParams.get('limit') ?? '')
        return HttpResponse.json(conceptGraph)
      }),
    )
    const user = userEvent.setup()
    renderWithProviders(<BookConceptMap bookId={B} />)
    await screen.findAllByTestId('canvas-node')

    await user.click(screen.getByTestId('concept-limit'))
    await user.click(await screen.findByRole('option', { name: '120' }))

    await screen.findAllByTestId('canvas-node')
    expect(limits).toEqual(['60', '120'])
  })

  it('says when the book has no concepts, is not ready, or cannot be read', async () => {
    server.use(http.get('/api/books/:id/concept-graph', () => HttpResponse.json({ ...conceptGraph, nodes: [], edges: [], concepts: 0 })))
    const view = renderWithProviders(<BookConceptMap bookId={B} />)
    expect(await screen.findByTestId('concepts-empty')).toBeInTheDocument()
    view.unmount()

    server.use(http.get('/api/books/:id/concept-graph', () => HttpResponse.json({ ...conceptGraph, ready: false, nodes: [], edges: [], notes: [{ code: 'BOOK_NOT_READY', message: 'Not ready.' }] })))
    const second = renderWithProviders(<BookConceptMap bookId={B} />)
    expect(await screen.findByTestId('concepts-not-ready')).toHaveTextContent('Not ready.')
    second.unmount()

    server.use(http.get('/api/books/:id/concept-graph', () => HttpResponse.json({ code: 'X', detail: 'Broken' }, { status: 500 })))
    renderWithProviders(<BookConceptMap bookId={B} />)
    expect(await screen.findByTestId('graph-error')).toBeInTheDocument()
  })
})

describe('BookGraphSection', () => {
  it('reads nothing until the reader opens it, then shows the reading order and the concept map in two tabs', async () => {
    let reads = 0
    server.use(
      http.get('/api/books/:id/dependencies', () => {
        reads++
        return HttpResponse.json(dependencies)
      }),
      http.get('/api/books/:id/concept-graph', () => HttpResponse.json(conceptGraph)),
    )
    const user = userEvent.setup()
    renderWithProviders(<BookGraphSection bookId={B} />)
    expect(reads).toBe(0)
    expect(screen.queryByTestId('graph-canvas')).not.toBeInTheDocument()

    await user.click(screen.getByTestId('graph-section-toggle'))
    expect(await screen.findAllByTestId('canvas-node')).toHaveLength(3)
    expect(screen.getByTestId('graph-section-large')).toHaveAttribute('href', `/books/${B}/graph?view=order`)

    await user.click(screen.getByTestId('section-tab-concepts'))
    expect(await screen.findByTestId('book-concept-map')).toBeInTheDocument()
    expect(screen.getByTestId('graph-section-large')).toHaveAttribute('href', `/books/${B}/graph?view=concepts`)
    expect(screen.getByTestId('graph-section-map')).toHaveAttribute('href', `/graph?book=${B}`)
  })
})
