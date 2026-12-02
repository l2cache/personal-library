import type {
  BookConceptGraph,
  BookDependencies,
  ConceptNeighbourhood,
  DependencyEdge,
  GraphBook,
  GraphEdge,
  LibraryMap,
} from '../../api/client'

/**
 * What the graph views draw, independent of the drawing library: nodes and edges with their look already decided, so the
 * mapping from the service's answers (kinds, strengths, layers) is testable without a canvas.
 */
export interface DrawNode {
  id: string
  label: string
  /** Diameter in pixels. */
  size: number
  color: string
  /** Border colour; a partly read book is drawn with a dashed orange one. */
  borderColor: string
  borderStyle: 'solid' | 'dashed'
  borderWidth: number
  shape: 'ellipse' | 'round-rectangle'
  /** Fixed position (layered drawings); absent when a force layout places the node. */
  position?: { x: number; y: number }
  /** Marks the node (selected, expanded, centre) for the style sheet. */
  classes: string[]
}

export interface DrawEdge {
  id: string
  source: string
  target: string
  kind: string
  width: number
  opacity: number
  color: string
  lineStyle: 'solid' | 'dashed' | 'dotted'
  /** Arrow at the target end. */
  arrow: 'none' | 'triangle'
  /** Arrow at the source end. */
  sourceArrow: 'none' | 'triangle'
  /** A curve is drawn when the same two nodes have edges in both directions. */
  label: string
}

export interface DrawGraph {
  nodes: DrawNode[]
  edges: DrawEdge[]
}

// ----------------------------------------------------------------------------------------------------- kinds and colours

/** Colour-blind safe colours (Okabe and Ito); the line style and the arrow tell the kinds apart without colour. */
export const PALETTE = ['#0072B2', '#E69F00', '#009E73', '#CC79A7', '#56B4E9', '#D55E00', '#F0E442', '#8C6D31']
export const NO_CATEGORY_COLOR = '#8a8f98'
export const PARTIAL_COLOR = '#d9480f'

export interface KindMeta {
  kind: string
  label: string
  color: string
  lineStyle: 'solid' | 'dashed' | 'dotted'
  directed: boolean
  help: string
}

/** The four kinds of edge of the library map, in the order the toggles and the legend list them. */
export const MAP_KINDS: KindMeta[] = [
  {
    kind: 'OVERLAP',
    label: 'Overlap',
    color: '#D55E00',
    lineStyle: 'solid',
    directed: false,
    help: 'Books with sections that cover the same ground (undirected)',
  },
  {
    kind: 'SHARED_CONCEPTS',
    label: 'Shared concepts',
    color: '#0072B2',
    lineStyle: 'dotted',
    directed: false,
    help: 'Books that speak of the same concepts (undirected)',
  },
  {
    kind: 'CITES',
    label: 'Cites',
    color: '#CC79A7',
    lineStyle: 'dashed',
    directed: true,
    help: 'The arrow points from the book that refers to a work to the book that is that work',
  },
  {
    kind: 'BUILDS_ON',
    label: 'Builds on',
    color: '#009E73',
    lineStyle: 'solid',
    directed: true,
    help: 'The arrow points from the book that needs concepts to the book that teaches them',
  },
]

export function kindMeta(kind: string): KindMeta {
  return MAP_KINDS.find((m) => m.kind === kind) ?? { kind, label: kind, color: '#888', lineStyle: 'solid', directed: false, help: '' }
}

/** Relation types of the concept views: how they are drawn and what they say. */
export interface RelationMeta {
  type: string
  label: string
  color: string
  lineStyle: 'solid' | 'dashed' | 'dotted'
  /** Which ends carry an arrow: none, the target, or both. */
  arrows: 'none' | 'target' | 'both'
  help: string
}

