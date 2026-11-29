import { screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { AnswerCard, QuestionBubble, viewOfMessage } from './AnswerCard'
import { exchange } from './fixtures'
import { renderWithProviders } from './testRender'

const base = {
  version: 1,
  intent: 'ANSWER',
  grounding: 'STRICT_LIBRARY',
  scope: { spaceKey: 'k', resolvedAt: '2026-11-29T10:00:00Z', usable: true, books: [], bookCount: 1, excluded: [], excludedCount: 0 },
  model: { vendor: 'stub', model: 'stub', ignored: {}, willAnswer: 'stub/stub' },
  retrieval: {},
  promptVersions: {},
}

function answerOf(overrides: Parameters<typeof exchange>[2]) {
  return viewOfMessage(exchange('A summary [P1].', [], overrides)[1]!)
}

describe('the intent of an answer', () => {
  it('names the intent and says that it was chosen from the question, with how sure the choice was', () => {
    renderWithProviders(
      <AnswerCard
        view={answerOf({
          intent: 'SUMMARIZE',
          intentSource: 'ROUTED',
          snapshot: {
            ...base,
            routing: { options: ['ANSWER', 'SUMMARIZE'], chosen: 'SUMMARIZE', probability: 0.92, accepted: true },
          } as never,
        })}
      />,
    )

    expect(screen.getByTestId('intent-badge')).toHaveTextContent('Summarize')
    expect(screen.getByTestId('intent-routed')).toHaveTextContent('Chosen from your question (92%).')
  })

  it('says that a research stopped at its limit, also in a stored answer, and says nothing when it did not', () => {
    const research = (stoppedAtLimit: boolean) =>
      answerOf({
        intent: 'RESEARCH',
        intentSource: 'USER',
        snapshot: { ...base, research: { toolCalls: 24, refused: 3, stoppedAtLimit, callBudget: 24 } } as never,
      })
    const { unmount } = renderWithProviders(<AnswerCard view={research(true)} />)
    expect(screen.getByTestId('research-limit')).toHaveTextContent('Research stopped at its limit (24 of 24 tool calls, 3 refused)')
    unmount()
    renderWithProviders(<AnswerCard view={research(false)} />)
    expect(screen.queryByTestId('research-limit')).toBeNull()
  })

  it('says when the choice was not sure enough and the question was answered directly', () => {
    renderWithProviders(
      <AnswerCard
        view={answerOf({
          intent: 'ANSWER',
          intentSource: 'ROUTED',
          snapshot: {
            ...base,
            routing: { options: ['ANSWER', 'SUMMARIZE'], chosen: 'SUMMARIZE', probability: 0.35, accepted: false },
          } as never,
        })}
      />,
    )

    expect(screen.getByTestId('intent-routed')).toHaveTextContent('Summarize (35%) was not certain enough')
  })

  it('shows what the owner chose without a routing note, with the problem it was applied to', () => {
    renderWithProviders(
      <AnswerCard
        view={answerOf({ intent: 'APPLY', intentSource: 'USER', intentInputs: { problem: 'Orders change freely' } })}
      />,
    )

    expect(screen.getByTestId('intent-badge')).toHaveTextContent('Apply to a problem')
    expect(screen.queryByTestId('intent-routed')).not.toBeInTheDocument()
    expect(screen.getByTestId('intent-problem')).toHaveTextContent('Orders change freely')
  })

  it('marks a question whose intent was chosen for the owner', () => {
    renderWithProviders(<QuestionBubble text="Summarise chapter 3" intent="SUMMARIZE" source="ROUTED" />)

    expect(screen.getByTestId('question-intent')).toHaveTextContent('Summarize (chosen from your question)')
  })
})
