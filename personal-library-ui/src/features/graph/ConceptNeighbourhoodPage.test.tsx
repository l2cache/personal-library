import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'
import { server } from '../../test/server'
import { renderRoutes } from '../conversations/testRender'
import ConceptNeighbourhoodPage, { MAX_OPEN } from './ConceptNeighbourhoodPage'
import { A, CONCEPT_EIGEN, CONCEPT_FIELD, CONCEPT_VECTOR, neighbourhoodEigen, neighbourhoodVector } from './graphFixtures'

vi.mock('./GraphCanvas', async () => await import('./fakeCanvas'))

const requested: string[] = []

function serve(options: { failEigen?: boolean } = {}) {
  requested.length = 0
  server.use(
    http.get('/api/concepts/:id/neighbourhood', ({ params }) => {
      requested.push(params.id as string)
      if (params.id === CONCEPT_VECTOR) return HttpResponse.json(neighbourhoodVector)
      if (params.id === CONCEPT_EIGEN && !options.failEigen) return HttpResponse.json(neighbourhoodEigen)
      return HttpResponse.json({ code: 'CONCEPT_NOT_FOUND', detail: 'There is no such concept' }, { status: 500 })
    }),
  )
}

function open() {
  return renderRoutes({ '/concepts/:conceptId/graph': <ConceptNeighbourhoodPage /> }, `/concepts/${CONCEPT_VECTOR}/graph`)
}

/** Selects a concept in the drawing and opens its neighbourhood from the panel. */
async function expand(user: ReturnType<typeof userEvent.setup>, id: string) {
  await user.click(screen.getAllByTestId('canvas-node').find((n) => n.getAttribute('data-id') === id)!)
  await user.click(await screen.findByTestId('neighbourhood-expand'))
}

const ids = () => screen.getAllByTestId('canvas-node').map((n) => n.getAttribute('data-id'))

