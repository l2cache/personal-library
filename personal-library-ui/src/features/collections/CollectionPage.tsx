import {
  Alert,
  Anchor,
  Badge,
  Button,
  Center,
  Drawer,
  Group,
  Loader,
  Modal,
  Stack,
  Text,
  TextInput,
  Title,
} from '@mantine/core'
import { useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { ApiProblem, type Collection } from '../../api/client'
import { CriteriaEditor } from '../library/CriteriaEditor'
import { LibraryGrid } from '../library/LibraryGrid'
import { filterCount } from '../library/criteria'
import { criteriaFromBody, criteriaToBody } from './criteriaBody'
import {
  danglingCount,
  useCollection,
  useCollectionActions,
  useCollectionBooks,
  useCollectionOrder,
} from './useCollections'

function problem(e: unknown, fallback: string) {
  return e instanceof ApiProblem ? e.message : fallback
}

/** The stale references of a smart collection and the one-click way to drop them from its criteria. */
function DanglingNotice({ collection }: { collection: Collection }) {
  const { update } = useCollectionActions()
  const d = collection.dangling
  const count = danglingCount(collection)
  if (count === 0) return null
  const parts = [
    d.tagIds.length > 0 && `${d.tagIds.length} tag${d.tagIds.length > 1 ? 's' : ''}`,
    d.authorIds.length > 0 && `${d.authorIds.length} author${d.authorIds.length > 1 ? 's' : ''}`,
    d.categoryIds.length > 0 && `${d.categoryIds.length} categor${d.categoryIds.length > 1 ? 'ies' : 'y'}`,
  ].filter(Boolean)
  const prune = () => {
    const criteria = criteriaFromBody(collection.criteria)
    update.mutate({
      id: collection.id,
      criteria: criteriaToBody({
        ...criteria,
        tagIds: criteria.tagIds.filter((id) => !d.tagIds.includes(id)),
        authorIds: criteria.authorIds.filter((id) => !d.authorIds.includes(id)),
        categoryIds: criteria.categoryIds.filter((id) => !d.categoryIds.includes(id)),
      }),
    })
  }
  return (
    <Alert color="yellow" title="This collection refers to deleted items" data-testid="collection-dangling">
      <Group justify="space-between" wrap="nowrap">
        <Text size="sm">
          {parts.join(', ')} in its criteria no longer exist and are ignored, so the collection may hold more books than
          you intended.
        </Text>
        <Button size="xs" variant="default" loading={update.isPending} onClick={prune}>
          Remove from criteria
        </Button>
      </Group>
      {update.isError && (
        <Text size="xs" c="red">
          {problem(update.error, 'The criteria could not be changed.')}
        </Text>
      )}
    </Alert>
  )
}

/** The criteria of a smart collection in the filter editor, saved explicitly. */
function CriteriaDrawer({
  collection,
  opened,
  onClose,
}: {
  collection: Collection
  opened: boolean
  onClose: () => void
}) {
  const { update } = useCollectionActions()
  const [draft, setDraft] = useState(() => criteriaFromBody(collection.criteria))
  const [error, setError] = useState<string | null>(null)
  return (
    <Drawer opened={opened} onClose={onClose} title="Criteria of this collection" position="right" size="md">
      <Stack>
        <TextInput
          label="Search text"
          value={draft.text}
          onChange={(e) => setDraft({ ...draft, text: e.currentTarget.value })}
        />
        <CriteriaEditor value={draft} onChange={setDraft} />
        {error && (
          <Text c="red" size="sm">
            {error}
          </Text>
        )}
        <Button
          loading={update.isPending}
          onClick={() =>
            update.mutate(
              { id: collection.id, criteria: criteriaToBody(draft) },
              {
                onSuccess: onClose,
                onError: (e) => setError(problem(e, 'The criteria could not be saved.')),
              },
            )
          }
        >
          Save criteria
        </Button>
      </Stack>
    </Drawer>
  )
}

/** Name, description, rename and delete of a collection. */
function CollectionHeader({ collection }: { collection: Collection }) {
  const { update, remove } = useCollectionActions()
  const navigate = useNavigate()
  const [renaming, setRenaming] = useState(false)
  const [name, setName] = useState(collection.name)
  const [confirming, setConfirming] = useState(false)
  const [error, setError] = useState<string | null>(null)

  return (
    <Stack gap="xs">
      <Group justify="space-between" align="flex-start">
        <Group gap="sm" align="baseline">
          <Title order={2} data-testid="collection-title">
            {collection.name}
          </Title>
          <Badge variant="light" color={collection.kind === 'SMART' ? 'grape' : 'gray'}>
            {collection.kind === 'SMART' ? 'Smart collection' : 'Collection'}
          </Badge>
          <Text c="dimmed" size="sm" data-testid="collection-count">
            {collection.bookCount} {collection.bookCount === 1 ? 'book' : 'books'}
          </Text>
        </Group>
        <Group gap="xs">
          <Button
            size="xs"
            variant="default"
            onClick={() => {
              setName(collection.name)
              setRenaming((r) => !r)
            }}
          >
            Rename
          </Button>
          <Button size="xs" variant="default" color="red" onClick={() => setConfirming(true)}>
            Delete
          </Button>
        </Group>
      </Group>
      {collection.description && <Text size="sm">{collection.description}</Text>}
      {renaming && (
        <Group align="flex-end" gap="xs">
          <TextInput
            label="Collection name"
            value={name}
            error={error}
            onChange={(e) => setName(e.currentTarget.value)}
          />
          <Button
            disabled={!name.trim() || name.trim() === collection.name}
            loading={update.isPending}
            onClick={() =>
              update.mutate(
                { id: collection.id, name: name.trim() },
                {
                  onSuccess: () => setRenaming(false),
                  onError: (e) => setError(problem(e, 'The collection could not be renamed.')),
                },
              )
            }
          >
            Save name
          </Button>
        </Group>
      )}
      <Modal opened={confirming} onClose={() => setConfirming(false)} title={`Delete ${collection.name}?`}>
        <Stack>
          <Text size="sm">
            {collection.kind === 'SMART'
              ? 'The saved search is deleted. No book is deleted.'
              : 'The collection is deleted. The books stay in your library and in your other collections.'}
          </Text>
          <Group justify="flex-end">
            <Button variant="subtle" onClick={() => setConfirming(false)}>
              Cancel
            </Button>
            <Button
              color="red"
              loading={remove.isPending}
              onClick={() =>
                remove.mutate(collection.id, {
                  onSuccess: () => void navigate('/'),
                })
              }
            >
              Delete collection
            </Button>
          </Group>
        </Stack>
      </Modal>
    </Stack>
  )
}

/**
 * `/collections/:collectionId`: a manual collection (the owner's order, with move and remove) or a smart one (the
 * saved criteria, evaluated by the service on every view).
 */
export function CollectionPage() {
  const { collectionId = '' } = useParams()
  const collection = useCollection(collectionId)
  const books = useCollectionBooks(collectionId)
  const order = useCollectionOrder(collectionId)
  const [criteriaOpen, setCriteriaOpen] = useState(false)

  if (collection.isError) {
    return (
      <Alert color="red" title="Collection not found">
        <Anchor component={Link} to="/">
          Back to the library
        </Anchor>
      </Alert>
    )
  }
  if (!collection.data) {
    return (
      <Center mih={240}>
        <Loader />
      </Center>
    )
  }
  const c = collection.data
  const cards = books.data?.pages.flatMap((p) => p.items) ?? []
  const criteriaFilters = filterCount(criteriaFromBody(c.criteria))
  return (
    <Stack data-testid="collection-page">
      <CollectionHeader key={c.id} collection={c} />
      {c.kind === 'SMART' && (
        <>
          <Group gap="sm">
            <Text size="sm" c="dimmed">
              Search: {c.criteria?.text ? `"${c.criteria.text}"` : 'any text'}, {criteriaFilters} filter
              {criteriaFilters === 1 ? '' : 's'}
            </Text>
            <Button size="xs" variant="default" onClick={() => setCriteriaOpen(true)}>
              Edit criteria
            </Button>
          </Group>
          <DanglingNotice collection={c} />
          {criteriaOpen && (
            <CriteriaDrawer key={c.updatedAt} collection={c} opened onClose={() => setCriteriaOpen(false)} />
          )}
        </>
      )}
      {books.isPending && (
        <Center mih={200}>
          <Loader />
        </Center>
      )}
      {books.isError && <Alert color="red">The books could not be loaded.</Alert>}
      {books.isSuccess && cards.length === 0 && (
        <Center mih={200}>
          <Stack align="center" gap={4}>
            <Title order={3}>No books in this collection</Title>
            <Text c="dimmed">
              {c.kind === 'SMART'
                ? 'No book matches the criteria now; books that match later appear here.'
                : 'Add books from the library with the Collections button on a cover or on the book page.'}
            </Text>
          </Stack>
        </Center>
      )}
      {cards.length > 0 && (
        <LibraryGrid
          books={cards}
          extra={
            c.kind === 'MANUAL'
              ? (book, index) => (
                  <Group gap="xs" wrap="nowrap">
                    <Button
                      size="compact-xs"
                      variant="default"
                      disabled={index === 0 || order.move.isPending}
                      aria-label={`Move ${book.title} earlier`}
                      onClick={() =>
                        order.move.mutate({
                          bookId: book.id,
                          position: index - 1,
                        })
                      }
                    >
                      Earlier
                    </Button>
                    <Button
                      size="compact-xs"
                      variant="default"
                      disabled={index === cards.length - 1 || order.move.isPending}
                      aria-label={`Move ${book.title} later`}
                      onClick={() =>
                        order.move.mutate({
                          bookId: book.id,
                          position: index + 1,
                        })
                      }
                    >
                      Later
                    </Button>
                    <Button
                      size="compact-xs"
                      variant="default"
                      color="red"
                      aria-label={`Remove ${book.title} from ${c.name}`}
                      onClick={() => order.remove.mutate(book.id)}
                    >
                      Remove
                    </Button>
                  </Group>
                )
              : undefined
          }
        />
      )}
      {books.hasNextPage && (
        <Center>
          <Button variant="default" onClick={() => books.fetchNextPage()} loading={books.isFetchingNextPage}>
            Load more
          </Button>
        </Center>
      )}
    </Stack>
  )
}
