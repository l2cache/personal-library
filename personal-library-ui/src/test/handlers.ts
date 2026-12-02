import { http, HttpResponse } from 'msw'
import type { components } from '../api/schema'

export type SystemInfo = components['schemas']['SystemInfo']

export const sampleSystemInfo: SystemInfo = {
  applicationName: 'personal-library-service',
  applicationVersion: '0.1.0',
  databaseVersion: '18.1',
  pgvectorVersion: '0.8.7',
  modelProfile: 'stub',
  activeProfiles: ['stub'],
}

export function systemInfoHandler(info: SystemInfo = sampleSystemInfo) {
  return http.get('/api/system/info', () => HttpResponse.json(info))
}
export type BookDetail = components['schemas']['BookDetail']
export type BookCard = components['schemas']['BookCardResponse']

export const sampleBook: BookDetail = {
  id: '0196a000-0000-7000-8000-000000000001',
  originalFilename: 'Domain-Driven Design.pdf',
  pageCount: 560,
  sizeBytes: 5_452_595,
  sha256: 'a'.repeat(64),
  indexingStatus: 'PENDING',
  createdAt: '2026-11-28T10:00:00Z',
  catalogReadyAt: '2026-11-28T10:00:02Z',
  title: 'Domain-Driven Design',
  subtitle: 'Tackling Complexity in the Heart of Software',
  authors: [{ id: '0196a000-0000-7000-8000-0000000000a1', name: 'Eric Evans' }],
  edition: null,
  publisher: 'Addison-Wesley',
  publicationYear: 2003,
  isbn: null,
  language: 'en',
  description: null,
  sources: {
    TITLE: 'MODEL',
    SUBTITLE: 'MODEL',
    AUTHORS: 'MODEL',
    PUBLISHER: 'MODEL',
    YEAR: 'MODEL',
    LANGUAGE: 'MODEL',
  },
  indexingMode: 'SYNC',
  tocPages: [],
  hasCover: true,
  version: 1,
  identificationState: 'IDENTIFIED',
  identificationFailure: null,
  identificationCallId: '0196a000-0000-7000-8000-0000000000c9',
}

/** The grid line of a book, as `GET /api/books` returns it. */
export function cardOf(book: BookDetail): BookCard {
  return {
    id: book.id,
    title: book.title,
    authors: book.authors.map((a) => a.name),
    originalFilename: book.originalFilename,
    pageCount: book.pageCount,
    indexingStatus: book.indexingStatus,
    identificationState: book.identificationState,
    catalogReadyAt: book.catalogReadyAt ?? book.createdAt,
    hasCover: book.hasCover,
    favorite: false,
    readingStatus: 'UNREAD',
  }
}

export const sampleCard: BookCard = cardOf(sampleBook)

/**
 * Answers `GET /api/books`. With `pageSize` the cards are served page by page (cursor = index of the next card) and
 * `onRequest` sees every request URL.
 */
export function booksHandler(books: BookCard[] = [], pageSize = books.length || 1, onRequest?: (url: URL) => void) {
  return http.get('/api/books', ({ request }) => {
    const url = new URL(request.url)
    onRequest?.(url)
    const from = Number(url.searchParams.get('cursor') ?? 0)
    const items = books.slice(from, from + pageSize)
    const next = from + pageSize < books.length ? String(from + pageSize) : null
    return HttpResponse.json({ items, nextCursor: next, dangling: noDangling })
  })
}

/** No reference of the search names something that was deleted. */
export const noDangling = { authorIds: [], tagIds: [], categoryIds: [] }

/** Answers `GET /api/books/{id}` and `GET /api/books/{id}/pages` (printed page labels) for the reader. */
export function readerHandlers(book: BookDetail = sampleBook, labels: (string | null)[] = []) {
  return [
    http.get(`/api/books/${book.id}`, () => HttpResponse.json(book)),
    http.get(`/api/books/${book.id}/pages`, () =>
      HttpResponse.json({
        source: labels.some(Boolean) ? 'PDF_PAGE_LABELS' : 'NONE',
        labels,
      }),
    ),
    http.get(`/api/books/${book.id}/sections`, () => HttpResponse.json({ source: null, sections: [] })),
  ]
}

/** Answers an upload with the given book (201) or a problem+json rejection. */
export function uploadHandler(result: BookDetail | { status: number; code: string; detail: string }) {
  return http.post('/api/books', () =>
    'code' in result
      ? HttpResponse.json(
          { status: result.status, code: result.code, detail: result.detail },
          {
            status: result.status,
            headers: { 'Content-Type': 'application/problem+json' },
          },
        )
      : HttpResponse.json(result, { status: 201 }),
  )
}

