import { Group, Select, Stack, Text, TextInput, Textarea } from '@mantine/core'
import type { ScopeKind } from '../../api/client'
import { INTENTS, intentBlocked, intentInfo, type ComposerIntent } from './intents'

/**
 * Chooses what the question asks for: "Auto" (the service chooses from the question) or one intent, with the input the
 * intent needs (the problem of "Apply to a problem", the language of "Translate and explain"). An intent that cannot be
 * asked about the chosen scope is shown with the reason and cannot be picked.
 *
 * @param settingsLanguage the explanation language of the settings, shown where the language is left empty
 * @param include          the intents on offer (the dialog that asks again offers no "Auto")
 */
export function IntentSelector({
  intent,
  problem,
  language,
  scopeKind,
  settingsLanguage,
  include,
  onIntent,
  onProblem,
  onLanguage,
  testIdPrefix = 'intent',
}: {
  intent: ComposerIntent
  problem: string
  language: string
  scopeKind?: ScopeKind
  settingsLanguage?: string | null
  include?: ComposerIntent[]
  onIntent: (intent: ComposerIntent) => void
  onProblem: (problem: string) => void
  onLanguage: (language: string) => void
  testIdPrefix?: string
}) {
  const info = intentInfo(intent)
  const blocked = intentBlocked(intent, scopeKind)
  return (
    <Stack gap={6} data-testid={`${testIdPrefix}-selector`}>
      <Select
        label="What to ask for"
        size="xs"
        allowDeselect={false}
        data={INTENTS.filter((i) => !include || include.includes(i.value)).map((i) => ({
          value: i.value,
          label: i.label,
          disabled: intentBlocked(i.value, scopeKind) !== null && i.value !== intent,
        }))}
        value={intent}
        onChange={(value) => value && onIntent(value as ComposerIntent)}
        data-testid={`${testIdPrefix}-select`}
      />
      <Text size="xs" c={blocked ? 'red' : 'dimmed'} data-testid={`${testIdPrefix}-hint`}>
        {blocked ?? info?.hint}
      </Text>
      {info?.input === 'problem' && (
        <Textarea
          label="The problem"
          description="Describe the situation the ideas of the books are applied to."
          size="xs"
          rows={3}
          resize="vertical"
          maxLength={4000}
          value={problem}
          onChange={(event) => onProblem(event.currentTarget.value)}
          data-testid={`${testIdPrefix}-problem`}
        />
      )}
      {info?.input === 'language' && (
        <Group>
          <TextInput
            label="Language"
            size="xs"
            maxLength={40}
            placeholder={settingsLanguage ? `From your settings (${settingsLanguage})` : 'The language of your question'}
            value={language}
            onChange={(event) => onLanguage(event.currentTarget.value)}
            data-testid={`${testIdPrefix}-language`}
          />
        </Group>
      )}
    </Stack>
  )
}
