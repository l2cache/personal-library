import { HttpResponse } from 'msw'
import type {
  AnswerReport,
  Citation,
  Conversation,
  ConversationDetail,
  Message,
  MessageView,
  PassageView,
} from '../../api/client'
import type { AnswerEvent } from './StreamedAnswer'

/** Test fixtures of the conversations feature: records as the service returns them. */
export function citation(overrides: Partial<Citation> = {}): Citation {
  return {
    id: 'cit-1',
    messageId: 'a1',
    ordinal: 1,
    label: 'P1',
    markerStart: 31,
    chunkId: 'c1',
    bookId: 'b1',
    sectionId: 's1',
    title: 'Domain-Driven Design',
    authors: ['Eric Evans'],
    edition: 'Second edition',
    chapterTitle: 'Model-Driven Design',
    sectionTitle: 'Aggregates',
    headingPath: 'Model-Driven Design › Aggregates',
    printedPage: '23',
    printedPageEnd: '23',
    pdfPage: 41,
    pdfPageEnd: 41,
    textGeneration: 3,
    charStart: 1000,
    charEnd: 1500,
    claim: 'An aggregate guards a boundary.',
    excerpt: 'An aggregate is a cluster of associated objects.',
    gaps: [],
    createdAt: '2026-11-29T10:00:00Z',
    readerPath: '/books/b1/read?page=41&citation=cit-1&hl=1000-1500&gen=3',
    ...overrides,
  }
}

export function typedSearch(question = 'How does an aggregate guard its boundary?') {
  return { typed: question, used: question, source: 'TYPED' as const }
}

export function passageView(overrides: Partial<PassageView> = {}): PassageView {
  return {
    label: 'P1',
    rank: 1,
    book: { id: 'b1', title: 'Domain-Driven Design', authors: ['Eric Evans'], edition: 'Second edition' },
    chapterTitle: 'Model-Driven Design',
    sectionTitle: 'Aggregates',
    headingPath: 'Model-Driven Design › Aggregates',
    pdfPageStart: 41,
    pdfPageEnd: 41,
    printedPageStart: '23',
    printedPageEnd: '23',
    gaps: [],
    relevance: 0.9,
    ...overrides,
  }
}

export function report(overrides: Partial<AnswerReport> = {}): AnswerReport {
  return {
    outcome: 'FOUND',
    notes: [],
    booksWithoutEvidence: [],
    droppedPassages: 0,
    relevance: { requested: false, applied: false, unjudged: 0 },
    passageCount: 1,
    unknownLabels: [],
    unsourced: [],
    weakEvidence: false,
    support: { status: 'SKIPPED', checkedSentences: 0, flaggedFirst: 0, repaired: false, unchecked: 0, applied: 0 },
    ...overrides,
  }
}

export function conversation(overrides: Partial<Conversation> = {}): Conversation {
  return {
    id: 'conv-1',
    title: 'Aggregates',
    settings: { scope: { kind: 'LIBRARY' }, grounding: 'STRICT_LIBRARY' },
    activeLeafId: 'a1',
    createdAt: '2026-11-29T09:00:00Z',
    updatedAt: '2026-11-29T10:00:00Z',
    ...overrides,
  }
}

export function message(overrides: Partial<Message> = {}): Message {
  return {
    id: 'q1',
    conversationId: 'conv-1',
    parentId: null,
    role: 'USER',
    intent: 'ANSWER',
    content: 'How does an aggregate guard its boundary?',
    unsupportedClaims: [],
    status: 'COMPLETE',
    createdAt: '2026-11-29T10:00:00Z',
    ...overrides,
  }
}

/** A question and its answer, the answer carrying the given content and citations. */
export function exchange(
  content = 'An aggregate guards a boundary [P1].',
  citations: Citation[] = [citation()],
  answer: Partial<Message> = {},
): MessageView[] {
  return [
    { message: message(), citations: [], passages: [] },
    {
      message: message({ id: 'a1', parentId: 'q1', role: 'ASSISTANT', intent: null, content, report: report(), ...answer }),
      citations,
      passages: [passageView()],
    },
  ]
}

export function detail(messages: MessageView[] = exchange(), overrides: Partial<Conversation> = {}): ConversationDetail {
  return { conversation: conversation(overrides), messages }
}

/** The events of a normal answer: ids, phases, passages, text in two pieces, one citation, done. */
export function answerEvents(): AnswerEvent[] {
  const made = citation()
  return [
    { name: 'message', data: { conversationId: 'conv-1', questionId: 'q2', answerId: 'a2', traceId: 't1' } },
    { name: 'status', data: { phase: 'RETRIEVING' } },
    { name: 'passages', data: { passages: [passageView()], report: report(), search: typedSearch() } },
    { name: 'status', data: { phase: 'GENERATING' } },
    { name: 'delta', data: { text: 'An aggregate guards ' } },
    { name: 'delta', data: { text: 'a boundary [P1].' } },
    { name: 'citation', data: { citation: made } },
    {
      name: 'done',
      data: {
        answerId: 'a2',
        content: 'An aggregate guards a boundary [P1].',
        citations: [made],
        unsupportedClaims: [],
        report: report(),
        status: 'COMPLETE',
      },
    },
  ]
}

/** The text of an event stream. */
export function sseText(events: AnswerEvent[]): string {
  return events.map((e) => `event: ${e.name}\ndata: ${JSON.stringify(e.data)}\n\n`).join('')
}

/**
 * A response of the answer stream, delivered in chunks of `chunkSize` characters (so frames break anywhere). With
 * `keepOpen` the stream does not end after the events (an answer still being written).
 */
export function sseResponse(events: AnswerEvent[], chunkSize = 17, keepOpen = false): Response {
  const encoder = new TextEncoder()
  const text = sseText(events)
  return new HttpResponse(
    new ReadableStream({
      start(controller) {
        for (let i = 0; i < text.length; i += chunkSize) controller.enqueue(encoder.encode(text.slice(i, i + chunkSize)))
        if (!keepOpen) controller.close()
      },
    }),
    { headers: { 'Content-Type': 'text/event-stream' } },
  )
}