export type LlmCallSummary = components['schemas']['LlmCallSummary']
export type LlmCallDetail = components['schemas']['LlmCallDetail']
export type ModelsOverview = components['schemas']['ModelsOverview']
export type ModelTestResult = components['schemas']['ModelTestResult']
export type PromptInfo = components['schemas']['PromptInfo']

export const sampleCall: LlmCallSummary = {
  id: '0196a000-0000-7000-8000-0000000000c1',
  startedAt: '2026-11-28T10:00:00Z',
  purpose: 'settings.test-model',
  role: 'generation',
  mode: 'ONLINE',
  promptId: 'system/ping',
  promptVersion: 1,
  vendorRequested: 'anthropic',
  modelRequested: 'claude-haiku-5-5',
  vendor: 'anthropic',
  model: 'claude-haiku-5-5',
  substituted: false,
  status: 'SUCCEEDED',
  inputTokens: 58,
  outputTokens: 4,
  latencyMs: 640,
  traceId: '0196a000-0000-7000-8000-0000000000d1',
  error: null,
}

export const sampleDetail: LlmCallDetail = {
  ...sampleCall,
  finishedAt: '2026-11-28T10:00:01Z',
  promptRevisionId: '0196a000-0000-7000-8000-0000000000e1',
  cacheReadTokens: 0,
  cacheWriteTokens: 0,
  reasoningTokens: null,
  parentCallId: null,
  bookId: null,
  conversationId: null,
  messageId: null,
  modelBatchId: null,
  batchCustomId: null,
  parameters: { effort: 'low', maxTokens: 400 },
  request: {
    system: 'You are a connectivity probe.',
    user: 'Reply with the single word "pong".',
  },
  response: { id: 'msg_1', finishReason: 'end_turn' },
  result: { finishReason: 'end_turn' },
  responseText: 'pong',
}

export const sampleOverview: ModelsOverview = {
  profile: 'default',
  strictVendors: false,
  vendors: [
    {
      key: 'anthropic',
      credentialsPresent: true,
      roles: [{ role: 'generation', available: true }],
    },
    {
      key: 'openai',
      credentialsPresent: false,
      roles: [
        { role: 'generation', available: false },
        { role: 'embeddings', available: false },
      ],
    },
  ],
  roleSwitches: [],
  roleEffects: [
    {
      role: 'generation',
      fileVendor: 'anthropic',
      fileModel: 'claude-haiku-5-5',
      switchVendor: null,
      switchModel: null,
      switchSource: null,
      requestedVendor: 'anthropic',
      requestedModel: 'claude-haiku-5-5',
      vendor: 'anthropic',
      model: 'claude-haiku-5-5',
      substituted: false,
      substitutionReason: null,
      problem: null,
    },
    {
      role: 'classification',
      fileVendor: 'typesafe',
      fileModel: 'jev-1.14.0',
      switchVendor: null,
      switchModel: null,
      switchSource: null,
      requestedVendor: 'typesafe',
      requestedModel: 'jev-1.14.0',
      vendor: 'typesafe',
      model: 'jev-1.14.0',
      substituted: false,
      substitutionReason: null,
      problem: null,
    },
  ],
  classification: {
    vendorRequested: 'typesafe',
    modelRequested: 'jev-1.14.0',
    vendor: 'typesafe',
    model: 'jev-1.14.0',
    substituted: false,
    source: 'prompt',
    problem: null,
  },
  substitutions: [
    {
      vendor: 'anthropic',
      substituteVendor: 'openai',
      substituteModel: 'gpt-5.5',
      active: false,
    },
  ],
  models: [
    {
      vendor: 'anthropic',
      model: 'claude-opus-5-5',
      roles: ['generation'],
      supportsEffort: true,
      effortLevels: ['low', 'medium', 'high', 'xhigh', 'max'],
      supportsTemperature: false,
      contextWindow: 1_000_000,
      structuredOutput: true,
      tools: true,
      dimensions: null,
    },
  ],
}

export const samplePrompts: PromptInfo[] = [
  {
    id: 'system/ping',
    role: 'generation',
    version: 1,
    vendor: 'anthropic',
    model: 'claude-haiku-5-5',
    variables: ['word'],
    valid: true,
    error: null,
    warning: null,
    origin: 'file',
    sha256: 'b'.repeat(64),
    revisionId: '0196a000-0000-7000-8000-0000000000e1',
  },
]

/** Answers the call-log list; `onRequest` sees every request URL (to assert the filters that were sent). */
export function llmCallsHandler(
  items: LlmCallSummary[] = [],
  onRequest?: (url: URL) => void,
  nextCursor: string | null = null,
) {
  return http.get('/api/llm-calls', ({ request }) => {
    onRequest?.(new URL(request.url))
    return HttpResponse.json({ items, nextCursor })
  })
}

export function llmCallHandler(detail: LlmCallDetail = sampleDetail) {
  return http.get('/api/llm-calls/:id', () => HttpResponse.json(detail))
}

