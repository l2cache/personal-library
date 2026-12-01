import {
  Alert,
  Anchor,
  Badge,
  Button,
  Center,
  Code,
  Drawer,
  Group,
  Loader,
  Modal,
  Select,
  Stack,
  Text,
  TextInput,
  Title,
} from '@mantine/core'
import { useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { ApiProblem, type Collection } from '../../api/client'
import { AuthorSelect, TagSelect } from '../library/AsyncMultiSelect'
import { CriteriaEditor } from '../library/CriteriaEditor'
import { LibraryGrid } from '../library/LibraryGrid'
import { emptyCriteria, filterCount, isEmptyCriteria, type Criteria } from '../library/criteria'
import { categoryOptions } from '../organization/BookCategories'
import { useCategories } from '../organization/useOrganization'
import { criteriaFromBody, criteriaToBody } from './criteriaBody'
import { useCollection, useCollectionActions, useCollectionBooks, useCollectionOrder } from './useCollections'

function problem(e: unknown, fallback: string) {
  return e instanceof ApiProblem ? e.message : fallback
}

type Kind = 'tag' | 'author' | 'category'

interface Reference {
  kind: Kind
  id: string
}

/** What the owner decided for one deleted reference: use another one, or drop the criterion. */
type Choice = { action: 'replace'; id: string } | { action: 'remove' }

const KIND_LABEL: Record<Kind, string> = { tag: 'tag', author: 'author', category: 'category' }

function danglingReferences(collection: Collection): Reference[] {
  const d = collection.dangling
  return [
    ...d.tagIds.map((id) => ({ kind: 'tag' as const, id })),
    ...d.authorIds.map((id) => ({ kind: 'author' as const, id })),
    ...d.categoryIds.map((id) => ({ kind: 'category' as const, id })),
  ]
}

/** The criteria without the deleted references (what the editor starts from when repairing by hand). */
function withoutDangling(collection: Collection): Criteria {
  const criteria = criteriaFromBody(collection.criteria)
  const d = collection.dangling
  return {
    ...criteria,
    tagIds: criteria.tagIds.filter((id) => !d.tagIds.includes(id)),
    authorIds: criteria.authorIds.filter((id) => !d.authorIds.includes(id)),
    categoryIds: criteria.categoryIds.filter((id) => !d.categoryIds.includes(id)),
  }
}

/** The criteria after the owner's decisions: each deleted reference replaced by the chosen one, or dropped. */
function repaired(collection: Collection, choices: Record<string, Choice | undefined>): Criteria {
  const criteria = withoutDangling(collection)
  const add = (list: string[], id: string) => (list.includes(id) ? list : [...list, id])
  for (const ref of danglingReferences(collection)) {
    const choice = choices[`${ref.kind}:${ref.id}`]
    if (choice?.action !== 'replace') continue
    if (ref.kind === 'tag') criteria.tagIds = add(criteria.tagIds, choice.id)
    if (ref.kind === 'author') criteria.authorIds = add(criteria.authorIds, choice.id)
    if (ref.kind === 'category') criteria.categoryIds = add(criteria.categoryIds, choice.id)
  }
  return criteria
}

function ReplacementPicker({ kind, onPick }: { kind: Kind; onPick: (id: string | undefined) => void }) {
  const categories = useCategories()
  const [picked, setPicked] = useState<string[]>([])
  if (kind === 'category') {
    return (
      <Select
        label="Replace with category"
        placeholder="Choose a category"
        searchable
        clearable
        data={categoryOptions(categories.data ?? [])}
        value={picked[0] ?? null}
        onChange={(id) => {
          setPicked(id ? [id] : [])
          onPick(id ?? undefined)
        }}
      />
    )
  }
  const change = (ids: string[]) => {
    // a replacement is one item: the last one chosen
    const last = ids.at(-1)
    setPicked(last ? [last] : [])
    onPick(last)
  }
  return kind === 'tag' ? (
    <TagSelect value={picked} onChange={change} />
  ) : (
    <AuthorSelect value={picked} onChange={change} />
  )
}

/**
 * A smart collection that refers to deleted tags, authors or categories holds no books until it is repaired. Each
 * deleted reference gets a decision (replace it, or remove the criterion) and all decisions are applied together,
 * because the service refuses criteria that still name something that does not exist. When removing every deleted
 * criterion would leave nothing to filter by, the panel says so and offers to delete the collection or edit the
 * criteria instead.
 */
function RepairPanel({
  collection,
  onDelete,
  onEditCriteria,
}: {
  collection: Collection
  onDelete: () => void
  onEditCriteria: () => void
}) {
  const { update } = useCollectionActions()
  const [choices, setChoices] = useState<Record<string, Choice | undefined>>({})
  const [error, setError] = useState<string | null>(null)
  const references = danglingReferences(collection)
  const decided = references.every((ref) => choices[`${ref.kind}:${ref.id}`] !== undefined)
  const result = repaired(collection, choices)
  const nothingLeft = decided && isEmptyCriteria(result)

  const decide = (ref: Reference, choice: Choice | undefined) =>
    setChoices((current) => ({ ...current, [`${ref.kind}:${ref.id}`]: choice }))

  return (
    <Alert
      color="yellow"
      title="This collection needs attention: it refers to deleted items"
      data-testid="collection-dangling"
    >
      <Stack gap="sm">
        <Text size="sm">
          {references.length === 1
            ? 'A criterion of this collection'
            : `${references.length} criteria of this collection`}{' '}
          no longer exist, so the collection holds no books until you repair it. Choose what to do with each.
        </Text>
        {references.map((ref) => {
          const choice = choices[`${ref.kind}:${ref.id}`]
          return (
            <Stack key={`${ref.kind}:${ref.id}`} gap={4} data-testid="dangling-reference">
              <Group justify="space-between">
                <Text size="sm" fw={600}>
                  Deleted {KIND_LABEL[ref.kind]}{' '}
                  <Text span size="xs" c="dimmed">
                    {ref.id}
                  </Text>
                </Text>
                <Button
                  size="compact-xs"
                  variant={choice?.action === 'remove' ? 'filled' : 'default'}
                  aria-pressed={choice?.action === 'remove'}
                  onClick={() => decide(ref, choice?.action === 'remove' ? undefined : { action: 'remove' })}
                >
                  Remove this criterion
                </Button>
              </Group>
              <ReplacementPicker
                kind={ref.kind}
                onPick={(id) => decide(ref, id ? { action: 'replace', id } : undefined)}
              />
            </Stack>
          )
        })}
        {nothingLeft ? (
          <Stack gap="xs" data-testid="repair-empty">
            <Text size="sm">
              Without these criteria nothing would be left to filter by, and a smart collection needs at least one.
              Delete the collection, or edit its criteria.
            </Text>
            <Group>
              <Button size="xs" color="red" variant="default" onClick={onDelete}>
                Delete the collection
              </Button>
              <Button size="xs" variant="default" onClick={onEditCriteria}>
                Edit criteria
              </Button>
            </Group>
          </Stack>
        ) : (
          <Group>
            <Button
              size="xs"
              disabled={!decided}
              loading={update.isPending}
              onClick={() => {
                setError(null)
                update.mutate(
                  { id: collection.id, version: collection.version, criteria: criteriaToBody(result) },
                  { onError: (e) => setError(problem(e, 'The criteria could not be changed.')) },
                )
              }}
            >
              Apply repair
            </Button>
            <Button size="xs" variant="default" onClick={onEditCriteria}>
              Edit criteria
            </Button>
          </Group>
        )}
        {error && (
          <Text size="xs" c="red">
            {error}
          </Text>
        )}
      </Stack>
    </Alert>
  )
}

/** A smart collection whose stored criteria this version cannot read: shown as stored, replaceable, never lost. */
function UnreadablePanel({ collection, onEditCriteria }: { collection: Collection; onEditCriteria: () => void }) {
  return (
    <Alert color="red" title="The criteria of this collection cannot be read" data-testid="collection-unreadable">
      <Stack gap="xs">
        <Text size="sm">
          {collection.problem ?? 'The stored criteria are not readable.'} The collection holds no books until you
          replace its criteria; the stored text is kept until then.
        </Text>
        <Code block data-testid="collection-raw-criteria">
          {collection.rawCriteria}
        </Code>
        <Group>
          <Button size="xs" variant="default" onClick={onEditCriteria}>
            Replace criteria
          </Button>
        </Group>
      </Stack>
    </Alert>
  )
}

/** The criteria of a smart collection in the filter editor, saved explicitly. */
function CriteriaDrawer({
  collection,
  initial,
  onClose,
}: {
  collection: Collection
  initial: Criteria
  onClose: () => void
}) {
  const { update } = useCollectionActions()
  const [draft, setDraft] = useState(initial)
  const [error, setError] = useState<string | null>(null)
  return (
    <Drawer opened onClose={onClose} title="Criteria of this collection" position="right" size="md">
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
          disabled={isEmptyCriteria(draft)}
          onClick={() =>
            update.mutate(
              { id: collection.id, version: collection.version, criteria: criteriaToBody(draft) },
              { onSuccess: onClose, onError: (e) => setError(problem(e, 'The criteria could not be saved.')) },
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
function CollectionHeader({
  collection,
  confirming,
  setConfirming,
}: {
  collection: Collection
  confirming: boolean
  setConfirming: (open: boolean) => void
}) {
  const { update, remove } = useCollectionActions()
  const navigate = useNavigate()
  const [renaming, setRenaming] = useState(false)
  const [name, setName] = useState(collection.name)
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
                { id: collection.id, version: collection.version, name: name.trim() },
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
              onClick={() => remove.mutate(collection.id, { onSuccess: () => void navigate('/collections') })}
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
 * saved criteria, evaluated by the service on every view). A smart collection that needs attention or is unreadable
 * shows no books and offers its repair.
 */
export function CollectionPage() {
  const { collectionId = '' } = useParams()
  const collection = useCollection(collectionId)
  const books = useCollectionBooks(collectionId)
  const order = useCollectionOrder(collectionId)
  const [criteriaOpen, setCriteriaOpen] = useState(false)
  const [confirming, setConfirming] = useState(false)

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
  const holdsBooks = c.state === 'OK'
  return (
    <Stack data-testid="collection-page">
      <CollectionHeader key={c.id} collection={c} confirming={confirming} setConfirming={setConfirming} />
      {c.kind === 'SMART' && (
        <>
          {c.state === 'OK' && (
            <Group gap="sm">
              <Text size="sm" c="dimmed">
                Search: {c.criteria?.text ? `"${c.criteria.text}"` : 'any text'}, {criteriaFilters} filter
                {criteriaFilters === 1 ? '' : 's'}
              </Text>
              <Button size="xs" variant="default" onClick={() => setCriteriaOpen(true)}>
                Edit criteria
              </Button>
            </Group>
          )}
          {c.state === 'NEEDS_ATTENTION' && (
            <RepairPanel
              key={c.updatedAt}
              collection={c}
              onDelete={() => setConfirming(true)}
              onEditCriteria={() => setCriteriaOpen(true)}
            />
          )}
          {c.state === 'UNREADABLE' && <UnreadablePanel collection={c} onEditCriteria={() => setCriteriaOpen(true)} />}
          {criteriaOpen && (
            <CriteriaDrawer
              key={c.updatedAt}
              collection={c}
              initial={c.state === 'UNREADABLE' ? emptyCriteria : withoutDangling(c)}
              onClose={() => setCriteriaOpen(false)}
            />
          )}
        </>
      )}
      {holdsBooks && books.isPending && (
        <Center mih={200}>
          <Loader />
        </Center>
      )}
      {books.isError && <Alert color="red">The books could not be loaded.</Alert>}
      {holdsBooks && books.isSuccess && cards.length === 0 && (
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
      {holdsBooks && cards.length > 0 && (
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
                      onClick={() => order.move.mutate({ bookId: book.id, position: index - 1 })}
                    >
                      Earlier
                    </Button>
                    <Button
                      size="compact-xs"
                      variant="default"
                      disabled={index === cards.length - 1 || order.move.isPending}
                      aria-label={`Move ${book.title} later`}
                      onClick={() => order.move.mutate({ bookId: book.id, position: index + 1 })}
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
      {holdsBooks && books.hasNextPage && (
        <Center>
          <Button variant="default" onClick={() => books.fetchNextPage()} loading={books.isFetchingNextPage}>
            Load more
          </Button>
        </Center>
      )}
    </Stack>
  )
}