export const RELATION_TYPES: RelationMeta[] = [
  { type: 'PART_OF', label: 'Part of', color: '#0072B2', lineStyle: 'solid', arrows: 'target', help: 'The arrow points from the part to the whole' },
  {
    type: 'PREREQUISITE_OF',
    label: 'Prerequisite of',
    color: '#009E73',
    lineStyle: 'solid',
    arrows: 'target',
    help: 'The arrow points from the concept to understand first to the one that needs it',
  },
  { type: 'CONTRASTS_WITH', label: 'Contrasts with', color: '#D55E00', lineStyle: 'dashed', arrows: 'both', help: 'Two concepts set against each other' },
  { type: 'ALTERNATIVE_TO', label: 'Alternative to', color: '#CC79A7', lineStyle: 'dotted', arrows: 'none', help: 'Two concepts that serve the same purpose' },
]

export function relationMeta(type: string): RelationMeta {
  return RELATION_TYPES.find((m) => m.type === type) ?? { type, label: type, color: '#888', lineStyle: 'solid', arrows: 'none', help: '' }
}

// -------------------------------------------------------------------------------------------------------- the library map

/** One edge of a kind is drawn from its strength: wider and less transparent when stronger (comparable within a kind only). */
export function strengthWidth(strength: number): number {
  return 1 + 4 * clamp01(strength)
}
export function strengthOpacity(strength: number): number {
  return 0.25 + 0.65 * clamp01(strength)
}
function clamp01(value: number): number {
  return Math.min(1, Math.max(0, value))
}

export function edgeKey(edge: { source: string; target: string; kind: string }): string {
  return `${edge.kind}:${edge.source}>${edge.target}`
}

/** The edges of the kinds that are switched on, each kind cut to its strongest share (1 keeps every edge). */
export function visibleEdges(edges: GraphEdge[], kinds: ReadonlySet<string>, share: number): GraphEdge[] {
  const result: GraphEdge[] = []
  for (const meta of MAP_KINDS) {
    if (!kinds.has(meta.kind)) continue
    const ofKind = edges.filter((e) => e.kind === meta.kind).sort((a, b) => b.strength - a.strength || edgeKey(a).localeCompare(edgeKey(b)))
    result.push(...ofKind.slice(0, share >= 1 ? ofKind.length : Math.ceil(ofKind.length * share)))
  }
  return result
}

/** A map this large is drawn with the weaker half of each kind hidden until the reader asks for them. */
export const MANY_EDGES = 1500

export function defaultShare(edges: GraphEdge[]): number {
  return edges.length > MANY_EDGES ? 0.5 : 1
}

/** What the books of a map are coloured by: their first category, or, when no book has a category, their first collection. */
export type Grouping = 'category' | 'collection' | 'none'

export function groupingOf(books: GraphBook[]): Grouping {
  if (books.some((b) => b.categories.length > 0)) return 'category'
  if (books.some((b) => b.collections.length > 0)) return 'collection'
  return 'none'
}

/** The group of a book under a grouping: the first category or the first collection. */
export function groupOf(book: GraphBook, grouping: Grouping): { id: string; name: string } | undefined {
  if (grouping === 'category') return book.categories[0]
  if (grouping === 'collection') return book.collections[0]
  return undefined
}

/** Colour of each group; the groups sorted by name take the palette in turn. */
export function categoryColors(books: GraphBook[]): Map<string, string> {
  const grouping = groupingOf(books)
  const used = new Map<string, string>()
  for (const book of books) {
    const first = groupOf(book, grouping)
    if (first) used.set(first.id, first.name)
  }
  const sorted = [...used.entries()].sort((a, b) => a[1].localeCompare(b[1]) || a[0].localeCompare(b[0]))
  return new Map(sorted.map(([id], index) => [id, PALETTE[index % PALETTE.length]!]))
}

/** The legend of the colours: name and colour. */
export function categoryLegend(books: GraphBook[]): { id: string; name: string; color: string }[] {
  const grouping = groupingOf(books)
  const colors = categoryColors(books)
  const names = new Map<string, string>()
  books.forEach((b) => {
    const first = groupOf(b, grouping)
    if (first) names.set(first.id, first.name)
  })
  return [...colors.entries()].map(([id, color]) => ({ id, name: names.get(id) ?? id, color })).sort((a, b) => a.name.localeCompare(b.name))
}

