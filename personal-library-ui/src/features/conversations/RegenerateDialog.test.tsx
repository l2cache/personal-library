import { screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'
import type { MessageSnapshot, RegenerateOverride } from '../../api/client'
import { server } from '../../test/server'
import { RegenerateDialog, regenerateSettings } from './RegenerateDialog'
import { renderWithProviders } from './testRender'

const before = {
  version: 1,
  intent: 'ANSWER',
  grounding: 'STRICT_LIBRARY',
  retrieval: { limit: 10, candidates: 60, perBookMin: 2, perBookMax: 5, mode: 'HYBRID', neighbours: 1 },
  settings: { model: { vendor: 'anthropic', model: 'claude-sonnet-5-5' } },
} as unknown as MessageSnapshot

const draft = {
  limit: 10,
  perBookMax: 5 as number | '',
  mode: 'HYBRID',
  neighbours: 1,
  rewrite: true,
  grounding: 'STRICT_LIBRARY' as const,
  modelKey: 'anthropic/claude-sonnet-5-5',
  effort: '',
  temperature: '' as number | '',
  intent: 'ANSWER' as const,
  problem: '',
  language: '',
}

describe('regenerateSettings', () => {
  it('sends nothing for an unchanged dialog', () => {
    expect(regenerateSettings(before, draft, true, true)).toEqual({})
  })

  it('asks again with another intent, and with the problem an APPLY needs', () => {
    expect(regenerateSettings(before, { ...draft, intent: 'EXPLAIN' }, true, true)).toEqual({ intent: 'EXPLAIN' })
    expect(regenerateSettings(before, { ...draft, intent: 'APPLY', problem: ' My orders break ' }, true, true)).toEqual({
      intent: 'APPLY',
      intentInputs: { problem: 'My orders break' },
    })
  })

  it('sends only the retrieval fields that changed: the service keeps the rest as the answer had it', () => {
    const settings = regenerateSettings(before, { ...draft, mode: 'VECTOR', neighbours: 0 }, true, true)

    expect(settings.retrieval).toEqual({ mode: 'VECTOR', neighbours: 0 })
    expect(settings.grounding).toBeUndefined()
    expect(settings.model).toBeUndefined()
  })

  it('lets a new limit derive its own per-book cap: the cap is not sent unless the owner changed it', () => {
    expect(regenerateSettings(before, { ...draft, limit: 1 }, true, true).retrieval).toEqual({ limit: 1 })
    expect(regenerateSettings(before, { ...draft, limit: 20, perBookMax: 8 }, true, true).retrieval).toEqual({
      limit: 20,
      perBookMax: 8,
    })
  })

  it('names rewriting the question as a retrieval setting', () => {
    expect(regenerateSettings(before, { ...draft, rewrite: false }, true, true).retrieval?.rewriteQuery).toBe(false)
  })

  it('sends a changed grounding mode alone', () => {
    expect(regenerateSettings(before, { ...draft, grounding: 'GENERAL' }, true, true)).toEqual({ grounding: 'GENERAL' })
  })

  it('sends the model with effort and temperature only where the model supports them, or an empty one to reset', () => {
    const changed = { ...draft, modelKey: 'openai/gpt-x', effort: 'high', temperature: 0.4 }
    expect(regenerateSettings(before, changed, true, true).model).toEqual({
      vendor: 'openai',
      model: 'gpt-x',
      effort: 'HIGH',
      temperature: 0.4,
    })
    expect(regenerateSettings(before, changed, false, false).model).toEqual({ vendor: 'openai', model: 'gpt-x' })
    expect(regenerateSettings(before, { ...draft, modelKey: '' }, true, true).model).toEqual({})
  })
})

describe('RegenerateDialog', () => {
  it('starts from the settings of the answer and hands over only the change', async () => {
    const user = userEvent.setup()
    server.use(
      http.get('/api/models', () =>
        HttpResponse.json({
          profile: 'stub',
          strictVendors: false,
          vendors: [],
          roleSwitches: [],
    roleEffects: [],
          substitutions: [],
          models: [],
          classification: { substituted: false },
        }),
      ),
    )
    const onRegenerate = vi.fn<(settings: RegenerateOverride) => void>()
    const onClose = vi.fn()
    renderWithProviders(<RegenerateDialog opened snapshot={before} onClose={onClose} onRegenerate={onRegenerate} />)

    const dialog = await screen.findByTestId('regenerate-dialog')
    expect(within(dialog).getByTestId('regen-limit')).toHaveValue('10')
    expect(within(dialog).getByTestId('regen-per-book')).toHaveValue('5')
    expect(within(dialog).getByTestId('regen-neighbours')).toHaveValue('1')
    await user.clear(within(dialog).getByTestId('regen-neighbours'))
    await user.type(within(dialog).getByTestId('regen-neighbours'), '3')
    await user.click(within(dialog).getByTestId('regen-rewrite'))
    await user.click(within(dialog).getByTestId('regen-submit'))

    expect(onRegenerate).toHaveBeenCalledTimes(1)
    expect(onRegenerate.mock.calls[0]![0].retrieval).toEqual({ neighbours: 3, rewriteQuery: false })
    expect(onRegenerate.mock.calls[0]![0].grounding).toBeUndefined()
    expect(onClose).toHaveBeenCalled()
  })
})
