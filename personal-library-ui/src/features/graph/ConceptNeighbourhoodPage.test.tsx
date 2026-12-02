import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'
import { server } from '../../test/server'
import { renderRoutes } from '../conversations/testRender'
import ConceptNeighbourhoodPage from './ConceptNeighbourhoodPage'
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

  it('opens a neighbour in place: its neighbourhood is read and merged into the drawing', async () => {
    serve()
    const user = userEvent.setup()
    open()
    await screen.findAllByTestId('canvas-node')
    const before = ids()
    expect(before).not.toContain(CONCEPT_FIELD)

    await user.click(screen.getAllByTestId('canvas-node').find((n) => n.getAttribute('data-id') === CONCEPT_EIGEN)!)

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
    await user.click(screen.getAllByTestId('canvas-node').find((n) => n.getAttribute('data-id') === CONCEPT_EIGEN)!)
    await waitFor(() => expect(ids()).toContain(CONCEPT_FIELD))
    expect(screen.getByTestId('neighbourhood-back')).toBeEnabled()

    await user.click(screen.getByTestId('neighbourhood-back'))

    await waitFor(() => expect(ids()).not.toContain(CONCEPT_FIELD))
    expect(screen.getByTestId('neighbourhood-back')).toBeDisabled()
    expect(screen.getAllByTestId('trail-item')).toHaveLength(1)
  })

  it('opens a neighbour from the panel list as well', async () => {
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

    await user.click(screen.getAllByTestId('canvas-node').find((n) => n.getAttribute('data-id') === CONCEPT_EIGEN)!)

    expect(await screen.findByTestId('expand-error')).toHaveTextContent('Eigenvalue')
    await user.click(screen.getByRole('button', { name: 'Close it' }))
    await waitFor(() => expect(screen.queryByTestId('expand-error')).not.toBeInTheDocument())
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
