import { Alert, Anchor, Badge, Button, Center, Group, Loader, Paper, SegmentedControl, Stack, Tabs, Text } from '@mantine/core'
import { useMemo, useRef, useState } from 'react'
import { Link } from 'react-router'
import type { DependencyBook, DependencyEdge, GraphPlace } from '../../api/client'
import type { GraphCanvasHandle } from './canvasTypes'
import { GraphFrame } from './GraphFrame'
import { GraphError, GraphNotes, GraphTables, Legend } from './GraphParts'
import { dependencyKey, drawReadingOrder, kindMeta, layerLabel, mutualPairs, PALETTE } from './graphModel'
import { useDependencies } from './useGraph'

/**
 * The reading order of a book: the books it builds on at the left (foundations first), the book in the middle, the books that
 * build on it at the right. An edge opens the evidence: the prerequisite concepts with where each is taught and needed, or the
 * works a book cites. A table lists the same books and edges for keyboards and screen readers.
 */
export function ReadingOrder(props: { bookId: string; height?: number | string; showTitle?: boolean }) {
  // another book starts again: no selection of the previous one stays
  return <ReadingOrderOf key={props.bookId} {...props} />
}

function ReadingOrderOf({ bookId, height = 440, showTitle = true }: { bookId: string; height?: number | string; showTitle?: boolean }) {
  const [depth, setDepth] = useState('1')
  const [selectedNode, setSelectedNode] = useState<string | null>(null)
  const [selectedEdge, setSelectedEdge] = useState<string | null>(null)
  const [view, setView] = useState<string>('graph')
  const handle = useRef<GraphCanvasHandle | null>(null)
  const query = useDependencies(bookId, Number(depth))
  const data = query.data

  const drawing = useMemo(() => (data ? drawReadingOrder(data, selectedNode) : null), [data, selectedNode])
  const books = useMemo(() => new Map((data?.nodes ?? []).map((b) => [b.id, b])), [data])
  const edges = useMemo(() => new Map((data?.edges ?? []).map((e) => [dependencyKey(e), e])), [data])
  const mutual = useMemo(() => mutualPairs(data?.edges ?? []), [data])
  const edge = selectedEdge ? edges.get(selectedEdge) : undefined
  const node = selectedNode ? books.get(selectedNode) : undefined

  return (
    <Stack gap="sm" data-testid="reading-order">
      <Group justify="space-between" align="flex-end">
        {showTitle && <Text fw={600}>Reading order</Text>}
        <SegmentedControl
          size="xs"
          value={depth}
          onChange={(v) => {
            setDepth(v)
            setSelectedEdge(null)
          }}
          data={[
            { value: '1', label: 'One step each way' },
            { value: '2', label: 'Two steps' },
          ]}
          data-testid="order-depth"
        />
      </Group>
      {query.isPending && (
        <Center mih={160}>
          <Loader size="sm" />
        </Center>
      )}
      {query.isError && <GraphError error={query.error} what="The reading order" onRetry={() => void query.refetch()} />}
      {data && !data.ready && (
        <Alert color="gray" data-testid="order-not-ready" title="Not ready for discovery yet">
          <GraphNotes notes={data.notes} />
        </Alert>
      )}
      {data && data.ready && (
        <>
          <GraphNotes notes={data.notes.filter((n) => n.code !== 'NO_DEPENDENCIES')} />
          {data.edges.length === 0 ? (
            <Alert color="gray" data-testid="order-empty">
              {data.notes.find((n) => n.code === 'NO_DEPENDENCIES')?.message ?? 'No other book is linked to this book by what it needs or teaches.'}
            </Alert>
          ) : (
            <Tabs value={view} onChange={(v) => setView(v ?? 'graph')} keepMounted={false}>
              <Tabs.List>
                <Tabs.Tab value="graph">Drawing</Tabs.Tab>
                <Tabs.Tab value="table" data-testid="order-table-tab">
                  Table
                </Tabs.Tab>
              </Tabs.List>
              <Tabs.Panel value="graph" pt="xs">
                <Paper withBorder p={0} style={{ overflow: 'hidden' }}>
                  {drawing && (
                    <GraphFrame
                      graph={drawing}
                      layout="preset"
                      layoutKey={`${bookId}:${depth}:${data.nodes.length}:${data.edges.length}`}
                      selectedId={selectedNode}
                      selectedEdgeId={selectedEdge}
                      label={`Reading order of ${books.get(bookId)?.title ?? 'the book'}: ${data.nodes.length} books and ${data.edges.length} links; the Table tab lists them`}
                      height={height}
                      onSelectNode={(id) => {
                        setSelectedNode(id)
                        setSelectedEdge(null)
                      }}
                      onSelectEdge={(id) => {
                        setSelectedEdge(id)
                        setSelectedNode(null)
                      }}
                      handleRef={handle}
                      tooltip={(id) => books.get(id)?.title}
                    />
                  )}
                </Paper>
                <Group mt="xs" gap="xl" align="flex-start">
                  <Legend
                    title="Left to right"
                    items={[
                      { key: 'before', label: 'Read before (foundations)', color: PALETTE[2]!, sample: 'dot' },
                      { key: 'self', label: 'This book', color: PALETTE[0]!, sample: 'dot' },
                      { key: 'after', label: 'Builds on it', color: PALETTE[1]!, sample: 'dot' },
                    ]}
                  />
                  <Legend
                    title="Links (the arrow points to what the book builds on or cites)"
                    items={[
                      { key: 'b', label: 'Builds on (number: prerequisites)', color: kindMeta('BUILDS_ON').color, sample: 'line', arrow: true },
                      { key: 'c', label: 'Cites', color: kindMeta('CITES').color, sample: 'line', lineStyle: 'dashed', arrow: true },
                    ]}
                  />
                </Group>
              </Tabs.Panel>
              <Tabs.Panel value="table" pt="xs">
                <GraphTables
                  nodes={data.nodes.map((b) => ({ id: b.id, label: b.title, detail: `${layerLabel(b.layer)}${b.partial ? ' · read in part' : ''}` }))}
                  edges={data.edges.map((e) => ({
                    id: dependencyKey(e),
                    from: e.source,
                    to: e.target,
                    kind: kindMeta(e.kind).label,
                    detail: edgeSummary(e, mutual.has(dependencyKey(e))),
                  }))}
                  selectedId={selectedNode}
                  onSelectNode={(id) => {
                    setSelectedNode(id)
                    setSelectedEdge(null)
                    setView('graph')
                  }}
                  onSelectEdge={(id) => {
                    setSelectedEdge(id)
                    setSelectedNode(null)
                    setView('graph')
                  }}
                  edgeAction="Show evidence"
                />
              </Tabs.Panel>
            </Tabs>
          )}
          {edge && <EvidencePanel edge={edge} books={books} mutual={mutual.has(dependencyKey(edge))} />}
          {node && <OrderNodePanel book={node} current={node.id === bookId} />}
        </>
      )}
    </Stack>
  )
}

