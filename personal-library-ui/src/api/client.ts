import type { components, operations } from './schema'

export type SystemInfo = components['schemas']['SystemInfo']
export type BookDetail = components['schemas']['BookDetail']
export type BookCard = components['schemas']['BookCardResponse']
export type BookCardPage = components['schemas']['BookCardPageResponse']
export type IdentificationState = BookDetail['identificationState']
export type IdentificationResult = components['schemas']['IdentificationResultResponse']
export type BookPatch = components['schemas']['BookPatch']
export type FieldSource = BookDetail['sources'][string]
export type ReadingStatus = components['schemas']['ReadingStateResponse']['readingStatus']
export type ReadingState = components['schemas']['ReadingStateResponse']
export type BookTag = components['schemas']['BookTagResponse']
export type RejectedTag = components['schemas']['RejectedTagResponse']
/** The tags a book shows and the model tags the owner removed (they can be restored). */
export type BookTags = components['schemas']['BookTagsResponse']
export type TagInfo = components['schemas']['TagResponse']
export type TagPage = components['schemas']['TagListResponse']
export type CategoryNode = components['schemas']['CategoryResponse']
export type BookCategory = components['schemas']['BookCategoryResponse']
export type RejectedCategory = components['schemas']['RejectedCategoryResponse']
export type BookCategories = components['schemas']['BookCategoriesResponse']
/** A category the model proposed for a book when none of the owner's fits; the owner accepts or dismisses it. */
export type CategorySuggestion = components['schemas']['CategorySuggestionResponse']
/** A shelf the model proposed: the open suggestions that share a path, with a few of their books. */
export type SuggestedShelf = components['schemas']['ShelfResponse']
export type ShelfAction = components['schemas']['ShelfActionResponse']
/** Where an accepted shelf goes: renamed (`name`, optionally `parentName`) or into an existing category. */
export type ShelfTarget = { parentName?: string; name?: string; categoryId?: string }
/** What the last classification run of a book found and decided; `report` is null until a run finished. */
export type Classification = components['schemas']['ClassificationResponse']
export type ClassificationReport = NonNullable<Classification['report']>
/** Ids of a search that name an author, tag or category that no longer exists; the search ignored them. */
export type Dangling = components['schemas']['DanglingResponse']
export type Collection = components['schemas']['CollectionResponse']
export type CollectionKind = Collection['kind']
/** OK holds books; NEEDS_ATTENTION (deleted references) and UNREADABLE (stored criteria) hold none until repaired. */
export type CollectionState = Collection['state']
/** The criteria of a smart collection as the service stores and returns them. */
export type CriteriaBody = components['schemas']['CriteriaBody']
export type CollectionBooksPage = components['schemas']['CollectionBooksResponse']
export type CollectionRef = components['schemas']['CollectionRefResponse']
export type AuthorInfo = components['schemas']['AuthorResponse']
export type AuthorPage = components['schemas']['AuthorPageResponse']
export type PageLabels = components['schemas']['PageLabelsResponse']
export type ProcessingState = components['schemas']['ProcessingResponse']
export type ProcessingStage = ProcessingState['stages'][number]
export type IndexingStatus = ProcessingState['indexingStatus']
export type IndexingMode = ProcessingState['indexingMode']
export type ProcessingBatch = NonNullable<ProcessingStage['batch']>
export type SectionList = components['schemas']['SectionsResponse']
export type BookReferences = components['schemas']['ReferencesResponse']
export type WorkReference = components['schemas']['WorkReference']
export type ReferenceMention = components['schemas']['ReferenceMention']
export type BookCitedBy = components['schemas']['CitedByResponse']
/** A discovery query with its result; `kind` says which of `subjectBooks`, `prerequisites` and `nextReads` is set. */
export type DiscoveryRun = components['schemas']['DiscoveryRun']
export type DiscoveryOverview = components['schemas']['DiscoveryOverview']
export type DiscoveryBook = components['schemas']['DiscoveryBook']
export type DiscoveryNote = components['schemas']['DiscoveryNote']
export type DiscoveryCoverage = components['schemas']['DiscoveryCoverage']
export type ApproachesResult = components['schemas']['ApproachesResult']
export type ApproachItem = components['schemas']['ApproachItem']
export type ApproachSide = components['schemas']['ApproachSide']
export type BookPairOverlap = components['schemas']['BookPairOverlap']
export type OverlapSection = components['schemas']['OverlapSection']
export type RelatedBooks = components['schemas']['RelatedBooks']
export type RelatedBook = components['schemas']['RelatedBook']
export type BookOverlaps = components['schemas']['OverlapsResponse']
export type ConceptChapters = components['schemas']['ConceptChapters']
/** The four graph reads: the library map, a book's dependencies, a book's concept map and a concept's neighbourhood. */
export type LibraryMap = components['schemas']['LibraryMap']
export type GraphBook = components['schemas']['GraphBook']
export type GraphEdge = components['schemas']['GraphEdge']
export type BookDependencies = components['schemas']['BookDependencies']
export type DependencyBook = components['schemas']['DependencyBook']
export type DependencyEdge = components['schemas']['DependencyEdge']
export type BookConceptGraph = components['schemas']['BookConceptGraph']
export type BookConceptNode = components['schemas']['BookConceptNode']
export type ConceptEdge = components['schemas']['ConceptEdge']
export type ConceptNeighbourhood = components['schemas']['ConceptNeighbourhood']
export type GraphPlace = components['schemas']['GraphPlace']

