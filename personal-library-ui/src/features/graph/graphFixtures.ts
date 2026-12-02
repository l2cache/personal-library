import type { BookConceptGraph, BookDependencies, ConceptNeighbourhood, LibraryMap } from '../../api/client'

const id = (n: number) => `0196a000-0000-7000-8000-${String(n).padStart(12, '0')}`

export const A = id(1)
export const B = id(2)
export const C = id(3)
export const D = id(4)
export const CAT_MATH = id(21)
export const CAT_CODE = id(22)
export const COLLECTION = id(31)

const coverage = { libraryBooks: 5, readyBooks: 4, partialBooks: 1, notReadyCount: 1, notReady: [] }

/** Four ready books: A and B overlap and share concepts, B builds on A (and A on B), C cites A, D is read in part. */
export const libraryMap: LibraryMap = {
  coverage,
  inScope: 4,
  nodes: [
    { id: A, title: 'Linear Algebra Done Right', authors: ['Sheldon Axler'], categories: [{ id: CAT_MATH, name: 'Mathematics' }], collections: [], partial: false, gaps: 0, skipped: 0, parts: 0, concepts: 120, readingStatus: 'FINISHED' },
    { id: B, title: 'Matrix Analysis', authors: ['Roger Horn'], categories: [{ id: CAT_MATH, name: 'Mathematics' }], collections: [], partial: false, gaps: 0, skipped: 0, parts: 0, concepts: 80, readingStatus: 'UNREAD' },
    { id: C, title: 'Programming Pearls', authors: ['Jon Bentley'], categories: [{ id: CAT_CODE, name: 'Programming' }], collections: [], partial: false, gaps: 0, skipped: 0, parts: 0, concepts: 40, readingStatus: 'UNREAD' },
    { id: D, title: 'A Book Read In Part', authors: [], categories: [], collections: [], partial: true, gaps: 2, skipped: 3, parts: 12, concepts: 10, readingStatus: 'UNREAD' },
  ],
  edges: [
    { source: A, target: B, kind: 'OVERLAP', directed: false, strength: 0.6, evidence: { sectionPairs: 7 } },
    { source: A, target: B, kind: 'SHARED_CONCEPTS', directed: false, strength: 0.3, evidence: { shared: 14 } },
    { source: A, target: C, kind: 'SHARED_CONCEPTS', directed: false, strength: 0.1, evidence: { shared: 3 } },
    { source: C, target: A, kind: 'CITES', directed: true, strength: 1, evidence: { references: 2, mentions: 5 } },
    { source: B, target: A, kind: 'BUILDS_ON', directed: true, strength: 0.4, evidence: { prerequisites: 4 } },
    { source: D, target: A, kind: 'BUILDS_ON', directed: true, strength: 0.2, evidence: { prerequisites: 2 } },
  ],
  cut: {
    perBook: 8,
    minSharedConcepts: 3,
    minPrerequisites: 2,
    maxPerKind: 1000,
    hubBooks: 20,
    kinds: [
      { kind: 'OVERLAP', candidates: 1, kept: 1 },
      { kind: 'SHARED_CONCEPTS', candidates: 2, kept: 2 },
      { kind: 'CITES', candidates: 1, kept: 1 },
      { kind: 'BUILDS_ON', candidates: 6200, kept: 2 },
    ],
  },
  notes: [
    { code: 'BOOKS_NOT_READY', message: '1 of 5 books are not ready for discovery and are not used: Unfinished.' },
    { code: 'EDGES_LIMITED', message: '6198 weaker relations between the books are not shown.' },
  ],
}

export const noReadyMap: LibraryMap = {
  coverage: { libraryBooks: 3, readyBooks: 0, partialBooks: 0, notReadyCount: 3, notReady: [] },
  inScope: 0,
  nodes: [],
  edges: [],
  cut: { perBook: 8, minSharedConcepts: 3, minPrerequisites: 2, maxPerKind: 1000, hubBooks: 20, kinds: [] },
  notes: [{ code: 'NO_READY_BOOKS', message: 'None of the 3 books is ready for discovery.' }],
}

