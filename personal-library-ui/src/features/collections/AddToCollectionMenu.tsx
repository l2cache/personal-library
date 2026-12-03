import { Alert, Button, Checkbox, Group, Popover, Stack, Text, TextInput } from '@mantine/core'
import { useEffect, useRef, useState } from 'react'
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
      onFilter('')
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
        <Text size="sm" c="dimmed" role="status">
          No collections match
        </Text>
      )}
      {collections.data && held.data && shown.length > 0 && (
        <Stack
          gap="xs"
          mah="min(16rem, 45vh)"
          style={{ overflowY: 'auto' }}
          role="group"
          aria-label="Collections"
          data-testid="collection-choices"
        >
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
  const button = useRef<HTMLButtonElement>(null)
  const change = (open: boolean) => {
    setOpened(open)
    setFilter('')
  }
  // Escape works wherever the focus is (also while loading, with no collections, or after a click on the padding of
  // the dropdown): the first Escape clears a filter, the next closes the dropdown and returns the focus to the button.
  useEffect(() => {
    if (!opened) return
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return
      if (filter) {
        setFilter('')
      } else {
        change(false)
        button.current?.focus()
      }
    }
    document.addEventListener('keydown', onKey)
    return () => document.removeEventListener('keydown', onKey)
  }, [opened, filter])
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
          ref={button}
          size="compact-xs"
          variant="default"
          aria-label={`Add ${title} to collections`}
          aria-expanded={opened}
          onClick={() => change(!opened)}
        >
          Collections
        </Button>
      </Popover.Target>
      <Popover.Dropdown>
        {opened && <CollectionChoices bookId={bookId} filter={filter} onFilter={setFilter} />}
      </Popover.Dropdown>
    </Popover>
  )
}