/** The server-side parameters of the library map. */
export interface GraphMapParams {
  collectionId?: string
  categoryId?: string
  perBook?: number
}
export type ConceptLine = components['schemas']['ConceptLine']
export type SectionItem = components['schemas']['SectionResponse']
export type SummaryOverview = components['schemas']['SummaryOverview']
export type SummaryNode = components['schemas']['SummaryNode']
export type SummaryText = components['schemas']['SummaryText']
export type SummaryBranch = components['schemas']['SummaryBranch']
export type SummaryBranchItem = components['schemas']['SummaryBranchItem']
export type ModelsOverview = components['schemas']['ModelsOverview']
export type RoleEffect = components['schemas']['RoleEffect']
export type EmbeddingSpaces = components['schemas']['EmbeddingSpacesOverview']
export type EmbeddingSpace = components['schemas']['EmbeddingSpaceView']
export type EmbeddingHoldings = components['schemas']['EmbeddingHoldings']
export type EmbeddingSpaceDeletion = components['schemas']['EmbeddingSpaceDeletion']
export type EmbeddingBackfill = components['schemas']['EmbeddingBackfillView']
export type ModelTestRequest = components['schemas']['ModelTestRequest']
export type ModelTestResult = components['schemas']['ModelTestResult']
export type PromptInfo = components['schemas']['PromptInfo']
export type PromptRevisionInfo = components['schemas']['PromptRevisionInfo']
export type LlmCallPage = components['schemas']['LlmCallPage']
export type LlmCallSummary = components['schemas']['LlmCallSummary']
export type LlmCallDetail = components['schemas']['LlmCallDetail']
/** Which books a question may consult, as stored and sent (`kind` says which other components count). */
export type ScopeDocument = components['schemas']['ScopeDocument']
export type ScopeKind = ScopeDocument['kind']
/** What a scope means now: the books consulted, the section span, everything left out and why. */
export type ScopeResolution = components['schemas']['ScopeResolutionResponse']
export type RetrievalSettings = components['schemas']['RetrievalSettings']
export type PassageSearchRequest = components['schemas']['PassageSearchRequest']
export type PassageSearchResult = components['schemas']['PassageSearchResponse']
export type FoundPassage = components['schemas']['FoundPassage']
export type ConversationSettings = components['schemas']['ConversationSettings']
export type ModelSelection = components['schemas']['ModelSelection']
export type Grounding = NonNullable<ConversationSettings['grounding']>
export type Conversation = components['schemas']['Conversation']
export type ConversationListItem = components['schemas']['ConversationListItem']
export type ConversationDetail = components['schemas']['ConversationDetail']
export type MessageView = components['schemas']['MessageView']
export type Message = components['schemas']['Message']
export type MessageSnapshot = components['schemas']['MessageSnapshot']
export type AskBody = components['schemas']['AskBody']
export type RegenerateBody = components['schemas']['RegenerateBody']
export type RegenerateOverride = NonNullable<RegenerateBody['settings']>
export type RetrievalPatch = NonNullable<RegenerateOverride['retrieval']>
export type ConversationOrder = NonNullable<
  NonNullable<operations['listConversations']['parameters']['query']>['order']
