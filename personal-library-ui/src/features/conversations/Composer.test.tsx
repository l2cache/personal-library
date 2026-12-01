import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { CatalogModel, ConversationSettings, ModelsOverview, ScopeDocument } from '../../api/client'
import { conversationDefaultsHandler, sampleConversationDefaults } from '../../test/handlers'
import { server } from '../../test/server'
import { resolutionFor } from '../search/fixtures'
import { Composer } from './Composer'
import { initialComposer, type ComposerState } from './composerSettings'
import { renderWithProviders } from './testRender'

function model(overrides: Partial<CatalogModel>): CatalogModel {
  return {
    vendor: 'anthropic',
    model: 'claude-sonnet-5-5',
    roles: ['generation'],
    supportsEffort: true,
    effortLevels: ['low', 'medium', 'high'],
    supportsTemperature: false,
    structuredOutput: true,
    tools: true,
    ...overrides,
  }
}

const catalog: CatalogModel[] = [
  model({}),
  model({ vendor: 'stub', model: 'stub', effortLevels: ['low'], supportsTemperature: true }),
  model({ vendor: 'openai', model: 'gpt-5.5', supportsEffort: false, effortLevels: [], supportsTemperature: true }),
  model({ vendor: 'voyage', model: 'voyage-4', roles: ['embeddings'], supportsEffort: false, effortLevels: [] }),
]

function overview(): ModelsOverview {
  return {
    profile: 'stub',
    strictVendors: false,
    vendors: [],
    roleSwitches: [],
    roleEffects: [],
    substitutions: [],
    models: catalog,
    classification: { substituted: false },
  }
}

type Sent = { text: string; state: ComposerState; settings: ConversationSettings }

function renderComposer(options: { initial?: ComposerState; busy?: boolean; restore?: { id: number; text: string } } = {}) {
  const sent: Sent[] = []
  const onStop = vi.fn()
  server.use(
    http.get('/api/models', () => HttpResponse.json(overview())),
    http.post('/api/scopes/resolve', async ({ request }) =>
      HttpResponse.json(resolutionFor((await request.json()) as ScopeDocument)),
    ),
  )
  renderWithProviders(
    <Composer
      initial={options.initial ?? initialComposer()}
      busy={options.busy ?? false}
      onSend={(text, state, settings) => sent.push({ text, state, settings })}
      onStop={onStop}
      settingsOpen
      restore={options.restore}
    />,
  )
  return { sent, onStop }
}

async function chooseModel(user: ReturnType<typeof userEvent.setup>, name: string) {
  await user.click(screen.getByTestId('model-select'))
  await user.click(await screen.findByRole('option', { name }))
}

async function chooseIntent(user: ReturnType<typeof userEvent.setup>, name: string) {
  await user.click(screen.getByTestId('intent-select'))
  await user.click(await screen.findByRole('option', { name }))
}

