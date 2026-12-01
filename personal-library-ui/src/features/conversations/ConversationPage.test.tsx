import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'
import type { AskBody, ConversationSettings, ScopeDocument } from '../../api/client'
import { server } from '../../test/server'
import { resolutionFor } from '../search/fixtures'
import { ConversationPage } from './ConversationPage'
import {
  answerEvents,
  citation,
  conversation,
  detail,
  exchange,
  message,
  report,
  sseResponse,
} from './fixtures'
import { comparison, comparisonCitations } from './comparisonFixtures'
import { renderRoutes } from './testRender'

function common() {
  server.use(
    http.get('/api/models', () =>
      HttpResponse.json({
        profile: 'stub',
        strictVendors: false,
        vendors: [],
        roleSwitches: [],
    roleEffects: [],
        substitutions: [],
        models: [],
        classification: { substituted: false },
      }),
    ),
    http.post('/api/scopes/resolve', async ({ request }) =>
      HttpResponse.json(resolutionFor((await request.json()) as ScopeDocument)),
    ),
  )
}

function renderConversation(id: string, search = '') {
  common()
  renderRoutes({ '/conversations/:conversationId': <ConversationPage /> }, `/conversations/${id}${search}`)
}

describe('ConversationPage: a stored conversation', () => {
  it('shows the path of the active leaf with its chips, not the other branch', async () => {
    const messages = [
      ...exchange('An aggregate guards a boundary [P1].'),
      { message: message({ id: 'q2', parentId: 'a1', content: 'And repositories?' }), citations: [], passages: [] },
      { message: message({ id: 'a2', parentId: 'q2', role: 'ASSISTANT', intent: null, content: 'Other branch [P1].' }), citations: [citation({ id: 'x' })], passages: [] },
      { message: message({ id: 'q3', parentId: 'a1', content: 'And factories?' }), citations: [], passages: [] },
      {
        message: message({ id: 'a3', parentId: 'q3', role: 'ASSISTANT', intent: null, content: 'Factories build aggregates [P1][P2].', report: report() }),
        citations: [
          citation({ id: 'c1', ordinal: 1, markerStart: 'Factories build aggregates '.length }),
          citation({ id: 'c2', ordinal: 2, label: 'P2', title: 'Implementing DDD', markerStart: 'Factories build aggregates [P1]'.length }),
        ],
        passages: [],
      },
    ]
    server.use(http.get('/api/conversations/conv-1', () => HttpResponse.json(detail(messages, { activeLeafId: 'a3' }))))
    renderConversation('conv-1')

    const answers = await screen.findAllByTestId('answer')
    expect(screen.getAllByTestId('question').map((q) => q.textContent)).toEqual([
      'How does an aggregate guard its boundary?',
      'And factories?',
    ])
    expect(answers).toHaveLength(2)
    expect(within(answers[1]!).getAllByTestId('citation-chip').map((c) => c.textContent)).toEqual(['1', '2'])
    expect(screen.queryByText(/Other branch/)).not.toBeInTheDocument()
    expect(screen.getByRole('heading', { name: 'Aggregates' })).toBeInTheDocument()
  })

  it('shows the structure of a stored comparison, and says so when the stored structure cannot be read', async () => {
    const compared = exchange('The root guards invariants.[P1]', comparisonCitations(), {
      intent: 'COMPARE',
      comparison: comparison(),
    })
    server.use(http.get('/api/conversations/conv-1', () => HttpResponse.json(detail(compared))))
    renderConversation('conv-1')

    expect(await screen.findByTestId('comparison-view')).toBeInTheDocument()
    expect(screen.queryByTestId('comparison-unreadable')).not.toBeInTheDocument()
  })

  it('falls back to the text and tells the owner when a stored comparison could not be read', async () => {
    const unreadable = exchange('The root guards invariants.', [], {
      intent: 'COMPARE',
      comparisonProblem: 'UNREADABLE',
    })
    server.use(http.get('/api/conversations/conv-1', () => HttpResponse.json(detail(unreadable))))
    renderConversation('conv-1')

    expect(await screen.findByTestId('comparison-unreadable')).toHaveTextContent('could not be read')
    expect(screen.queryByTestId('comparison-view')).not.toBeInTheDocument()
    expect(screen.getByTestId('answer-body')).toHaveTextContent('The root guards invariants.')
  })

  it('shows unsupported claims, a failed support check, and the details of the report and the snapshot', async () => {
    const user = userEvent.setup()
    const messages = exchange('Claim [P1].', [citation()], {
      unsupportedClaims: [{ sentence: 'A claim nobody backs.', labels: ['P1'], reason: 'UNSUPPORTED', probability: 0.2 }],
      report: report({
        outcome: 'FOUND',
        notes: ['RELEVANCE_UNAVAILABLE'],
        booksWithoutEvidence: [{ bookId: 'b9', title: 'Silent Book' }],
        relevance: { requested: true, applied: false, reason: 'judge failed', unjudged: 3 },
        rerank: { requested: true, applied: false, reason: 'MODEL_CALL_TIMEOUT: no answer', candidates: 60, truncated: 0, model: 'rerank-2.5', callId: null, millis: 10000 },
        support: { status: 'UNAVAILABLE', checkedSentences: 0, flaggedFirst: 0, repaired: false, unchecked: 3, reason: 'model down', applied: 0 },
        unknownLabels: ['P99'],
      }),
      snapshot: {
        version: 1,
        intent: 'ANSWER',
        grounding: 'STRICT_LIBRARY',
        scope: {
          spaceKey: 'k',
          resolvedAt: '2026-11-29T10:00:00Z',
          usable: true,
          books: [],
          bookCount: 2,
          excluded: [{ bookId: 'b3', title: 'Unready Book', reason: 'INDEXING_IN_PROGRESS', detail: '' }],
          excludedCount: 1,
        },
        model: {
          vendor: 'anthropic',
          model: 'claude-sonnet-5-5',
          effort: 'HIGH',
          temperature: 0.3,
          effortApplied: 'high',
          temperatureApplied: null,
          ignored: { temperature: 'not supported' },
          willAnswer: 'stub/stub',
        },
        retrieval: {},
        promptVersions: {},
      },
    })
    server.use(http.get('/api/conversations/conv-1', () => HttpResponse.json(detail(messages))))
    renderConversation('conv-1')

    expect(await screen.findByTestId('unsupported-claim')).toHaveTextContent('unsupported')
    expect(screen.getByTestId('unsupported-claim')).toHaveTextContent('A claim nobody backs.')
    expect(screen.getByTestId('report-support-unavailable')).toHaveTextContent('Support check UNAVAILABLE')
    expect(screen.getByTestId('report-support-unavailable')).toHaveTextContent('model down')

    await user.click(screen.getByTestId('report-toggle'))
    expect(screen.getByTestId('report-snapshot')).toHaveTextContent('Strict library')
    expect(screen.getByTestId('report-answering-model')).toHaveTextContent('stub/stub')
    expect(screen.getByTestId('report-ignored')).toHaveTextContent('temperature')
    expect(screen.getByTestId('report-excluded')).toHaveTextContent('Unready Book — still being processed')
    expect(screen.getByTestId('report-without-evidence')).toHaveTextContent('Silent Book')
    expect(screen.getByTestId('report-relevance-unavailable')).toHaveTextContent('Relevance unavailable: judge failed')
    expect(screen.getByTestId('report-rerank-unavailable')).toHaveTextContent('Reranker unavailable: MODEL_CALL_TIMEOUT')
    expect(screen.getByTestId('report-unknown-labels')).toHaveTextContent('P99')
    expect(screen.getByTestId('report-note')).toHaveTextContent('relevance check was not available')
  })

  it('shows a failed answer with its code, message and partial text, and a cancelled one', async () => {
    const messages = [
      ...exchange('Half an ans', [], { status: 'FAILED', errorCode: 'MODEL_FAILED', errorMessage: 'The model refused' }),
      { message: message({ id: 'q2', parentId: 'a1', content: 'Again?' }), citations: [], passages: [] },
      { message: message({ id: 'a2', parentId: 'q2', role: 'ASSISTANT', intent: null, content: 'Stopped he', status: 'CANCELLED' }), citations: [], passages: [] },
    ]
    server.use(http.get('/api/conversations/conv-1', () => HttpResponse.json(detail(messages, { activeLeafId: 'a2' }))))
    renderConversation('conv-1')

    const failed = await screen.findByTestId('answer-failed')
    expect(failed).toHaveTextContent('MODEL_FAILED')
    expect(failed).toHaveTextContent('The model refused')
    expect(screen.getAllByTestId('answer-body')[0]).toHaveTextContent('Half an ans')
    expect(screen.getByTestId('answer-cancelled')).toBeInTheDocument()
  })

  it('says when a conversation does not exist', async () => {
    server.use(
      http.get('/api/conversations/nope', () =>
        HttpResponse.json({ status: 404, code: 'CONVERSATION_NOT_FOUND', detail: 'no' }, { status: 404 }),
      ),
    )
    renderConversation('nope')

    expect(await screen.findByTestId('conversation-error')).toHaveTextContent('could not be found')
  })
})