/** Diameter of a book: grows with the square root of its concept count. */
export function bookSize(concepts: number, maxConcepts: number): number {
  return Math.round(14 + 26 * Math.sqrt(Math.max(0, concepts) / Math.max(1, maxConcepts)))
}

export function bookLabel(book: { title: string }): string {
  return book.title.length > 34 ? `${book.title.slice(0, 33)}…` : book.title
}

export interface MapDrawing extends DrawGraph {
  edgeCount: number
}

export function drawLibraryMap(map: LibraryMap, kinds: ReadonlySet<string>, share: number, selectedId: string | null): MapDrawing {
  const colors = categoryColors(map.nodes)
  const grouping = groupingOf(map.nodes)
  const max = Math.max(1, ...map.nodes.map((n) => n.concepts))
  const nodes: DrawNode[] = map.nodes.map((book) => ({
    id: book.id,
    label: bookLabel(book),
    size: bookSize(book.concepts, max),
    color: colors.get(groupOf(book, grouping)?.id ?? '') ?? NO_CATEGORY_COLOR,
    borderColor: book.partial ? PARTIAL_COLOR : '#ffffff',
    borderStyle: book.partial ? 'dashed' : 'solid',
    borderWidth: book.partial ? 3 : 1,
    shape: 'ellipse',
    classes: book.id === selectedId ? ['selected'] : [],
  }))
  const ids = new Set(map.nodes.map((n) => n.id))
  const shown = visibleEdges(map.edges, kinds, share).filter((e) => ids.has(e.source) && ids.has(e.target))
  const edges: DrawEdge[] = shown.map((edge) => {
    const meta = kindMeta(edge.kind)
    return {
      id: edgeKey(edge),
      source: edge.source,
      target: edge.target,
      kind: edge.kind,
      width: strengthWidth(edge.strength),
      opacity: strengthOpacity(edge.strength),
      color: meta.color,
      lineStyle: meta.lineStyle,
      arrow: edge.directed ? 'triangle' : 'none',
      sourceArrow: 'none',
      label: '',
    }
  })
  return { nodes, edges, edgeCount: edges.length }
}

/** What the map kept of each kind, as sentences: "1,000 of 6,200 builds-on links shown". */
export function cutSentences(map: LibraryMap): string[] {
  const fmt = new Intl.NumberFormat('en')
  return map.cut.kinds
    .filter((cut) => cut.candidates > cut.kept)
    .map((cut) => `${fmt.format(cut.kept)} of ${fmt.format(cut.candidates)} ${kindMeta(cut.kind).label.toLowerCase()} links shown`)
}

/** How a number of the evidence of an edge reads, "12 shared concepts". */
export function evidenceText(edge: GraphEdge): string {
  const e = edge.evidence
  switch (edge.kind) {
    case 'OVERLAP':
      return `${Math.round(edge.strength * 100)}% overlap · ${e.sectionPairs ?? 0} section pairs`
    case 'SHARED_CONCEPTS':
      return `${e.shared ?? 0} shared concepts · ${Math.round(edge.strength * 100)}% alike`
    case 'CITES':
      return `${e.references ?? 0} cited ${e.references === 1 ? 'work' : 'works'} · ${e.mentions ?? 0} mentions`
    case 'BUILDS_ON':
      return `${e.prerequisites ?? 0} prerequisite ${e.prerequisites === 1 ? 'concept' : 'concepts'}`
    default:
      return `${Math.round(edge.strength * 100)}%`
  }
}

export interface BookLink {
  edge: GraphEdge
  otherId: string
  /** Whether the selected book is the source (for directed kinds: it cites / builds on the other). */
  outgoing: boolean
}

