import type {
  CatalogModel,
  ConversationDefaults,
  ConversationSettings,
  Grounding,
  Intent,
  ModelSelection,
  ScopeDocument,
} from '../../api/client'
import { emptyScope } from '../search/scope'
import { inputsOf, type ComposerIntent } from './intents'

export type RelevanceChoice = 'default' | 'on' | 'off'

/** Everything the composer lets the owner choose for the next question. */
export interface ComposerState {
  scope: ScopeDocument
  grounding: Grounding
  /** `vendor/model` of a generation model, or '' for the prompt's own model. */
  modelKey: string
  /** An effort level of the model as the catalog spells it ('' for the model's own). */
  effort: string
  /** null: the model's own; ignored (and not sent) when the model does not support it. */
  temperature: number | null
  relevance: RelevanceChoice
  /** What the question asks for: 'AUTO' lets the service choose from the question. */
  intent: ComposerIntent
  /** The problem of an 'APPLY' question. */
  problem: string
  /** The language of a 'TRANSLATE_EXPLAIN' question; '' leaves it to the owner's settings. */
  language: string
}

export function initialComposer(scope: ScopeDocument = emptyScope('LIBRARY')): ComposerState {
  return {
    scope,
    grounding: 'STRICT_LIBRARY',
    modelKey: '',
    effort: '',
    temperature: null,
    relevance: 'default',
    intent: 'AUTO',
    problem: '',
    language: '',
  }
}

/** The intent whose model answers a question asked with this choice ('AUTO' starts with the model of a plain answer). */
export function modelIntent(intent: ComposerIntent): Intent {
  return intent === 'AUTO' ? 'ANSWER' : intent
}

/** The intent part of a question as the service takes it: the intent or `auto`, and the inputs the intent needs. */
export function intentRequest(state: ComposerState): {
  intent?: Intent
  auto?: boolean
  intentInputs?: ReturnType<typeof inputsOf>
} {
  if (state.intent === 'AUTO') return { auto: true }
  const inputs = inputsOf(state.intent, state.problem, state.language)
  return { intent: state.intent, ...(inputs ? { intentInputs: inputs } : {}) }
}

export const modelKey = (m: Pick<CatalogModel, 'vendor' | 'model'>) => `${m.vendor}/${m.model}`

/** The composer as it was when the conversation last asked: its stored settings. */
export function composerFromSettings(settings: ConversationSettings, scopeFallback?: ScopeDocument): ComposerState {
  const model = settings.model
  return {
    scope: settings.scope ?? scopeFallback ?? emptyScope('LIBRARY'),
    grounding: settings.grounding ?? 'STRICT_LIBRARY',
    modelKey: model?.vendor && model.model ? `${model.vendor}/${model.model}` : '',
    effort: model?.effort ? model.effort.toLowerCase() : '',
    temperature: model?.temperature ?? null,
    relevance: settings.relevanceFilter === true ? 'on' : settings.relevanceFilter === false ? 'off' : 'default',
    intent: 'AUTO',
    problem: '',
    language: '',
  }
}

/** `vendor/model` the prompt of the intent answers with when the owner chooses none ('' while the defaults are not known). */
export function defaultModelKey(defaults: ConversationDefaults | undefined, intent: Intent): string {
  const entry = defaults?.models.find((m) => m.intent === intent)
  return entry ? modelKey(entry) : ''
}

/** The catalog entry whose capabilities apply to the choice ('' is the intent's default model). */
export function capabilitiesOf(
  models: CatalogModel[],
  key: string,
  defaults?: ConversationDefaults,
  intent: Intent = 'ANSWER',
): CatalogModel | undefined {
  const wanted = key || defaultModelKey(defaults, intent)
  return models.find((m) => modelKey(m) === wanted)
}

/** The relevance filter as it is when the owner leaves the choice on default: what the service says for the grounding. */
export function relevanceDefault(grounding: Grounding, defaults?: ConversationDefaults): boolean {
  return defaults?.groundings.find((g) => g.mode === grounding)?.relevanceFilter ?? grounding === 'STRICT_LIBRARY'
}

/**
 * The settings the composer stands for. A temperature or effort the model does not support is left out instead of
 * being sent to be ignored. The relevance filter cannot be reset to "unset" once a conversation has stored a value (the
 * service keeps what the settings leave null), so the default is spelled out as what it means for the grounding.
 */