describe('ConversationPage: asking', () => {
  it('creates the conversation with the settings, asks, shows provisional chips and then the final ones', async () => {
    const user = userEvent.setup()
    const created: { title?: string | null; settings?: ConversationSettings }[] = []
    const asked: AskBody[] = []
    server.use(
      http.post('/api/conversations', async ({ request }) => {
        created.push((await request.json()) as never)
        return HttpResponse.json(conversation({ activeLeafId: null }), { status: 201 })
      }),
      http.post('/api/conversations/conv-1/messages', async ({ request }) => {
        asked.push((await request.json()) as AskBody)
        return sseResponse(answerEvents(), 11)
      }),
      http.get('/api/conversations/conv-1', () => HttpResponse.json(detail())),
    )
    renderConversation('new', '?book=b1')

    expect(await screen.findByRole('heading', { name: 'New conversation' })).toBeInTheDocument()
    await user.type(screen.getByTestId('composer-text'), 'How does an aggregate guard its boundary?')
    await user.click(screen.getByTestId('composer-send'))

    // after the stream: the stored conversation, with the final chip of citation 1
    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/conversations/conv-1'))
    const chip = await screen.findByTestId('citation-chip')
    expect(chip).toHaveTextContent('1')
    expect(created).toHaveLength(1)
    expect(created[0]!.settings).toMatchObject({ scope: { kind: 'BOOK', bookId: 'b1' }, grounding: 'STRICT_LIBRARY', relevanceFilter: true })
    expect(asked).toHaveLength(1)
    // the question is asked without settings of its own: the conversation was created with them
    expect(asked[0]).toEqual({ text: 'How does an aggregate guard its boundary?', auto: true })
  })

  it('shows the phase and provisional chips while the answer is written, and stops it on request', async () => {
    const user = userEvent.setup()
    const partial = answerEvents().slice(0, 6) // up to the second delta, no done
    let aborted = false
    server.use(
      http.post('/api/conversations/conv-1/messages', ({ request }) => {
        request.signal.addEventListener('abort', () => (aborted = true))
        return sseResponse(partial, 11, true)
      }),
      http.get('/api/conversations/conv-1', () => HttpResponse.json(detail())),
    )
    renderConversation('conv-1')
    await screen.findAllByTestId('answer')

    await user.type(screen.getByTestId('composer-text'), 'Next question?')
    await user.click(screen.getByTestId('composer-send'))

    expect(await screen.findByTestId('provisional-chip')).toHaveTextContent('P1')
    expect(screen.getByTestId('answer-phase')).toHaveTextContent('Writing')
    await user.click(screen.getByTestId('composer-stop'))

    await waitFor(() => expect(aborted).toBe(true))
    // the stored answer is reloaded; the live card is gone and the composer can send again
    await waitFor(() => expect(screen.queryByTestId('answer-phase')).not.toBeInTheDocument())
    expect(screen.getByTestId('composer-send')).toBeInTheDocument()
  })

  it('shows a refusal before the stream as a problem and keeps the question writable', async () => {
    const user = userEvent.setup()
    server.use(
      http.post('/api/conversations/conv-1/messages', () =>
        HttpResponse.json(
          { status: 400, code: 'QUESTION_TOO_LONG', detail: 'The question is too long' },
          { status: 400, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
      http.get('/api/conversations/conv-1', () => HttpResponse.json(detail())),
    )
    renderConversation('conv-1')
    await screen.findAllByTestId('answer')

    await user.type(screen.getByTestId('composer-text'), 'Too long')
    await user.click(screen.getByTestId('composer-send'))

    expect(await screen.findByTestId('ask-problem')).toHaveTextContent('QUESTION_TOO_LONG: The question is too long')
    expect(screen.getAllByTestId('answer')).toHaveLength(1)
  })

  it('shows a failure that arrives in the stream with its code and the partial text, as the stored message', async () => {
    const user = userEvent.setup()
    let stored = detail()
    server.use(
      http.post('/api/conversations/conv-1/messages', () => {
        stored = detail(
          [
            ...exchange(),
            { message: message({ id: 'q2', parentId: 'a1', content: 'Q2' }), citations: [], passages: [] },
            {
              message: message({
                id: 'a2',
                parentId: 'q2',
                role: 'ASSISTANT',
                intent: null,
                content: 'Partial text',
                status: 'FAILED',
                errorCode: 'MODEL_FAILED',
                errorMessage: 'The model broke',
              }),
              citations: [],
              passages: [],
            },
          ],
          { activeLeafId: 'a2' },
        )
        return sseResponse([
          { name: 'message', data: { conversationId: 'conv-1', questionId: 'q2', answerId: 'a2', traceId: 't' } },
          { name: 'delta', data: { text: 'Partial ' } },
          { name: 'error', data: { answerId: 'a2', code: 'MODEL_FAILED', message: 'The model broke', partial: 'Partial text' } },
        ])
      }),
      http.get('/api/conversations/conv-1', () => HttpResponse.json(stored)),
    )
    renderConversation('conv-1')
    await screen.findAllByTestId('answer')

    await user.type(screen.getByTestId('composer-text'), 'Q2')
    await user.click(screen.getByTestId('composer-send'))

    const failed = await screen.findByTestId('answer-failed')
    expect(failed).toHaveTextContent('MODEL_FAILED')
    expect(failed).toHaveTextContent('The model broke')
    expect(screen.getAllByTestId('answer-body')[1]).toHaveTextContent('Partial text')
  })
})

describe('ConversationPage: the composer and the conversation settings', () => {
  function open(settingsConversation = conversation()) {
    const patches: unknown[] = []
    const asked: AskBody[] = []
    const order: string[] = []
    server.use(
      http.get('/api/conversations/conv-1', () => HttpResponse.json(detail(undefined, settingsConversation))),
      http.patch('/api/conversations/conv-1', async ({ request }) => {
        patches.push(await request.json())
        order.push('patch')
        return HttpResponse.json(settingsConversation)
      }),
      http.post('/api/conversations/conv-1/messages', async ({ request }) => {
        asked.push((await request.json()) as AskBody)
        order.push('ask')
        return sseResponse(answerEvents(), 40)
      }),
    )
    renderConversation('conv-1')
    return { patches, asked, order }
  }

  it('asks without changing anything when the controls were not touched', async () => {
    const user = userEvent.setup()
    const { patches, asked } = open()
    await screen.findAllByTestId('answer')

    await user.type(screen.getByTestId('composer-text'), 'Next?')
    await user.click(screen.getByTestId('composer-send'))

    await waitFor(() => expect(asked).toHaveLength(1))
    expect(patches).toEqual([])
    expect(asked[0]).toEqual({ text: 'Next?', auto: true })
  })

  it('sends what the owner changed to the conversation first and then asks without settings of its own', async () => {
    const user = userEvent.setup()
    const { patches, asked, order } = open()
    await screen.findAllByTestId('answer')

    await user.click(screen.getByTestId('composer-settings-toggle'))
    await user.click(await screen.findByRole('radio', { name: /Library first/ }))
    await user.type(screen.getByTestId('composer-text'), 'Next?')
    await user.click(screen.getByTestId('composer-send'))

    await waitFor(() => expect(asked).toHaveLength(1))
    expect(patches).toEqual([{ settings: { grounding: 'LIBRARY_FIRST', relevanceFilter: false } }])
    expect(order).toEqual(['patch', 'ask'])
    expect(asked[0]).toEqual({ text: 'Next?', auto: true })
  })

  it('does not ask when the conversation could not be changed, and gives the question back', async () => {
    const user = userEvent.setup()
    const { asked } = open()
    server.use(
      http.patch('/api/conversations/conv-1', () =>
        HttpResponse.json(
          { status: 400, code: 'SCOPE_INVALID', detail: 'The scope is not valid' },
          { status: 400, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    )
    await screen.findAllByTestId('answer')

    await user.click(screen.getByTestId('composer-settings-toggle'))
    await user.click(await screen.findByRole('radio', { name: /General/ }))
    await user.type(screen.getByTestId('composer-text'), 'Keep this question')
    await user.click(screen.getByTestId('composer-send'))

    expect(await screen.findByTestId('ask-problem')).toHaveTextContent('SCOPE_INVALID')
    expect(asked).toEqual([])
    await waitFor(() => expect(screen.getByTestId('composer-text')).toHaveValue('Keep this question'))
  })

  it('says that the conversation is still answering and keeps the typed question', async () => {
    const user = userEvent.setup()
    open()
    server.use(
      http.post('/api/conversations/conv-1/messages', () =>
        HttpResponse.json(
          { status: 409, code: 'ANSWER_IN_PROGRESS', detail: 'This conversation is still answering the previous question' },
          { status: 409, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    )
    await screen.findAllByTestId('answer')

    await user.type(screen.getByTestId('composer-text'), 'Too early')
    await user.click(screen.getByTestId('composer-send'))

    expect(await screen.findByTestId('ask-problem')).toHaveTextContent(
      'The conversation is still answering the previous question.',
    )
    await waitFor(() => expect(screen.getByTestId('composer-text')).toHaveValue('Too early'))
    expect(screen.getAllByTestId('answer')).toHaveLength(1)
  })

  it('keeps the composer, with the intent the owner chose, after the first question of a new conversation', async () => {
    const user = userEvent.setup()
    server.use(
      http.post('/api/conversations', () => HttpResponse.json(conversation({ activeLeafId: null }), { status: 201 })),
      http.post('/api/conversations/conv-1/messages', () => sseResponse(answerEvents(), 40)),
      http.get('/api/conversations/conv-1', () => HttpResponse.json(detail())),
    )
    renderConversation('new')
    await screen.findByRole('heading', { name: 'New conversation' })

    await user.click(screen.getByTestId('intent-select'))
    await user.click(await screen.findByRole('option', { name: 'Explain' }))
    await user.type(screen.getByTestId('composer-text'), 'Explain aggregates')
    await user.click(screen.getByTestId('composer-send'))
    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/conversations/conv-1'))
    await screen.findByTestId('citation-chip')

    expect(screen.getByTestId('intent-select')).toHaveValue('Explain')
    expect(screen.getByTestId('composer-settings')).toBeInTheDocument()
  })

  it('shows the query a follow-up was searched for, from the stream and from the stored answer', async () => {
    const user = userEvent.setup()
    const search = { typed: 'and the second?', used: 'what does the second book say about aggregates', source: 'CONDENSED' as const }
    const stored = exchange('An aggregate guards a boundary [P1].', [citation()], {
      snapshot: {
        version: 1,
        intent: 'ANSWER',
        grounding: 'STRICT_LIBRARY',
        scope: { spaceKey: 'k', resolvedAt: '2026-11-29T10:00:00Z', usable: true, books: [], bookCount: 1, excluded: [], excludedCount: 0 },
        model: { vendor: 'stub', model: 'stub', effortApplied: null, temperatureApplied: null, ignored: {}, willAnswer: 'stub/stub' },
        retrieval: {},
        promptVersions: {},
        search,
      } as never,
    })
    server.use(
      http.get('/api/conversations/conv-1', () => HttpResponse.json(detail(stored))),
      http.post('/api/conversations/conv-1/messages', () =>
        sseResponse(
          [
            { name: 'message', data: { conversationId: 'conv-1', questionId: 'q2', answerId: 'a2', traceId: 't' } },
            { name: 'status', data: { phase: 'CONDENSING' } },
            { name: 'passages', data: { passages: [], report: report(), search } },
          ],
          40,
          true,
        ),
      ),
    )
    renderConversation('conv-1')
    await screen.findAllByTestId('answer')
    expect(screen.getByTestId('search-query')).toHaveTextContent('Searched for: what does the second book say about aggregates')

    await user.type(screen.getByTestId('composer-text'), 'and the second?')
    await user.click(screen.getByTestId('composer-send'))

    await waitFor(() => expect(screen.getAllByTestId('search-query')).toHaveLength(2))
  })

  it('shows what the owner can do about a conversation whose stored settings cannot be read', async () => {
    const user = userEvent.setup()
    let deleted = false
    server.use(
      http.get('/api/conversations/conv-1', () =>
        HttpResponse.json(
          { status: 500, code: 'CONVERSATION_SETTINGS_CORRUPT', detail: 'cannot be read' },
          { status: 500, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
      http.delete('/api/conversations/conv-1', () => {
        deleted = true
        return new HttpResponse(null, { status: 204 })
      }),
      http.get('/api/conversations', () => HttpResponse.json({ items: [] })),
    )
    renderRoutes(
      { '/conversations/:conversationId': <ConversationPage />, '/conversations': <div data-testid="list" /> },
      '/conversations/conv-1',
    )

    expect(await screen.findByTestId('conversation-error')).toHaveTextContent('settings stored with this conversation cannot be read')
    expect(screen.getByRole('link', { name: 'Back to the conversations' })).toBeInTheDocument()
    expect(screen.queryByTestId('composer')).not.toBeInTheDocument()
    await user.click(screen.getByTestId('conversation-delete'))

    await waitFor(() => expect(deleted).toBe(true))
    expect(await screen.findByTestId('list')).toBeInTheDocument()
  })
})
