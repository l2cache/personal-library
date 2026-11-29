import { Button, Group, Modal, NumberInput, Radio, Select, Stack, Switch, Text } from '@mantine/core'
import { useState } from 'react'
import type { Grounding, Intent, MessageSnapshot, RegenerateOverride, RetrievalPatch } from '../../api/client'
import { useUserSettings } from '../settings/useUserSettings'
import { IntentSelector } from './IntentSelector'
import { INTENTS, inputsOf, inputsReady } from './intents'
import { useGenerationModels } from '../settings/useModels'
import { GROUNDING_OPTIONS, capabilitiesOf, modelKey } from './composerSettings'
import { MODE_LABEL } from './settingsDiff'
import { useConversationDefaults } from './useConversations'

/** What the dialog edits: the retrieval settings that shape what is found, the model and the grounding. */
interface Draft {
  limit: number
  perBookMax: number | ''
  mode: string
  neighbours: number
  rewrite: boolean
  grounding: Grounding
  modelKey: string
  effort: string
  temperature: number | ''
  intent: Intent
  problem: string
  language: string
}

function draftOf(snapshot: MessageSnapshot | null | undefined): Draft {
  const r = snapshot?.retrieval
  const m = snapshot?.settings?.model
  return {
    limit: r?.limit ?? 10,
    perBookMax: r?.perBookMax ?? '',
    mode: r?.mode ?? 'HYBRID',
    neighbours: r?.neighbours ?? 1,
    rewrite: r?.rewriteQuery !== false,
    grounding: snapshot?.grounding ?? 'STRICT_LIBRARY',
    modelKey: m?.vendor && m.model ? `${m.vendor}/${m.model}` : '',
    effort: m?.effort ? m.effort.toLowerCase() : '',
    temperature: m?.temperature ?? '',
    intent: snapshot?.intent ?? 'ANSWER',
    problem: snapshot?.intentInputs?.problem ?? '',
    language: snapshot?.intentInputs?.language ?? '',
  }
}

/**
 * What the new answer is made with, as the part the owner changed: only the fields that differ from what the answer had
 * are sent, and the service changes just those (retrieval field by field), so everything else stays as that answer had it.
 * A new limit with no new per-book cap leaves the cap to be derived from the new limit.
 */
export function regenerateSettings(
  before: MessageSnapshot | null | undefined,
  draft: Draft,
  supportsEffort: boolean,
  supportsTemperature: boolean,
): RegenerateOverride {
  const was = draftOf(before)
  const settings: RegenerateOverride = {}
  const r: RetrievalPatch = {}
  if (draft.limit !== was.limit) r.limit = draft.limit
  if (draft.perBookMax !== '' && draft.perBookMax !== was.perBookMax) r.perBookMax = draft.perBookMax
  if (draft.mode !== was.mode) r.mode = draft.mode as RetrievalPatch['mode']
  if (draft.neighbours !== was.neighbours) r.neighbours = draft.neighbours
  if (draft.rewrite !== was.rewrite) r.rewriteQuery = draft.rewrite
  if (Object.keys(r).length > 0) settings.retrieval = r
  if (draft.grounding !== was.grounding) settings.grounding = draft.grounding
  // another intent, or the same one asked with another problem or language: the question is asked again as the owner's choice
  if (draft.intent !== was.intent || draft.problem.trim() !== was.problem || draft.language.trim() !== was.language) {
    settings.intent = draft.intent
    const inputs = inputsOf(draft.intent, draft.problem, draft.language)
    if (inputs) settings.intentInputs = inputs
  }
  const modelChanged =
    draft.modelKey !== was.modelKey ||
    (supportsEffort ? draft.effort : '') !== was.effort ||
    (supportsTemperature ? draft.temperature : '') !== was.temperature
  if (modelChanged) {
    if (!draft.modelKey) {
      settings.model = {}
    } else {
      const [vendor, ...rest] = draft.modelKey.split('/')
      settings.model = {
        vendor,
        model: rest.join('/'),
        effort: supportsEffort && draft.effort ? (draft.effort.toUpperCase() as 'LOW') : undefined,
        temperature: supportsTemperature && draft.temperature !== '' ? draft.temperature : undefined,
      }
    }
  }
  return settings
}

/**
 * "Regenerate…": makes another answer to the same question with other retrieval settings (passages, per-book cap, search
 * mode, neighbours, rewriting the question) and, when the owner wants, another grounding mode or model. It starts from
 * what the answer was made with; the answer stays and the new one is shown next to it.
 */