function edgeSummary(edge: DependencyEdge, mutual: boolean): string {
  const base = edge.kind === 'BUILDS_ON' ? `${edge.weight} prerequisite ${edge.weight === 1 ? 'concept' : 'concepts'}` : `${edge.weight} cited ${edge.weight === 1 ? 'work' : 'works'}`
  return mutual ? `${base} · each builds on the other` : base
}

function OrderNodePanel({ book, current }: { book: DependencyBook; current: boolean }) {
  return (
    <Paper withBorder p="sm" data-testid="order-node-panel">
      <Group justify="space-between" align="flex-start">
        <div>
          <Anchor component={Link} to={`/books/${book.id}`} fw={700} data-testid="order-node-link">
            {book.title}
          </Anchor>
          <Text size="sm">{book.authors.join(', ')}</Text>
          <Group gap={6} mt={4}>
            <Badge variant="light" size="sm">
              {layerLabel(book.layer)}
            </Badge>
            {book.partial && (
              <Badge color="orange" variant="light" size="sm" title={`${book.gaps} parts could not be read and ${book.skipped} were left unread of ${book.parts}`}>
                Read in part
              </Badge>
            )}
          </Group>
        </div>
        {!current && (
          <Button component={Link} to={`/books/${book.id}/graph?view=order`} size="compact-sm" variant="light" data-testid="order-from-here">
            Reading order of this book
          </Button>
        )}
      </Group>
    </Paper>
  )
}

