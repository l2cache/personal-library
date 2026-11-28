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

  it('shows the vendor request and response as exchanged, with the mapped view beside them', async () => {
    server.use(
      llmCallHandler({
        ...sampleDetail,
        request: { user: 'hi', vendorRequests: [{ model: 'claude-haiku-5-5', messages: ['sent-body'] }] },
        response: {
          exchanges: [{ attemptCount: 1, status: 200, stream: true, body: 'event: message_start' + String.fromCharCode(10) + 'data: {}' }],
          mapped: { finishReason: 'end_turn' },
        },
      }),
    )
    renderDetail()

    await screen.findByTestId('llm-call-summary')
    expect(screen.getByTestId('json-request')).not.toHaveTextContent('sent-body')
    expect(screen.getByTestId('json-vendor-request')).toHaveTextContent('sent-body')
    expect(screen.getByTestId('json-vendor-response-1-status')).toHaveTextContent('"status": 200')
    expect(screen.getByTestId('json-vendor-response-1-body')).toHaveTextContent('event: message_start')
    expect(screen.getByTestId('json-mapped-response')).toHaveTextContent('end_turn')
  })

  it('shows a row written before the raw capture (no exchanges) as one response', async () => {
    server.use(
      llmCallHandler({
        ...sampleDetail,
        request: { user: 'hi' },
        response: { id: 'msg_old', requests: 1, responses: [{ model: 'claude-haiku-5-5' }], toolInvocations: [] },
      }),
    )
    renderDetail()

    await screen.findByTestId('llm-call-summary')
    expect(screen.getByTestId('json-response')).toHaveTextContent('msg_old')
    expect(screen.queryByTestId('json-vendor-request')).not.toBeInTheDocument()
    expect(screen.queryByTestId('json-mapped-response')).not.toBeInTheDocument()
  })

  it('shows the truncation marker of a cut vendor response', async () => {
    server.use(
      llmCallHandler({
        ...sampleDetail,
        response: { exchanges: [{ status: 200, truncated: true, originalBytes: 99, storedBytes: 10, body: 'abc' }] },
      }),
    )
    renderDetail()

    await screen.findByTestId('llm-call-summary')
    expect(screen.getByTestId('json-vendor-response-1-status')).toHaveTextContent('"truncated": true')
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
          lastActivatedAt: '2026-11-28T09:00:00Z',
          active: true,
        }),
      ),
    )
    renderDetail()

    await userEvent.setup().click(await screen.findByText('Show the prompt revision that was used'))

    expect(await screen.findByTestId('prompt-revision-body')).toHaveTextContent('Reply with the single word')
  })

  it('compares the revision the call used with the prompt file in use now', async () => {
    const revision = (id: string, body: string, active: boolean) => ({
      id,
      promptId: 'system/ping',
      version: active ? 2 : 1,
      sha256: id.repeat(64).slice(0, 64),
      frontmatter: {},
      body,
      firstSeenAt: '2026-11-28T09:00:00Z',
      lastActivatedAt: '2026-11-28T09:30:00Z',
      active,
    })
    const used = revision(sampleDetail.promptRevisionId!, 'line one\nold line\nline three', false)
    const current = revision('0196a000-0000-7000-8000-0000000000e2', 'line one\nnew line\nline three', true)
    server.use(
      llmCallHandler(),
      http.get('/api/prompt-revisions/:id', () => HttpResponse.json(used)),
      http.get('/api/prompts/revisions', () => HttpResponse.json([current, used])),
    )
    renderDetail()
    const user = userEvent.setup()

    await user.click(await screen.findByText('Show the prompt revision that was used'))
    await user.click(await screen.findByText('Compare with the current prompt file'))

    const diff = await screen.findByTestId('revision-diff')
    expect(diff).toHaveTextContent('- old line')
    expect(diff).toHaveTextContent('+ new line')
    expect(diff).toHaveTextContent('line one')
  })

  it('says so when the revision of the call is the one in use', async () => {
    const same = {
      id: sampleDetail.promptRevisionId,
      promptId: 'system/ping',
      version: 1,
      sha256: 'c'.repeat(64),
      frontmatter: {},
      body: 'text',
      firstSeenAt: '2026-11-28T09:00:00Z',
      lastActivatedAt: '2026-11-28T09:00:00Z',
      active: true,
    }
    server.use(
      llmCallHandler(),
      http.get('/api/prompt-revisions/:id', () => HttpResponse.json(same)),
      http.get('/api/prompts/revisions', () => HttpResponse.json([same])),
    )
    renderDetail()
    const user = userEvent.setup()

    await user.click(await screen.findByText('Show the prompt revision that was used'))
    await user.click(await screen.findByText('Compare with the current prompt file'))

    expect(await screen.findByTestId('revision-diff')).toHaveTextContent('revision in use now')
  })

  it('keeps a very large payload collapsed until it is opened and then renders only a window of it', async () => {
    const big = Array.from({ length: 5000 }, (_, i) => `line ${i} of a huge response`).join('\n')
    server.use(llmCallHandler({ ...sampleDetail, responseText: big }))
    renderDetail()
    const user = userEvent.setup()

    await screen.findByTestId('llm-call-summary')
    expect(screen.queryByTestId('response-text')).not.toBeInTheDocument()
    await user.click(screen.getByText('Expand'))

    const viewer = await screen.findByTestId('response-text')
    expect(viewer.textContent).toContain('line 0 of a huge response')
    expect(viewer.textContent).not.toContain('line 4999 of a huge response')
    expect(viewer.textContent!.length).toBeLessThan(5000)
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
