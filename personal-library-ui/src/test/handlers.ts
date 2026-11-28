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

export const sampleBook: BookDetail = {
  id: '0196a000-0000-7000-8000-000000000001',
  originalFilename: 'Domain-Driven Design.pdf',
  pageCount: 560,
  sizeBytes: 5_452_595,
  sha256: 'a'.repeat(64),
  indexingStatus: 'PENDING',
  createdAt: '2026-11-28T10:00:00Z',
}

export function booksHandler(books: BookDetail[] = []) {
  return http.get('/api/books', () => HttpResponse.json(books))
}

/** Answers `GET /api/books/{id}` and `GET /api/books/{id}/pages` (printed page labels) for the reader. */
export function readerHandlers(book: BookDetail = sampleBook, labels: (string | null)[] = []) {
  return [
    http.get(`/api/books/${book.id}`, () => HttpResponse.json(book)),
    http.get(`/api/books/${book.id}/pages`, () =>
      HttpResponse.json({ source: labels.some(Boolean) ? 'PDF_PAGE_LABELS' : 'NONE', labels }),
    ),
  ]
}

/** Answers an upload with the given book (201) or a problem+json rejection. */
export function uploadHandler(result: BookDetail | { status: number; code: string; detail: string }) {
  return http.post('/api/books', () =>
    'code' in result
      ? HttpResponse.json(
          { status: result.status, code: result.code, detail: result.detail },
          { status: result.status, headers: { 'Content-Type': 'application/problem+json' } },
        )
      : HttpResponse.json(result, { status: 201 }),
  )
}