function Place({ label, book, place }: { label: string; book: string; place: GraphPlace }) {
  return (
    <div data-testid={`evidence-${label.toLowerCase().replace(/ /g, '-')}`}>
      <Text size="sm">
        <Text span fw={600}>
          {label}
        </Text>{' '}
        {book}:{' '}
        <Anchor component={Link} to={place.readerPath} size="sm" data-testid="evidence-reader-link">
          {place.sectionTitle ? `${place.sectionTitle}, ` : ''}p. {place.pdfPage}
        </Anchor>{' '}
        <Badge size="xs" variant="outline">
          {place.kind.toLowerCase()}
        </Badge>
      </Text>
      <Text size="xs" c="dimmed" lineClamp={3}>
        “{place.statement}”
      </Text>
    </div>
  )
}

/** The evidence behind one edge: the prerequisites of a "builds on", the cited works of a "cites". */
export function EvidencePanel({ edge, books, mutual }: { edge: DependencyEdge; books: Map<string, DependencyBook>; mutual: boolean }) {
  const source = books.get(edge.source)
  const target = books.get(edge.target)
  if (!source || !target) return null
  return (
    <Paper withBorder p="sm" data-testid="evidence-panel" data-kind={edge.kind}>
      <Stack gap="xs">
        <Text fw={600}>
          {edge.kind === 'BUILDS_ON' ? (
            <>
              “{source.title}” builds on “{target.title}”
            </>
          ) : (
            <>
              “{source.title}” cites “{target.title}”
            </>
          )}
        </Text>
        {mutual && (
          <Text size="sm" c="dimmed" data-testid="evidence-mutual">
            Each of the two books needs concepts the other teaches.
          </Text>
        )}
        {edge.kind === 'BUILDS_ON' && (
          <>
            <Text size="sm" c="dimmed">
              {edge.weight} prerequisite {edge.weight === 1 ? 'concept' : 'concepts'}
              {edge.evidence.length < edge.weight && edge.evidence.length > 0 ? `; the ${edge.evidence.length} that more books state are listed` : ''}
            </Text>
            {edge.evidence.length === 0 && (
              <Text size="sm" c="dimmed" data-testid="evidence-none">
                The prerequisites of this edge are not listed (only the strongest edges carry them).
              </Text>
            )}
            {edge.evidence.map((item) => (
              <Paper key={item.prerequisite.id} withBorder p="xs" data-testid="evidence-item">
                <Text size="sm">
                  <Anchor component={Link} to={`/concepts/${item.prerequisite.id}/graph`} fw={600} data-testid="evidence-prerequisite">
                    {item.prerequisite.name}
                  </Anchor>{' '}
                  is needed for{' '}
                  <Anchor component={Link} to={`/concepts/${item.neededFor.id}/graph`} data-testid="evidence-needed-for">
                    {item.neededFor.name}
                  </Anchor>{' '}
                  <Text span size="xs" c="dimmed">
                    (stated by {item.statedBy} {item.statedBy === 1 ? 'book' : 'books'})
                  </Text>
                </Text>
                <Place label="Taught in" book={target.title} place={item.taughtIn} />
                <Place label="Needed in" book={source.title} place={item.neededIn} />
              </Paper>
            ))}
          </>
        )}
        {edge.kind === 'CITES' && (
          <Stack gap={4}>
            {edge.works.map((work) => (
              <Text size="sm" key={`${work.title}-${work.year ?? ''}`} data-testid="evidence-work">
                {work.title}
                {work.year ? ` (${work.year})` : ''} · named {work.mentions} {work.mentions === 1 ? 'time' : 'times'}
                {work.readerPath && (
                  <>
                    {' '}
                    <Anchor component={Link} to={work.readerPath} size="sm" data-testid="evidence-reader-link">
                      open where {source.title} names it
                    </Anchor>
                  </>
                )}
              </Text>
            ))}
            {edge.weight > edge.works.length && (
              <Text size="xs" c="dimmed">
                {edge.works.length} of {edge.weight} cited works listed
              </Text>
            )}
          </Stack>
        )}
      </Stack>
    </Paper>
  )
}
