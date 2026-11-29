import { Button, Collapse, Group, List, SimpleGrid, Stack, Text } from '@mantine/core'
import { useState } from 'react'
import type { MessageView } from '../../api/client'
import { AnswerCard, viewOfMessage } from './AnswerCard'
import { retrievalLine, settingsDiff } from './settingsDiff'

/**
 * Two versions of an answer side by side: the one on the path and another version of the same question, each with the
 * settings it was made with and a list of what differs. The versions are the siblings of the answer in the tree.
 */
export function CompareAnswers({ current, versions }: { current: MessageView; versions: MessageView[] }) {
  const [open, setOpen] = useState(false)
  const [otherId, setOtherId] = useState<string | null>(null)
  const others = versions.filter((v) => v.message.id !== current.message.id)
  const other = others.find((v) => v.message.id === otherId) ?? others[others.length - 1]
  if (!other) return null
  const diff = settingsDiff(current.message.snapshot, other.message.snapshot)
  return (
    <Stack gap="xs" data-testid="compare">
      <Group gap="xs">
        <Button variant="subtle" size="compact-xs" onClick={() => setOpen((v) => !v)} data-testid="compare-toggle">
          {open ? 'Hide comparison' : 'Compare versions'}
        </Button>
        {open &&
          others.length > 1 &&
          others.map((v) => (
            <Button
              key={v.message.id}
              size="compact-xs"
              variant={v.message.id === other.message.id ? 'filled' : 'light'}
              onClick={() => setOtherId(v.message.id)}
            >
              with version {versions.indexOf(v) + 1}
            </Button>
          ))}
      </Group>
      <Collapse expanded={open}>
        <Stack gap="sm" data-testid="compare-body">
          <Text size="sm" fw={500} data-testid="compare-diff-title">
            {diff.length === 0 ? 'Both were made with the same settings.' : 'What differs in the settings'}
          </Text>
          {diff.length > 0 && (
            <List size="sm" data-testid="compare-diff">
              {diff.map((line) => (
                <List.Item key={line}>{line}</List.Item>
              ))}
            </List>
          )}
          <SimpleGrid cols={{ base: 1, md: 2 }} spacing="md">
            {[current, other].map((version) => (
              <Stack key={version.message.id} gap={4} data-testid="compare-version">
                <Text size="xs" c="dimmed" data-testid="compare-settings">
                  Version {versions.indexOf(version) + 1}
                  {version.message.id === current.message.id ? ' (shown above)' : ''}:{' '}
                  {version.message.snapshot ? retrievalLine(version.message.snapshot.retrieval) : 'settings not stored'}
                </Text>
                <AnswerCard view={viewOfMessage(version)} />
              </Stack>
            ))}
          </SimpleGrid>
        </Stack>
      </Collapse>
    </Stack>
  )
}
