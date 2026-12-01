import { Button, Loader, NavLink, ScrollArea, Stack, Text, TextInput } from '@mantine/core'
import { useEffect, useRef, useState } from 'react'
import { NavLink as RouterNavLink, useNavigate, useParams } from 'react-router'
import { ApiProblem, type Collection } from '../../api/client'
import { useCollectionActions, useCollections } from './useCollections'

/** Lower case without accents, so "cafe" finds "Café". */
function fold(text: string) {
  return text.normalize('NFD').replace(/\p{M}/gu, '').toLowerCase()
}

function attentionNote(c: Collection) {
  if (c.state === 'NEEDS_ATTENTION') return 'Needs attention: refers to deleted items'
  if (c.state === 'UNREADABLE') return 'Unreadable criteria'
  return undefined
}

function CollectionRow({ collection: c, selected }: { collection: Collection; selected: boolean }) {
  const ref = useRef<HTMLAnchorElement>(null)
  useEffect(() => {
    if (selected) ref.current?.scrollIntoView({ block: 'nearest' })
  }, [selected])
  const note = attentionNote(c)
  return (
    <NavLink
      ref={ref}
      component={RouterNavLink}
      to={`/collections/${c.id}`}
      data-testid="collection-link"
      active={selected}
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
}

/**
 * The list of the collections page: a name filter, "New collection" and a link per collection with its book count
 * (marked when a smart collection needs attention). It scrolls on its own, so any number of collections stays reachable.
 */
export function CollectionList() {
  const collections = useCollections()
  const { create } = useCollectionActions()
  const navigate = useNavigate()
  const { collectionId } = useParams()
  const [filter, setFilter] = useState('')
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

  const all = collections.data ?? []
  const needle = fold(filter.trim())
  const shown = needle ? all.filter((c) => fold(c.name).includes(needle)) : all

  return (
    <Stack gap="xs" h="100%" data-testid="collections-list">
      <TextInput
        size="xs"
        label="Filter collections"
        placeholder="Filter by name"
        value={filter}
        onChange={(e) => setFilter(e.currentTarget.value)}
      />
      <Button size="xs" variant="light" onClick={() => setAdding((a) => !a)}>
        + New collection
      </Button>
      {adding && (
        <TextInput
          size="xs"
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
      {collections.isPending && <Loader size="xs" />}
      {collections.isError && (
        <Text size="xs" c="red">
          The collections could not be loaded.
        </Text>
      )}
      <ScrollArea flex={1} mih={0} type="auto" data-testid="collections-scroll">
        <Stack gap={2} component="nav" aria-label="Collections">
          {shown.map((c) => (
            <CollectionRow key={c.id} collection={c} selected={c.id === collectionId} />
          ))}
        </Stack>
        {collections.isSuccess && all.length === 0 && (
          <Text size="sm" c="dimmed" px="sm">
            No collections yet.
          </Text>
        )}
        {collections.isSuccess && all.length > 0 && shown.length === 0 && (
          <Text size="sm" c="dimmed" px="sm">
            No collection matches the filter.
          </Text>
        )}
      </ScrollArea>
    </Stack>
  )
}
