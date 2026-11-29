import {
  ActionIcon,
  Alert,
  Anchor,
  Badge,
  Button,
  Center,
  Group,
  Loader,
  Select,
  Stack,
  Table,
  Text,
  TextInput,
  Title,
} from '@mantine/core'
import { useDebouncedValue } from '@mantine/hooks'
import { useState } from 'react'
import { Link } from 'react-router'
import type { ConversationListItem, ConversationOrder } from '../../api/client'
import { formatInstant } from '../../shared/format'
import { problemText } from './problemText'
import { useConversations, useDeleteConversation, useRenameConversation } from './useConversations'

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

const ORDER_LABEL: Record<ConversationOrder, string> = {
  RECENT: 'Last used first',
  CREATED: 'Newest first',
  TITLE: 'Title, A to Z',
}

/**
 * `/conversations`: the conversations, searched by the text of their titles, questions and answers (every branch),
 * ordered by last use, creation or title, each one reopened by its title, renamed or deleted; and the way to start a new one.
 */
export function ConversationsPage() {
  const [search, setSearch] = useState('')
  const [order, setOrder] = useState<ConversationOrder>('RECENT')
  const [q] = useDebouncedValue(search, 250)
  const list = useConversations({ q, order })
  const remove = useDeleteConversation()
  const items = list.data?.items ?? []
  const searching = q.trim().length > 0
  return (
    <Stack p="md" maw={1000} data-testid="conversations-page">
      <Group justify="space-between">
        <Title order={2}>Conversations</Title>
        <Button component={Link} to="/conversations/new" data-testid="new-conversation">
          New conversation
        </Button>
      </Group>
      <Group align="flex-end">
        <TextInput
          label="Search"
          placeholder="Words in a title, a question or an answer"
          value={search}
          onChange={(event) => setSearch(event.currentTarget.value)}
          style={{ flex: 1 }}
          data-testid="conversation-search"
        />
        <Select
          label="Order"
          data={Object.entries(ORDER_LABEL).map(([value, label]) => ({
            value,
            label,
          }))}
          value={order}
          onChange={(value) => setOrder((value as ConversationOrder | null) ?? 'RECENT')}
          allowDeselect={false}
          data-testid="conversation-order"
        />
      </Group>
      {list.isPending && (
        <Center mih={160}>
          <Loader />
        </Center>
      )}
      {list.isError && <Alert color="red">The conversations could not be loaded.</Alert>}
      {remove.isError && (
        <Alert color="red" withCloseButton onClose={() => remove.reset()} data-testid="conversation-delete-problem">
          {problemText('The conversation could not be deleted', remove.error)}
        </Alert>
      )}
      {list.isSuccess && items.length === 0 && (
        <Text c="dimmed" data-testid="conversations-empty">
          {searching ? 'No conversation has that text.' : 'No conversations yet. Start one to ask about your books.'}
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
              <ConversationRow
                key={item.id}
                item={item}
                searching={searching}
                onDelete={() => remove.mutate(item.id)}
                deleting={remove.isPending && remove.variables === item.id}
              />
            ))}
          </Table.Tbody>
        </Table>
      )}
      {list.data?.more && (
        <Text size="sm" c="dimmed" data-testid="conversations-more">
          Only the first {items.length} conversations are shown. Search, or order them differently, to find the others.
        </Text>
      )}
    </Stack>
  )
}

function ConversationRow({
  item,
  searching,
  onDelete,
  deleting,
}: {
  item: ConversationListItem
  searching: boolean
  onDelete: () => void
  deleting: boolean
}) {
  const rename = useRenameConversation()
  const [editing, setEditing] = useState(false)
  const [draft, setDraft] = useState('')
  const detail = searching && item.snippet ? item.snippet : item.lastQuestion
  return (
    <Table.Tr data-testid="conversation-row">
      <Table.Td>
        {editing ? (
          <form
            onSubmit={(event) => {
              event.preventDefault()
              if (draft.trim())
                rename.mutate({ id: item.id, title: draft.trim() }, { onSuccess: () => setEditing(false) })
            }}
          >
            <Group gap="xs" wrap="nowrap">
              <TextInput
                aria-label="Conversation title"
                value={draft}
                onChange={(event) => setDraft(event.currentTarget.value)}
                maxLength={200}
                autoFocus
                data-testid="rename-input"
              />
              <Button
                type="submit"
                size="compact-sm"
                disabled={!draft.trim()}
                loading={rename.isPending}
                data-testid="rename-save"
              >
                Save
              </Button>
              <Button size="compact-sm" variant="subtle" onClick={() => setEditing(false)}>
                Cancel
              </Button>
            </Group>
            {rename.isError && (
              <Text c="red" size="xs" data-testid="rename-problem">
                {problemText('The title could not be saved', rename.error)}
              </Text>
            )}
          </form>
        ) : (
          <Stack gap={0}>
            <Anchor component={Link} to={`/conversations/${item.id}`} data-testid="conversation-title">
              {item.title ?? 'Untitled conversation'}
            </Anchor>
            {detail && (
              <Text
                size="xs"
                c="dimmed"
                lineClamp={2}
                data-testid={searching && item.snippet ? 'conversation-snippet' : 'conversation-last-question'}
              >
                {detail}
              </Text>
            )}
          </Stack>
        )}
      </Table.Td>
      <Table.Td data-testid="conversation-questions">{item.questions}</Table.Td>
      <Table.Td>
        {item.grounding ? <Badge variant="light">{GROUNDING_LABEL[item.grounding] ?? item.grounding}</Badge> : '—'}
      </Table.Td>
      <Table.Td>{item.scopeKind ? (SCOPE_LABEL[item.scopeKind] ?? item.scopeKind) : '—'}</Table.Td>
      <Table.Td>{formatInstant(item.updatedAt)}</Table.Td>
      <Table.Td>
        <Group gap={2} wrap="nowrap">
          <ActionIcon
            variant="subtle"
            aria-label={`Rename ${item.title ?? 'conversation'}`}
            onClick={() => {
              setDraft(item.title ?? '')
              setEditing(true)
            }}
            data-testid="rename-conversation"
          >
            ✎
          </ActionIcon>
          <ActionIcon
            variant="subtle"
            color="red"
            aria-label={`Delete ${item.title ?? 'conversation'}`}
            loading={deleting}
            onClick={() => {
              if (
                window.confirm(
                  'Delete this conversation and its answers? The links to the passages its answers cited stop working too: a citation link lives as long as its conversation.',
                )
              )
                onDelete()
            }}
          >
            ✕
          </ActionIcon>
        </Group>
      </Table.Td>
    </Table.Tr>
  )
}
