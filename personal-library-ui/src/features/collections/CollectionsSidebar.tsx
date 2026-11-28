import { ActionIcon, Group, NavLink, Stack, Text, TextInput } from '@mantine/core'
import { useState } from 'react'
import { NavLink as RouterNavLink, useNavigate } from 'react-router'
import { ApiProblem } from '../../api/client'
import { useCollectionActions, useCollections } from './useCollections'

/**
 * The collections in the sidebar: a link with the book count each (marked when a smart collection needs attention) and "New collection".
 */
export function CollectionsSidebar() {
  const collections = useCollections()
  const { create } = useCollectionActions()
  const navigate = useNavigate()
  const [adding, setAdding] = useState(false)
  const [name, setName] = useState('')
  const [error, setError] = useState<string | null>(null)

  const submit = () => {
    setError(null)
    create.mutate(
      { name: name.trim(), kind: 'MANUAL' },
      {
        onSuccess: (created) => {
          setName('')
          setAdding(false)
          void navigate(`/collections/${created.id}`)
        },
        onError: (e) => setError(e instanceof ApiProblem ? e.message : 'The collection could not be created.'),
      },
    )
  }

  return (
    <Stack gap={2} component="section" aria-label="Collections" data-testid="collections-sidebar">
      <Group justify="space-between" mt="sm" px="sm">
        <Text size="xs" fw={700} tt="uppercase" c="dimmed">
          Collections
        </Text>
        <ActionIcon size="sm" variant="subtle" aria-label="New collection" onClick={() => setAdding((a) => !a)}>
          +
        </ActionIcon>
      </Group>
      {adding && (
        <TextInput
          size="xs"
          px="sm"
          aria-label="Collection name"
          placeholder="Collection name"
          data-autofocus
          value={name}
          error={error}
          onChange={(e) => setName(e.currentTarget.value)}
          onKeyDown={(e) => {
            if (e.key === 'Enter' && name.trim()) submit()
            if (e.key === 'Escape') setAdding(false)
          }}
        />
      )}
      {collections.data?.map((c) => {
        const note =
          c.state === 'NEEDS_ATTENTION'
            ? 'Needs attention: refers to deleted items'
            : c.state === 'UNREADABLE'
              ? 'Unreadable criteria'
              : undefined
        return (
          <NavLink
            key={c.id}
            component={RouterNavLink}
            to={`/collections/${c.id}`}
            data-testid="collection-link"
            label={c.name}
            description={c.kind === 'SMART' ? 'Smart' : undefined}
            rightSection={
              <Text size="xs" c={note ? 'orange' : 'dimmed'} title={note}>
                {note ? '! ' : ''}
                {c.bookCount}
              </Text>
            }
          />
        )
      })}
      {collections.isSuccess && collections.data.length === 0 && !adding && (
        <Text size="xs" c="dimmed" px="sm">
          No collections yet.
        </Text>
      )}
    </Stack>
  )
}