export function RegenerateDialog({
  opened,
  snapshot,
  onClose,
  onRegenerate,
}: {
  opened: boolean
  snapshot: MessageSnapshot | null | undefined
  onClose: () => void
  onRegenerate: (settings: RegenerateOverride) => void
}) {
  const [draft, setDraft] = useState<Draft>(() => draftOf(snapshot))
  const models = useGenerationModels()
  const defaults = useConversationDefaults().data
  const catalog = models.data ?? []
  const caps = capabilitiesOf(catalog, draft.modelKey, defaults, draft.intent)
  const settingsLanguage = useUserSettings().data?.language
  const patch = (change: Partial<Draft>) => setDraft((d) => ({ ...d, ...change }))
  const supportsEffort = caps?.supportsEffort ?? false
  const supportsTemperature = caps?.supportsTemperature ?? false
  return (
    <Modal opened={opened} onClose={onClose} title="Regenerate this answer" size="lg" data-testid="regenerate-dialog">
      <Stack gap="md">
        <Text size="sm" c="dimmed">
          The question is answered again with the settings below, starting from those of this answer. This answer is
          kept and the new one is shown next to it.
        </Text>
        <IntentSelector
          intent={draft.intent}
          problem={draft.problem}
          language={draft.language}
          scopeKind={snapshot?.scope?.scope?.kind}
          settingsLanguage={settingsLanguage}
          include={INTENTS.map((i) => i.value).filter((v) => v !== 'AUTO')}
          onIntent={(value) => patch({ intent: value as Intent })}
          onProblem={(problem) => patch({ problem })}
          onLanguage={(language) => patch({ language })}
          testIdPrefix="regen-intent"
        />
        <Group align="flex-start" gap="md">
          <NumberInput
            label="Passages (top K)"
            min={1}
            max={50}
            value={draft.limit}
            onChange={(v) => patch({ limit: typeof v === 'number' ? v : draft.limit })}
            data-testid="regen-limit"
          />
          <NumberInput
            label="At most per book"
            min={1}
            max={50}
            placeholder="Half of the passages"
            value={draft.perBookMax}
            onChange={(v) => patch({ perBookMax: typeof v === 'number' ? v : '' })}
            data-testid="regen-per-book"
          />
          <NumberInput
            label="Neighbouring chunks"
            min={0}
            max={3}
            value={draft.neighbours}
            onChange={(v) =>
              patch({
                neighbours: typeof v === 'number' ? v : draft.neighbours,
              })
            }
            data-testid="regen-neighbours"
          />
        </Group>
        <Group align="flex-start" gap="md">
          <Select
            label="Search mode"
            data={Object.entries(MODE_LABEL).map(([value, label]) => ({
              value,
              label,
            }))}
            value={draft.mode}
            onChange={(v) => patch({ mode: v ?? 'HYBRID' })}
            allowDeselect={false}
            data-testid="regen-mode"
          />
          <Switch
            mt={26}
            label="Rewrite follow-up questions into a standalone search"
            checked={draft.rewrite}
            onChange={(e) => patch({ rewrite: e.currentTarget.checked })}
            data-testid="regen-rewrite"
          />
        </Group>
        <Radio.Group
          label="Grounding"
          value={draft.grounding}
          onChange={(v) => patch({ grounding: v as Grounding })}
          data-testid="regen-grounding"
        >
          <Stack gap={4} mt={6}>
            {GROUNDING_OPTIONS.map((o) => (
              <Radio key={o.value} value={o.value} label={o.label} />
            ))}
          </Stack>
        </Radio.Group>
        <Group align="flex-start" gap="md">
          <Select
            label="Model"
            data={[
              { value: '', label: 'Prompt default' },
              ...catalog.map((m) => ({
                value: modelKey(m),
                label: modelKey(m),
              })),
            ]}
            value={draft.modelKey}
            onChange={(v) => patch({ modelKey: v ?? '', effort: '' })}
            allowDeselect={false}
            data-testid="regen-model"
          />
          <Select
            label="Effort"
            data={[
              { value: '', label: 'Model default' },
              ...(caps?.effortLevels ?? []).map((l) => ({
                value: l,
                label: l,
              })),
            ]}
            value={supportsEffort ? draft.effort : ''}
            onChange={(v) => patch({ effort: v ?? '' })}
            allowDeselect={false}
            disabled={!supportsEffort}
            data-testid="regen-effort"
          />
          <NumberInput
            label="Temperature"
            min={0}
            max={2}
            step={0.1}
            decimalScale={2}
            placeholder="Model default"
            value={supportsTemperature ? draft.temperature : ''}
            onChange={(v) => patch({ temperature: typeof v === 'number' ? v : '' })}
            disabled={!supportsTemperature}
            data-testid="regen-temperature"
          />
        </Group>
        <Group justify="flex-end">
          <Button variant="subtle" onClick={onClose}>
            Cancel
          </Button>
          <Button
            disabled={!inputsReady(draft.intent, draft.problem)}
            onClick={() => {
              onRegenerate(regenerateSettings(snapshot, draft, supportsEffort, supportsTemperature))
              onClose()
            }}
            data-testid="regen-submit"
          >
            Regenerate
          </Button>
        </Group>
      </Stack>
    </Modal>
  )
}
