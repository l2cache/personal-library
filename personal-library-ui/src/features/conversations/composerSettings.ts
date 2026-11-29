import type {
  CatalogModel,
  ConversationSettings,
  Grounding,
  Intent,
  ModelSelection,
  ScopeDocument,
} from '../../api/client'
import { emptyScope } from '../search/scope'

/** The model a prompt answers with when the owner chooses none (the catalog entry whose capabilities then apply). */
export const DEFAULT_MODEL = { vendor: 'anthropic', model: 'claude-sonnet-5-5' }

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
  intent: Intent
}

export function initialComposer(scope: ScopeDocument = emptyScope('LIBRARY')): ComposerState {
  return {
    scope,
    grounding: 'STRICT_LIBRARY',
    modelKey: '',
    effort: '',
    temperature: null,
    relevance: 'default',
    intent: 'ANSWER',
  }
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
    intent: 'ANSWER',
  }
}

/** The catalog entry whose capabilities apply to the choice ('' is the prompt's default model). */
export function capabilitiesOf(models: CatalogModel[], key: string): CatalogModel | undefined {
  const wanted = key || modelKey(DEFAULT_MODEL)
  return models.find((m) => modelKey(m) === wanted)
}

/** The relevance filter as it is when the owner leaves the choice on default: on in strict grounding, off otherwise. */
export const relevanceDefault = (grounding: Grounding) => grounding === 'STRICT_LIBRARY'

/**
 * The settings to send with a question. The model selection replaces the stored one as a whole, so it is always sent
 * (empty for the prompt's own model). A temperature or effort the model does not support is left out instead of being
 * sent to be ignored. The relevance filter cannot be reset to "unset" once a conversation has stored a value (the
 * service keeps what the settings leave null), so the default is sent as what it means for the grounding.
 */
export function toSettings(state: ComposerState, models: CatalogModel[]): ConversationSettings {
  const caps = capabilitiesOf(models, state.modelKey)
  const model: ModelSelection = {}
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
    relevanceFilter: state.relevance === 'default' ? relevanceDefault(state.grounding) : state.relevance === 'on',
  }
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
