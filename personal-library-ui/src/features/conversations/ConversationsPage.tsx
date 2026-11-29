import { ActionIcon, Alert, Anchor, Badge, Button, Center, Group, Loader, Stack, Table, Text, Title } from '@mantine/core'
import { Link } from 'react-router'
import { formatInstant } from '../../shared/format'
import { useConversations, useDeleteConversation } from './useConversations'

const GROUNDING_LABEL: Record<string, string> = {
  STRICT_LIBRARY: 'Strict library',
  LIBRARY_FIRST: 'Library first',
  GENERAL: 'General',
}

const SCOPE_LABEL: Record<string, string> = {
  LIBRARY: 'Entire library',
  COLLECTION: 'Collection',
  SELECTED_BOOKS: 'Selected books',
  BOOK: 'One book',
  SECTION: 'Chapter or section',
}

/** `/conversations`: the conversations, the most recently active first, and the way to start a new one. */
export function ConversationsPage() {
  const list = useConversations()
  const remove = useDeleteConversation()
  const items = list.data ?? []
  return (
    <Stack p="md" maw={1000} data-testid="conversations-page">
      <Group justify="space-between">
        <Title order={2}>Conversations</Title>
        <Button component={Link} to="/conversations/new" data-testid="new-conversation">
          New conversation
        </Button>
      </Group>
      {list.isPending && (
        <Center mih={160}>
          <Loader />
        </Center>
      )}
      {list.isError && <Alert color="red">The conversations could not be loaded.</Alert>}
      {list.isSuccess && items.length === 0 && (
        <Text c="dimmed" data-testid="conversations-empty">
          No conversations yet. Start one to ask about your books.
        </Text>
      )}
      {items.length > 0 && (
        <Table data-testid="conversation-list">
          <Table.Thead>
            <Table.Tr>
              <Table.Th>Conversation</Table.Th>
              <Table.Th>Questions</Table.Th>
              <Table.Th>Grounding</Table.Th>
              <Table.Th>Books</Table.Th>
              <Table.Th>Last active</Table.Th>
              <Table.Th />
            </Table.Tr>
          </Table.Thead>
          <Table.Tbody>
            {items.map((item) => (
              <Table.Tr key={item.id} data-testid="conversation-row">
                <Table.Td>
                  <Anchor component={Link} to={`/conversations/${item.id}`} data-testid="conversation-title">
                    {item.title ?? 'Untitled conversation'}
                  </Anchor>
                </Table.Td>
                <Table.Td data-testid="conversation-questions">{item.questions}</Table.Td>
                <Table.Td>
                  {item.grounding ? <Badge variant="light">{GROUNDING_LABEL[item.grounding] ?? item.grounding}</Badge> : '—'}
                </Table.Td>
                <Table.Td>{item.scopeKind ? (SCOPE_LABEL[item.scopeKind] ?? item.scopeKind) : '—'}</Table.Td>
                <Table.Td>{formatInstant(item.updatedAt)}</Table.Td>
                <Table.Td>
                  <ActionIcon
                    variant="subtle"
                    color="red"
                    aria-label={`Delete ${item.title ?? 'conversation'}`}
                    loading={remove.isPending && remove.variables === item.id}
                    onClick={() => {
                      if (window.confirm('Delete this conversation and its answers?')) remove.mutate(item.id)
                    }}
                  >
                    ✕
                  </ActionIcon>
                </Table.Td>
              </Table.Tr>
            ))}
          </Table.Tbody>
        </Table>
      )}
    </Stack>
  )
}
