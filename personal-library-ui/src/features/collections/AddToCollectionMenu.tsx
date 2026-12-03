import { Alert, Button, Checkbox, Group, Popover, Stack, Text, TextInput } from '@mantine/core'
import { useState } from 'react'
import { ApiProblem } from '../../api/client'
import { useBookCollections, useCollectionActions, useCollections, useMembershipActions } from './useCollections'

function CollectionChoices({ bookId }: { bookId: string }) {
  const collections = useCollections('MANUAL')
  const held = useBookCollections(bookId)
  const { add, remove } = useMembershipActions(bookId)
  const { create } = useCollectionActions()
  const [name, setName] = useState('')
  const [error, setError] = useState<string | null>(null)

  const fail = (e: unknown) => setError(e instanceof ApiProblem ? e.message : 'The change could not be saved.')
  const inIds = new Set((held.data ?? []).map((c) => c.id))

  const createAndAdd = async () => {
    setError(null)
    try {
      const created = await create.mutateAsync({
        name: name.trim(),
        kind: 'MANUAL',
      })
      await add.mutateAsync(created.id)
      setName('')
    } catch (e) {
      fail(e)
    }
  }

  return (
    <Stack gap="xs" data-testid="add-to-collection">
      {(collections.isPending || held.isPending) && <Text size="sm">Loading…</Text>}
      {(collections.isError || held.isError) && <Alert color="red">Collections could not be loaded.</Alert>}
      {collections.data && held.data && collections.data.length === 0 && (
        <Text size="sm" c="dimmed">
          No collections yet.
        </Text>
      )}
      {collections.data &&
        held.data &&
        collections.data.map((c) => (
          <Checkbox
            key={c.id}
            label={c.name}
            checked={inIds.has(c.id)}
            disabled={add.isPending || remove.isPending}
            onChange={(event) => {
              setError(null)
              const mutation = event.currentTarget.checked ? add : remove
              mutation.mutate(c.id, { onError: fail })
            }}
          />
        ))}
      <Group gap="xs" wrap="nowrap" align="flex-end">
        <TextInput
          size="xs"
          style={{ flex: 1 }}
          label="New collection"
          value={name}
          onChange={(e) => setName(e.currentTarget.value)}
          onKeyDown={(e) => {
            if (e.key === 'Enter' && name.trim()) void createAndAdd()
          }}
        />
        <Button size="xs" disabled={!name.trim()} loading={create.isPending} onClick={() => void createAndAdd()}>
          Create and add
        </Button>
      </Group>
      {error && (
        <Text size="xs" c="red" data-testid="collection-error">
          {error}
        </Text>
      )}
    </Stack>
  )
}

/**
 * A button that opens a list of the manual collections with a checkbox each: ticking puts the book in, unticking takes
 * it out, at once (one call per change). A new collection can be created from the menu. Smart collections are not
 * listed; their books are decided by their criteria.
 */
export function AddToCollectionMenu({ bookId, title }: { bookId: string; title: string }) {
  const [opened, setOpened] = useState(false)
  return (
    <Popover opened={opened} onChange={setOpened} position="bottom-start" width={260} withArrow shadow="md">
      <Popover.Target>
        <Button
          size="compact-xs"
          variant="default"
          aria-label={`Add ${title} to collections`}
          aria-expanded={opened}
          onClick={() => setOpened((o) => !o)}
        >
          Collections
        </Button>
      </Popover.Target>
      <Popover.Dropdown mah="min(24rem, 70vh)" style={{ overflowY: 'auto' }}>
        {opened && <CollectionChoices bookId={bookId} />}
      </Popover.Dropdown>
    </Popover>
  )
}
