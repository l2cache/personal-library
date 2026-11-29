import {
  Button,
  Collapse,
  Group,
  NumberInput,
  Radio,
  SegmentedControl,
  Select,
  Stack,
  Text,
  Textarea,
  Tooltip,
} from '@mantine/core'
import { useState, type FormEvent } from 'react'
import type { ConversationSettings, Grounding } from '../../api/client'
import { ScopePicker } from '../search/ScopePicker'
import { isComplete } from '../search/scope'
import { useGenerationModels } from '../settings/useModels'
import { useConversationDefaults } from './useConversations'
import { useUserSettings } from '../settings/useUserSettings'
import { IntentSelector } from './IntentSelector'
import { intentBlocked, inputsReady } from './intents'
import {
  GROUNDING_OPTIONS,
  capabilitiesOf,
  defaultModelKey,
  modelIntent,
  modelKey,
  relevanceDefault,
  toSettings,
  type ComposerState,
  type RelevanceChoice,
} from './composerSettings'

/**
 * The place where a question is written and its settings chosen: scope, grounding, intent (Auto or one of the intents, with the input it needs), model,
 * effort, temperature and the relevance filter. The controls stand for the conversation's settings: `onSend` gets the
 * text, the choices and the settings they stand for; while an answer is written the send button is a stop button. The
 * text is cleared when it is sent; a refusal gives it back through `restore`.
 */
