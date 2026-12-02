import { describe, expect, it } from 'vitest'
import {
  A,
  B,
  C,
  CONCEPT_BASIS,
  CONCEPT_EIGEN,
  CONCEPT_FIELD,
  CONCEPT_VECTOR,
  conceptGraph,
  D,
  dependencies,
  libraryMap,
  neighbourhoodEigen,
  neighbourhoodVector,
} from './graphFixtures'
import {
  bookSize,
  categoryColors,
  cutSentences,
  defaultShare,
  drawConceptMap,
  drawLibraryMap,
  drawNeighbourhoods,
  drawReadingOrder,
  evidenceText,
  groupingOf,
  LAYER_GAP_X,
  linkVerb,
  MANY_EDGES,
  mutualPairs,
  NO_CATEGORY_COLOR,
  PARTIAL_COLOR,
  relationTypesIn,
  searchBooks,
  strengthOpacity,
  strengthWidth,
  strongestLinks,
  visibleEdges,
} from './graphModel'

const ALL = new Set(['OVERLAP', 'SHARED_CONCEPTS', 'CITES', 'BUILDS_ON'])
const RELATIONS = new Set(['PART_OF', 'PREREQUISITE_OF', 'CONTRASTS_WITH', 'ALTERNATIVE_TO'])

describe('the library map drawing', () => {
  it('draws every book with its colour by category, size by concept count and a dashed border when read in part', () => {
    const drawing = drawLibraryMap(libraryMap, ALL, 1, null)
    const byId = new Map(drawing.nodes.map((n) => [n.id, n]))
    const colors = categoryColors(libraryMap.nodes)

    expect(drawing.nodes).toHaveLength(4)
    expect(byId.get(A)!.color).toBe(colors.get('0196a000-0000-7000-8000-000000000021'))
    expect(byId.get(A)!.color).toBe(byId.get(B)!.color)
    expect(byId.get(A)!.color).not.toBe(byId.get(C)!.color)
    expect(byId.get(D)!.color).toBe(NO_CATEGORY_COLOR)
    expect(byId.get(A)!.size).toBeGreaterThan(byId.get(B)!.size)
    expect(byId.get(A)!.size).toBe(bookSize(120, 120))
    expect(byId.get(D)!.borderStyle).toBe('dashed')
    expect(byId.get(D)!.borderColor).toBe(PARTIAL_COLOR)
    expect(byId.get(A)!.borderStyle).toBe('solid')
  })

  it('draws directed kinds with an arrow from source to target and undirected ones without', () => {
    const drawing = drawLibraryMap(libraryMap, ALL, 1, null)
    const builds = drawing.edges.find((e) => e.kind === 'BUILDS_ON' && e.source === B)!
    const overlap = drawing.edges.find((e) => e.kind === 'OVERLAP')!

    expect(builds.arrow).toBe('triangle')
    expect(builds.target).toBe(A)
    expect(overlap.arrow).toBe('none')
    expect(overlap.lineStyle).not.toBe(builds.lineStyle === 'solid' ? 'dashed' : 'solid')
  })

  it('draws a stronger edge wider and less transparent', () => {
    expect(strengthWidth(0.9)).toBeGreaterThan(strengthWidth(0.1))
    expect(strengthOpacity(0.9)).toBeGreaterThan(strengthOpacity(0.1))
    expect(strengthWidth(7)).toBe(strengthWidth(1))
  })

  it('leaves out the kinds that are switched off', () => {
    const drawing = drawLibraryMap(libraryMap, new Set(['CITES']), 1, null)

    expect(drawing.edges.map((e) => e.kind)).toEqual(['CITES'])
    expect(drawing.edgeCount).toBe(1)
  })

  it('keeps the strongest share of each kind separately, since strength is comparable within a kind only', () => {
    const shown = visibleEdges(libraryMap.edges, ALL, 0.5)

    // BUILDS_ON has two edges: the stronger stays; SHARED_CONCEPTS has two: the stronger stays; single edges stay
    expect(shown.filter((e) => e.kind === 'BUILDS_ON').map((e) => e.source)).toEqual([B])
    expect(shown.filter((e) => e.kind === 'SHARED_CONCEPTS').map((e) => e.target)).toEqual([B])
    expect(shown.filter((e) => e.kind === 'OVERLAP')).toHaveLength(1)
  })

  it('hides the weaker half by default only when the map is large', () => {
    expect(defaultShare(libraryMap.edges)).toBe(1)
    expect(defaultShare(Array.from({ length: MANY_EDGES + 1 }, () => libraryMap.edges[0]!))).toBe(0.5)
  })

  it('says how much of each kind the service cut', () => {
    expect(cutSentences(libraryMap)).toEqual(['2 of 6,200 builds on links shown'])
  })

  it('lists a book\'s strongest links first and names the direction', () => {
    const links = strongestLinks(A, libraryMap.edges)

    expect(links[0]!.edge.kind).toBe('CITES')
    expect(links.map((l) => linkVerb(l))).toContain('is built on by')
    expect(links.find((l) => l.edge.kind === 'CITES')!.otherId).toBe(C)
    expect(strongestLinks(A, libraryMap.edges, 2)).toHaveLength(2)
  })

  it('writes the evidence of an edge in words', () => {
    expect(evidenceText(libraryMap.edges[1]!)).toBe('14 shared concepts · 30% alike')
    expect(evidenceText(libraryMap.edges[4]!)).toBe('4 prerequisite concepts')
  })

  it('finds a book by title or author', () => {
    expect(searchBooks(libraryMap.nodes, 'matrix').map((b) => b.id)).toEqual([B])
    expect(searchBooks(libraryMap.nodes, 'bentley').map((b) => b.id)).toEqual([C])
    expect(searchBooks(libraryMap.nodes, '  ')).toEqual([])
  })
})

