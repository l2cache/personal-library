import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import { App } from '../../app/App'
import {
  embeddingSpacesHandler,
  modelsHandler,
  promptsHandler,
  sampleOverview,
  userSettingsHandlers,
  type ModelsOverview,
} from '../../test/handlers'
import { server } from '../../test/server'

function renderSettings() {
  return render(
    <MemoryRouter initialEntries={['/settings']}>
      <App />
    </MemoryRouter>,
  )
}

const withModels: ModelsOverview = {
  ...sampleOverview,
  models: [
    ...sampleOverview.models,
    { vendor: 'openai', model: 'gpt-6-luna', roles: ['classification'], supportsEffort: false, effortLevels: [], supportsTemperature: false, contextWindow: null, structuredOutput: false, tools: false, dimensions: null },
    { vendor: 'typesafe', model: 'jev-1.14.0', roles: ['classification'], supportsEffort: false, effortLevels: [], supportsTemperature: false, contextWindow: null, structuredOutput: false, tools: false, dimensions: null },
  ],
}

function switched(overview: ModelsOverview): ModelsOverview {
  return {
    ...overview,
    roleSwitches: [{ role: 'classification', vendor: 'openai', model: 'gpt-6-luna', source: 'runtime' }],
    roleEffects: overview.roleEffects.map((e) =>
      e.role === 'classification'
        ? { ...e, switchVendor: 'openai', switchModel: 'gpt-6-luna', switchSource: 'runtime', requestedVendor: 'openai', requestedModel: 'gpt-6-luna', vendor: 'openai', model: 'gpt-6-luna' }
        : e,
    ),
  }
}

describe('Role switch', () => {
  it('switches classification to OpenAI and back, showing requested and answering vendor', async () => {
    const calls: string[] = []
    server.use(
      modelsHandler(withModels),
      promptsHandler(),
      ...userSettingsHandlers(null),
      embeddingSpacesHandler(),
      http.put('/api/models/roles/:role', async ({ params, request }) => {
        calls.push(`PUT ${String(params.role)} ${JSON.stringify(await request.json())}`)
        return HttpResponse.json(switched(withModels))
      }),
      http.delete('/api/models/roles/:role', ({ params }) => {
        calls.push(`DELETE ${String(params.role)}`)
        return HttpResponse.json(withModels)
      }),
    )
    renderSettings()
    const user = userEvent.setup()

    const row = await screen.findByTestId('role-classification')
    expect(within(row).getByTestId('role-effect-classification')).toHaveTextContent('typesafe / jev-1.14.0')

    await user.selectOptions(screen.getByTestId('role-select-classification'), 'openai/gpt-6-luna')
    await waitFor(() => expect(calls).toEqual(['PUT classification {"vendor":"openai","model":"gpt-6-luna"}']))
    await waitFor(() =>
      expect(screen.getByTestId('role-effect-classification')).toHaveTextContent('openai / gpt-6-luna'),
    )
    expect(screen.getByTestId('role-select-classification')).toHaveValue('openai/gpt-6-luna')

    await user.selectOptions(screen.getByTestId('role-select-classification'), '')
    await waitFor(() => expect(calls[1]).toBe('DELETE classification'))
    await waitFor(() =>
      expect(screen.getByTestId('role-effect-classification')).toHaveTextContent('typesafe / jev-1.14.0'),
    )
  })

  it('shows a substitution and a refusal of the service', async () => {
    const substituted: ModelsOverview = {
      ...withModels,
      roleEffects: withModels.roleEffects.map((e) =>
        e.role === 'classification' ? { ...e, vendor: 'openai', model: 'gpt-6-luna', substituted: true, substitutionReason: 'no API key for typesafe' } : e,
      ),
    }
    server.use(
      modelsHandler(substituted),
      promptsHandler(),
      ...userSettingsHandlers(null),
      embeddingSpacesHandler(),
      http.put('/api/models/roles/:role', () =>
        HttpResponse.json(
          { type: 'about:blank', title: 'Bad Request', status: 400, code: 'ROLE_SWITCH_INVALID', detail: 'Vendor anthropic does not serve the classification role' },
          { status: 400, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    )
    renderSettings()
    const user = userEvent.setup()

    expect(await screen.findByTestId('role-effect-classification')).toHaveTextContent('substituted')
    await user.selectOptions(screen.getByTestId('role-select-classification'), 'openai/gpt-6-luna')
    expect(await screen.findByTestId('role-switch-error')).toHaveTextContent('does not serve')
  })
})