describe('Composer', () => {
  beforeEach(() => vi.useRealTimers())

  it('lists the generation models only and starts with the prompt default', async () => {
    renderComposer()
    const user = userEvent.setup()
    await waitFor(() => expect(screen.getByTestId('model-select')).toBeEnabled())

    await waitFor(() =>
      expect(screen.getByTestId('model-select')).toHaveValue('Prompt default (anthropic/claude-sonnet-5-5)'),
    )
    await user.click(screen.getByTestId('model-select'))
    const options = (await screen.findAllByRole('option')).map((o) => o.textContent)
    expect(options).toEqual([
      'Prompt default (anthropic/claude-sonnet-5-5)',
      'anthropic/claude-sonnet-5-5',
      'stub/stub',
      'openai/gpt-5.5',
    ])
  })

  it('disables the temperature for a model that does not support it and says why in a tooltip', async () => {
    renderComposer()
    const user = userEvent.setup()
    // the default model is the catalog entry anthropic/claude-sonnet-5-5, which has no temperature
    await waitFor(() => expect(screen.getByTestId('effort-select')).toBeEnabled())

    expect(screen.getByTestId('temperature-input')).toBeDisabled()
    expect(screen.getByText('Not supported by this model')).toBeInTheDocument()
    await user.hover(screen.getByTestId('temperature-wrap'))
    expect(await screen.findByText(/anthropic\/claude-sonnet-5-5 does not support a temperature/)).toBeInTheDocument()
  })

  it('enables the temperature and the effort levels of the chosen model, and hides what it cannot do', async () => {
    renderComposer()
    const user = userEvent.setup()
    await waitFor(() => expect(screen.getByTestId('effort-select')).toBeEnabled())

    await chooseModel(user, 'stub/stub')
    expect(screen.getByTestId('temperature-input')).toBeEnabled()
    await user.click(screen.getByTestId('effort-select'))
    expect((await screen.findAllByRole('option')).map((o) => o.textContent)).toEqual(['Model default', 'low'])
    await user.keyboard('{Escape}')

    await chooseModel(user, 'openai/gpt-5.5')
    expect(screen.getByTestId('effort-select')).toBeDisabled()
    expect(screen.getByText('This model has no effort setting.')).toBeInTheDocument()
  })

  it('asks in Auto unless another intent is chosen, and sends the inputs the intent needs', async () => {
    const { sent } = renderComposer()
    const user = userEvent.setup()
    await waitFor(() => expect(screen.getByTestId('effort-select')).toBeEnabled())

    expect(screen.getByTestId('intent-select')).toHaveValue('Auto')
    await chooseIntent(user, 'Apply to a problem')
    await user.type(screen.getByTestId('composer-text'), 'How do aggregates help?')
    expect(screen.getByTestId('composer-send')).toBeDisabled() // the problem is missing
    await user.type(screen.getByTestId('intent-problem'), 'Orders change without the root')
    await user.click(screen.getByTestId('composer-send'))

    expect(sent[0]!.state.intent).toBe('APPLY')
    expect(sent[0]!.state.problem).toBe('Orders change without the root')
  })

  it('sends the question with every choice as settings', async () => {
    const { sent } = renderComposer()
    const user = userEvent.setup()
    await waitFor(() => expect(screen.getByTestId('effort-select')).toBeEnabled())

    expect(screen.getByTestId('composer-send')).toBeDisabled()
    await chooseModel(user, 'stub/stub')
    await user.click(screen.getByRole('radio', { name: /Library first/ }))
    await chooseIntent(user, 'Explain')
    await user.click(screen.getByText('Off'))
    await user.clear(screen.getByTestId('temperature-input'))
    await user.type(screen.getByTestId('temperature-input'), '0.4')
    await user.type(screen.getByTestId('composer-text'), '  What is an aggregate?  ')
    await user.click(screen.getByTestId('composer-send'))

    expect(sent).toHaveLength(1)
    expect(sent[0]!.text).toBe('What is an aggregate?')
    expect(sent[0]!.state.intent).toBe('EXPLAIN')
    expect(sent[0]!.settings).toEqual({
      scope: { kind: 'LIBRARY' },
      grounding: 'LIBRARY_FIRST',
      model: { vendor: 'stub', model: 'stub', temperature: 0.4 },
      relevanceFilter: false,
    })
    expect(screen.getByTestId('composer-text')).toHaveValue('')
  })

  it('does not send a temperature the model does not support, and spells the default relevance by grounding', async () => {
    const { sent } = renderComposer({ initial: { ...initialComposer(), temperature: 0.9, effort: 'high' } })
    const user = userEvent.setup()
    await waitFor(() => expect(screen.getByTestId('effort-select')).toBeEnabled())

    expect(screen.getByTestId('relevance-choice')).toHaveTextContent('Default (on)')
    await user.type(screen.getByTestId('composer-text'), 'Q')
    await user.click(screen.getByTestId('composer-send'))

    expect(sent[0]!.settings.model).toEqual({ effort: 'HIGH' })
    expect(sent[0]!.settings.relevanceFilter).toBe(true)
  })

  it('does not send until the scope names its books', async () => {
    renderComposer({ initial: initialComposer({ kind: 'SELECTED_BOOKS', bookIds: [] }) })
    server.use(http.get('/api/books', () => HttpResponse.json({ items: [], nextCursor: null })))
    const user = userEvent.setup()

    await user.type(screen.getByTestId('composer-text'), 'Q')

    expect(screen.getByTestId('composer-send')).toBeDisabled()
  })

  it('turns the send button into a stop button while an answer is written', async () => {
    const { onStop } = renderComposer({ busy: true })
    const user = userEvent.setup()

    expect(screen.queryByTestId('composer-send')).not.toBeInTheDocument()
    await user.click(screen.getByTestId('composer-stop'))

    expect(onStop).toHaveBeenCalledOnce()
  })

  it('takes the capabilities of the default model from the service, not from a fixed name', async () => {
    server.use(
      conversationDefaultsHandler({
        ...sampleConversationDefaults,
        models: [
          { intent: 'ANSWER', vendor: 'openai', model: 'gpt-5.5' },
          { intent: 'EXPLAIN', vendor: 'anthropic', model: 'claude-sonnet-5-5' },
        ],
      }),
    )
    renderComposer()
    const user = userEvent.setup()

    // the answer prompt's model supports a temperature and has no effort; the explain prompt's model is the reverse
    await waitFor(() => expect(screen.getByTestId('model-select')).toHaveValue('Prompt default (openai/gpt-5.5)'))
    expect(screen.getByTestId('temperature-input')).toBeEnabled()
    expect(screen.getByTestId('effort-select')).toBeDisabled()

    await user.click(screen.getByText('Explain'))
    await waitFor(() => expect(screen.getByTestId('model-select')).toHaveValue('Prompt default (anthropic/claude-sonnet-5-5)'))
    expect(screen.getByTestId('temperature-input')).toBeDisabled()
    expect(screen.getByTestId('effort-select')).toBeEnabled()
  })

  it('names the default model that does not support a temperature in the tooltip', async () => {
    renderComposer()
    const user = userEvent.setup()
    await waitFor(() => expect(screen.getByTestId('model-select')).toHaveValue('Prompt default (anthropic/claude-sonnet-5-5)'))

    await user.hover(screen.getByTestId('temperature-wrap'))

    expect(await screen.findByText(/anthropic\/claude-sonnet-5-5 does not support a temperature/)).toBeInTheDocument()
  })

  it('puts a refused question back into the text field', async () => {
    renderComposer({ restore: { id: 1, text: 'The question that was refused' } })

    expect(screen.getByTestId('composer-text')).toHaveValue('The question that was refused')
  })
})