describe('ConceptNeighbourhoodPage', () => {
  it('draws the concept, its neighbours by type and the books that speak of it', async () => {
    serve()
    open()

    expect(await screen.findByRole('heading', { name: 'Vector space' })).toBeInTheDocument()
    await screen.findAllByTestId('canvas-node')
    expect(ids()).toEqual(expect.arrayContaining([CONCEPT_VECTOR, CONCEPT_EIGEN, `book:${A}`]))
    expect(screen.getAllByTestId('canvas-edge').map((e) => e.getAttribute('data-kind')).sort()).toEqual(['PART_OF', 'PREREQUISITE_OF', 'SPEAKS_OF', 'SPEAKS_OF'])
    expect(screen.getByTestId('graph-cut')).toHaveTextContent('2 of 5 relations of Vector space shown')
    expect(screen.getByTestId('run-note')).toHaveAttribute('data-code', 'RELATIONS_LIMITED')
  })

  it('selecting a neighbour only shows it; opening it reads its neighbourhood and merges it into the drawing', async () => {
    serve()
    const user = userEvent.setup()
    open()
    await screen.findAllByTestId('canvas-node')
    const before = ids()
    expect(before).not.toContain(CONCEPT_FIELD)

    await user.click(screen.getAllByTestId('canvas-node').find((n) => n.getAttribute('data-id') === CONCEPT_EIGEN)!)
    expect(await screen.findByTestId('neighbourhood-concept-panel')).toHaveTextContent('Eigenvalue')
    expect(requested).toEqual([CONCEPT_VECTOR])
    expect(ids()).toEqual(before)
    await user.click(screen.getByTestId('neighbourhood-expand'))

    await waitFor(() => expect(ids()).toContain(CONCEPT_FIELD))
    expect(before.every((id) => ids().includes(id))).toBe(true)
    expect(requested).toEqual([CONCEPT_VECTOR, CONCEPT_EIGEN])
    // the relation read from both ends is drawn once
    expect(screen.getAllByTestId('canvas-edge').filter((e) => e.getAttribute('data-kind') === 'PREREQUISITE_OF')).toHaveLength(1)
    const trail = screen.getAllByTestId('trail-item').map((t) => t.textContent)
    expect(trail).toEqual(['Vector space', 'Eigenvalue'])
    expect(screen.getAllByTestId('neighbourhood-relation').length).toBeGreaterThan(0)
  })

  it('goes back by one concept and by breadcrumb', async () => {
    serve()
    const user = userEvent.setup()
    open()
    await screen.findAllByTestId('canvas-node')
    await expand(user, CONCEPT_EIGEN)
    await waitFor(() => expect(ids()).toContain(CONCEPT_FIELD))
    expect(screen.getByTestId('neighbourhood-back')).toBeEnabled()

    await user.click(screen.getByTestId('neighbourhood-back'))

    await waitFor(() => expect(ids()).not.toContain(CONCEPT_FIELD))
    expect(screen.getByTestId('neighbourhood-back')).toBeDisabled()
    expect(screen.getAllByTestId('trail-item')).toHaveLength(1)
  })

  it('selects a neighbour from the panel list and opens it from there', async () => {
    serve()
    const user = userEvent.setup()
    open()
    await screen.findAllByTestId('canvas-node')
    await user.click(screen.getAllByTestId('canvas-node').find((n) => n.getAttribute('data-id') === CONCEPT_VECTOR)!)

    const panel = await screen.findByTestId('neighbourhood-concept-panel')
    expect(panel).toHaveTextContent('Also called: linear space')
    const relations = within(panel).getAllByTestId('neighbourhood-relation')
    expect(relations.map((r) => r.getAttribute('data-type'))).toEqual(['PREREQUISITE_OF', 'PART_OF'])
    expect(relations[0]).toHaveTextContent('is a prerequisite of')
    expect(relations[1]).toHaveTextContent('has as a part')
    expect(within(panel).getAllByTestId('neighbourhood-book')).toHaveLength(2)
    expect(panel).toHaveTextContent('1 more not ready for discovery')

    await user.click(within(relations[0]!).getByTestId('neighbourhood-open'))
    expect(screen.getByTestId('graph-canvas')).toHaveAttribute('data-selected', CONCEPT_EIGEN)
    await user.click(await screen.findByTestId('neighbourhood-expand'))

    await waitFor(() => expect(ids()).toContain(CONCEPT_FIELD))
  })

  it('shows a book that speaks of the concept with the link to the reader', async () => {
    serve()
    const user = userEvent.setup()
    open()
    const nodes = await screen.findAllByTestId('canvas-node')

    await user.click(nodes.find((n) => n.getAttribute('data-id') === `book:${A}`)!)

    const panel = await screen.findByTestId('neighbourhood-book-panel')
    expect(within(panel).getByTestId('neighbourhood-reader-link')).toHaveAttribute('href', `/books/${A}/read?page=12`)
    expect(requested).toEqual([CONCEPT_VECTOR])
  })

  it('switches a relation type off', async () => {
    serve()
    const user = userEvent.setup()
    open()
    await screen.findAllByTestId('canvas-node')

    await user.click(screen.getByTestId('relation-PART_OF'))

    expect(screen.getAllByTestId('canvas-edge').map((e) => e.getAttribute('data-kind'))).not.toContain('PART_OF')
  })

  it('reports a neighbour that cannot be opened and lets the reader close it', async () => {
    serve({ failEigen: true })
    const user = userEvent.setup()
    open()
    await screen.findAllByTestId('canvas-node')

    await expand(user, CONCEPT_EIGEN)

    expect(await screen.findByTestId('expand-error')).toHaveTextContent('Eigenvalue')
    await user.click(screen.getByRole('button', { name: 'Close it' }))
    await waitFor(() => expect(screen.queryByTestId('expand-error')).not.toBeInTheDocument())
  })

  it('says what each relation is in the table', async () => {
    serve()
    const user = userEvent.setup()
    open()
    await screen.findAllByTestId('canvas-node')

    await user.click(screen.getByTestId('neighbourhood-table-tab'))

    const rows = await screen.findAllByTestId('graph-edge-row')
    expect(rows).toHaveLength(2)
    const prerequisite = rows.find((r) => r.getAttribute('data-kind') === 'Prerequisite of')!
    expect(prerequisite).toHaveTextContent('Vector space is a prerequisite of Eigenvalue · stated by 2 books')
  })

  it('holds a limited number of open concepts and says so', async () => {
    // every concept has one new neighbour: a chain that could be opened without end
    const idOf = (n: number) => `0196a000-0000-7000-8000-${String(900 + n).padStart(12, '0')}`
    const link = (n: number) => ({
      concept: { id: idOf(n), name: `Concept ${n}`, description: null, books: 1, mentions: 1 },
      aliases: [],
      neighbours: [{ id: idOf(n + 1), name: `Concept ${n + 1}`, description: null, books: 1, mentions: 1 }],
      relations: [{ source: idOf(n), target: idOf(n + 1), type: 'PART_OF', outgoing: true, books: 1, statedBy: [] }],
      relationsTotal: 1,
      books: [],
      booksTotal: 0,
      booksNotReady: 0,
      notes: [],
    })
    server.use(http.get('/api/concepts/:id/neighbourhood', ({ params }) => HttpResponse.json(link(Number(String(params.id).slice(-3)) - 900))))
    const user = userEvent.setup()
    renderRoutes({ '/concepts/:conceptId/graph': <ConceptNeighbourhoodPage /> }, `/concepts/${idOf(0)}/graph`)
    await screen.findAllByTestId('canvas-node')

    for (let n = 1; n < MAX_OPEN; n++) {
      await expand(user, idOf(n))
      await waitFor(() => expect(screen.getAllByTestId('trail-item')).toHaveLength(n + 1))
    }

    expect(await screen.findByTestId('open-limit')).toBeInTheDocument()
    await user.click(screen.getAllByTestId('canvas-node').find((n) => n.getAttribute('data-id') === idOf(MAX_OPEN))!)
    expect(await screen.findByTestId('neighbourhood-expand')).toBeDisabled()
  })

  it('shows an error when the concept itself cannot be read', async () => {
    server.use(http.get('/api/concepts/:id/neighbourhood', () => HttpResponse.json({ code: 'CONCEPT_NOT_FOUND', detail: 'There is no such concept' }, { status: 404 })))
    open()

    expect(await screen.findByTestId('graph-error')).toHaveTextContent('There is no such concept')
  })

  it('says when no ready book relates the concept to another', async () => {
    server.use(http.get('/api/concepts/:id/neighbourhood', () => HttpResponse.json({ ...neighbourhoodVector, neighbours: [], relations: [], relationsTotal: 0 })))
    open()

    expect(await screen.findByTestId('neighbourhood-empty')).toBeInTheDocument()
  })
})
