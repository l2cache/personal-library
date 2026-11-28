import { Alert, Anchor, Badge, Center, Collapse, Loader, Stack, Table, Text, Title } from '@mantine/core'
import { useState } from 'react'
import { formatInstant } from '../../shared/format'
import { usePromptRevisions } from '../system/useLlmCalls'
import { usePrompts } from './useModels'

/** Stored revisions of one prompt: the one in use is marked, and going back to older content shows as the newest activation. */
function RevisionList({ promptId }: { promptId: string }) {
  const [open, setOpen] = useState(false)
  const revisions = usePromptRevisions(promptId, open)
  return (
    <Stack gap={4}>
      <Anchor component="button" type="button" size="xs" onClick={() => setOpen((v) => !v)} aria-label={`Revisions of ${promptId}`}>
        {open ? 'Hide revisions' : 'Revisions'}
      </Anchor>
      <Collapse expanded={open}>
        {revisions.isPending && <Loader size="xs" />}
        {revisions.isError && <Alert color="red">The revisions could not be loaded.</Alert>}
        {revisions.isSuccess && (
          <Table data-testid={`revisions-${promptId}`}>
            <Table.Tbody>
              {revisions.data.map((revision) => (
                <Table.Tr key={revision.id}>
                  <Table.Td>version {revision.version}</Table.Td>
                  <Table.Td>{revision.sha256.slice(0, 8)}</Table.Td>
                  <Table.Td>activated {formatInstant(revision.lastActivatedAt)}</Table.Td>
                  <Table.Td>{revision.active && <Badge color="green">in use</Badge>}</Table.Td>
                </Table.Tr>
              ))}
            </Table.Tbody>
          </Table>
        )}
      </Collapse>
    </Stack>
  )
}

/** Every prompt file with its version and validation state; an invalid edit shows its error here. */
export function PromptRegistry() {
  const prompts = usePrompts()

  if (prompts.isPending) {
    return (
      <Center mih={120}>
        <Loader />
      </Center>
    )
  }
  if (prompts.isError) {
    return <Alert color="red">The prompts could not be loaded.</Alert>
  }
  return (
    <Stack>
      <Title order={3}>Prompts</Title>
      <Table data-testid="prompt-registry">
        <Table.Thead>
          <Table.Tr>
            <Table.Th>Prompt</Table.Th>
            <Table.Th>Role</Table.Th>
            <Table.Th>Version</Table.Th>
            <Table.Th>Requested model</Table.Th>
            <Table.Th>Source</Table.Th>
            <Table.Th>State</Table.Th>
          </Table.Tr>
        </Table.Thead>
        <Table.Tbody>
          {prompts.data.map((prompt) => (
            <Table.Tr key={prompt.id}>
              <Table.Td>
                {prompt.id}
                {prompt.revisionId && <RevisionList promptId={prompt.id} />}
              </Table.Td>
              <Table.Td>{prompt.role ?? '-'}</Table.Td>
              <Table.Td>{prompt.version ?? '-'}</Table.Td>
              <Table.Td>{prompt.vendor ? `${prompt.vendor} / ${prompt.model}` : '-'}</Table.Td>
              <Table.Td>{prompt.origin ?? '-'}</Table.Td>
              <Table.Td>
                {prompt.valid ? (
                  <Stack gap={2}>
                    <Badge color="green">valid</Badge>
                    {prompt.warning && (
                      <Text size="xs" c="orange" data-testid="prompt-warning">
                        {prompt.warning}
                      </Text>
                    )}
                  </Stack>
                ) : (
                  <Stack gap={2}>
                    <Badge color="red">invalid</Badge>
                    <Text size="xs" c="red">
                      {prompt.error}
                    </Text>
                    {prompt.version != null && (
                      <Text size="xs" c="dimmed">
                        Version {prompt.version} stays in use{prompt.origin === 'classpath' ? ' (packaged copy)' : ''}.
                      </Text>
                    )}
                  </Stack>
                )}
              </Table.Td>
            </Table.Tr>
          ))}
        </Table.Tbody>
      </Table>
    </Stack>
  )
}
