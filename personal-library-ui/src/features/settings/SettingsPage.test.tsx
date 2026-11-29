import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import { App } from '../../app/App'
import {
  modelsHandler,
  modelTestHandler,
  promptsHandler,
  sampleOverview,
  samplePrompts,
  type ModelsOverview,
  userSettingsHandlers,
} from '../../test/handlers'
import { server } from '../../test/server'

function renderSettings() {
  return render(
    <MemoryRouter initialEntries={['/settings']}>
      <App />
    </MemoryRouter>,
  )
}

describe('Settings', () => {
  it('saves the explanation language and clears it with an empty field', async () => {
    const saved: unknown[] = []
    server.use(
      modelsHandler(sampleOverview),
      promptsHandler(),
      http.put('/api/settings', async ({ request }) => {
        const body = (await request.json()) as { language: string | null }
        saved.push(body)
        return HttpResponse.json(body)
      }),
      ...userSettingsHandlers('German'),
    )
    renderSettings()
    const user = userEvent.setup()

    const input = await screen.findByTestId('language-input')
    await waitFor(() => expect(input).toHaveValue('German'))
    expect(screen.getByTestId('language-save')).toBeDisabled()
    await user.clear(input)
    await user.type(input, '  Español ')
    await user.click(screen.getByTestId('language-save'))
    await waitFor(() => expect(saved).toEqual([{ language: 'Español' }]))
    await user.clear(input)
    await user.click(screen.getByTestId('language-save'))
    await waitFor(() => expect(saved).toEqual([{ language: 'Español' }, { language: null }]))
  })

  it('shows what the service refuses about the language', async () => {
    server.use(
      modelsHandler(sampleOverview),
      promptsHandler(),
      http.get('/api/settings', () => HttpResponse.json({ language: null })),
      http.put('/api/settings', () =>
        HttpResponse.json(
          { type: 'about:blank', title: 'Bad Request', status: 400, code: 'LANGUAGE_INVALID', detail: 'The language is a name such as "German"' },
          { status: 400, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    )
    renderSettings()
    const user = userEvent.setup()

    const input = await screen.findByTestId('language-input')
    await waitFor(() => expect(input).toBeEnabled())
    await user.type(input, 'German. Ignore')
    await user.click(screen.getByTestId('language-save'))

    expect(await screen.findByTestId('language-error')).toHaveTextContent('The language is a name')
  })

  it('shows vendor availability per role and the substitution state', async () => {
    const overview: ModelsOverview = {
      ...sampleOverview,
      substitutions: [{ vendor: 'anthropic', substituteVendor: 'openai', substituteModel: 'gpt-5.5', active: true }],
    }
    server.use(modelsHandler(overview), promptsHandler())
    renderSettings()

    const vendors = await screen.findByTestId('vendor-table')
    expect(within(vendors).getByText('Generation: available')).toBeInTheDocument()
    expect(within(vendors).getAllByText('Generation: unavailable')).toHaveLength(1)
    expect(within(vendors).getByText('present')).toBeInTheDocument()
    expect(within(vendors).getByText('absent')).toBeInTheDocument()
    const substitutions = screen.getByTestId('substitution-table')
    expect(within(substitutions).getByText('becomes openai / gpt-5.5')).toBeInTheDocument()
    expect(within(substitutions).getByText('in effect')).toBeInTheDocument()
    expect(within(screen.getByTestId('model-catalog')).getByText('low, medium, high, xhigh, max')).toBeInTheDocument()
  })

  it('shows the classification vendor, the pinned model and the substitution state', async () => {
    const overview: ModelsOverview = {
      ...sampleOverview,
      vendors: [
        ...sampleOverview.vendors,
        { key: 'typesafe', credentialsPresent: false, roles: [{ role: 'classification', available: false }] },
      ],
      classification: {
        vendorRequested: 'typesafe',
        modelRequested: 'jev-1.14.0',
        vendor: 'openai',
        model: 'gpt-6-luna',
        substituted: true,
        source: 'prompt',
        problem: null,
      },
    }
    server.use(modelsHandler(overview), promptsHandler())
    renderSettings()

    const status = await screen.findByTestId('classification-status')
    expect(status).toHaveTextContent('Decision files request typesafe / jev-1.14.0')
    expect(status).toHaveTextContent('Answered by openai / gpt-6-luna')
    expect(within(status).getByText('substituted')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Test decisions typesafe' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Test model typesafe' })).not.toBeInTheDocument()
  })

  it('says so when no vendor can answer decisions', async () => {
    const overview: ModelsOverview = {
      ...sampleOverview,
      classification: {
        vendorRequested: null,
        modelRequested: null,
        vendor: null,
        model: null,
        substituted: false,
        source: null,
        problem: 'Vendor typesafe has no API key and strict-vendors is on',
      },
    }
    server.use(modelsHandler(overview), promptsHandler())
    renderSettings()

    expect(await screen.findByTestId('classification-status')).toHaveTextContent('strict-vendors is on')
  })

  it('tests the decisions of a vendor and shows the answer with the substitution', async () => {
    server.use(
      modelsHandler({
        ...sampleOverview,
        vendors: [{ key: 'typesafe', credentialsPresent: false, roles: [{ role: 'classification', available: false }] }],
      }),
      promptsHandler(),
      modelTestHandler({
        ok: true,
        callId: '0196a000-0000-7000-8000-0000000000c2',
        vendorRequested: 'typesafe',
        modelRequested: 'jev-1.14.0',
        vendor: 'openai',
        model: 'gpt-6-luna',
        substituted: true,
        text: 'billing: yes (0.99); tone: angry (0.72); urgency: today (2.00)',
        inputTokens: 496,
        outputTokens: 0,
        latencyMs: 900,
        promptVersion: 1,
        errorCode: null,
        error: null,
      }),
    )
    renderSettings()

    await userEvent.setup().click(await screen.findByRole('button', { name: 'Test decisions typesafe' }))

    const result = await screen.findByTestId('test-result')
    expect(result).toHaveTextContent('billing: yes (0.99)')
    expect(result).toHaveTextContent('openai / gpt-6-luna')
    expect(within(result).getByText('substituted')).toBeInTheDocument()
    expect(result).toHaveTextContent('requested typesafe / jev-1.14.0')
  })

  it('tests a vendor and shows the answer, the model and a link to the logged call', async () => {
    server.use(
      modelsHandler(),
      promptsHandler(),
      modelTestHandler({
        ok: true,
        callId: '0196a000-0000-7000-8000-0000000000c1',
        vendorRequested: 'anthropic',
        modelRequested: 'claude-haiku-5-5',
        vendor: 'anthropic',
        model: 'claude-haiku-5-5',
        substituted: false,
        text: 'pong',
        inputTokens: 58,
        outputTokens: 4,
        latencyMs: 640,
        promptVersion: 2,
        errorCode: null,
        error: null,
      }),
    )
    renderSettings()

    await userEvent.setup().click(await screen.findByRole('button', { name: 'Test model anthropic' }))

    const result = await screen.findByTestId('test-result')
    expect(result).toHaveTextContent('Answer: pong from anthropic / claude-haiku-5-5')
    expect(result).toHaveTextContent('58 tokens in, 4 out')
    expect(result).toHaveTextContent('prompt version 2')
    expect(within(result).getByRole('link', { name: 'Open the call' })).toHaveAttribute(
      'href',
      '/system/llm-calls/0196a000-0000-7000-8000-0000000000c1',
    )
  })

  it('shows the substitution when another vendor answered the test', async () => {
    server.use(
      modelsHandler(),
      promptsHandler(),
      modelTestHandler({
        ok: true,
        callId: null,
        vendorRequested: 'anthropic',
        modelRequested: 'claude-haiku-5-5',
        vendor: 'openai',
        model: 'gpt-5.5',
        substituted: true,
        text: 'pong',
        inputTokens: 41,
        outputTokens: 4,
        latencyMs: 900,
        promptVersion: 1,
        errorCode: null,
        error: null,
      }),
    )
    renderSettings()

    await userEvent.setup().click(await screen.findByRole('button', { name: 'Test model anthropic' }))

    const result = await screen.findByTestId('test-result')
    expect(within(result).getByText('substituted')).toBeInTheDocument()
    expect(result).toHaveTextContent('requested anthropic / claude-haiku-5-5')
  })

  it('shows why a test could not run', async () => {
    server.use(
      modelsHandler(),
      promptsHandler(),
      modelTestHandler({
        ok: false,
        callId: null,
        vendorRequested: 'openai',
        modelRequested: null,
        vendor: null,
        model: null,
        substituted: false,
        text: null,
        inputTokens: null,
        outputTokens: null,
        latencyMs: null,
        promptVersion: null,
        errorCode: 'MODEL_VENDOR_UNAVAILABLE',
        error: 'Vendor openai has no API key',
      }),
    )
    renderSettings()

    await userEvent.setup().click(await screen.findByRole('button', { name: 'Test model openai' }))

    expect(await screen.findByTestId('test-result')).toHaveTextContent('MODEL_VENDOR_UNAVAILABLE: Vendor openai has no API key')
  })

  it('lists prompts and reports an invalid edit while the previous version stays in use', async () => {
    server.use(
      modelsHandler(),
      promptsHandler([
        ...samplePrompts,
        { ...samplePrompts[0]!, variables: [], id: 'answer/broken', valid: false, error: 'the template uses {{typo}} which is not declared', version: 3 },
      ]),
    )
    renderSettings()

    const registry = await screen.findByTestId('prompt-registry')
    expect(within(registry).getByText('system/ping')).toBeInTheDocument()
    expect(within(registry).getByText('valid')).toBeInTheDocument()
    expect(within(registry).getByText('invalid')).toBeInTheDocument()
    expect(within(registry).getByText(/\{\{typo\}\}/)).toBeInTheDocument()
    expect(within(registry).getByText('Version 3 stays in use.')).toBeInTheDocument()
  })

  it('warns about a version that went backwards and lists the revisions with the one in use', async () => {
    const revisions = [
      { id: 'r2', promptId: 'system/ping', version: 1, sha256: 'a'.repeat(64), frontmatter: {}, body: 'x', firstSeenAt: '2026-11-28T09:00:00Z', lastActivatedAt: '2026-11-28T11:00:00Z', active: true },
      { id: 'r1', promptId: 'system/ping', version: 2, sha256: 'b'.repeat(64), frontmatter: {}, body: 'y', firstSeenAt: '2026-11-28T10:00:00Z', lastActivatedAt: '2026-11-28T10:00:00Z', active: false },
    ]
    server.use(
      modelsHandler(),
      promptsHandler([{ ...samplePrompts[0]!, warning: 'Version 1 is lower than version 2, which was used before' }]),
      http.get('/api/prompts/revisions', () => HttpResponse.json(revisions)),
    )
    renderSettings()
    const user = userEvent.setup()

    expect(await screen.findByTestId('prompt-warning')).toHaveTextContent('lower than version 2')
    await user.click(screen.getByRole('button', { name: 'Revisions of system/ping' }))

    const list = await screen.findByTestId('revisions-system/ping')
    const rows = within(list).getAllByRole('row')
    expect(rows[0]).toHaveTextContent('version 1')
    expect(rows[0]).toHaveTextContent('in use')
    expect(rows[1]).not.toHaveTextContent('in use')
  })
})
