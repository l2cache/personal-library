import { Alert, Badge, Center, Loader, Stack, Table, Text, Title } from '@mantine/core'
import { usePrompts } from './useModels'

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
              <Table.Td>{prompt.id}</Table.Td>
              <Table.Td>{prompt.role ?? '-'}</Table.Td>
              <Table.Td>{prompt.version ?? '-'}</Table.Td>
              <Table.Td>{prompt.vendor ? `${prompt.vendor} / ${prompt.model}` : '-'}</Table.Td>
              <Table.Td>{prompt.origin ?? '-'}</Table.Td>
              <Table.Td>
                {prompt.valid ? (
                  <Badge color="green">valid</Badge>
                ) : (
                  <Stack gap={2}>
                    <Badge color="red">invalid</Badge>
                    <Text size="xs" c="red">
                      {prompt.error}
                    </Text>
                    {prompt.version != null && (
                      <Text size="xs" c="dimmed">
                        Version {prompt.version} stays in use.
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
