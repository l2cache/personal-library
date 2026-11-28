import type { components } from './schema'

export type SystemInfo = components['schemas']['SystemInfo']
export type BookDetail = components['schemas']['BookDetail']
export type BookCard = components['schemas']['BookCardResponse']
export type BookPatch = components['schemas']['BookPatch']
export type FieldSource = BookDetail['sources'][string]
export type PageLabels = components['schemas']['PageLabelsResponse']
export type ModelsOverview = components['schemas']['ModelsOverview']
export type ModelTestRequest = components['schemas']['ModelTestRequest']
export type ModelTestResult = components['schemas']['ModelTestResult']
export type PromptInfo = components['schemas']['PromptInfo']
export type PromptRevisionInfo = components['schemas']['PromptRevisionInfo']
export type LlmCallPage = components['schemas']['LlmCallPage']
export type LlmCallSummary = components['schemas']['LlmCallSummary']
export type LlmCallDetail = components['schemas']['LlmCallDetail']

/** What the owner can supply with an upload besides the file; empty values are not sent. */
export interface UploadMetadata {
  title?: string
  authors?: string[]
  /** PDF page ranges of the table of contents, for example "5-8, 12". */
  tocPages?: string
  tags?: string[]
  indexingMode?: 'SYNC' | 'BATCH'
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
 * Uploads a PDF as multipart form data. XMLHttpRequest is used instead of fetch because it reports upload progress
 * (a fraction between 0 and 1). Aborting `signal` cancels the request (rejects with code `UPLOAD_CANCELLED`); the
 * service then rolls its transaction back and keeps nothing.
 */
function uploadBook(
  file: File,
  metadata: UploadMetadata = {},
  onProgress?: (fraction: number) => void,
  signal?: AbortSignal,
): Promise<BookDetail> {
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
    if (metadata.title?.trim()) form.append('title', metadata.title.trim())
    for (const author of metadata.authors ?? []) form.append('authors', author)
    if (metadata.tocPages?.trim()) form.append('tocPages', metadata.tocPages.trim())
    for (const tag of metadata.tags ?? []) form.append('tags', tag)
    if (metadata.indexingMode) form.append('indexingMode', metadata.indexingMode)
    request.send(form)
  })
}

async function sendJson<T>(method: string, path: string, body: unknown): Promise<T> {
  const response = await fetch(path, {
    method,
    headers: { Accept: 'application/json', 'Content-Type': 'application/json' },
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

/** The cover (600 px wide) or its thumbnail (200 px wide) of a book. */
export function bookCoverUrl(id: string, size: 'cover' | 'thumbnail' = 'cover'): string {
  return `/api/books/${id}/cover?size=${size}`
}

export const api = {
  systemInfo: () => getJson<SystemInfo>('/api/system/info'),
  books: () => getJson<BookCard[]>('/api/books'),
  book: (id: string) => getJson<BookDetail>(`/api/books/${id}`),
  pageLabels: (id: string) => getJson<PageLabels>(`/api/books/${id}/pages`),
  uploadBook,
  updateBook: (id: string, patch: BookPatch) => sendJson<BookDetail>('PATCH', `/api/books/${id}`, patch),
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