describe('the colour of the books', () => {
  it('colours by category, and by collection when no book has a category', () => {
    const books = libraryMap.nodes.map((b) => ({ ...b, categories: [], collections: b.id === A || b.id === B ? [{ id: 'c1', name: 'Linear things' }] : [] }))
    const drawing = drawLibraryMap({ ...libraryMap, nodes: books }, ALL, 1, null)
    const color = (id: string) => drawing.nodes.find((n) => n.id === id)!.color

    expect(groupingOf(libraryMap.nodes)).toBe('category')
    expect(groupingOf(books)).toBe('collection')
    expect(color(A)).toBe(color(B))
    expect(color(A)).not.toBe(NO_CATEGORY_COLOR)
    expect(color(C)).toBe(NO_CATEGORY_COLOR)
    expect(groupingOf(books.map((b) => ({ ...b, collections: [] })))).toBe('none')
  })
})

describe('the reading order drawing', () => {
  it('puts foundations left of the book and the books that build on it right, each layer in a column', () => {
    const drawing = drawReadingOrder(dependencies, null)
    const x = (id: string) => drawing.nodes.find((n) => n.id === id)!.position!.x

    expect(x(A)).toBeLessThan(x(B))
    expect(x(B)).toBeLessThan(x(D))
    expect(x(B) - x(A)).toBe(LAYER_GAP_X)
  })

  it('draws a builds-on edge from the book that builds on to the book it builds on, as the map does, and keeps both edges of a 2-cycle', () => {
    const drawing = drawReadingOrder(dependencies, null)
    const builds = drawing.edges.filter((e) => e.kind === 'BUILDS_ON')

    expect(builds.find((e) => e.source === B && e.target === A && e.label === '7')).toBeDefined()
    expect(builds.find((e) => e.source === A && e.target === B && e.label === '1')).toBeDefined()
    expect(new Set(builds.map((e) => e.id)).size).toBe(builds.length)
    expect([...mutualPairs(dependencies.edges)].sort()).toHaveLength(2)
  })

  it('draws a citation from the citing book to the cited one', () => {
    const cite = drawReadingOrder(dependencies, null).edges.find((e) => e.kind === 'CITES')!

    expect([cite.source, cite.target]).toEqual([B, A])
  })

  it('marks a book read in part', () => {
    expect(drawReadingOrder(dependencies, null).nodes.find((n) => n.id === D)!.borderStyle).toBe('dashed')
  })
})

