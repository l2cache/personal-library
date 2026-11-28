import type { components } from './schema'

export type SystemInfo = components['schemas']['SystemInfo']
export type BookDetail = components['schemas']['BookDetail']
export type BookCard = components['schemas']['BookCardResponse']
export type BookCardPage = components['schemas']['BookCardPageResponse']
export type IdentificationState = BookDetail['identificationState']
export type BookPatch = components['schemas']['BookPatch']
export type FieldSource = BookDetail['sources'][string]
export type PageLabels = components['schemas']['PageLabelsResponse']
export type ProcessingState = components['schemas']['ProcessingResponse']
export type ProcessingStage = ProcessingState['stages'][number]
export type IndexingStatus = ProcessingState['indexingStatus']
export type ModelsOverview = components['schemas']['ModelsOverview']
export type ModelTestRequest = components['schemas']['ModelTestRequest']
export type ModelTestResult = components['schemas']['ModelTestResult']
export type PromptInfo = components['schemas']['PromptInfo']
export type PromptRevisionInfo = components['schemas']['PromptRevisionInfo']
export type LlmCallPage = components['schemas']['LlmCallPage']
export type LlmCallSummary = components['schemas']['LlmCallSummary']
export type LlmCallDetail = components['schemas']['LlmCallDetail']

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

function problemFrom(status: number, text: string): ApiProblem {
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
  const response = await fetch(path, { headers: { Accept: 'application/json' } })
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

async function sendJson<T>(method: string, path: string, body: unknown, headers: Record<string, string> = {}): Promise<T> {
  const response = await fetch(path, {
    method,
    headers: { Accept: 'application/json', 'Content-Type': 'application/json', ...headers },
    body: JSON.stringify(body),
  })
  if (!response.ok) {
    throw problemFrom(response.status, await response.text())
  }
  return (await response.json()) as T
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

function booksUrl(cursor: string | null, limit: number): string {
  const params = new URLSearchParams({ limit: String(limit) })
  if (cursor) params.set('cursor', cursor)
  return `/api/books?${params.toString()}`
}

/** How many books the grid loads at a time. */
export const BOOKS_PAGE_SIZE = 48

export const api = {
  systemInfo: () => getJson<SystemInfo>('/api/system/info'),
  books: (cursor: string | null = null, limit = BOOKS_PAGE_SIZE) => getJson<BookCardPage>(booksUrl(cursor, limit)),
  book: (id: string) => getJson<BookDetail>(`/api/books/${id}`),
  processing: (id: string) => getJson<ProcessingState>(`/api/books/${id}/processing`),
  retryProcessing: (id: string) => sendJson<ProcessingState>('POST', `/api/books/${id}/processing/retry`, {}),
  pageLabels: (id: string) => getJson<PageLabels>(`/api/books/${id}/pages`),
  uploadBook,
  /** `version` is the version of the book the correction is based on; the service refuses it when the book moved on. */
  updateBook: (id: string, patch: BookPatch, version?: number) =>
    sendJson<BookDetail>('PATCH', `/api/books/${id}`, patch, version === undefined ? {} : { 'If-Match': `"${version}"` }),
  /** Runs the identification again for a book whose last attempt fell back. */
  retryIdentification: (id: string) => sendJson<BookDetail>('POST', `/api/books/${id}/identification`, {}),
  modelsOverview: () => getJson<ModelsOverview>('/api/models'),
  testModel: (request: ModelTestRequest) => postJson<ModelTestResult>('/api/models/test', request),
  prompts: () => getJson<PromptInfo[]>('/api/prompts'),
  promptRevisions: (promptId: string) =>
    getJson<PromptRevisionInfo[]>(`/api/prompts/revisions?promptId=${encodeURIComponent(promptId)}`),
  promptRevision: (id: string) => getJson<PromptRevisionInfo>(`/api/prompt-revisions/${id}`),
  llmCalls: (filter: LlmCallFilter, limit: number, cursor: string | null) =>
    getJson<LlmCallPage>(llmCallsUrl(filter, limit, cursor)),
  llmCall: (id: string) => getJson<LlmCallDetail>(`/api/llm-calls/${id}`),
}
