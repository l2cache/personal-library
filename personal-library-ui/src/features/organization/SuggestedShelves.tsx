import { Alert, Anchor, Badge, Button, Checkbox, Group, Paper, Select, Stack, Text, TextInput, Title } from '@mantine/core'
import { useState } from 'react'
import { Link } from 'react-router'
import type { SuggestedShelf } from '../../api/client'
import { categoryOptions } from './BookCategories'
import {
  SHELF_BOOKS_MAX,
  useCategories,
  useShelfActions,
  useShelfBooks,
  useSuggestedShelves,
} from './useOrganization'

function label(shelf: SuggestedShelf): string {
  return shelf.parentName ? `${shelf.parentName} / ${shelf.name}` : shelf.name
}

type Mode = 'none' | 'rename' | 'merge'

/** Books loaded each time "Show all" or "Show more" is used. */
const BOOKS_PAGE = 200

/** One proposed shelf with its books and the actions that apply to all of them. */
function ShelfRow({
  shelf,
  selected,
  onSelect,
}: {
  shelf: SuggestedShelf
  selected: boolean
  onSelect: (on: boolean) => void
}) {
  const actions = useShelfActions()
  const tree = useCategories()
  const [mode, setMode] = useState<Mode>('none')
  const [allBooks, setAllBooks] = useState(false)
  const [bookLimit, setBookLimit] = useState(BOOKS_PAGE)
  const [parentName, setParentName] = useState(shelf.parentName ?? '')
  const [name, setName] = useState(shelf.name)
  const [categoryId, setCategoryId] = useState<string | null>(null)
  const books = useShelfBooks(shelf.path, bookLimit, allBooks)
  const busy = actions.accept.isPending || actions.dismiss.isPending || actions.never.isPending
  const error = actions.accept.error ?? actions.dismiss.error ?? actions.never.error
  const stopped = [actions.accept.data, actions.dismiss.data, actions.never.data]
    .flatMap((d) => d?.results ?? [])
    .find((r) => r.error)
  const title = label(shelf)
  const hidden = shelf.bookCount - shelf.sampleTitles.length

  return (
    <Paper withBorder p="sm" data-testid="suggested-shelf" data-path={shelf.path}>
      <Stack gap="xs">
        <Group justify="space-between" wrap="nowrap" align="flex-start">
          <Group gap="xs" wrap="nowrap">
            <Checkbox
              aria-label={`Select shelf ${title}`}
              checked={selected}
              onChange={(e) => onSelect(e.currentTarget.checked)}
            />
            <Text fw={600} data-testid="shelf-name">
              {title}
            </Text>
            <Badge variant="light" data-testid="shelf-count">
              {shelf.bookCount} {shelf.bookCount === 1 ? 'book' : 'books'}
            </Badge>
            {shelf.existingCategoryId && (
              <Badge variant="outline" color="teal" title="A category with this name exists; accepting puts the books in it">
                already a category
              </Badge>
            )}
          </Group>
        </Group>
        <Text size="sm" c="dimmed" data-testid="shelf-titles">
          {allBooks && books.data ? books.data.items.map((b) => b.title).join(' · ') : shelf.sampleTitles.join(' · ')}
          {!allBooks && hidden > 0 ? ` · and ${hidden} more` : ''}
        </Text>
        {books.isError && <Alert color="red">The books could not be loaded.</Alert>}
        {hidden > 0 && (
          <Group gap="sm">
            <Anchor
              component="button"
              type="button"
              size="xs"
              onClick={() => {
                setAllBooks((v) => !v)
                setBookLimit(BOOKS_PAGE)
              }}
            >
              {allBooks ? 'Show fewer books' : `Show all ${shelf.bookCount} books`}
            </Anchor>
            {allBooks && books.data && books.data.items.length < books.data.total && (
              bookLimit >= SHELF_BOOKS_MAX ? (
                <Text size="xs" c="dimmed">
                  first {books.data.items.length} of {books.data.total} shown
                </Text>
              ) : (
                <Anchor
                  component="button"
                  type="button"
                  size="xs"
                  onClick={() => setBookLimit((n) => Math.min(n + BOOKS_PAGE, SHELF_BOOKS_MAX))}
                >
                  Show more ({books.data.items.length} of {books.data.total} shown)
                </Anchor>
              )
            )}
          </Group>
        )}
        <Group gap="xs">
          <Button
            size="compact-sm"
            disabled={busy}
            aria-label={`Accept shelf ${title}`}
            onClick={() => actions.accept.mutate({ paths: [shelf.path] })}
          >
            Accept for all books
          </Button>
          <Button
            size="compact-sm"
            variant="light"
            disabled={busy}
            aria-label={`Rename shelf ${title}`}
            onClick={() => setMode(mode === 'rename' ? 'none' : 'rename')}
          >
            Rename and accept
          </Button>
          <Button
            size="compact-sm"
            variant="light"
            disabled={busy}
            aria-label={`Accept shelf ${title} into an existing category`}
            onClick={() => setMode(mode === 'merge' ? 'none' : 'merge')}
          >
            Accept into existing
          </Button>
          <Button
            size="compact-sm"
            variant="subtle"
            color="gray"
            disabled={busy}
            aria-label={`Dismiss shelf ${title}`}
            onClick={() => actions.dismiss.mutate([shelf.path])}
          >
            Dismiss
          </Button>
          <Button
            size="compact-sm"
            variant="subtle"
            color="red"
            disabled={busy}
            aria-label={`Never suggest shelf ${title}`}
            title="Hide this shelf for every book, now and later"
            onClick={() => actions.never.mutate([shelf.path])}
          >
            Never suggest
          </Button>
        </Group>
        {mode === 'rename' && (
          <Group gap="xs" align="flex-end" data-testid="shelf-rename">
            <TextInput
              label="Category"
              description="Top level; leave empty to accept as a top-level category"
              value={parentName}
              onChange={(e) => setParentName(e.currentTarget.value)}
            />
            <TextInput label="Subcategory" value={name} onChange={(e) => setName(e.currentTarget.value)} />
            <Button
              disabled={busy || name.trim() === ''}
              aria-label={`Accept shelf ${title} under the new name`}
              onClick={() =>
                actions.accept.mutate(
                  {
                    paths: [shelf.path],
                    target: parentName.trim() ? { parentName: parentName.trim(), name: name.trim() } : { name: name.trim() },
                  },
                  { onSuccess: () => setMode('none') },
                )
              }
            >
              Accept as renamed
            </Button>
          </Group>
        )}
        {mode === 'merge' && (
          <Group gap="xs" align="flex-end" data-testid="shelf-merge">
            <Select
              label="Existing category"
              placeholder="Choose a category or subcategory"
              searchable
              data={categoryOptions(tree.data ?? [])}
              value={categoryId}
              onChange={setCategoryId}
            />
            <Button
              disabled={busy || !categoryId}
              aria-label={`Accept shelf ${title} into the chosen category`}
              onClick={() =>
                categoryId &&
                actions.accept.mutate({ paths: [shelf.path], target: { categoryId } }, { onSuccess: () => setMode('none') })
              }
            >
              Accept into it
            </Button>
          </Group>
        )}
        {error && <Alert color="red">{error.message}</Alert>}
        {stopped && <Alert color="orange">{stopped.error}</Alert>}
      </Stack>
    </Paper>
  )
}

