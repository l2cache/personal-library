import type { components } from './schema'

export type SystemInfo = components['schemas']['SystemInfo']
export type BookDetail = components['schemas']['BookDetail']
export type PageLabels = components['schemas']['PageLabelsResponse']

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
function uploadBook(file: File, onProgress?: (fraction: number) => void, signal?: AbortSignal): Promise<BookDetail> {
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
    request.send(form)
  })
}

export function bookFileUrl(id: string, download = false): string {
  return `/api/books/${id}/file${download ? '?download=true' : ''}`
}

export const api = {
  systemInfo: () => getJson<SystemInfo>('/api/system/info'),
  books: () => getJson<BookDetail[]>('/api/books'),
  book: (id: string) => getJson<BookDetail>(`/api/books/${id}`),
  pageLabels: (id: string) => getJson<PageLabels>(`/api/books/${id}/pages`),
  uploadBook,
}
