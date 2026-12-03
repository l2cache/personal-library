import { Alert, Button, Checkbox, Group, Popover, Stack, Text, TextInput } from '@mantine/core'
import { useState } from 'react'
import { ApiProblem } from '../../api/client'
import { useBookCollections, useCollectionActions, useCollections, useMembershipActions } from './useCollections'

/** Lower case without accents, so that "cafe" finds "Café". */
function plain(text: string) {
  return text.normalize('NFD').replace(/\p{M}/gu, '').toLowerCase()
}

function CollectionChoices({
  bookId,
  filter,
  onFilter,
}: {
  bookId: string
  filter: string
  onFilter: (text: string) => void
}) {
  const collections = useCollections('MANUAL')
  const held = useBookCollections(bookId)
  const { add, remove } = useMembershipActions(bookId)
  const { create } = useCollectionActions()
  const [name, setName] = useState('')
  const [error, setError] = useState<string | null>(null)

  const fail = (e: unknown) => setError(e instanceof ApiProblem ? e.message : 'The change could not be saved.')
  const inIds = new Set((held.data ?? []).map((c) => c.id))
  // The collections that held the book when the list was first shown go first; ticking does not re-sort, so a
  // checkbox never moves away under the cursor.
  const [heldAtOpen, setHeldAtOpen] = useState<Set<string> | null>(null)
  if (heldAtOpen === null && collections.data && held.data) setHeldAtOpen(new Set(held.data.map((c) => c.id)))
  const first = heldAtOpen ?? inIds
  const ordered = [...(collections.data ?? [])].sort((a, b) => Number(first.has(b.id)) - Number(first.has(a.id)))
  const needle = plain(filter.trim())
  const shown = ordered.filter((c) => plain(c.name).includes(needle))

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
      {collections.data && held.data && collections.data.length > 0 && (
        <TextInput
          size="xs"
          placeholder="Filter collections"
          aria-label="Filter collections"
          data-autofocus
          autoFocus
          value={filter}
          onChange={(e) => onFilter(e.currentTarget.value)}
        />
      )}
      {collections.data && held.data && collections.data.length === 0 && (
        <Text size="sm" c="dimmed">
          No collections yet.
        </Text>
      )}
      {collections.data && held.data && collections.data.length > 0 && shown.length === 0 && (
        <Text size="sm" c="dimmed">
          No collections match
        </Text>
      )}
      {collections.data && held.data && shown.length > 0 && (
        <Stack gap="xs" mah="min(16rem, 45vh)" style={{ overflowY: 'auto' }} data-testid="collection-choices">
          {shown.map((c) => (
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
        </Stack>
      )}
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
  const [filter, setFilter] = useState('')
  const change = (open: boolean) => {
    setOpened(open)
    setFilter('')
  }
  return (
    <Popover
      opened={opened}
      onChange={change}
      closeOnEscape={false}
      position="bottom-start" 
      width={260}
      withArrow
      shadow="md"
    >
      <Popover.Target>
        <Button
          size="compact-xs"
          variant="default"
          aria-label={`Add ${title} to collections`}
          aria-expanded={opened}
          onClick={() => change(!opened)}
        >
          Collections
        </Button>
      </Popover.Target>
      <Popover.Dropdown
        onKeyDownCapture={(e) => {
          if (e.key !== 'Escape') return
          // The first Escape clears the filter, the second closes the dropdown.
          if (filter) {
            e.stopPropagation()
            setFilter('')
          } else {
            change(false)
          }
        }}
      >
        {opened && <CollectionChoices bookId={bookId} filter={filter} onFilter={setFilter} />}
      </Popover.Dropdown>
    </Popover>
  )
}
