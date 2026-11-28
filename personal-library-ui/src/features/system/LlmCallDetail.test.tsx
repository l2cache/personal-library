import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import { App } from '../../app/App'
import { llmCallHandler, sampleDetail } from '../../test/handlers'
import { server } from '../../test/server'

function renderDetail(id = sampleDetail.id) {
  return render(
    <MemoryRouter initialEntries={[`/system/llm-calls/${id}`]}>
      <App />
    </MemoryRouter>,
  )
}

describe('LlmCallDetail', () => {
  it('shows request, response, tokens, trace, prompt version and the model', async () => {
    server.use(llmCallHandler())
    renderDetail()

    const summary = await screen.findByTestId('llm-call-summary')
    expect(within(summary).getByText('anthropic / claude-haiku-5-5')).toBeInTheDocument()
    expect(within(summary).getByText('version 1')).toBeInTheDocument()
    expect(within(summary).getByText(/in 58 · out 4/)).toBeInTheDocument()
    expect(within(summary).getByText('640 ms')).toBeInTheDocument()
    expect(within(summary).getByRole('link', { name: sampleDetail.traceId })).toHaveAttribute(
      'href',
      `/system/llm-calls?trace=${sampleDetail.traceId}`,
    )
    expect(screen.getByTestId('json-request')).toHaveTextContent('You are a connectivity probe.')
    expect(screen.getByTestId('json-parameters')).toHaveTextContent('"effort": "low"')
    expect(screen.getByTestId('json-response')).toHaveTextContent('end_turn')
    expect(screen.getByTestId('response-text')).toHaveTextContent('pong')
  })

  it('shows requested versus effective vendor and model when another vendor answered', async () => {
    server.use(llmCallHandler({ ...sampleDetail, vendor: 'openai', model: 'gpt-5.5-2026-04-23', substituted: true }))
    renderDetail()

    const summary = await screen.findByTestId('llm-call-summary')
    expect(within(summary).getByText('openai / gpt-5.5-2026-04-23')).toBeInTheDocument()
    expect(within(summary).getByText('substituted')).toBeInTheDocument()
    expect(within(summary).getByText('requested anthropic / claude-haiku-5-5')).toBeInTheDocument()
  })

  it('loads the prompt revision that was used on demand', async () => {
    server.use(
      llmCallHandler(),
      http.get('/api/prompt-revisions/:id', () =>
        HttpResponse.json({
          id: sampleDetail.promptRevisionId,
          promptId: 'system/ping',
          version: 1,
          sha256: 'c'.repeat(64),
          frontmatter: {},
          body: 'Reply with the single word "{{word}}"',
          firstSeenAt: '2026-11-28T09:00:00Z',
        }),
      ),
    )
    renderDetail()

    await userEvent.setup().click(await screen.findByText('Show the prompt revision that was used'))

    expect(await screen.findByTestId('prompt-revision-body')).toHaveTextContent('Reply with the single word')
  })

  it('shows the error of a failed call', async () => {
    server.use(
      llmCallHandler({ ...sampleDetail, status: 'ERROR', error: 'The vendor rejected the API key (HTTP 401)', response: null }),
    )
    renderDetail()

    expect(await screen.findByText('The vendor rejected the API key (HTTP 401)')).toBeInTheDocument()
    expect(screen.queryByTestId('json-response')).not.toBeInTheDocument()
  })

  it('reports a call that does not exist', async () => {
    server.use(
      http.get('/api/llm-calls/:id', () =>
        HttpResponse.json({ code: 'LLM_CALL_NOT_FOUND' }, { status: 404, headers: { 'Content-Type': 'application/problem+json' } }),
      ),
    )
    renderDetail()

    expect(await screen.findByText('This model call could not be loaded.')).toBeInTheDocument()
  })
})
