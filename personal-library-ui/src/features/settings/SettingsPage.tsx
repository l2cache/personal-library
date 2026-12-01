import { Stack, Title } from '@mantine/core'
import { EmbeddingSpacesPanel } from './EmbeddingSpacesPanel'
import { LanguagePanel } from './LanguagePanel'
import { ModelsPanel } from './ModelsPanel'
import { PromptRegistry } from './PromptRegistry'

export function SettingsPage() {
  return (
    <Stack gap="xl">
      <Title order={2}>Settings</Title>
      <LanguagePanel />
      <ModelsPanel />
      <EmbeddingSpacesPanel />
      <PromptRegistry />
    </Stack>
  )
}
