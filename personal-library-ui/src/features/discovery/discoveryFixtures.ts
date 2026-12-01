import type { BookPairOverlap, Citation, ConceptChapters, DiscoveryBook, DiscoveryOverview, DiscoveryRun, RelatedBooks } from '../../api/client'

export const BOOK_A = '0196a000-0000-7000-8000-00000000000a'
export const BOOK_B = '0196a000-0000-7000-8000-00000000000b'

export function book(id: string, title: string, partial = false): DiscoveryBook {
  return { id, title, authors: ['An Author'], partial, gaps: partial ? 2 : 0, skipped: partial ? 3 : 0, parts: partial ? 12 : 8, readingStatus: 'UNREAD' }
}

export function citation(ordinal: number, bookId: string, title: string): Citation {
  return {
    id: `0196a000-0000-7000-8000-0000000001${ordinal}0`,
    messageId: null,
    ordinal,
    label: `P${ordinal}`,
    markerStart: -1,
    chunkId: null,
    bookId,
    sectionId: null,
    title,
    authors: ['An Author'],
    edition: null,
    chapterTitle: 'Chapter 1',
    sectionTitle: null,
    headingPath: 'Chapter 1',
    printedPage: '11',
    printedPageEnd: '11',
    pdfPage: 1,
    pdfPageEnd: 1,
    textGeneration: 1,
    charStart: 0,
    charEnd: 20,
    claim: 'x',
    excerpt: 'The aggregate root guards the boundary.',
    gaps: [],
    createdAt: '2026-12-01T00:00:00Z',
    readerPath: `/books/${bookId}/read?page=1&citation=c${ordinal}`,
  }
}

const coverage = { libraryBooks: 3, readyBooks: 2, partialBooks: 1, notReadyCount: 1, notReady: [] }

export const emptyRun = {
  id: '0196a000-0000-7000-8000-0000000000f0',
  question: '',
  createdAt: '2026-12-01T00:00:00Z',
  coverage,
  notes: [],
  citations: [],
  promptVersions: {},
  traceId: null,
}

export const subjectRun: DiscoveryRun = {
  ...emptyRun,
  kind: 'SUBJECT_BOOKS',
  question: 'aggregates',
  notes: [{ code: 'BOOKS_PARTLY_READ', message: '1 of the books used were read only in part.' }],
  subjectBooks: {
    subject: 'aggregates',
    concepts: [{ id: 'c1', name: 'aggregate root', how: 'NAME', similarity: 1, books: 1, mentions: 3 }],
    books: [
      {
        book: book(BOOK_A, 'Roots'),
        rank: 1,
        score: 0.81,
        passages: 2,
        bestRelevance: 0.9,
        conceptMentions: 3,
        matchedConcepts: ['aggregate root'],
        citations: [1],
        places: [
          {
            book: book(BOOK_A, 'Roots'),
            sectionTitle: 'Chapter 1 Roots',
            headingPath: 'Chapter 1 Roots',
            pdfPage: 1,
            kind: 'DEFINES',
            statement: 'The root guards the boundary',
            readerPath: `/books/${BOOK_A}/read?page=1&hl=0-20&gen=1`,
          },
        ],
      },
      {
        book: book(BOOK_B, 'Partial book', true),
        rank: 2,
        score: 0.3,
        passages: 0,
        bestRelevance: null,
        conceptMentions: 1,
        matchedConcepts: ['aggregate root'],
        citations: [],
        places: [],
      },
    ],
    withoutEvidence: [book('0196a000-0000-7000-8000-00000000000c', 'Gardens')],
  },
  citations: [citation(1, BOOK_A, 'Roots')],
}

export const prerequisitesRun: DiscoveryRun = {
  ...emptyRun,
  kind: 'PREREQUISITES',
  question: 'aggregate root',
  prerequisites: {
    topic: 'aggregate root',
    targets: [{ id: 'c1', name: 'aggregate root', how: 'NAME', similarity: 1, books: 1, mentions: 3 }],
    steps: [
      {
        conceptId: 'c2',
        concept: 'domain events',
        depth: 1,
        requiredFor: 'aggregate root',
        statedBy: [book(BOOK_A, 'Roots')],
        readIn: [],
        explanation: 'Domain events are needed before aggregate root.',
        citations: [1],
        support: 'UNSUPPORTED',
      },
    ],
    targetPlaces: [],
    overview: 'Learn events first.',
    overviewCitations: [1],
    overviewSupport: 'SUPPORTED',
    synthesis: 'DONE',
    synthesisProblem: null,
    overviewStatus: 'WRITTEN',
  },
  citations: [citation(1, BOOK_A, 'Roots')],
}

export const nextReadsRun: DiscoveryRun = {
  ...emptyRun,
  kind: 'NEXT_READS',
  question: 'how do roots work',
  nextReads: {
    question: 'how do roots work',
    candidates: 2,
    reads: [
      {
        book: book(BOOK_A, 'Roots'),
        rank: 1,
        score: 0.7,
        reason: 'For how roots work this book offers passages.',
        basis: ['2 passages bear on the question'],
        cautions: ['80% of it overlaps "Finished", which you finished'],
        citations: [1],
        support: 'SUPPORTED',
        reasonStatus: 'WRITTEN',
      },
    ],
    excluded: [book(BOOK_B, 'Finished')],
    withoutEvidence: [],
    withoutEvidenceTotal: 0,
    notShown: 0,
  },
  citations: [citation(1, BOOK_A, 'Roots')],
}