/** The strongest links of a book among the edges shown: per kind strongest first, at most `limit` in all. */
export function strongestLinks(bookId: string, edges: GraphEdge[], limit = 8): BookLink[] {
  const links: BookLink[] = edges
    .filter((e) => e.source === bookId || e.target === bookId)
    .map((edge) => ({ edge, otherId: edge.source === bookId ? edge.target : edge.source, outgoing: edge.source === bookId }))
  const order = (kind: string) => MAP_KINDS.findIndex((k) => k.kind === kind)
  links.sort((a, b) => b.edge.strength - a.edge.strength || order(a.edge.kind) - order(b.edge.kind) || a.otherId.localeCompare(b.otherId))
  return links.slice(0, limit)
}

/** The sentence that names an edge from the point of view of a book: "builds on", "is built on by", "cites", "is cited by". */
export function linkVerb(link: BookLink): string {
  switch (link.edge.kind) {
    case 'BUILDS_ON':
      return link.outgoing ? 'builds on' : 'is built on by'
    case 'CITES':
      return link.outgoing ? 'cites' : 'is cited by'
    case 'OVERLAP':
      return 'overlaps'
    default:
      return 'shares concepts with'
  }
}

/** Books whose title contains the text, for the search box. */
export function searchBooks(books: GraphBook[], text: string, limit = 20): GraphBook[] {
  const needle = text.trim().toLowerCase()
  if (!needle) return []
  return books
    .filter((b) => b.title.toLowerCase().includes(needle) || b.authors.some((a) => a.toLowerCase().includes(needle)))
    .slice(0, limit)
}

// ---------------------------------------------------------------------------------------------------------- reading order

export const LAYER_GAP_X = 300
export const ROW_GAP_Y = 76

/**
 * The reading order of a book: the books of each layer in a column, foundations (layer -2, -1) on the left, the book in the
 * middle, the books that build on it on the right. As on the library map, an arrow points from the book that builds on
 * or cites to the book it builds on or cites (here: from right to left for a builds-on edge). Two books that build on each other get two
 * edges that curve apart.
 */
export function drawReadingOrder(dependencies: BookDependencies, selectedId: string | null, extra: { layerFilter?: ReadonlySet<number> } = {}): DrawGraph {
  const byLayer = new Map<number, typeof dependencies.nodes>()
  for (const node of dependencies.nodes) {
    if (extra.layerFilter && !extra.layerFilter.has(node.layer)) continue
    const list = byLayer.get(node.layer) ?? []
    list.push(node)
    byLayer.set(node.layer, list)
  }
  const nodes: DrawNode[] = []
  for (const [layer, books] of byLayer) {
    books.forEach((book, index) => {
      const self = layer === 0
      nodes.push({
        id: book.id,
        label: bookLabel(book),
        size: self ? 44 : 32,
        color: self ? PALETTE[0]! : layer < 0 ? PALETTE[2]! : PALETTE[1]!,
        borderColor: book.partial ? PARTIAL_COLOR : '#ffffff',
        borderStyle: book.partial ? 'dashed' : 'solid',
        borderWidth: book.partial ? 3 : 1,
        shape: 'ellipse',
        position: { x: layer * LAYER_GAP_X, y: (index - (books.length - 1) / 2) * ROW_GAP_Y },
        classes: book.id === selectedId ? ['selected'] : [],
      })
    })
  }
  const ids = new Set(nodes.map((n) => n.id))
  const edges: DrawEdge[] = []
  for (const edge of dependencies.edges) {
    if (!ids.has(edge.source) || !ids.has(edge.target)) continue
    const builds = edge.kind === 'BUILDS_ON'
    const meta = kindMeta(edge.kind)
    edges.push({
      id: dependencyKey(edge),
      source: edge.source,
      target: edge.target,
      kind: edge.kind,
      width: builds ? 1.5 + Math.min(4, edge.weight) : 2,
      opacity: 0.85,
      color: meta.color,
      lineStyle: meta.lineStyle,
      arrow: 'triangle',
      sourceArrow: 'none',
      label: builds ? String(edge.weight) : '',
    })
  }
  return { nodes, edges }
}

export function dependencyKey(edge: { source: string; target: string; kind: string }): string {
  return `${edge.kind}:${edge.source}>${edge.target}`
}

