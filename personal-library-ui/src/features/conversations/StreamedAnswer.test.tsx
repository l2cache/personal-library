import { describe, expect, it } from 'vitest'
import { answerEvents, citation, report } from './fixtures'
import { parseSse } from './sse'
import {
  breakAnswer,
  cancelAnswer,
  decodeFrame,
  reduceAnswer,
  startedAnswer,
  type AnswerEvent,
  PHASE_TEXT,
  type StreamedAnswer,
} from './StreamedAnswer'
import { sseText } from './fixtures'

function run(events: AnswerEvent[]): StreamedAnswer {
  return events.reduce(reduceAnswer, startedAnswer())
}

describe('decodeFrame', () => {
  it('decodes the events of the contract and ignores others and broken data', () => {
    expect(decodeFrame({ event: 'delta', data: '{"text":"a"}' })).toEqual({ name: 'delta', data: { text: 'a' } })
    expect(decodeFrame({ event: 'heartbeat', data: '{}' })).toBeNull()
    expect(decodeFrame({ event: 'delta', data: '{broken' })).toBeNull()
  })

  it('decodes a whole stream text frame by frame', () => {
    const events = answerEvents()
    const decoded = parseSse(sseText(events)).map(decodeFrame)
    expect(decoded).toEqual(events)
  })
})

describe('reduceAnswer', () => {
  it('collects ids, phase, passages and text while the answer is written', () => {
    const events = answerEvents()
    const midway = run(events.slice(0, 5))

    expect(midway.state).toBe('streaming')
    expect(midway.answerId).toBe('a2')
    expect(midway.phase).toBe('GENERATING')
    expect(midway.passages).toHaveLength(1)
    expect(midway.text).toBe('An aggregate guards ')
    expect(midway.citations).toEqual([])
  })

  it('replaces the text and the citations with those of done', () => {
    const state = run([
      ...answerEvents().slice(0, 6),
      { name: 'delta', data: { text: ' (a sentence the repair will remove)' } },
      ...answerEvents().slice(6),
    ])

    expect(state.state).toBe('complete')
    expect(state.phase).toBeNull()
    expect(state.text).toBe('An aggregate guards a boundary [P1].')
    expect(state.citations.map((c) => c.ordinal)).toEqual([1])
    expect(state.report).toEqual(report())
  })

  it('keeps provisional citations in ordinal order and one per ordinal', () => {
    const second = citation({ id: 'c2', ordinal: 2, label: 'P2' })
    const state = run([
      { name: 'citation', data: { citation: second } },
      { name: 'citation', data: { citation: citation() } },
      { name: 'citation', data: { citation: citation({ id: 'again' }) } },
    ])
    expect(state.citations.map((c) => c.id)).toEqual(['again', 'c2'])
  })

  it('maps the final status of done: failed and cancelled answers keep their content', () => {
    const done = (status: 'FAILED' | 'CANCELLED') =>
      run([
        { name: 'delta', data: { text: 'part' } },
        { name: 'done', data: { answerId: 'a', content: 'part', citations: [], unsupportedClaims: [], report: report(), status } },
      ]).state
    expect(done('FAILED')).toBe('failed')
    expect(done('CANCELLED')).toBe('cancelled')
  })

  it('shows an error event as a failure with its code, message and the partial text', () => {
    const state = run([
      { name: 'delta', data: { text: 'abc' } },
      { name: 'error', data: { answerId: 'a', code: 'MODEL_FAILED', message: 'The model refused', partial: 'abc def' } },
    ])
    expect(state.state).toBe('failed')
    expect(state.error).toEqual({ code: 'MODEL_FAILED', message: 'The model refused' })
    expect(state.text).toBe('abc def')

    const noPartial = run([
      { name: 'delta', data: { text: 'abc' } },
      { name: 'error', data: { answerId: 'a', code: 'X', message: 'm' } },
    ])
    expect(noPartial.text).toBe('abc')
  })

  it('marks a stopped answer cancelled and a broken stream failed, but never changes a finished answer', () => {
    const streaming = run(answerEvents().slice(0, 5))
    expect(cancelAnswer(streaming).state).toBe('cancelled')
    expect(cancelAnswer(streaming).text).toBe('An aggregate guards ')
    expect(breakAnswer(streaming, 'gone').error).toEqual({ code: 'STREAM_INTERRUPTED', message: 'gone' })

    const finished = run(answerEvents())
    expect(cancelAnswer(finished)).toBe(finished)
    expect(breakAnswer(finished, 'late')).toBe(finished)
  })
})

describe('the search query of a follow-up', () => {
  it('is kept from the passages event, and the condensing phase has its words', () => {
    const search = { typed: 'and the second?', used: 'what does the second book say about aggregates', source: 'CONDENSED' as const }
    const state = run([
      { name: 'status', data: { phase: 'CONDENSING' } },
      { name: 'passages', data: { passages: [], report: report(), search } },
    ])

    expect(state.search).toEqual(search)
    expect(PHASE_TEXT.CONDENSING).toBe('Understanding the question')
    expect(startedAnswer().search).toBeNull()
  })
})
