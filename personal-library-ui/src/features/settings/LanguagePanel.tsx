import { Alert, Button, Group, Stack, Text, TextInput, Title } from '@mantine/core'
import { useState, type FormEvent } from 'react'
import { ApiProblem } from '../../api/client'
import { useUpdateUserSettings, useUserSettings } from './useUserSettings'

/**
 * The language explanations are written in ("Translate and explain" questions and the Auto choice use it). Saved with
 * the button, not on every keystroke; an empty field clears it, and an explanation then follows the question's language.
 */
export function LanguagePanel() {
  const settings = useUserSettings()
  const update = useUpdateUserSettings()
  const saved = settings.data?.language ?? ''
  const [draft, setDraft] = useState<string | null>(null)
  const value = draft ?? saved
  const dirty = value.trim() !== saved

  function submit(event: FormEvent) {
    event.preventDefault()
    update.mutate({ language: value.trim() || null }, { onSuccess: () => setDraft(null) })
  }

  const problem = update.error instanceof ApiProblem ? update.error : null
  return (
    <Stack gap="xs" component="form" onSubmit={submit} data-testid="language-panel">
      <Title order={3}>Explanation language</Title>
      <Text size="sm" c="dimmed">
        The language "Translate and explain" writes in, also when the books are in another language. Leave it empty to
        follow the language of the question.
      </Text>
      <Group align="flex-end">
        <TextInput
          label="Language"
          placeholder="For example German, Español or de"
          maxLength={40}
          value={value}
          onChange={(event) => setDraft(event.currentTarget.value)}
          disabled={settings.isLoading}
          data-testid="language-input"
        />
        <Button type="submit" disabled={!dirty || update.isPending} loading={update.isPending} data-testid="language-save">
          Save
        </Button>
      </Group>
      {problem && (
        <Alert color="red" data-testid="language-error">
          {problem.message}
        </Alert>
      )}
    </Stack>
  )
}
