import type { components } from '../../api/schema'
import type { AnswerReport, Citation, PassageView, SearchQuery, UnsupportedClaim } from '../../api/client'
import type { SseFrame } from './sse'

type Stream = components['schemas']['AnswerStream']

/** The events of the answer stream, decoded: the name says which member of the payload is meant. */
export type AnswerEvent =
  | { name: 'message'; data: Stream['message'] }
  | { name: 'status'; data: Stream['status'] }
  | { name: 'passages'; data: Stream['passages'] }
  | { name: 'delta'; data: Stream['delta'] }
  | { name: 'citation'; data: Stream['citation'] }
  | { name: 'done'; data: Stream['done'] }
  | { name: 'error'; data: Stream['error'] }

const NAMES = ['message', 'status', 'passages', 'delta', 'citation', 'done', 'error']

/** A frame as an event; frames of an unknown name or with data that is not JSON are not part of the contract and give null. */
export function decodeFrame(frame: SseFrame): AnswerEvent | null {
  if (!NAMES.includes(frame.event)) return null
  try {
    return { name: frame.event, data: JSON.parse(frame.data) } as AnswerEvent
  } catch {
    return null
  }
}

export type AnswerPhase = 'ROUTING' | 'RESEARCHING' | 'CONDENSING' | 'RETRIEVING' | 'GENERATING' | 'CHECKING' | 'REPAIRING' | 'VERIFYING'

/** What the owner sees of an answer while it is written and after: text so far, the passages, the citations made. */
export interface StreamedAnswer {
  /** `streaming` until `done` or `error`; `cancelled` when the owner stopped it. */
  state: 'streaming' | 'complete' | 'failed' | 'cancelled'
  phase: string | null
  questionId: string | null
  answerId: string | null
  text: string
  passages: PassageView[]
  /** The citations made so far (one per valid marker) or, after `done`, all of the answer. */
  citations: Citation[]
  unsupportedClaims: UnsupportedClaim[]
  report: AnswerReport | null
  /** The query the passages were searched with, next to the question as typed; null before the search. */
  search: SearchQuery | null
  error: { code: string; message: string } | null
}

export function startedAnswer(): StreamedAnswer {
  return {
    state: 'streaming',
    phase: null,
    questionId: null,
    answerId: null,
    text: '',
    passages: [],
    citations: [],
    unsupportedClaims: [],
    report: null,
    search: null,
    error: null,
  }
}

/** Phase codes of the service in the words the owner reads. */
export const PHASE_TEXT: Record<AnswerPhase, string> = {
  ROUTING: 'Choosing how to answer',
  RESEARCHING: 'Researching in the books',
  CONDENSING: 'Understanding the question',
  RETRIEVING: 'Searching',
  GENERATING: 'Writing',
  CHECKING: 'Checking claims',
  REPAIRING: 'Repairing',
  VERIFYING: 'Verifying disagreements',
}

/**
 * The next state of an answer after one event. `delta` appends; `done` replaces the text with the stored content (the
 * service may have removed markers or repaired sentences) and the citations with the final ones; `error` keeps the
 * text so far (or the partial text the service reports).
 */
export function reduceAnswer(state: StreamedAnswer, event: AnswerEvent): StreamedAnswer {
  switch (event.name) {
    case 'message':
      return { ...state, questionId: event.data.questionId, answerId: event.data.answerId }
    case 'status':
      return { ...state, phase: event.data.phase }
    case 'passages':
      return { ...state, passages: event.data.passages, report: event.data.report, search: event.data.search }
    case 'delta':
      return { ...state, text: state.text + event.data.text }
    case 'citation': {
      const made = event.data.citation
      const others = state.citations.filter((c) => c.ordinal !== made.ordinal)
      return { ...state, citations: [...others, made].sort((a, b) => a.ordinal - b.ordinal) }
    }
    case 'done':
      return {
        ...state,
        state:
          event.data.status === 'FAILED'
            ? 'failed'
            : event.data.status === 'CANCELLED'
              ? 'cancelled'
              : event.data.status === 'STREAMING'
                ? 'streaming'
                : 'complete',
        phase: null,
        answerId: event.data.answerId,
        text: event.data.content,
        citations: event.data.citations,
        unsupportedClaims: event.data.unsupportedClaims,
        report: event.data.report,
      }
    case 'error':
      return {
        ...state,
        state: 'failed',
        phase: null,
        text: event.data.partial ?? state.text,
        error: { code: event.data.code, message: event.data.message },
      }
  }
}

/** The owner stopped the answer: what has arrived stays, marked cancelled. */
export function cancelAnswer(state: StreamedAnswer): StreamedAnswer {
  return state.state === 'streaming' ? { ...state, state: 'cancelled', phase: null } : state
}

/** The stream broke without `done` or `error` (network, proxy): shown as a failure with what arrived. */
export function breakAnswer(state: StreamedAnswer, message: string, code = 'STREAM_INTERRUPTED'): StreamedAnswer {
  return state.state === 'streaming' ? { ...state, state: 'failed', phase: null, error: { code, message } } : state
}