export type EmbeddingSpaces = components['schemas']['EmbeddingSpacesOverview']

export const sampleSpaces: EmbeddingSpaces = {
  activeKey: 'voyage/voyage-4',
  backfillingKey: null,
  costNote: 'A switch embeds every chunk of every book once in the new space; the vendor bills these tokens.',
  spaces: [
    {
      key: 'voyage/voyage-4',
      vendor: 'voyage',
      model: 'voyage-4',
      dimensions: 1024,
      status: 'ACTIVE',
      callable: true,
      unavailableReason: null,
      booksReady: 3,
      booksTotal: 3,
      activatedAt: '2026-11-28T10:00:00Z',
      holdsVectors: false,
    },
    {
      key: 'openai/text-embedding-3-small',
      vendor: 'openai',
      model: 'text-embedding-3-small',
      dimensions: 1536,
      status: 'AVAILABLE',
      callable: true,
      unavailableReason: null,
      booksReady: 0,
      booksTotal: 3,
      activatedAt: null,
      holdsVectors: false,
    },
  ],
}

export function embeddingSpacesHandler(spaces: EmbeddingSpaces = sampleSpaces) {
  return http.get('/api/embedding-spaces', () => HttpResponse.json(spaces))
}

export function modelsHandler(overview: ModelsOverview = sampleOverview) {
  return http.get('/api/models', () => HttpResponse.json(overview))
}

export function promptsHandler(prompts: PromptInfo[] = samplePrompts) {
  return http.get('/api/prompts', () => HttpResponse.json(prompts))
}

export function modelTestHandler(result: ModelTestResult) {
  return http.post('/api/models/test', () => HttpResponse.json(result))
}

export type CategoryNode = components['schemas']['CategoryResponse']
export type BookTag = components['schemas']['BookTagResponse']
export type TagInfo = components['schemas']['TagResponse']
export type AuthorInfo = components['schemas']['AuthorResponse']

export const sampleTag: BookTag = {
  id: '0196a000-0000-7000-8000-0000000000b1',
  name: 'architecture',
  source: 'USER',
  confidence: null,
}

/** Empty organization state of the app: no tags, categories or authors; tests override what they need. */
export function organizationHandlers() {
  return [
    http.get('/api/tags', () => HttpResponse.json({ items: [], nextCursor: null })),
    http.get('/api/categories', () => HttpResponse.json({ items: [] })),
    http.get('/api/category-suggestions/shelves', () =>
      HttpResponse.json({ items: [], totalShelves: 0, totalBooks: 0 }),
    ),
    http.get('/api/authors', () => HttpResponse.json({ items: [], nextCursor: null })),
    http.get('/api/books/:id/reading-state', () => HttpResponse.json({ favorite: false, readingStatus: 'UNREAD' })),
    http.get('/api/books/:id/tags', () => HttpResponse.json({ tags: [], rejected: [] })),
    http.get('/api/books/:id/categories', () => HttpResponse.json({ categories: [], rejected: [] })),
  ]
}

/** Answers the organization calls of one book page: reading state, tags and categories (all empty by default). */
export function bookOrganizationHandlers(
  bookId: string,
  state: {
    favorite: boolean
    readingStatus: components['schemas']['ReadingStateResponse']['readingStatus']
  } = {
    favorite: false,
    readingStatus: 'UNREAD',
  },
  tags: BookTag[] = [],
) {
  return [
    http.get(`/api/books/${bookId}/reading-state`, () => HttpResponse.json(state)),
    http.get(`/api/books/${bookId}/tags`, () => HttpResponse.json({ tags, rejected: [] })),
    http.get(`/api/books/${bookId}/categories`, () => HttpResponse.json({ categories: [], rejected: [] })),
  ]
}

export type Collection = components['schemas']['CollectionResponse']

/** A manual collection as `GET /api/collections` returns it. */
export function sampleCollection(overrides: Partial<Collection> = {}): Collection {
  return {
    id: '0196a000-0000-7000-8000-0000000000e1',
    version: 0,
    state: 'OK',
    name: 'Java',
    description: null,
    kind: 'MANUAL',
    bookCount: 0,
    dangling: noDangling,
    createdAt: '2026-11-28T10:00:00Z',
    updatedAt: '2026-11-28T10:00:00Z',
    ...overrides,
  }
}

/** No collections: the sidebar and the book page sections of the app find nothing; tests override what they need. */
export function collectionHandlers() {
  return [
    http.get('/api/collections', () => HttpResponse.json({ items: [] })),
    http.get('/api/books/:id/collections', () => HttpResponse.json({ items: [] })),
  ]
}

export type ProcessingState = components['schemas']['ProcessingResponse']

