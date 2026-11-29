import type { Citation, Comparison } from '../../api/client'
import { citation } from './fixtures'

/** A comparison of two authors: Alice (book b1, citations 1 and 2) and Bob (book b2, citations 3 and 4), one confirmed disagreement and one rejected. */
export function comparison(overrides: Partial<Comparison> = {}): Comparison {
  const checks: Comparison['checks'] = {
    foreignCitationsRemoved: 0,
    itemsDropped: 0,
    itemsOverLimit: 0,
    claimCheck: 'DONE',
    itemsChecked: 4,
    itemsFlaggedFirst: 0,
    repaired: false,
    itemsUnsupported: 0,
    itemsUnchecked: 0,
    disagreementsProposed: 2,
    disagreementsMalformed: 0,
    disagreementsOverLimit: 0,
    stanceCheck: 'DONE',
  }
  const side = (author: string, authorName: string, itemId: string, text: string, citations: number[]) => ({
    author,
    authorName,
    itemId,
    text,
    citations,
  })
  const item = (id: string, text: string, citations: number[], label: string, term: string | null = null) => ({
    id,
    term,
    text,
    labels: [label],
    citations,
    support: 'SUPPORTED' as const,
  })
  return {
    version: 1,
    outcome: 'COMPARED',
    topic: 'Guarding aggregates',
    topicRelation: 'SAME_TOPIC',
    relationNote: 'Both write about aggregates.',
    authors: [
      {
        key: 'A1',
        name: 'Alice Author',
        books: [{ id: 'b1', title: 'Builders' }],
        passageCount: 2,
        hasEvidence: true,
        definitions: [item('A1.d1', 'An aggregate is a cluster.', [1], 'P1', 'Aggregate')],
        assumptions: [],
        limitations: [],
        positions: [item('A1.p1', 'The root guards invariants.', [2], 'P2')],
      },
      {
        key: 'A2',
        name: 'Bob Builder',
        books: [{ id: 'b2', title: 'Tests' }],
        passageCount: 2,
        hasEvidence: true,
        definitions: [],
        assumptions: [item('A2.a1', 'Tests build valid roots.', [3], 'P3')],
        limitations: [],
        positions: [item('A2.p1', 'Invariants are checked by tests.', [4], 'P4')],
      },
    ],
    disagreements: [
      {
        id: 'D1',
        topic: 'Who guards invariants',
        summary: 'One says the root, the other the tests.',
        left: side('A1', 'Alice Author', 'A1.p1', 'The root guards invariants.', [2]),
        right: side('A2', 'Bob Builder', 'A2.p1', 'Invariants are checked by tests.', [4]),
        stance: 'CONFLICTING',
        confidence: 0.9,
      },
    ],
    rejectedDisagreements: [
      {
        id: 'D2',
        topic: 'Size of aggregates',
        summary: 'Both want them small.',
        left: side('A1', 'Alice Author', 'A1.d1', 'An aggregate is a cluster.', [1]),
        right: side('A2', 'Bob Builder', 'A2.a1', 'Tests build valid roots.', [3]),
        stance: 'AGREEING',
        confidence: 0.88,
        reason: 'OTHER_STANCE',
      },
    ],
    droppedItems: [],
    coverage: {
      booksInScope: 2,
      authorsInScope: 2,
      maxAuthors: 6,
      passagesPerAuthor: 5,
      withoutEvidence: [],
      withoutEvidenceCount: 0,
      omitted: [],
      omittedCount: 0,
    },
    checks,
    ...overrides,
  }
}

/** The four citations of {@link comparison}: ordinals 1 and 2 of book b1, 3 and 4 of book b2. */
export function comparisonCitations(): Citation[] {
  const base = { authors: [] as string[] }
  return [
    citation({ ...base, id: 'c1', ordinal: 1, label: 'P1', bookId: 'b1', title: 'Builders', authors: ['Alice Author'] }),
    citation({
      id: 'c2',
      ordinal: 2,
      label: 'P2',
      bookId: 'b1',
      title: 'Builders',
      authors: ['Alice Author'],
      pdfPage: 50,
      pdfPageEnd: 50,
      printedPage: '32',
      printedPageEnd: '32',
      readerPath: '/books/b1/read?page=50&citation=c2',
    }),
    citation({ id: 'c3', ordinal: 3, label: 'P3', bookId: 'b2', title: 'Tests', authors: ['Bob Builder'], readerPath: '/books/b2/read?page=7&citation=c3' }),
    citation({ id: 'c4', ordinal: 4, label: 'P4', bookId: 'b2', title: 'Tests', authors: ['Bob Builder'], readerPath: '/books/b2/read?page=9&citation=c4' }),
  ]
}