export function toSettings(
  state: ComposerState,
  models: CatalogModel[],
  defaults?: ConversationDefaults,
): ConversationSettings {
  const caps = capabilitiesOf(models, state.modelKey, defaults, modelIntent(state.intent))
  const model = {} as ModelSelection
  if (state.modelKey) {
    const [vendor, ...rest] = state.modelKey.split('/')
    model.vendor = vendor
    model.model = rest.join('/')
  }
  if (state.effort && (caps?.supportsEffort ?? true)) {
    model.effort = state.effort.toUpperCase() as NonNullable<ModelSelection['effort']>
  }
  if (state.temperature !== null && (caps?.supportsTemperature ?? false)) model.temperature = state.temperature
  return {
    scope: state.scope,
    grounding: state.grounding,
    model,
    relevanceFilter:
      state.relevance === 'default' ? relevanceDefault(state.grounding, defaults) : state.relevance === 'on',
  }
}

/** A scope without the locator the service adds when it stores a section scope. */
function scopeKey(scope: ScopeDocument | null | undefined): string {
  const fields = { ...((scope ?? {}) as Record<string, unknown>) }
  delete fields.locator
  return JSON.stringify(Object.keys(fields).sort().map((k) => [k, fields[k]]))
}

/** What the model of a selection is asked, without what its catalog entry says it cannot do. */
function comparableModel(model: ModelSelection | null | undefined, caps: CatalogModel | undefined) {
  return {
    vendor: model?.vendor || null,
    model: model?.model || null,
    effort: caps && !caps.supportsEffort ? null : (model?.effort ?? null),
    temperature: caps && !caps.supportsTemperature ? null : (model?.temperature ?? null),
  }
}

/**
 * The changes of a conversation's settings that make them what the composer shows, as the requests to send in order
 * (none when nothing differs). Settings change part by part, and a model selection merges field by field (naming a
 * vendor and model replaces both, effort and temperature replace each on its own), so a model that must lose a value
 * (back to the prompt's own model, no effort, no temperature) is first reset with an empty selection and then set
 * again to what stays.
 */
export function settingsChanges(
  current: ConversationSettings,
  desired: ConversationSettings,
  capsOf: (key: string) => CatalogModel | undefined,
  defaults?: ConversationDefaults,
): ConversationSettings[] {
  const first: ConversationSettings = {}
  if (scopeKey(current.scope) !== scopeKey(desired.scope)) first.scope = desired.scope
  if ((current.grounding ?? 'STRICT_LIBRARY') !== desired.grounding) first.grounding = desired.grounding
  const wasOn = current.relevanceFilter ?? relevanceDefault(current.grounding ?? 'STRICT_LIBRARY', defaults)
  if (wasOn !== desired.relevanceFilter) first.relevanceFilter = desired.relevanceFilter

  const keyOf = (m: ModelSelection | null | undefined) => (m?.vendor && m.model ? `${m.vendor}/${m.model}` : '')
  const was = comparableModel(current.model, capsOf(keyOf(current.model)))
  const want = comparableModel(desired.model, capsOf(keyOf(desired.model)))
  const modelChanged = JSON.stringify(was) !== JSON.stringify(want)
  const loses =
    (was.vendor && !want.vendor) || (was.effort && !want.effort) || (was.temperature !== null && want.temperature === null)
  const wanted = {} as ModelSelection
  if (desired.model?.vendor) {
    wanted.vendor = desired.model.vendor
    wanted.model = desired.model.model
  }
  if (desired.model?.effort) wanted.effort = desired.model.effort
  if (desired.model?.temperature != null) wanted.temperature = desired.model.temperature

  const changes: ConversationSettings[] = []
  if (modelChanged && loses) {
    changes.push({ ...first, model: {} as ModelSelection })
    if (Object.keys(wanted).length > 0) changes.push({ model: wanted })
  } else if (modelChanged) {
    changes.push({ ...first, model: wanted })
  } else if (Object.keys(first).length > 0) {
    changes.push(first)
  }
  return changes
}

export const GROUNDING_OPTIONS: { value: Grounding; label: string; hint: string }[] = [
  {
    value: 'STRICT_LIBRARY',
    label: 'Strict library',
    hint: 'Answers only from your books; every claim is checked against the passages and unsupported ones are marked.',
  },
  {
    value: 'LIBRARY_FIRST',
    label: 'Library first',
    hint: 'Starts from your books and may add general knowledge, which is marked as such.',
  },
  {
    value: 'GENERAL',
    label: 'General',
    hint: 'Answers freely, and cites your books where they bear on the question.',
  },
]