/**
 * `/categories/suggestions`: the shelves the model proposed, grouped by path, largest first. Every action applies to
 * all the books of a shelf at once; the per-book Accept and Dismiss stay on the book page.
 */
export function SuggestedShelvesPage() {
  const shelves = useSuggestedShelves()
  const actions = useShelfActions()
  const [selected, setSelected] = useState<string[]>([])
  const items = shelves.data?.items ?? []
  const chosen = selected.filter((p) => items.some((s) => s.path === p))
  const several = (actions.accept.data?.results.length ?? 0) > 1
  const failed = several ? (actions.accept.data?.results ?? []).filter((r) => r.error) : []

  return (
    <Stack>
      <Anchor component={Link} to="/categories" size="sm">
        Categories
      </Anchor>
      <Title order={2}>Suggested categories</Title>
      <Text c="dimmed" size="sm">
        The model proposed these shelves because none of your categories fitted. Accepting a shelf creates the category
        and puts all its books in it as your own choice.
      </Text>
      {shelves.isPending && <Text>Loading suggestions…</Text>}
      {shelves.isError && <Alert color="red">The suggestions could not be loaded.</Alert>}
      {shelves.data && (
        <Group justify="space-between">
          <Text size="sm" data-testid="shelves-total">
            {shelves.data.totalShelves} shelves, {shelves.data.totalBooks} books
            {shelves.data.totalShelves > items.length ? ` (the largest ${items.length} shown)` : ''}
          </Text>
          {items.length > 0 && (
            <Button
              disabled={chosen.length === 0 || actions.accept.isPending}
              onClick={() => actions.accept.mutate({ paths: chosen }, { onSuccess: () => setSelected([]) })}
            >
              Accept {chosen.length} selected
            </Button>
          )}
        </Group>
      )}
      {shelves.data && items.length === 0 && <Text c="dimmed">No suggested categories to review.</Text>}
      {actions.accept.isError && chosen.length > 1 && <Alert color="red">{actions.accept.error.message}</Alert>}
      {failed.length > 0 && (
        <Alert color="orange" title="Some shelves were not accepted" data-testid="shelves-failed">
          <Text size="sm">
            {(actions.accept.data?.results.length ?? 0) - failed.length} of {actions.accept.data?.results.length}{' '}
            shelves accepted
          </Text>
          {failed.map((r) => (
            <Text size="sm" key={r.path}>
              {r.path}: {r.error}
            </Text>
          ))}
        </Alert>
      )}
      {items.map((shelf) => (
        <ShelfRow
          key={shelf.path}
          shelf={shelf}
          selected={selected.includes(shelf.path)}
          onSelect={(on) => setSelected((cur) => (on ? [...cur, shelf.path] : cur.filter((p) => p !== shelf.path)))}
        />
      ))}
    </Stack>
  )
}
