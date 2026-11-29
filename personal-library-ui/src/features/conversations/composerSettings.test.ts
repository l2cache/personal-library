import { describe, expect, it } from 'vitest'
import type { CatalogModel, ConversationSettings } from '../../api/client'
import { sampleConversationDefaults } from '../../test/handlers'
import {
  capabilitiesOf,
  initialComposer,
  relevanceDefault,
  settingsChanges,
  toSettings,
  type ComposerState,
} from './composerSettings'

function model(vendor: string, name: string, over: Partial<CatalogModel> = {}): CatalogModel {
  return {
    vendor,
    model: name,
    roles: ['generation'],
    supportsEffort: true,
    effortLevels: ['low', 'high'],
    supportsTemperature: false,
    structuredOutput: true,
    tools: true,
    ...over,
  }
}

const catalog = [
  model('anthropic', 'claude-sonnet-5-5'),
  model('stub', 'stub', { supportsTemperature: true }),
  model('openai', 'gpt-5.5', { supportsEffort: false, effortLevels: [], supportsTemperature: true }),
]
const defaults = sampleConversationDefaults
const capsOf = (key: string) => capabilitiesOf(catalog, key, defaults)

const stored = (over: Partial<ConversationSettings> = {}): ConversationSettings => ({
  scope: { kind: 'LIBRARY' },
  grounding: 'STRICT_LIBRARY',
  model: {} as never,
  ...over,
})

function changes(current: ConversationSettings, over: Partial<ComposerState>) {
  return settingsChanges(current, toSettings({ ...initialComposer(), ...over }, catalog, defaults), capsOf, defaults)
}

describe('capabilitiesOf', () => {
  it('uses the default model of the intent for the prompt default', () => {
    expect(capabilitiesOf(catalog, '', defaults, 'ANSWER')?.model).toBe('claude-sonnet-5-5')
    const other = { ...defaults, models: [{ intent: 'ANSWER' as const, vendor: 'openai', model: 'gpt-5.5' }] }
    expect(capabilitiesOf(catalog, '', other, 'ANSWER')?.supportsTemperature).toBe(true)
    expect(capabilitiesOf(catalog, '', undefined)).toBeUndefined()
  })
})

describe('relevanceDefault', () => {
  it('is what the service says per mode', () => {
    expect(relevanceDefault('STRICT_LIBRARY', defaults)).toBe(true)
    expect(relevanceDefault('GENERAL', defaults)).toBe(false)
    expect(relevanceDefault('LIBRARY_FIRST', { ...defaults, groundings: [{ mode: 'LIBRARY_FIRST', relevanceFilter: true }] })).toBe(true)
  })
})

describe('settingsChanges', () => {
  it('is empty when the composer shows what the conversation has', () => {
    expect(changes(stored(), {})).toEqual([])
    expect(changes(stored({ relevanceFilter: true }), {})).toEqual([])
  })

  it('does not take the locator of a stored section scope for a change', () => {
    const scope = { kind: 'SECTION' as const, bookId: 'b', sectionId: 's' }
    expect(changes(stored({ scope: { ...scope, locator: { path: ['A'] } } as never }), { scope })).toEqual([])
  })

  it('sends the parts that changed, with the relevance default spelled out for the new grounding', () => {
    expect(changes(stored(), { grounding: 'LIBRARY_FIRST', scope: { kind: 'BOOK', bookId: 'b1' } })).toEqual([
      { scope: { kind: 'BOOK', bookId: 'b1' }, grounding: 'LIBRARY_FIRST', relevanceFilter: false },
    ])
  })

  it('names a model and an effort in one change', () => {
    expect(changes(stored(), { modelKey: 'stub/stub', effort: 'low', temperature: 0.3 })).toEqual([
      { model: { vendor: 'stub', model: 'stub', effort: 'LOW', temperature: 0.3 } },
    ])
  })

  it('changes only the effort without naming the model again', () => {
    const current = stored({ model: { vendor: 'stub', model: 'stub', effort: 'LOW' } as never })
    expect(changes(current, { modelKey: 'stub/stub', effort: 'high' })).toEqual([
      { model: { vendor: 'stub', model: 'stub', effort: 'HIGH' } },
    ])
  })

  it('resets the model first when a value has to go, then sets what stays', () => {
    const current = stored({ model: { vendor: 'stub', model: 'stub', effort: 'LOW', temperature: 0.5 } as never })
    expect(changes(current, { modelKey: 'stub/stub', effort: 'low', temperature: null, grounding: 'GENERAL' })).toEqual([
      { grounding: 'GENERAL', relevanceFilter: false, model: {} },
      { model: { vendor: 'stub', model: 'stub', effort: 'LOW' } },
    ])
  })

  it('resets to the prompt default model with one empty selection', () => {
    const current = stored({ model: { vendor: 'stub', model: 'stub' } as never })
    expect(changes(current, { modelKey: '' })).toEqual([{ model: {} }])
  })

  it('does not compare what the stored model cannot do', () => {
    // a temperature stored for a model that ignores it is not a difference when the composer cannot show it
    const current = stored({ model: { temperature: 0.9 } as never })
    expect(changes(current, { temperature: 0.9 })).toEqual([])
  })
})