>
export type ConversationList = components['schemas']['ConversationList']
export type Intent = NonNullable<AskBody['intent']>
export type IntentInputs = components['schemas']['IntentInputs']
export type UserSettings = components['schemas']['UserSettings']
export type Routing = NonNullable<MessageSnapshot['routing']>
export type Citation = components['schemas']['Citation']
export type CitationGap = Citation['gaps'][number]
export type CitationHighlight = NonNullable<Citation['highlight']>
export type PassageHighlight = components['schemas']['HighlightResponse']
export type PassageView = components['schemas']['PassageView']
export type AnswerReport = components['schemas']['AnswerReport']
export type UnsupportedClaim = components['schemas']['UnsupportedClaim']
export type CatalogModel = components['schemas']['CatalogModelInfo']
export type ConversationDefaults = components['schemas']['ConversationDefaults']
export type ExcerptPolicy = components['schemas']['ExcerptPolicyBody']['policy']
export type SearchQuery = components['schemas']['SearchQuery']
export type Comparison = components['schemas']['Comparison']
export type ComparisonVoice = components['schemas']['ComparedVoice']
export type ComparisonItem = components['schemas']['ComparedItem']
export type ComparisonDisagreement = components['schemas']['ComparedDisagreement']

/**
 * What the owner can supply with an upload besides the file (the JSON part `metadata`); empty values are not sent.
 * `tocPages` are PDF page ranges of the table of contents, for example "5-8, 12".
 */
export type UploadMetadata = components['schemas']['UploadMetadata']

/** Callbacks of an upload: bytes sent (0 to 1), all bytes sent (the service now identifies the book), cancellation. */
export interface UploadCallbacks {
  onProgress?: (fraction: number) => void
  onSent?: () => void
  signal?: AbortSignal
}

/** Filters of the call-log list; empty values are not sent. */
export interface LlmCallFilter {
  purpose?: string
  prompt?: string
  role?: string
  vendor?: string
  model?: string
  status?: string
  trace?: string
  book?: string
  conversation?: string
  /** ISO instants; `from` is inclusive, `to` exclusive. */
  from?: string
  to?: string
}

/** An `application/problem+json` response of the service. */
export class ApiProblem extends Error {
  readonly status: number
  readonly code: string
  /** Extra problem properties, for example `existingBookId` of a duplicate upload. */
  readonly properties: Record<string, unknown>

  constructor(status: number, code: string, detail: string, properties: Record<string, unknown> = {}) {
    super(detail)
    this.name = 'ApiProblem'
    this.status = status
    this.code = code
    this.properties = properties
  }
}

/** Reverse proxies answer an oversized body themselves (HTTP 413, not problem+json); it is the upload size limit. */
function fallbackProblem(status: number): ApiProblem {
  if (status === 413) {
    return new ApiProblem(status, 'UPLOAD_TOO_LARGE', 'The file is larger than the upload limit')
  }
  return new ApiProblem(status, `HTTP_${status}`, `Request failed with status ${status}`)
}

export function problemFrom(status: number, text: string): ApiProblem {
  try {
    const body = JSON.parse(text) as Record<string, unknown>
    const code = typeof body.code === 'string' ? body.code : `HTTP_${status}`
    const detail = typeof body.detail === 'string' ? body.detail : `Request failed with status ${status}`
    return new ApiProblem(status, code, detail, body)
  } catch {
    return fallbackProblem(status)
  }
}

async function getJson<T>(path: string): Promise<T> {
  const response = await fetch(path, {
    headers: { Accept: 'application/json' },
  })
  if (!response.ok) {
    throw problemFrom(response.status, await response.text())
  }
  return (await response.json()) as T
}

/**
 * Uploads a PDF as multipart form data: the part `file` and, when there is anything to say, the JSON part `metadata`.
 * XMLHttpRequest is used instead of fetch because it reports upload progress. Aborting `signal` cancels the request
 * (rejects with code `UPLOAD_CANCELLED`); while the bytes are still being sent the service keeps nothing. Once
 * `onSent` has been called the book is stored and identification runs on the service: cancelling then does not undo
 * the upload.
 */
function uploadBook(file: File, metadata: UploadMetadata = {}, callbacks: UploadCallbacks = {}): Promise<BookDetail> {
  const { onProgress, onSent, signal } = callbacks
  return new Promise((resolve, reject) => {
    const request = new XMLHttpRequest()
    const cancelled = () => new ApiProblem(0, 'UPLOAD_CANCELLED', 'The upload was cancelled')
    if (signal?.aborted) {
      reject(cancelled())
      return
    }
    signal?.addEventListener('abort', () => request.abort(), { once: true })
    request.onabort = () => reject(cancelled())
    request.open('POST', '/api/books')
    request.setRequestHeader('Accept', 'application/json')
    request.upload.onprogress = (event) => {
      if (event.lengthComputable) {
        onProgress?.(event.loaded / event.total)
      }
    }
    request.upload.onload = () => onSent?.()
    request.onload = () => {
      if (request.status >= 200 && request.status < 300) {
        resolve(JSON.parse(request.responseText) as BookDetail)
      } else {
        reject(problemFrom(request.status, request.responseText))
      }
    }
    request.onerror = () => reject(new ApiProblem(0, 'NETWORK_ERROR', 'The service could not be reached'))
    const form = new FormData()
    form.append('file', file)
    const supplied = cleanMetadata(metadata)
    if (Object.keys(supplied).length > 0) {
      form.append('metadata', new Blob([JSON.stringify(supplied)], { type: 'application/json' }), 'metadata.json')
    }
    request.send(form)
  })
}

