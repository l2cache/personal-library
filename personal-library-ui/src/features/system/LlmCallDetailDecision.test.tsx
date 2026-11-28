import { render, screen, within } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import { App } from '../../app/App'
import type { LlmCallDetail } from '../../api/client'
import { llmCallHandler, sampleDetail } from '../../test/handlers'
import { server } from '../../test/server'

const decision: LlmCallDetail = {
  ...sampleDetail,
  role: 'classification',
  mode: 'DECISION',
  promptId: 'system/ping-decision',
  vendorRequested: 'typesafe',
  modelRequested: 'jev-latest',
  vendor: 'typesafe',
  model: 'jev-1.14.0',
  inputTokens: 496,
  outputTokens: 73,
  responseText: null,
  parameters: {
    split: '2/3',
    thresholds: {
      billing: { acceptAt: 0.7 },
      tone: { acceptAt: 0.5, abstain: 'NONE' },
      urgency: { acceptAt: 0.5, minLevel: 1 },
      'applies#t-17': { acceptAt: 0.7 },
      'applies#t-18': { acceptAt: 0.7, rejectAt: 0.3 },
      'same#p1': { acceptAt: 0.6 },
      'kind#e1': { acceptAt: 0.6 },
    },
  },
  request: {
    state: 'I was charged twice.',
    questions: [
      { key: 'billing', type: 'yes-no', instructions: 'Is this message about billing?' },
      { key: 'urgency', type: 'score', instructions: 'How urgent is this message?', levels: [{ label: 'can-wait' }, { label: 'this-week' }, { label: 'today' }] },
    ],
  },
  response: { model: 'jev-1.14.0' },
  result: {
    answers: {
      billing: { type: 'yes-no', probability: 0.98, accepted: true },
      tone: {
        type: 'choice',
        option: 'NONE',
        confidence: 0.9,
        probabilities: { angry: 0.05, NONE: 0.9 },
        abstained: true,
        accepted: false,
      },
      urgency: {
        type: 'score',
        value: 1.7,
        nearestLevel: 2,
        levelLabel: 'today',
        confidence: 0.55,
        probabilities: [0.1, 0.1, 0.8],
        accepted: true,
      },
      'applies#t-17': { type: 'yes-no', refused: true, reason: 'policy', accepted: false },
      'applies#t-18': { type: 'yes-no', probability: 0.1, confidentNo: true, accepted: false },
      'same#p1': {
        type: 'choice',
        option: 'NEW',
        confidence: 1,
        probabilities: { NEW: 1 },
        abstained: true,
        local: true,
        accepted: false,
      },
      'kind#e1': { type: 'choice', failed: true, code: 'MODEL_OUTPUT_INVALID', reason: 'not an option', accepted: false },
    },
  },
}

describe('LlmCallDetail of a decision', () => {
  it('shows each question with its answer, probabilities, threshold and accepted badge', async () => {
    server.use(llmCallHandler(decision))
    render(
      <MemoryRouter initialEntries={[`/system/llm-calls/${decision.id}`]}>
        <App />
      </MemoryRouter>,
    )

    const answers = await screen.findByTestId('decision-answers')
    const billing = within(screen.getByTestId('decision-answer-billing'))
    expect(billing.getByText(/probability of yes 98 %/)).toBeInTheDocument()
    expect(billing.getByText(/accept at 70 %/)).toBeInTheDocument()
    expect(billing.getByText('accepted')).toBeInTheDocument()
    expect(billing.getByText(/Is this message about billing\?/)).toBeInTheDocument()

    const tone = within(screen.getByTestId('decision-answer-tone'))
    expect(tone.getAllByText('NONE')).toHaveLength(2)
    expect(tone.getByText(/the abstain option/)).toBeInTheDocument()
    expect(tone.getByText(/abstain NONE/)).toBeInTheDocument()
    expect(tone.getByText('not accepted')).toBeInTheDocument()
    expect(tone.getByText('90 %', { selector: 'p' })).toBeInTheDocument()

    const urgency = within(screen.getByTestId('decision-answer-urgency'))
    expect(urgency.getByText('today')).toBeInTheDocument()
    expect(urgency.getByText(/score 1\.70, confidence 55 %/)).toBeInTheDocument()
    expect(urgency.getByText('2: today')).toBeInTheDocument()
    expect(urgency.getByText(/min level 1/)).toBeInTheDocument()

    const refused = within(screen.getByTestId('decision-answer-applies#t-17'))
    expect(refused.getByText('Refused: policy')).toBeInTheDocument()
    expect(refused.getByText('not accepted')).toBeInTheDocument()

    const no = within(screen.getByTestId('decision-answer-applies#t-18'))
    expect(no.getByText(/confident no/)).toBeInTheDocument()
    expect(no.getByText(/reject at 30 %/)).toBeInTheDocument()
    expect(within(screen.getByTestId('decision-answer-same#p1')).getByText(/decided locally/)).toBeInTheDocument()
    expect(within(screen.getByTestId('decision-answer-kind#e1')).getByText(/Failed \(MODEL_OUTPUT_INVALID\)/))
      .toBeInTheDocument()

    expect(within(answers).getByTestId('decision-models')).toHaveTextContent(
      'requested typesafe / jev-latest, answered by typesafe / jev-1.14.0, request 2/3',
    )
  })

  it('does not render the decision section for a generation call', async () => {
    server.use(llmCallHandler())
    render(
      <MemoryRouter initialEntries={[`/system/llm-calls/${sampleDetail.id}`]}>
        <App />
      </MemoryRouter>,
    )

    await screen.findByTestId('llm-call-summary')
    expect(screen.queryByTestId('decision-answers')).not.toBeInTheDocument()
  })
})