const place = (book: string, page: number, statement: string, kind = 'DEFINES') => ({
  kind,
  statement,
  pdfPage: page,
  sectionTitle: `Chapter ${page}`,
  readerPath: `/books/${book}/read?page=${page}`,
})

/** The reading order of B: A is its foundation (and builds on B in turn: a 2-cycle), D builds on B, C cites A. */
export const dependencies: BookDependencies = {
  bookId: B,
  ready: true,
  depth: 1,
  nodes: [
    { id: A, title: 'Linear Algebra Done Right', authors: ['Sheldon Axler'], layer: -1, partial: false, gaps: 0, skipped: 0, parts: 0 },
    { id: B, title: 'Matrix Analysis', authors: ['Roger Horn'], layer: 0, partial: false, gaps: 0, skipped: 0, parts: 0 },
    { id: D, title: 'A Book Read In Part', authors: [], layer: 1, partial: true, gaps: 2, skipped: 3, parts: 12 },
  ],
  edges: [
    {
      source: B,
      target: A,
      kind: 'BUILDS_ON',
      weight: 7,
      strength: 0.7,
      evidence: [
        { prerequisite: { id: id(51), name: 'Vector space' }, neededFor: { id: id(52), name: 'Eigenvalue' }, statedBy: 3, taughtIn: place(A, 12, 'A vector space is a set'), neededIn: place(B, 40, 'Eigenvalues live in a vector space', 'EXPLAINS') },
      ],
      works: [],
    },
    { source: A, target: B, kind: 'BUILDS_ON', weight: 1, strength: 0.1, evidence: [], works: [] },
    { source: D, target: B, kind: 'BUILDS_ON', weight: 2, strength: 0.2, evidence: [], works: [] },
    { source: B, target: A, kind: 'CITES', weight: 2, strength: 1, evidence: [], works: [{ title: 'Linear Algebra', year: 1996, mentions: 3, readerPath: `/books/${B}/read?page=77` }] },
  ],
  notes: [{ code: 'BOOKS_PARTLY_READ', message: 'Some of the books drawn were read only in part.' }],
}

export const noDependencies: BookDependencies = {
  bookId: B,
  ready: true,
  depth: 1,
  nodes: [{ id: B, title: 'Matrix Analysis', authors: [], layer: 0, partial: false, gaps: 0, skipped: 0, parts: 0 }],
  edges: [],
  notes: [{ code: 'NO_DEPENDENCIES', message: 'No other book teaches what this book needs.' }],
}

export const notReadyDependencies: BookDependencies = {
  bookId: B,
  ready: false,
  depth: 1,
  nodes: [{ id: B, title: 'Matrix Analysis', authors: [], layer: 0, partial: false, gaps: 0, skipped: 0, parts: 0 }],
  edges: [],
  notes: [{ code: 'BOOK_NOT_READY', message: 'This book is not ready for discovery yet.' }],
}

export const CONCEPT_VECTOR = id(51)
export const CONCEPT_EIGEN = id(52)
export const CONCEPT_BASIS = id(53)
export const CONCEPT_FIELD = id(54)

