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
  request: { system: 'You are a connectivity probe.', user: 'Reply with the single word "pong".' },
  response: { id: 'msg_1', finishReason: 'end_turn' },
  result: { finishReason: 'end_turn' },
  responseText: 'pong',
}

export const sampleOverview: ModelsOverview = {
  profile: 'default',
  strictVendors: false,
  vendors: [
    { key: 'anthropic', credentialsPresent: true, roles: [{ role: 'generation', available: true }] },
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
  classification: {
    vendorRequested: 'typesafe',
    modelRequested: 'jev-1.14.0',
    vendor: 'typesafe',
    model: 'jev-1.14.0',
    substituted: false,
    source: 'prompt',
    problem: null,
  },
  substitutions: [{ vendor: 'anthropic', substituteVendor: 'openai', substituteModel: 'gpt-5.5', active: false }],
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

export function modelsHandler(overview: ModelsOverview = sampleOverview) {
  return http.get('/api/models', () => HttpResponse.json(overview))
}

export function promptsHandler(prompts: PromptInfo[] = samplePrompts) {
  return http.get('/api/prompts', () => HttpResponse.json(prompts))
}

export function modelTestHandler(result: ModelTestResult) {
  return http.post('/api/models/test', () => HttpResponse.json(result))
}