export const overview: DiscoveryOverview = {
  coverage,
  notes: [{ code: 'BOOKS_NOT_READY', message: '1 of 3 books are not ready for discovery and are not used: Pending.' }],
  readyBooks: [book(BOOK_A, 'Roots'), book(BOOK_B, 'Partial book', true)],
  concepts: 4,
  sharedConcepts: 0,
}

export const chapters: ConceptChapters = {
  id: 'c1',
  name: 'data type',
  description: 'About data type',
  aliases: ['type of data'],
  books: [
    {
      book: book(BOOK_A, 'Roots'),
      mentions: 3,
      chapters: [
        {
          sectionId: 's1',
          title: 'Chapter 1',
          headingPath: 'Part > Chapter 1',
          pdfPage: 4,
          mentions: 2,
          kinds: ['DEFINES', 'MENTIONS'],
          statement: 'Defined in the first chapter',
          readerPath: `/books/${BOOK_A}/read?page=4&hl=10-40&gen=1`,
        },
      ],
    },
  ],
  notReady: [{ id: 'p', title: 'Pending', authors: [], reason: 'Still being indexed' }],
  notes: [{ code: 'ONE_BOOK_ONLY', message: 'Only "Roots" speaks of this concept.' }],
}

function side(bookId: string, title: string, voice: string, ordinal: number, unsupported = false) {
  return {
    voice: { name: voice, books: [book(bookId, title)] },
    book: book(bookId, title),
    kind: 'EXPLAINS',
    statement: `${voice} states that replay is honest.`,
    position: `${voice} holds a position on event sourcing.`,
    assumptions: [{ text: `${voice} assumes an audit trail is needed.`, citations: [ordinal], support: 'SUPPORTED' }],
    citations: [ordinal],
    support: unsupported ? 'UNSUPPORTED' : 'SUPPORTED',
    readerPath: `/books/${bookId}/read?page=1&hl=0-20&gen=1`,
  }
}

export const conflictsRun: DiscoveryRun = {
  ...emptyRun,
  kind: 'CONFLICTS',
  question: 'event sourcing',
  approaches: {
    topic: 'event sourcing',
    relation: 'CONFLICTING',
    concepts: [{ id: 'c1', name: 'event sourcing', how: 'NAME', similarity: 1, books: 2, mentions: 4 }],
    voices: [
      { name: 'Alice Author', books: [book(BOOK_A, 'Ledgers')] },
      { name: 'Bob Writer', books: [book(BOOK_B, 'Snapshots')] },
    ],
    pairsFound: 2,
    pairsJudged: 2,
    items: [
      {
        conceptId: 'c1',
        concept: 'event sourcing',
        title: 'Replay or table',
        confidence: 0.9,
        sides: [side(BOOK_A, 'Ledgers', 'Alice Author', 1), side(BOOK_B, 'Snapshots', 'Bob Writer', 2, true)],
      },
    ],
    rejected: [
      {
        concept: 'event sourcing',
        leftVoice: 'Alice Author',
        leftStatement: 'Events are facts.',
        rightVoice: 'Bob Writer',
        rightStatement: 'Events are facts too.',
        stance: 'agreeing',
        confidence: 0.9,
        reason: 'OTHER_STANCE',
      },
    ],
    synthesis: 'DONE',
    synthesisProblem: null,
  },
  citations: [citation(1, BOOK_A, 'Ledgers'), citation(2, BOOK_B, 'Snapshots')],
}

export const alternativesRun: DiscoveryRun = {
  ...conflictsRun,
  kind: 'ALTERNATIVES',
  approaches: { ...conflictsRun.approaches!, relation: 'ALTERNATIVE', rejected: [] },
}

function overlapSide(bookId: string, title: string) {
  return { sectionId: `s-${title}`, title, headingPath: `Part > ${title}`, pdfPage: 3, readerPath: `/books/${bookId}/read?page=3` }
}

export const overlapResult: BookPairOverlap = {
  a: { id: BOOK_A, title: 'Ledgers', authors: ['Alice Author'], ready: true },
  b: { id: BOOK_B, title: 'Snapshots', authors: ['Bob Writer'], ready: true },
  compared: true,
  score: 0.4,
  sharedA: 0.4,
  sharedB: 0.2,
  topics: [{ topic: 'event sourcing', conceptId: 'c1', sectionPairs: 1, level: 'overlapping' }],
  sections: [
    {
      a: overlapSide(BOOK_A, 'Replay'),
      b: overlapSide(BOOK_B, 'Rebuild'),
      level: 'overlapping',
      score: 0.8,
      similarity: 0.91,
      topic: 'event sourcing',
      topicConceptId: 'c1',
      samples: [
        {
          a: { text: 'Events are replayed.', headingPath: 'Replay', pdfPage: 3, printedPage: '11', readerPath: `/books/${BOOK_A}/read?page=3&hl=1-5&gen=1` },
          b: { text: null, headingPath: 'Rebuild', pdfPage: 3, printedPage: null, readerPath: `/books/${BOOK_B}/read?page=3` },
          similarity: 0.91,
        },
      ],
    },
  ],
  notes: [],
}

export const relatedBooks: RelatedBooks = {
  bookId: BOOK_A,
  discoveryReady: true,
  related: [
    {
      id: BOOK_B,
      title: 'Snapshots',
      authors: ['Bob Writer'],
      ready: true,
      score: 1.2,
      reasons: [
        { kind: 'OVERLAP', text: '40% of this book and 20% of the other overlap' },
        { kind: 'SAME_AUTHOR', text: 'Also by Bob Writer' },
      ],
    },
  ],
  notes: [],
}