export const conceptGraph: BookConceptGraph = {
  bookId: B,
  title: 'Matrix Analysis',
  ready: true,
  partial: false,
  concepts: 900,
  relations: 300,
  nodes: [
    { id: CONCEPT_VECTOR, name: 'Vector space', description: 'A set with addition and scaling', mentions: 30, kind: 'DEFINES', kinds: { DEFINES: 2, MENTIONS: 28 }, otherBooks: 3, place: place(B, 12, 'A vector space is a set') },
    { id: CONCEPT_EIGEN, name: 'Eigenvalue', description: null, mentions: 20, kind: 'EXPLAINS', kinds: { EXPLAINS: 20 }, otherBooks: 0, place: place(B, 40, 'Eigenvalues are roots', 'EXPLAINS') },
    { id: CONCEPT_BASIS, name: 'Basis', description: null, mentions: 10, kind: 'MENTIONS', kinds: { MENTIONS: 10 }, otherBooks: 1, place: place(B, 14, 'A basis', 'MENTIONS') },
  ],
  edges: [
    { source: CONCEPT_VECTOR, target: CONCEPT_EIGEN, type: 'PREREQUISITE_OF', statedByOthers: 2 },
    { source: CONCEPT_BASIS, target: CONCEPT_VECTOR, type: 'PART_OF', statedByOthers: 0 },
    { source: CONCEPT_EIGEN, target: CONCEPT_BASIS, type: 'CONTRASTS_WITH', statedByOthers: 0 },
  ],
  notes: [{ code: 'CONCEPTS_LIMITED', message: '3 of 900 concepts are shown.' }],
}

const book = (n: string, title: string, partial = false) => ({ id: n, title, authors: ['An Author'], partial, gaps: 0, skipped: 0, parts: 0, readingStatus: 'UNREAD' })

/** The neighbourhood of Vector space: Eigenvalue needs it, it has Basis as a part; two books speak of it. */
export const neighbourhoodVector: ConceptNeighbourhood = {
  concept: { id: CONCEPT_VECTOR, name: 'Vector space', description: 'A set with addition and scaling', books: 3, mentions: 40 },
  aliases: ['linear space'],
  neighbours: [
    { id: CONCEPT_EIGEN, name: 'Eigenvalue', description: null, books: 2, mentions: 20 },
    { id: CONCEPT_BASIS, name: 'Basis', description: null, books: 1, mentions: 10 },
  ],
  relations: [
    { source: CONCEPT_VECTOR, target: CONCEPT_EIGEN, type: 'PREREQUISITE_OF', outgoing: true, books: 2, statedBy: [book(A, 'Linear Algebra Done Right')] },
    { source: CONCEPT_BASIS, target: CONCEPT_VECTOR, type: 'PART_OF', outgoing: false, books: 1, statedBy: [book(B, 'Matrix Analysis')] },
  ],
  relationsTotal: 5,
  books: [
    { book: book(A, 'Linear Algebra Done Right'), mentions: 25, kind: 'DEFINES', place: place(A, 12, 'A vector space is a set') },
    { book: book(B, 'Matrix Analysis', true), mentions: 15, kind: 'EXPLAINS', place: place(B, 14, 'Vector spaces', 'EXPLAINS') },
  ],
  booksTotal: 2,
  booksNotReady: 1,
  notes: [{ code: 'RELATIONS_LIMITED', message: '2 of 5 relations are shown.' }],
}

/** The neighbourhood of Eigenvalue: it needs Vector space (the same relation as above, read from its other end) and has Spectrum. */
export const neighbourhoodEigen: ConceptNeighbourhood = {
  concept: { id: CONCEPT_EIGEN, name: 'Eigenvalue', description: null, books: 2, mentions: 20 },
  aliases: [],
  neighbours: [
    { id: CONCEPT_VECTOR, name: 'Vector space', description: null, books: 3, mentions: 40 },
    { id: CONCEPT_FIELD, name: 'Spectrum', description: null, books: 1, mentions: 5 },
  ],
  relations: [
    { source: CONCEPT_VECTOR, target: CONCEPT_EIGEN, type: 'PREREQUISITE_OF', outgoing: false, books: 2, statedBy: [] },
    { source: CONCEPT_EIGEN, target: CONCEPT_FIELD, type: 'ALTERNATIVE_TO', outgoing: true, books: 1, statedBy: [] },
  ],
  relationsTotal: 2,
  books: [],
  booksTotal: 0,
  booksNotReady: 0,
  notes: [],
}