/** The metadata without blank values; names are kept as typed (a comma does not split them). */
function cleanMetadata(metadata: UploadMetadata): UploadMetadata {
  const supplied: UploadMetadata = {}
  if (metadata.title?.trim()) supplied.title = metadata.title.trim()
  const authors = (metadata.authors ?? []).map((a) => a.trim()).filter(Boolean)
  if (authors.length > 0) supplied.authors = authors
  if (metadata.tocPages?.trim()) supplied.tocPages = metadata.tocPages.trim()
  const tags = (metadata.tags ?? []).map((t) => t.trim()).filter(Boolean)
  if (tags.length > 0) supplied.tags = tags
  if (metadata.indexingMode) supplied.indexingMode = metadata.indexingMode
  return supplied
}

async function sendJson<T>(
  method: string,
  path: string,
  body: unknown,
  headers: Record<string, string> = {},
): Promise<T> {
  const response = await fetch(path, {
    method,
    headers: {
      Accept: 'application/json',
      'Content-Type': 'application/json',
      ...headers,
    },
    body: JSON.stringify(body),
  })
  if (!response.ok) {
    throw problemFrom(response.status, await response.text())
  }
  return (await response.json()) as T
}

/** A request without a body whose answer is JSON (an intent such as removing or restoring). */
async function sendEmpty<T>(method: string, path: string): Promise<T> {
  const response = await fetch(path, {
    method,
    headers: { Accept: 'application/json' },
  })
  if (!response.ok) {
    throw problemFrom(response.status, await response.text())
  }
  return (await response.json()) as T
}

async function sendNoContent(method: string, path: string): Promise<void> {
  const response = await fetch(path, { method })
  if (!response.ok) {
    throw problemFrom(response.status, await response.text())
  }
}