/** A book whose local stages all finished. */
export const sampleProcessing: ProcessingState = {
  indexingStatus: 'READY',
  indexingMode: 'SYNC',
  stages: [
    {
      stage: 'COVER',
      after: [],
      status: 'DONE',
      attempts: 1,
      enrichment: false,
      waitingForOwner: false,
      startedAt: '2026-11-28T10:00:03Z',
      finishedAt: '2026-11-28T10:00:03.200Z',
      summary: 'Cover already present',
      error: null,
    },
    {
      stage: 'EXTRACT_TEXT',
      after: [],
      status: 'DONE',
      attempts: 1,
      enrichment: false,
      waitingForOwner: false,
      startedAt: '2026-11-28T10:00:03Z',
      finishedAt: '2026-11-28T10:00:08Z',
      summary: '560 pages, 1,203,455 characters',
      error: null,
    },
    {
      stage: 'PAGE_LABELS',
      after: ['EXTRACT_TEXT'],
      status: 'DONE',
      attempts: 1,
      enrichment: false,
      waitingForOwner: false,
      startedAt: '2026-11-28T10:00:08Z',
      finishedAt: '2026-11-28T10:00:09Z',
      summary: '540 labels inferred from page headers and footers',
      error: null,
    },
    {
      stage: 'TOC_LOCATE',
      after: ['EXTRACT_TEXT'],
      status: 'DONE',
      attempts: 1,
      enrichment: false,
      waitingForOwner: false,
      startedAt: '2026-11-28T10:00:08Z',
      finishedAt: '2026-11-28T10:00:09Z',
      summary: 'Contents on PDF pages 5-8 (score 0.88)',
      error: null,
    },
  ],
}

/** Answers `GET /api/books/{id}/processing`. */
export function processingHandler(state: ProcessingState = sampleProcessing) {
  return http.get('/api/books/:id/processing', () => HttpResponse.json(state))
}

export const sampleConversationDefaults: components['schemas']['ConversationDefaults'] = {
  grounding: 'STRICT_LIBRARY',
  groundings: [
    { mode: 'STRICT_LIBRARY', relevanceFilter: true },
    { mode: 'LIBRARY_FIRST', relevanceFilter: false },
    { mode: 'GENERAL', relevanceFilter: false },
  ],
  models: [
    { intent: 'ANSWER', vendor: 'anthropic', model: 'claude-sonnet-5-5' },
    { intent: 'EXPLAIN', vendor: 'anthropic', model: 'claude-sonnet-5-5' },
    { intent: 'SUMMARIZE', vendor: 'anthropic', model: 'claude-sonnet-5-5' },
    { intent: 'TRANSLATE_EXPLAIN', vendor: 'anthropic', model: 'claude-sonnet-5-5' },
    { intent: 'APPLY', vendor: 'anthropic', model: 'claude-sonnet-5-5' },
    { intent: 'RESEARCH', vendor: 'anthropic', model: 'claude-sonnet-5-5' },
  ],
}

/** What a conversation falls back on: the prompt files' model for each intent, the relevance filter of each grounding mode. */
export function conversationDefaultsHandler(defaults = sampleConversationDefaults) {
  return http.get('/api/conversation-defaults', () => HttpResponse.json(defaults))
}

/** The owner's settings: the language explanations are written in; a PUT keeps what it was given until the handlers reset. */
export function userSettingsHandlers(initial: string | null = null) {
  let language = initial
  return [
    http.get('/api/settings', () => HttpResponse.json({ language })),
    http.put('/api/settings', async ({ request }) => {
      const body = (await request.json()) as { language?: string | null }
      language = body.language ?? null
      return HttpResponse.json({ language })
    }),
  ]
}

/** How much of a passage the citations of any book may quote: the default of the service. */
export function excerptPolicyHandler(policy: 'FULL' | 'SHORT' | 'NONE' = 'SHORT') {
  return http.get('/api/books/:id/excerpt-policy', () => HttpResponse.json({ policy }))
}

/**
 * No references, nobody cites the book, nothing overlaps or is related to it: the "References", "Related books" and "Overlap"
 * sections of the book page are empty.
 */
export function knowledgeHandlers() {
  return [
    http.get('/api/books/:id/summaries', () =>
      HttpResponse.json({
        state: 'DONE',
        detail: null,
        waiting: false,
        book: null,
        nodes: [],
        nodesTruncated: false,
        summarised: 0,
        gaps: 0,
        strayGaps: [],
        unplacedSummaries: 0,
      }),
    ),
    http.get('/api/books/:id/references', () => HttpResponse.json({ references: [] })),
    http.get('/api/books/:id/cited-by', () => HttpResponse.json({ citedBy: [] })),
    http.get('/api/books/:id/overlaps', () => HttpResponse.json({ overlaps: [] })),
    http.get('/api/books/:id/related', ({ params }) =>
      HttpResponse.json({ bookId: params.id, discoveryReady: false, related: [], notes: [] }),
    ),
  ]
}
