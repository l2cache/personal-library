import { Stack, Title } from '@mantine/core'
import { ModelsPanel } from './ModelsPanel'
import { PromptRegistry } from './PromptRegistry'

export function SettingsPage() {
  return (
    <Stack gap="xl">
      <Title order={2}>Settings</Title>
      <ModelsPanel />
      <PromptRegistry />
    </Stack>
  )
}