/** Pairs of books that build on each other (A builds on B and B builds on A). */
export function mutualPairs(edges: DependencyEdge[]): Set<string> {
  const builds = new Set(edges.filter((e) => e.kind === 'BUILDS_ON').map((e) => `${e.source}>${e.target}`))
  const mutual = new Set<string>()
  for (const edge of edges) {
    if (edge.kind === 'BUILDS_ON' && builds.has(`${edge.target}>${edge.source}`)) mutual.add(dependencyKey(edge))
  }
  return mutual
}

export function layerLabel(layer: number): string {
  if (layer === 0) return 'This book'
  if (layer === -1) return 'Read before it'
  if (layer === -2) return 'Read before those'
  if (layer === 1) return 'Builds on it'
  return 'Builds on those'
}

// ------------------------------------------------------------------------------------------------------------ concept map

export const SHARED_CONCEPT_COLOR = '#E69F00'
export const OWN_CONCEPT_COLOR = '#0072B2'

export function conceptSize(mentions: number, maxMentions: number): number {
  return Math.round(16 + 34 * Math.sqrt(Math.max(0, mentions) / Math.max(1, maxMentions)))
}

export function conceptLabel(name: string): string {
  return name.length > 30 ? `${name.slice(0, 29)}…` : name
}

function relationEdge(id: string, source: string, target: string, type: string, width: number): DrawEdge {
  const meta = relationMeta(type)
  return {
    id,
    source,
    target,
    kind: type,
    width,
    opacity: 0.8,
    color: meta.color,
    lineStyle: meta.lineStyle,
    arrow: meta.arrows === 'none' ? 'none' : 'triangle',
    sourceArrow: meta.arrows === 'both' ? 'triangle' : 'none',
    label: '',
  }
}

/** A book's concepts (size by mentions, orange ring when other books speak of them too) and the relations it states. */
export function drawConceptMap(graph: BookConceptGraph, types: ReadonlySet<string>, selectedId: string | null): DrawGraph {
  const max = Math.max(1, ...graph.nodes.map((n) => n.mentions))
  const nodes: DrawNode[] = graph.nodes.map((concept) => ({
    id: concept.id,
    label: conceptLabel(concept.name),
    size: conceptSize(concept.mentions, max),
    color: OWN_CONCEPT_COLOR,
    borderColor: concept.otherBooks > 0 ? SHARED_CONCEPT_COLOR : '#ffffff',
    borderStyle: 'solid',
    borderWidth: concept.otherBooks > 0 ? 5 : 1,
    shape: 'ellipse',
    classes: concept.id === selectedId ? ['selected'] : [],
  }))
  const ids = new Set(graph.nodes.map((n) => n.id))
  const edges = graph.edges
    .filter((e) => types.has(e.type) && ids.has(e.source) && ids.has(e.target))
    .map((e) => relationEdge(`${e.type}:${e.source}>${e.target}`, e.source, e.target, e.type, 1.5 + Math.min(2.5, e.statedByOthers * 0.5)))
  return { nodes, edges }
}

// ------------------------------------------------------------------------------------------------- concept neighbourhood

/** The neighbourhoods read so far, in the order they were read; the first is the one the route names. */
export type Neighbourhoods = ConceptNeighbourhood[]

export const CENTRE_COLOR = '#0072B2'
export const EXPANDED_COLOR = '#56B4E9'
export const NEIGHBOUR_COLOR = '#a5adb8'
export const BOOK_COLOR = '#E69F00'

export interface NeighbourhoodDrawing extends DrawGraph {
  /** The concepts drawn, by id, with the most recent facts about them. */
  concepts: Map<string, { id: string; name: string; books: number; mentions: number }>
}

/**
 * The union of the neighbourhoods read so far: every concept once (the one asked about, then its neighbours), every relation
 * once (a relation read from both of its ends is the same edge), and the books that speak of the first concept as small
 * square nodes tied to it. Expanding a concept adds its neighbourhood; removing the last one takes only its own additions away.
 */
