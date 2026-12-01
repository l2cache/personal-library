import type { FoundPassage, PassageSearchResult, ScopeDocument, ScopeResolution } from '../../api/client'

/** Test fixtures of the search feature: a resolution and a passage as the service returns them. */
export function resolutionFor(scope: ScopeDocument, overrides: Partial<ScopeResolution> = {}): ScopeResolution {
  return {
    scope,
    spaceKey: 'voyage/voyage-4',
    resolvedAt: '2026-11-29T10:00:00Z',
    usable: true,
    problem: undefined,
    books: [
      { bookId: 'b1', title: 'Domain-Driven Design', authors: ['Eric Evans'] },
      { bookId: 'b2', title: 'Implementing DDD', authors: ['Vaughn Vernon'] },
    ],
    bookCount: 2,
    excluded: [],
    excludedCount: 0,
    section: undefined,
    collection: undefined,
    ...overrides,
  }
}

export function passage(overrides: Partial<FoundPassage> = {}): FoundPassage {
  return {
    rank: 1,
    chunkId: 'c1',
    chunkIds: ['c1'],
    hitChunks: 1,
    book: { id: 'b1', title: 'Domain-Driven Design', authors: ['Eric Evans'], edition: 'Second edition' },
    place: {
      sectionId: 's2',
      sectionTitle: 'Aggregates',
      sectionKind: 'SECTION',
      chapterTitle: 'Model-Driven Design',
      chapterKind: 'CHAPTER',
      headingPath: 'Model-Driven Design › Aggregates',
      trail: [
        { title: 'Model-Driven Design', kind: 'CHAPTER', level: 1 },
        { title: 'Aggregates', kind: 'SECTION', level: 2 },
      ],
    },
    text: 'An aggregate is a cluster of associated objects that we treat as a unit.',
    charStart: 1000,
    coreStart: 1010,
    charEnd: 1500,
    textGeneration: 3,
    pdfPageStart: 41,
    pdfPageEnd: 41,
    printedPageStart: '23',
    printedPageEnd: '23',
    score: 0.033,
    vectorScore: 0.71,
    textScore: 0.2,
    vectorRank: 1,
    textRank: 2,
    relevance: undefined,
    gaps: [],
    ...overrides,
  }
}

export function searchResult(overrides: Partial<PassageSearchResult> = {}): PassageSearchResult {
  const scope: ScopeDocument = { kind: 'LIBRARY' }
  return {
    outcome: 'FOUND',
    query: 'aggregates',
    scope: resolutionFor(scope),
    settings: {},
    passages: [passage()],
    dropped: [],
    booksWithoutEvidence: [],
    relevance: { requested: false, applied: false, reason: null, unjudged: 0 },
    rerank: { requested: false, applied: false, reason: null, candidates: 0, truncated: 0, model: null, callId: null, millis: 0 },
    stats: {
      traceId: 't1',
      vectorCandidates: 10,
      textCandidates: 4,
      pooled: 12,
      judged: 0,
      memoised: 0,
      missingBookCount: 0,
      embeddingCallId: 'e1',
      embeddingTokens: 3,
      decisionCallIds: [],
      relevanceModel: null,
      resolveMs: 1,
      embedMs: 20,
      searchMs: 5,
      filterMs: 0,
      expandMs: 2,
      totalMs: 31,
    },
    notes: [],
    ...overrides,
  }
}
