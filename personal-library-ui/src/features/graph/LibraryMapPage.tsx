import {
  Alert,
  Anchor,
  Badge,
  Button,
  Checkbox,
  Center,
  Drawer,
  Grid,
  Group,
  Loader,
  Paper,
  SegmentedControl,
  Select,
  Stack,
  Tabs,
  Text,
  Title,
} from '@mantine/core'
import { useMediaQuery } from '@mantine/hooks'
import { useMemo, useRef, useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import type { GraphBook, GraphEdge, LibraryMap } from '../../api/client'
import { useCollections } from '../collections/useCollections'
import { categoryPath, useCategories } from '../organization/useOrganization'
import type { GraphCanvasHandle } from './canvasTypes'
import { GraphFrame } from './GraphFrame'
import {
  categoryLegend,
  cutSentences,
  defaultShare,
  drawLibraryMap,
  edgeKey,
  evidenceText,
  groupingOf,
  groupOf,
  type Grouping,
  kindMeta,
  linkVerb,
  MAP_KINDS,
  NO_CATEGORY_COLOR,
  PARTIAL_COLOR,
  searchBooks,
  strongestLinks,
  visibleEdges,
} from './graphModel'
import { GraphError, GraphNotes, GraphTables, Legend, type LegendItem } from './GraphParts'
import { useLibraryMap } from './useGraph'

const PER_BOOK_CHOICES = ['2', '4', '8', '16', '50']
const SHARE_CHOICES = [
  { value: '1', label: 'All' },
  { value: '0.5', label: 'Strongest half' },
  { value: '0.25', label: 'Strongest quarter' },
]

/**
 * `/graph`: the library as a map of books. Books are nodes (colour by category, size by concept count); the kinds of link
 * between them can be switched on and off, and a book opens a panel with its strongest links and the way to its reading
 * order and concept map.
 */
export default function LibraryMapPage() {
  const [params, setParams] = useSearchParams()
  const [collectionId, setCollectionId] = useState<string | null>(null)
  const [categoryId, setCategoryId] = useState<string | null>(null)
  const [perBook, setPerBook] = useState('8')
  const [kinds, setKinds] = useState<Set<string>>(() => new Set(MAP_KINDS.map((k) => k.kind)))
  const [shareChoice, setShareChoice] = useState<string | null>(null)
  const [selectedId, setSelectedId] = useState<string | null>(params.get('book'))
  const [view, setView] = useState<string>('graph')
  const handle = useRef<GraphCanvasHandle | null>(null)
  const narrow = useMediaQuery('(max-width: 62em)')

  const map = useLibraryMap({
    collectionId: collectionId ?? undefined,
    categoryId: categoryId ?? undefined,
    perBook: Number(perBook),
  })
  const collections = useCollections()
  const categories = useCategories()

  const data = map.data
  const share = shareChoice === null ? (data ? defaultShare(data.edges) : 1) : Number(shareChoice)
  const enabledEdges = useMemo(() => (data?.edges ?? []).filter((e) => kinds.has(e.kind)).length, [data, kinds])
  const drawing = useMemo(() => (data ? drawLibraryMap(data, kinds, share, selectedId) : null), [data, kinds, share, selectedId])
  const grouping = useMemo(() => groupingOf(data?.nodes ?? []), [data])
  const books = useMemo(() => new Map((data?.nodes ?? []).map((b) => [b.id, b])), [data])
  const selected = selectedId ? (books.get(selectedId) ?? null) : null
  // the drawing is laid out again when the books or the shown edges change, not when only the selection does
  const layoutKey = data ? `${data.nodes.length}:${drawing?.edgeCount ?? 0}:${[...kinds].sort().join('')}:${share}` : 'none'

  function select(id: string | null) {
    setSelectedId(id)
    const next = new URLSearchParams(params)
    if (id) next.set('book', id)
    else next.delete('book')
    setParams(next, { replace: true })
  }

  const categoryOptions = (categories.data ?? []).flatMap((top) => [
    { value: top.id, label: top.name },
    ...top.children.map((child) => ({ value: child.id, label: categoryPath(categories.data ?? [], child.id) })),
  ])

  const panel = selected && data ? (
    <BookPanel book={selected} map={data} books={books} kinds={kinds} share={share} onSelect={select} />
  ) : (
    <Text size="sm" c="dimmed" data-testid="map-panel-empty">
      Select a book in the drawing, the table or the search box to see how it relates to the others.
    </Text>
  )

  return (
    <Stack gap="md" data-testid="library-map-page">
      <Group justify="space-between" align="flex-end">
        <div>
          <Title order={2}>Library map</Title>
          <Text size="sm" c="dimmed">
            The books that are ready for discovery and how they relate. Strength is comparable within one kind of link only.
          </Text>
        </div>
        {data && <Text size="sm" data-testid="map-counts">{data.inScope} {data.inScope === 1 ? 'book' : 'books'} · {drawing?.edgeCount ?? 0} of {enabledEdges} links shown</Text>}
      </Group>

      {map.isPending && (
        <Center mih={240} data-testid="map-loading">
          <Loader />
        </Center>
      )}
      {map.isPlaceholderData && (
        <Group gap="xs" data-testid="map-updating" role="status">
          <Loader size="xs" />
          <Text size="sm">Updating the map for the new filter…</Text>
        </Group>
      )}
      {map.isError && <GraphError error={map.error} what="The library map" onRetry={() => void map.refetch()} />}

      {data && data.coverage.readyBooks === 0 && (
        <Alert color="gray" title="No book is ready for discovery yet" data-testid="map-empty">
          A book appears on the map when its concepts, references and overlaps have been worked out, which follows its indexing for
          questions.
          <GraphNotes notes={data.notes} />
        </Alert>
      )}

      {data && data.coverage.readyBooks > 0 && (
        <>
          <Paper withBorder p="sm" data-testid="map-filters">
            <Grid align="flex-end" gap="sm">
              <Grid.Col span={{ base: 12, md: 6 }}>
                <Group gap="md" role="group" aria-label="Kinds of link">
                  {MAP_KINDS.map((meta) => (
                    <Checkbox
                      key={meta.kind}
                      label={meta.label}
                      checked={kinds.has(meta.kind)}
                      title={meta.help}
                      onChange={(event) => {
                        const next = new Set(kinds)
                        if (event.currentTarget.checked) next.add(meta.kind)
                        else next.delete(meta.kind)
                        setKinds(next)
                      }}
                      data-testid={`kind-${meta.kind}`}
                      styles={{ label: { borderBottom: `3px ${meta.lineStyle === 'solid' ? 'solid' : meta.lineStyle} ${meta.color}` } }}
                    />
                  ))}
                </Group>
              </Grid.Col>
              <Grid.Col span={{ base: 6, md: 3 }}>
                <Select
                  label="Collection"
                  placeholder="All books"
                  clearable
                  searchable
                  data={(collections.data ?? []).map((c) => ({ value: c.id, label: c.name }))}
                  value={collectionId}
                  onChange={setCollectionId}
                  data-testid="map-collection"
                />
              </Grid.Col>
              <Grid.Col span={{ base: 6, md: 3 }}>
                <Select
                  label="Category"
                  placeholder="All categories"
                  clearable
                  searchable
                  data={categoryOptions}
                  value={categoryId}
                  onChange={setCategoryId}
                  data-testid="map-category"
                />
              </Grid.Col>
              <Grid.Col span={{ base: 6, md: 3 }}>
                <Select label="Links per book" data={PER_BOOK_CHOICES} value={perBook} onChange={(v) => setPerBook(v ?? '8')} allowDeselect={false} data-testid="map-per-book" />
              </Grid.Col>
              <Grid.Col span={{ base: 12, md: 5 }}>
                <Text size="sm" fw={500}>
                  Links shown
                </Text>
                <SegmentedControl
                  fullWidth
                  size="xs"
                  data={SHARE_CHOICES}
                  value={String(share)}
                  onChange={setShareChoice}
                  data-testid="map-share"
                />
              </Grid.Col>
              <Grid.Col span={{ base: 12, md: 4 }}>
                <BookSearch books={data.nodes} onPick={(id) => { select(id); handle.current?.focus(id) }} />
              </Grid.Col>
            </Grid>
          </Paper>

          <GraphNotes notes={data.notes} extra={cutSentences(data)} />

          {data.nodes.length === 0 ? (
            <Alert color="gray" data-testid="map-no-books">
              No book of the library is ready for discovery in this collection and category.
            </Alert>
          ) : (
            <Tabs value={view} onChange={(v) => setView(v ?? 'graph')} keepMounted={false}>
              <Tabs.List>
                <Tabs.Tab value="graph">Drawing</Tabs.Tab>
                <Tabs.Tab value="table" data-testid="map-table-tab">
                  Table
                </Tabs.Tab>
              </Tabs.List>
              <Tabs.Panel value="graph" pt="sm">
                <Grid gap="md">
                  <Grid.Col span={{ base: 12, lg: 8 }}>
                    <Paper withBorder p={0} style={{ overflow: 'hidden', opacity: map.isPlaceholderData ? 0.5 : 1 }}>
                      {drawing && (
                        <GraphFrame
                          graph={drawing}
                          layout="force"
                          layoutKey={layoutKey}
                          selectedId={selectedId}
                          label={`Map of ${data.inScope} books and ${drawing.edgeCount} links; the Table tab lists the same books and links`}
                          height="min(72vh, 720px)"
                          onSelectNode={select}
                          handleRef={handle}
                          tooltip={(id) => <BookTip book={books.get(id)} />}
                        />
                      )}
                    </Paper>
                    <Group mt="sm" align="flex-start" gap="xl" wrap="wrap">
                      <Legend title="Links" items={kindLegend()} />
                      <Legend title={grouping === 'collection' ? 'Books (colour: collection)' : grouping === 'category' ? 'Books (colour: category)' : 'Books'} items={bookLegend(data.nodes, grouping)} />
                    </Group>
                  </Grid.Col>
                  {!narrow && (
                    <Grid.Col span={{ base: 12, lg: 4 }}>
                      <Paper withBorder p="sm" data-testid="map-panel">
                        {panel}
                      </Paper>
                    </Grid.Col>
                  )}
                </Grid>
                {narrow && (
                  <Drawer opened={selected !== null} onClose={() => select(null)} position="bottom" size="60%" title="Book" data-testid="map-drawer">
                    {panel}
                  </Drawer>
                )}
              </Tabs.Panel>
              <Tabs.Panel value="table" pt="sm">
                <GraphTables
                  nodes={data.nodes.map((b) => ({
                    id: b.id,
                    label: b.title,
                    detail: `${b.authors.join(', ') || 'Unknown author'} · ${groupName(b, grouping)} · ${b.concepts} concepts${b.partial ? ' · read in part' : ''}`,
                  }))}
                  edges={visibleEdges(data.edges, kinds, share).map((e) => ({
                    id: edgeKey(e),
                    from: e.source,
                    to: e.target,
                    kind: kindMeta(e.kind).label,
                    detail: evidenceText(e),
                  }))}
                  selectedId={selectedId}
                  onSelectNode={(id) => {
                    select(id)
                    setView('graph')
                  }}
                />
              </Tabs.Panel>
            </Tabs>
          )}
        </>
      )}
    </Stack>
  )
}

/** The name of the group a book is coloured by, for the table. */
function groupName(book: GraphBook, grouping: Grouping): string {
  const group = groupOf(book, grouping)
  return group ? group.name : grouping === 'collection' ? 'No collection' : 'No category'
}

function kindLegend(): LegendItem[] {
  return MAP_KINDS.map((m) => ({ key: m.kind, label: m.label + (m.directed ? ' (arrow: from → to)' : ''), help: m.help, color: m.color, sample: 'line', lineStyle: m.lineStyle, arrow: m.directed }))
}

function bookLegend(books: GraphBook[], grouping: Grouping): LegendItem[] {
  const categories = categoryLegend(books).map((c) => ({ key: c.id, label: c.name, color: c.color, sample: 'dot' as const }))
  const items: LegendItem[] = [...categories]
  if (grouping === 'none') items.push({ key: 'none', label: 'No book has a category or a collection: one colour', color: NO_CATEGORY_COLOR, sample: 'dot' })
  else if (books.some((b) => !groupOf(b, grouping))) items.push({ key: 'none', label: grouping === 'collection' ? 'No collection' : 'No category', color: NO_CATEGORY_COLOR, sample: 'dot' })
  if (books.some((b) => b.partial)) items.push({ key: 'partial', label: 'Read only in part', color: PARTIAL_COLOR, sample: 'dashed-ring' })
  items.push({ key: 'size', label: 'Larger: more concepts', color: NO_CATEGORY_COLOR, sample: 'ring' })
  return items
}

function BookTip({ book }: { book: GraphBook | undefined }) {
  if (!book) return null
  return (
    <>
      <strong>{book.title}</strong>
      {book.authors.length > 0 && <div>{book.authors.join(', ')}</div>}
      <div>{book.concepts} concepts</div>
    </>
  )
}

function BookSearch({ books, onPick }: { books: GraphBook[]; onPick: (id: string) => void }) {
  const [text, setText] = useState('')
  const [value, setValue] = useState<string | null>(null)
  const options = useMemo(
    () => (text.trim() ? searchBooks(books, text, 20) : books.slice(0, 20)).map((b) => ({ value: b.id, label: b.title })),
    [books, text],
  )
  return (
    <Select
      label="Find a book"
      placeholder="Title or author"
      searchable
      clearable
      data={options}
      value={value}
      searchValue={text}
      onSearchChange={setText}
      filter={({ options: all }) => all}
      nothingFoundMessage="No such book on the map"
      onChange={(id) => {
        setValue(id)
        if (id) onPick(id)
      }}
      data-testid="map-search"
    />
  )
}

function BookPanel({
  book,
  map,
  books,
  kinds,
  share,
  onSelect,
}: {
  book: GraphBook
  map: LibraryMap
  books: Map<string, GraphBook>
  kinds: ReadonlySet<string>
  share: number
  onSelect: (id: string) => void
}) {
  const links = strongestLinks(book.id, visibleEdges(map.edges, kinds, share))
  return (
    <Stack gap="xs" data-testid="book-panel">
      <Anchor component={Link} to={`/books/${book.id}`} fw={700} size="lg" data-testid="panel-book-link">
        {book.title}
      </Anchor>
      {book.authors.length > 0 && <Text size="sm">{book.authors.join(', ')}</Text>}
      <Group gap={4}>
        {book.categories.map((c) => (
          <Badge key={c.id} variant="light" size="sm">
            {c.name}
          </Badge>
        ))}
        {book.partial && (
          <Badge color="orange" variant="light" size="sm" data-testid="panel-partial" title={`${book.gaps} parts could not be read and ${book.skipped} were left unread of ${book.parts}`}>
            Read in part
          </Badge>
        )}
      </Group>
      <Text size="sm" c="dimmed">
        {book.concepts} concepts
      </Text>
      <Group gap="xs">
        <Button component={Link} to={`/books/${book.id}/graph?view=order`} size="compact-sm" variant="light" data-testid="show-reading-order">
          Show reading order
        </Button>
        <Button component={Link} to={`/books/${book.id}/graph?view=concepts`} size="compact-sm" variant="light" data-testid="show-concept-map">
          Show concept map
        </Button>
      </Group>
      <Text fw={600} size="sm" mt="xs">
        Strongest links
      </Text>
      {links.length === 0 && (
        <Text size="sm" c="dimmed" data-testid="panel-no-links">
          No link of the kinds shown touches this book.
        </Text>
      )}
      {links.map((link) => (
        <LinkRow key={edgeKey(link.edge)} edge={link.edge} verb={linkVerb(link)} other={books.get(link.otherId)} onSelect={onSelect} />
      ))}
    </Stack>
  )
}

function LinkRow({ edge, verb, other, onSelect }: { edge: GraphEdge; verb: string; other: GraphBook | undefined; onSelect: (id: string) => void }) {
  const meta = kindMeta(edge.kind)
  if (!other) return null
  return (
    <Group gap={6} wrap="nowrap" align="flex-start" data-testid="panel-link" data-kind={edge.kind}>
      <span aria-hidden="true" style={{ width: 10, height: 10, borderRadius: 5, background: meta.color, marginTop: 6, flex: '0 0 auto' }} />
      <div>
        <Text size="sm">
          <Text span c="dimmed">
            {verb}{' '}
          </Text>
          <Anchor component="button" type="button" onClick={() => onSelect(other.id)} size="sm" data-testid="panel-link-open">
            {other.title}
          </Anchor>
        </Text>
        <Text size="xs" c="dimmed">
          {meta.label}: {evidenceText(edge)}
        </Text>
      </div>
    </Group>
  )
}