describe('the concept map drawing', () => {
  it('sizes concepts by mentions and rings those that other books speak of', () => {
    const drawing = drawConceptMap(conceptGraph, RELATIONS, null)
    const byId = new Map(drawing.nodes.map((n) => [n.id, n]))

    expect(byId.get(CONCEPT_VECTOR)!.size).toBeGreaterThan(byId.get(CONCEPT_BASIS)!.size)
    expect(byId.get(CONCEPT_VECTOR)!.borderWidth).toBeGreaterThan(byId.get(CONCEPT_EIGEN)!.borderWidth)
  })

  it('draws the four relation types with their own arrows and styles', () => {
    const edges = drawConceptMap(conceptGraph, RELATIONS, null).edges
    const of = (type: string) => edges.find((e) => e.kind === type)!

    expect(of('PREREQUISITE_OF').arrow).toBe('triangle')
    expect(of('PART_OF').arrow).toBe('triangle')
    expect(of('CONTRASTS_WITH')).toMatchObject({ arrow: 'triangle', sourceArrow: 'triangle', lineStyle: 'dashed' })
    expect(drawConceptMap(conceptGraph, new Set(['ALTERNATIVE_TO']), null).edges).toEqual([])
  })

  it('leaves out the relations that are switched off', () => {
    const drawing = drawConceptMap(conceptGraph, new Set(['PART_OF']), null)

    expect(drawing.edges.map((e) => e.kind)).toEqual(['PART_OF'])
  })
})

describe('the neighbourhood drawing', () => {
  it('draws the concept, its neighbours and the books that speak of it', () => {
    const drawing = drawNeighbourhoods([neighbourhoodVector], RELATIONS, null, true)

    expect(drawing.nodes.map((n) => n.id)).toEqual(expect.arrayContaining([CONCEPT_VECTOR, CONCEPT_EIGEN, CONCEPT_BASIS, `book:${A}`, `book:${B}`]))
    expect(drawing.nodes.find((n) => n.id === CONCEPT_VECTOR)!.classes).toContain('centre')
    expect(drawing.edges.filter((e) => e.kind === 'SPEAKS_OF')).toHaveLength(2)
    expect(drawing.nodes.find((n) => n.id === `book:${B}`)!.borderStyle).toBe('dashed')
  })

  it('keeps the direction of a relation as stored', () => {
    const edges = drawNeighbourhoods([neighbourhoodVector], RELATIONS, null, false).edges
    const part = edges.find((e) => e.kind === 'PART_OF')!

    expect([part.source, part.target]).toEqual([CONCEPT_BASIS, CONCEPT_VECTOR])
  })

  it('merges an opened neighbour in place: new concepts are added, a relation read from both ends is drawn once', () => {
    const before = drawNeighbourhoods([neighbourhoodVector], RELATIONS, null, false)
    const after = drawNeighbourhoods([neighbourhoodVector, neighbourhoodEigen], RELATIONS, null, false)

    expect(after.nodes.map((n) => n.id)).toContain(CONCEPT_FIELD)
    expect(after.nodes.length).toBe(before.nodes.length + 1)
    const prerequisite = after.edges.filter((e) => e.kind === 'PREREQUISITE_OF')
    expect(prerequisite).toHaveLength(1)
    expect(after.edges.find((e) => e.kind === 'ALTERNATIVE_TO')).toBeDefined()
    // the opened concept changes colour, and the nodes that were there are still there
    expect(after.nodes.find((n) => n.id === CONCEPT_EIGEN)!.color).not.toBe(before.nodes.find((n) => n.id === CONCEPT_EIGEN)!.color)
    expect(before.nodes.every((n) => after.nodes.some((m) => m.id === n.id))).toBe(true)
  })

  it('draws no books of the opened neighbours, only those of the first concept', () => {
    const drawing = drawNeighbourhoods([neighbourhoodVector, neighbourhoodEigen], RELATIONS, null, true)

    expect(drawing.nodes.filter((n) => n.id.startsWith('book:'))).toHaveLength(2)
  })

  it('names the relation types present', () => {
    expect(relationTypesIn([neighbourhoodVector])).toEqual(['PART_OF', 'PREREQUISITE_OF'])
    expect(relationTypesIn([neighbourhoodVector, neighbourhoodEigen])).toContain('ALTERNATIVE_TO')
  })
})