export function drawNeighbourhoods(read: Neighbourhoods, types: ReadonlySet<string>, selectedId: string | null, showBooks: boolean): NeighbourhoodDrawing {
  const concepts = new Map<string, { id: string; name: string; books: number; mentions: number }>()
  const expanded = new Set(read.map((n) => n.concept.id))
  for (const hood of read) {
    concepts.set(hood.concept.id, { id: hood.concept.id, name: hood.concept.name, books: hood.concept.books, mentions: hood.concept.mentions })
  }
  for (const hood of read) {
    for (const neighbour of hood.neighbours) {
      if (!concepts.has(neighbour.id)) {
        concepts.set(neighbour.id, { id: neighbour.id, name: neighbour.name, books: neighbour.books, mentions: neighbour.mentions })
      }
    }
  }
  const centre = read[0]?.concept.id
  const max = Math.max(1, ...[...concepts.values()].map((c) => c.mentions))
  const nodes: DrawNode[] = [...concepts.values()].map((concept) => ({
    id: concept.id,
    label: conceptLabel(concept.name),
    size: concept.id === centre ? 54 : conceptSize(concept.mentions, max),
    color: concept.id === centre ? CENTRE_COLOR : expanded.has(concept.id) ? EXPANDED_COLOR : NEIGHBOUR_COLOR,
    borderColor: '#ffffff',
    borderStyle: 'solid',
    borderWidth: 1,
    shape: 'ellipse',
    classes: [concept.id === selectedId ? 'selected' : '', concept.id === centre ? 'centre' : ''].filter(Boolean),
  }))
  const seen = new Set<string>()
  const edges: DrawEdge[] = []
  for (const hood of read) {
    for (const relation of hood.relations) {
      const id = `${relation.type}:${relation.source}>${relation.target}`
      if (seen.has(id) || !types.has(relation.type) || !concepts.has(relation.source) || !concepts.has(relation.target)) continue
      seen.add(id)
      edges.push(relationEdge(id, relation.source, relation.target, relation.type, 1.5 + Math.min(3, Math.log2(1 + relation.books))))
    }
  }
  if (showBooks && read[0]) {
    for (const speaking of read[0].books) {
      const bookNode = `book:${speaking.book.id}`
      nodes.push({
        id: bookNode,
        label: bookLabel(speaking.book),
        size: 18,
        color: BOOK_COLOR,
        borderColor: speaking.book.partial ? PARTIAL_COLOR : '#ffffff',
        borderStyle: speaking.book.partial ? 'dashed' : 'solid',
        borderWidth: speaking.book.partial ? 3 : 1,
        shape: 'round-rectangle',
        classes: bookNode === selectedId ? ['selected', 'book'] : ['book'],
      })
      edges.push({
        id: `speaks:${speaking.book.id}`,
        source: bookNode,
        target: read[0].concept.id,
        kind: 'SPEAKS_OF',
        width: 1,
        opacity: 0.5,
        color: BOOK_COLOR,
        lineStyle: 'dotted',
        arrow: 'none',
        sourceArrow: 'none',
        label: '',
      })
    }
  }
  return { nodes, edges, concepts }
}

/** Relation types that appear in the neighbourhoods read so far (types the reader can switch off). */
export function relationTypesIn(read: Neighbourhoods): string[] {
  const present = new Set<string>()
  read.forEach((hood) => hood.relations.forEach((r) => present.add(r.type)))
  return RELATION_TYPES.map((t) => t.type).filter((t) => present.has(t))
}

/** The sentence for a relation seen from a concept: "is part of", "has part", "must be understood before", and so on. */
export function relationPhrase(type: string, outgoing: boolean): string {
  switch (type) {
    case 'PART_OF':
      return outgoing ? 'is part of' : 'has as a part'
    case 'PREREQUISITE_OF':
      return outgoing ? 'is a prerequisite of' : 'has as a prerequisite'
    case 'CONTRASTS_WITH':
      return 'contrasts with'
    case 'ALTERNATIVE_TO':
      return 'is an alternative to'
    default:
      return type
  }
}