export function Composer({
  initial,
  busy,
  onSend,
  onStop,
  settingsOpen = false,
  restore = null,
}: {
  initial: ComposerState
  busy: boolean
  onSend: (text: string, state: ComposerState, settings: ConversationSettings) => void
  onStop: () => void
  settingsOpen?: boolean
  /** A question that was not asked (refused): it goes back into the text field; a new `id` puts it back again. */
  restore?: { id: number; text: string } | null
}) {
  const [state, setState] = useState<ComposerState>(initial)
  const [text, setText] = useState('')
  const [open, setOpen] = useState(settingsOpen)
  /** What is typed in the temperature field ("0." is not a number yet). */
  const [temperatureDraft, setTemperatureDraft] = useState<number | string>(initial.temperature ?? '')
  const models = useGenerationModels()
  const defaults = useConversationDefaults().data
  const catalog = models.data ?? []
  const caps = capabilitiesOf(catalog, state.modelKey, defaults, modelIntent(state.intent))
  const settingsLanguage = useUserSettings().data?.language
  const patch = (change: Partial<ComposerState>) => setState((previous) => ({ ...previous, ...change }))

  const ready =
    text.trim().length > 0 &&
    isComplete(state.scope) &&
    inputsReady(state.intent, state.problem) &&
    intentBlocked(state.intent, state.scope.kind) === null
  const defaultName = defaultModelKey(defaults, modelIntent(state.intent))

  // a question that was refused is given back once per `restore.id` (state adjusted while rendering, not in an effect)
  const [restored, setRestored] = useState(0)
  if (restore && restore.id !== restored) {
    setRestored(restore.id)
    setText(restore.text)
  }

  function submit(event: FormEvent) {
    event.preventDefault()
    if (busy || !ready) return
    onSend(text.trim(), state, toSettings(state, catalog, defaults))
    setText('')
  }

  function chooseModel(key: string | null) {
    const next = key ?? ''
    const entry = capabilitiesOf(catalog, next, defaults, modelIntent(state.intent))
    patch({
      modelKey: next,
      // a level the new model does not offer is dropped instead of being sent to be moved
      effort: entry && state.effort && !entry.effortLevels.includes(state.effort) ? '' : state.effort,
    })
  }

  const temperatureSupported = caps?.supportsTemperature ?? false
  const temperatureReason = `${caps ? modelKey(caps) : 'This model'} does not support a temperature; it is not sent.`

  return (
    <form onSubmit={submit} data-testid="composer">
      <Stack gap="xs">
        <Collapse expanded={open}>
          <Stack gap="md" p="sm" data-testid="composer-settings">
            <ScopePicker value={state.scope} onChange={(scope) => patch({ scope })} />

            <Radio.Group
              label="Grounding"
              value={state.grounding}
              onChange={(value) => patch({ grounding: value as Grounding })}
            >
              <Stack gap={6} mt={6}>
                {GROUNDING_OPTIONS.map((option) => (
                  <Radio key={option.value} value={option.value} label={option.label} description={option.hint} />
                ))}
              </Stack>
            </Radio.Group>

            <Group align="flex-start" gap="md">
              <Select
                label="Model"
                data={[
                  { value: '', label: defaultName ? `Prompt default (${defaultName})` : 'Prompt default' },
                  ...catalog.map((m) => ({ value: modelKey(m), label: modelKey(m) })),
                ]}
                value={state.modelKey}
                onChange={chooseModel}
                allowDeselect={false}
                data-testid="model-select"
              />
              <Select
                label="Effort"
                data={[
                  { value: '', label: 'Model default' },
                  ...(caps?.effortLevels ?? []).map((level) => ({ value: level, label: level })),
                ]}
                value={state.effort}
                onChange={(value) => patch({ effort: value ?? '' })}
                allowDeselect={false}
                disabled={!caps?.supportsEffort}
                description={caps && !caps.supportsEffort ? 'This model has no effort setting.' : undefined}
                data-testid="effort-select"
              />
              <Tooltip label={temperatureReason} disabled={temperatureSupported} withArrow>
                <div data-testid="temperature-wrap">
                  <NumberInput
                    label="Temperature"
                    min={0}
                    max={2}
                    step={0.1}
                    decimalScale={2}
                    placeholder="Model default"
                    value={temperatureSupported ? temperatureDraft : ''}
                    onChange={(value) => {
                      setTemperatureDraft(value)
                      patch({ temperature: typeof value === 'number' ? value : null })
                    }}
                    disabled={!temperatureSupported}
                    description={temperatureSupported ? undefined : 'Not supported by this model'}
                    data-testid="temperature-input"
                  />
                </div>
              </Tooltip>
            </Group>

            <Group align="flex-start" gap="xl">
              <Stack gap={4}>
                <Text size="sm" fw={500}>
                  Relevance filter
                </Text>
                <SegmentedControl
                  size="xs"
                  value={state.relevance}
                  onChange={(value) => patch({ relevance: value as RelevanceChoice })}
                  data={[
                    { value: 'default', label: `Default (${relevanceDefault(state.grounding, defaults) ? 'on' : 'off'})` },
                    { value: 'on', label: 'On' },
                    { value: 'off', label: 'Off' },
                  ]}
                  data-testid="relevance-choice"
                />
                <Text size="xs" c="dimmed">
                  Drops passages that do not bear on the question; on by default in strict grounding.
                </Text>
              </Stack>
            </Group>
          </Stack>
        </Collapse>

        <IntentSelector
          intent={state.intent}
          problem={state.problem}
          language={state.language}
          scopeKind={state.scope.kind}
          settingsLanguage={settingsLanguage}
          onIntent={(intent) => patch({ intent })}
          onProblem={(problem) => patch({ problem })}
          onLanguage={(language) => patch({ language })}
        />
        <Textarea
          aria-label="Your question"
          placeholder="Ask about your books"
          rows={3}
          resize="vertical"
          value={text}
          onChange={(event) => setText(event.currentTarget.value)}
          onKeyDown={(event) => {
            if (event.key === 'Enter' && (event.ctrlKey || event.metaKey)) submit(event)
          }}
          data-testid="composer-text"
        />
        <Group justify="space-between">
          <Button variant="subtle" size="xs" onClick={() => setOpen((v) => !v)} data-testid="composer-settings-toggle">
            {open ? 'Hide settings' : 'Settings'}
          </Button>
          {busy ? (
            <Button type="button" color="red" variant="light" onClick={onStop} data-testid="composer-stop">
              Stop
            </Button>
          ) : (
            <Button type="submit" disabled={!ready} data-testid="composer-send">
              Send
            </Button>
          )}
        </Group>
      </Stack>
    </form>
  )
}