async function postJson<T>(path: string, body: unknown): Promise<T> {
  const response = await fetch(path, {
    method: 'POST',
    headers: { Accept: 'application/json', 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  })
  if (!response.ok) {
    throw problemFrom(response.status, await response.text())
  }
  return (await response.json()) as T
}

function llmCallsUrl(filter: LlmCallFilter, limit: number, cursor: string | null): string {
  const params = new URLSearchParams()
  for (const [key, value] of Object.entries(filter)) {
    if (value) params.set(key, value)
  }
  params.set('limit', String(limit))
  if (cursor) params.set('cursor', cursor)
  return `/api/llm-calls?${params.toString()}`
}

export function bookFileUrl(id: string, download = false): string {
  return `/api/books/${id}/file${download ? '?download=true' : ''}`
}

/** The cover (at most 600 x 1200 px) or its thumbnail (at most 200 x 400 px) of a book; both never change. */
export function bookCoverUrl(id: string, size: 'full' | 'thumb' = 'full'): string {
  return `/api/books/${id}/cover?size=${size}`
}

/** How the catalog is ordered; RELEVANCE needs a search text. The service picks one when none is named. */
export type CatalogSort = 'RELEVANCE' | 'ADDED' | 'TITLE'

function booksUrl(cursor: string | null, limit: number, criteria: URLSearchParams, sort?: CatalogSort): string {
  const params = new URLSearchParams(criteria)
  params.set('limit', String(limit))
  if (cursor) params.set('cursor', cursor)
  if (sort) params.set('sort', sort)
  return `/api/books?${params.toString()}`
}

/** How many books the grid loads at a time. */
export const BOOKS_PAGE_SIZE = 48

export const api = {
  systemInfo: () => getJson<SystemInfo>('/api/system/info'),
  /** `criteria` are the query parameters of the catalog search (see `criteriaParams`). */
  books: (
    cursor: string | null = null,
    limit = BOOKS_PAGE_SIZE,
    criteria: URLSearchParams = new URLSearchParams(),
    sort?: CatalogSort,
  ) => getJson<BookCardPage>(booksUrl(cursor, limit, criteria, sort)),
  book: (id: string) => getJson<BookDetail>(`/api/books/${id}`),
  processing: (id: string) => getJson<ProcessingState>(`/api/books/${id}/processing`),
  retryProcessing: (id: string) => sendJson<ProcessingState>('POST', `/api/books/${id}/processing/retry`, {}),
  /** Chooses synchronous or batch indexing for what is left to do; the answer is the new processing state. */
  setIndexingMode: (id: string, mode: IndexingMode) =>
    sendJson<ProcessingState>('POST', `/api/books/${id}/indexing`, { mode }),
  pageLabels: (id: string) => getJson<PageLabels>(`/api/books/${id}/pages`),
  sections: (id: string) => getJson<SectionList>(`/api/books/${id}/sections`),
  /** The summaries of a book: its own and which section has one (no text of the sections), and the state of the stage. */
  summaries: (id: string) => getJson<SummaryOverview>(`/api/books/${id}/summaries`),
  /** The texts of the summaries of a section, and of the sections below it unless `subtree` is false. */
  summaryBranch: (id: string, sectionId: string, subtree: boolean) =>
    getJson<SummaryBranch>(`/api/books/${id}/summaries/sections/${sectionId}?subtree=${subtree}`),
  references: (id: string) => getJson<BookReferences>(`/api/books/${id}/references`),
  citedBy: (id: string) => getJson<BookCitedBy>(`/api/books/${id}/cited-by`),
  /** What discovery can use now: the ready books, those that are not, and how many concepts the ready books share. */
  discoveryOverview: () => getJson<DiscoveryOverview>('/api/discovery/overview'),
  subjectBooks: (subject: string) => sendJson<DiscoveryRun>('POST', '/api/discovery/subject-books', { subject }),
  prerequisites: (topic: string) => sendJson<DiscoveryRun>('POST', '/api/discovery/prerequisites', { topic }),
  nextReads: (question: string) => sendJson<DiscoveryRun>('POST', '/api/discovery/next-reads', { question }),
  /** Alternative solutions (`alternatives`) or conflicting opinions (`conflicts`) of different authors on a topic. */
  approaches: (kind: 'alternatives' | 'conflicts', topic: string) =>
    sendJson<DiscoveryRun>('POST', `/api/discovery/${kind}`, { topic }),
  /** What two books share, with a sample passage from each side. */
  overlap: (bookA: string, bookB: string) =>
    getJson<BookPairOverlap>(`/api/discovery/overlap?bookA=${encodeURIComponent(bookA)}&bookB=${encodeURIComponent(bookB)}`),
  /** The books that overlap a book (the pairs of sections each with the shared topic). */
  bookOverlaps: (id: string) => getJson<BookOverlaps>(`/api/books/${id}/overlaps`),
  relatedBooks: (id: string) => getJson<RelatedBooks>(`/api/books/${id}/related`),
  /** The concepts of the library, those spoken of in most books first; `shared` keeps those of at least two books. */
  concepts: (query = '', shared = false) => {
    const params = new URLSearchParams({ limit: '50' })
    if (query) params.set('q', query)
    if (shared) params.set('shared', 'true')
    return getJson<{ concepts: ConceptLine[] }>(`/api/concepts?${params.toString()}`)
  },
  graphBooks: (params: GraphMapParams) => {
    const query = new URLSearchParams()
    if (params.collectionId) query.set('collectionId', params.collectionId)
    if (params.categoryId) query.set('categoryId', params.categoryId)
    if (params.perBook) query.set('perBook', String(params.perBook))
    const text = query.toString()
    return getJson<LibraryMap>(`/api/graph/books${text ? `?${text}` : ''}`)
  },
  bookDependencies: (bookId: string, depth: number) =>
    getJson<BookDependencies>(`/api/books/${bookId}/dependencies?depth=${depth}`),
  bookConceptGraph: (bookId: string, limit: number) =>
    getJson<BookConceptGraph>(`/api/books/${bookId}/concept-graph?limit=${limit}`),
  conceptNeighbourhood: (conceptId: string) => getJson<ConceptNeighbourhood>(`/api/concepts/${conceptId}/neighbourhood`),
  conceptChapters: (id: string) => getJson<ConceptChapters>(`/api/concepts/${id}/chapters`),
  resolveScope: (scope: ScopeDocument) => postJson<ScopeResolution>('/api/scopes/resolve', scope),
  searchPassages: (request: PassageSearchRequest) =>
    postJson<PassageSearchResult>('/api/search/passages', request),
  searchDefaults: () => getJson<RetrievalSettings>('/api/search/defaults'),
  uploadBook,
  /** `version` is the version of the book the correction is based on; the service refuses it when the book moved on. */
  updateBook: (id: string, patch: BookPatch, version?: number) =>
    sendJson<BookDetail>(
      'PATCH',
      `/api/books/${id}`,
      patch,
      version === undefined ? {} : { 'If-Match': `"${version}"` },
    ),
  /** Identifies the book again, in any state; the answer holds the book and what the run did. */
  identifyAgain: (id: string) =>
    sendJson<IdentificationResult>('POST', `/api/books/${id}/identification`, {}),
  readingState: (bookId: string) => getJson<ReadingState>(`/api/books/${bookId}/reading-state`),
  /** Sets the favourite flag and/or the reading status; what is left out stays. */
  setReadingState: (bookId: string, patch: { favorite?: boolean; readingStatus?: ReadingStatus }) =>
    sendJson<ReadingState>('PUT', `/api/books/${bookId}/reading-state`, patch),
  bookTags: (bookId: string) => getJson<BookTags>(`/api/books/${bookId}/tags`),
  /** Adds one tag by name (a new name creates the tag); nothing else on the book changes. */
  addBookTag: (bookId: string, name: string) => sendJson<BookTags>('POST', `/api/books/${bookId}/tags`, { name }),
  /** Removes one tag; a model tag is remembered as rejected and can be restored. */
  removeBookTag: (bookId: string, tagId: string) => sendEmpty<BookTags>('DELETE', `/api/books/${bookId}/tags/${tagId}`),
  /** Takes back a model tag the owner removed. */
  restoreBookTag: (bookId: string, tagId: string) =>
    sendEmpty<BookTags>('POST', `/api/books/${bookId}/tags/${tagId}/restore`),
  /** The category suggestions of a book, newest first. */
  categorySuggestions: (bookId: string, status = 'OPEN') =>
    getJson<{ items: CategorySuggestion[] }>(`/api/category-suggestions?bookId=${bookId}&status=${status}`),
  /** Creates the proposed category and assigns the book to it as the owner's. */
  acceptCategorySuggestion: (id: string) => sendEmpty<CategorySuggestion>('POST', `/api/category-suggestions/${id}/accept`),
  dismissCategorySuggestion: (id: string) =>
    sendEmpty<CategorySuggestion>('POST', `/api/category-suggestions/${id}/dismiss`),
  /** The open suggestions grouped by shelf, the largest first. */
  suggestedShelves: (limit = 200, offset = 0) =>
    getJson<components['schemas']['ShelvesResponse']>(`/api/category-suggestions/shelves?limit=${limit}&offset=${offset}`),
  /** The books with an open suggestion on a shelf, by title. */
  shelfBooks: (path: string, limit = 50, offset = 0) =>
    getJson<components['schemas']['ShelfBooksResponse']>(
      `/api/category-suggestions/shelves/books?path=${encodeURIComponent(path)}&limit=${limit}&offset=${offset}`,
    ),
  /** Accepts shelves for all their books; a rename or an existing category applies to one shelf. */
  acceptShelves: (paths: string[], target: ShelfTarget = {}) =>
    sendJson<ShelfAction>('POST', '/api/category-suggestions/shelves/accept', { paths, ...target }),
  dismissShelves: (paths: string[]) =>
    sendJson<ShelfAction>('POST', '/api/category-suggestions/shelves/dismiss', { paths }),
  neverSuggestShelves: (paths: string[]) =>
    sendJson<ShelfAction>('POST', '/api/category-suggestions/shelves/never', { paths }),
  /** What the model found for the book: the proposals, the tags with their probabilities, the category decision. */
  classification: (bookId: string) => getJson<Classification>(`/api/books/${bookId}/classification`),
  /** Classifies the book again reusing the stored answers (cheap); with `force` every model is asked again (paid). */
  reclassify: (bookId: string, force = false) =>
    sendEmpty<{ queued: boolean }>('POST', `/api/books/${bookId}/classification/rerun${force ? '?force=true' : ''}`),
  /** Dismisses the suggestion and never suggests that category again for any book. */
  neverSuggestCategory: (id: string) =>
    sendEmpty<CategorySuggestion>('POST', `/api/category-suggestions/${id}/never`),
  /** The vocabulary by name, one page at a time; `text` narrows it to names that contain or resemble it. */
  tags: (text = '', cursor: string | null = null, limit = 50) => {
    const params = new URLSearchParams({ limit: String(limit) })
    if (text) params.set('q', text)
    if (cursor) params.set('cursor', cursor)
    return getJson<TagPage>(`/api/tags?${params.toString()}`)
  },
  /** The tags with these ids (those that exist): how the filter shows the names of ids held in the address. */
  tagsByIds: (ids: string[]) => getJson<TagPage>(`/api/tags?${ids.map((id) => `id=${id}`).join('&')}`),
  categories: () => getJson<{ items: CategoryNode[] }>('/api/categories'),
  createCategory: (name: string, parentId?: string) =>
    sendJson<CategoryNode>('POST', '/api/categories', {
      name,
      parentId: parentId ?? null,
    }),
  renameCategory: (id: string, name: string) => sendJson<CategoryNode>('PATCH', `/api/categories/${id}`, { name }),
  moveCategory: (id: string, parentId: string | null) =>
    sendJson<CategoryNode>('PUT', `/api/categories/${id}/parent`, { parentId }),
  /** One place up or down among the siblings. */
  shiftCategory: (id: string, direction: 'UP' | 'DOWN') =>
    sendJson<CategoryNode>('POST', `/api/categories/${id}/shift`, {
      direction,
    }),
  deleteCategory: (id: string) => sendNoContent('DELETE', `/api/categories/${id}`),
  bookCategories: (bookId: string) => getJson<BookCategories>(`/api/books/${bookId}/categories`),
  /** Assigns one category or subcategory; nothing else on the book changes. */
  assignBookCategory: (bookId: string, categoryId: string) =>
    sendEmpty<BookCategories>('PUT', `/api/books/${bookId}/categories/${categoryId}`),
  /** Removes one category; a model assignment is remembered as rejected and can be restored. */
  unassignBookCategory: (bookId: string, categoryId: string) =>
    sendEmpty<BookCategories>('DELETE', `/api/books/${bookId}/categories/${categoryId}`),
  restoreBookCategory: (bookId: string, categoryId: string) =>
    sendEmpty<BookCategories>('POST', `/api/books/${bookId}/categories/${categoryId}/restore`),
  authors: (text = '', cursor: string | null = null, limit = 100) => {
    const params = new URLSearchParams({ limit: String(limit) })
    if (text) params.set('q', text)
    if (cursor) params.set('cursor', cursor)
    return getJson<AuthorPage>(`/api/authors?${params.toString()}`)
  },
  /** The authors with these ids (those that exist): how the filter shows the names of ids held in the address. */
  authorsByIds: (ids: string[]) => getJson<AuthorPage>(`/api/authors?${ids.map((id) => `id=${id}`).join('&')}`),
  author: (id: string) => getJson<AuthorInfo>(`/api/authors/${id}`),
  collections: (kind?: CollectionKind) =>
    getJson<{ items: Collection[] }>(`/api/collections${kind ? `?kind=${kind}` : ''}`),
  collection: (id: string) => getJson<Collection>(`/api/collections/${id}`),
  /** A manual collection (`criteria` absent) or a smart one (`criteria` required). */
  createCollection: (body: {
    name: string
    description?: string | null
    kind: CollectionKind
    criteria?: CriteriaBody | null
  }) =>
    postJson<Collection>('/api/collections', {
      description: null,
      criteria: null,
      ...body,
    }),
  /** A null component leaves the field; criteria only for a smart collection. */
  updateCollection: (
    id: string,
    patch: {
      name?: string | null
      description?: string | null
      criteria?: CriteriaBody | null
    },
    /** The version of the collection the change is based on; the service refuses it when the collection moved on. */
    version?: number,
  ) =>
    sendJson<Collection>(
      'PATCH',
      `/api/collections/${id}`,
      { name: null, description: null, criteria: null, ...patch },
      version === undefined ? {} : { 'If-Match': `"${version}"` },
    ),
  deleteCollection: (id: string) => sendNoContent('DELETE', `/api/collections/${id}`),
  collectionBooks: (id: string, cursor: string | null = null, limit = BOOKS_PAGE_SIZE) => {
    const params = new URLSearchParams({ limit: String(limit) })
    if (cursor) params.set('cursor', cursor)
    return getJson<CollectionBooksPage>(`/api/collections/${id}/books?${params.toString()}`)
  },
  /** Puts the book into a manual collection (last, or at `position`); a member stays where it is without one. */
  addToCollection: (id: string, bookId: string, position?: number) =>
    sendJson<Collection>('PUT', `/api/collections/${id}/books/${bookId}`, {
      position: position ?? null,
    }),
  removeFromCollection: (id: string, bookId: string) =>
    sendEmpty<Collection>('DELETE', `/api/collections/${id}/books/${bookId}`),
  /** The manual collections that hold the book. */
  bookCollections: (bookId: string) => getJson<{ items: CollectionRef[] }>(`/api/books/${bookId}/collections`),
  /** The conversations; `q` keeps those with the text in the title or in any question or answer of any branch. */
  conversations: (filter: { q?: string; order?: ConversationOrder } = {}) => {
    const params = new URLSearchParams()
    if (filter.q?.trim()) params.set('q', filter.q.trim())
    if (filter.order && filter.order !== 'RECENT') params.set('order', filter.order)
    const query = params.toString()
    return getJson<ConversationList>(`/api/conversations${query ? `?${query}` : ''}`)
  },
  /** Shows another path of the tree: the active leaf becomes the leaf the path through the message ends in. */
  selectPath: (id: string, messageId: string) =>
    sendJson<Conversation>('PUT', `/api/conversations/${id}/active-leaf`, { messageId }),
  conversation: (id: string) => getJson<ConversationDetail>(`/api/conversations/${id}`),
  /** One citation, with the rectangles of its passage (computed by the service on the first read when it has none). */
  citation: (id: string) => getJson<Citation>(`/api/citations/${id}`),
  /** Where a character range of a book's text is drawn; for a passage that is not a citation (a search result). */
  highlight: (bookId: string, generation: number, start: number, end: number) =>
    getJson<PassageHighlight>(`/api/books/${bookId}/highlight?generation=${generation}&start=${start}&end=${end}`),
  createConversation: (body: { title?: string | null; settings?: ConversationSettings }) =>
    postJson<Conversation>('/api/conversations', body),
  /** Renames and/or changes the settings the conversation's next questions use; parts left out stay as they are. */
  updateConversation: (id: string, body: { title?: string | null; settings?: ConversationSettings }) =>
    sendJson<Conversation>('PATCH', `/api/conversations/${id}`, body),
  deleteConversation: (id: string) => sendNoContent('DELETE', `/api/conversations/${id}`),
  /** What a conversation does when its settings leave something out: the default model of each intent, the relevance filter of each mode. */
  conversationDefaults: () => getJson<ConversationDefaults>('/api/conversation-defaults'),
  /** The owner's settings (the language explanations are written in). */
  userSettings: () => getJson<UserSettings>('/api/settings'),
  updateUserSettings: (settings: UserSettings) => sendJson<UserSettings>('PUT', '/api/settings', settings),
  /** How much of a passage a citation of the book may quote. */
  excerptPolicy: (bookId: string) => getJson<{ policy: ExcerptPolicy }>(`/api/books/${bookId}/excerpt-policy`),
  setExcerptPolicy: (bookId: string, policy: ExcerptPolicy) =>
    sendJson<{ policy: ExcerptPolicy }>('PUT', `/api/books/${bookId}/excerpt-policy`, { policy }),
  modelsOverview: () => getJson<ModelsOverview>('/api/models'),
  /** Switches the vendor of the generation or classification role; the answer is the overview with the effect. */
  switchRole: (role: string, vendor: string, model?: string) =>
    sendJson<ModelsOverview>('PUT', `/api/models/roles/${role}`, { vendor, model: model ?? null }),
  clearRoleSwitch: (role: string) => sendEmpty<ModelsOverview>('DELETE', `/api/models/roles/${role}`),
  embeddingSpaces: () => getJson<EmbeddingSpaces>('/api/embedding-spaces'),
  activateEmbeddingSpace: (vendor: string, model: string) =>
    sendEmpty<EmbeddingSpaces>('POST', `/api/embedding-spaces/${encodeURIComponent(vendor)}/${encodeURIComponent(model)}/activate`),
  embeddingSpaceHoldings: (vendor: string, model: string) =>
    getJson<EmbeddingHoldings>(`/api/embedding-spaces/${encodeURIComponent(vendor)}/${encodeURIComponent(model)}/holdings`),
  deleteEmbeddingSpace: (vendor: string, model: string) =>
    sendEmpty<EmbeddingSpaceDeletion>('DELETE', `/api/embedding-spaces/${encodeURIComponent(vendor)}/${encodeURIComponent(model)}`),
  cancelEmbeddingSwitch: () => sendEmpty<EmbeddingSpaces>('POST', '/api/embedding-spaces/backfill/cancel'),
  testModel: (request: ModelTestRequest) => postJson<ModelTestResult>('/api/models/test', request),
  prompts: () => getJson<PromptInfo[]>('/api/prompts'),
  promptRevisions: (promptId: string) =>
    getJson<PromptRevisionInfo[]>(`/api/prompts/revisions?promptId=${encodeURIComponent(promptId)}`),
  promptRevision: (id: string) => getJson<PromptRevisionInfo>(`/api/prompt-revisions/${id}`),
  llmCalls: (filter: LlmCallFilter, limit: number, cursor: string | null) =>
    getJson<LlmCallPage>(llmCallsUrl(filter, limit, cursor)),
  llmCall: (id: string) => getJson<LlmCallDetail>(`/api/llm-calls/${id}`),
}
