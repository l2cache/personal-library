import { Alert, Anchor, Badge, Breadcrumbs, Button, Center, Checkbox, Drawer, Grid, Group, Loader, Paper, Stack, Tabs, Text, Title } from '@mantine/core'
import { useMediaQuery } from '@mantine/hooks'
import { useQueries } from '@tanstack/react-query'
import { useMemo, useRef, useState } from 'react'
import { Link, useParams } from 'react-router'
import { api, type ConceptNeighbourhood } from '../../api/client'
import { queryKeys } from '../../shared/queryKeys'
import type { GraphCanvasHandle } from './canvasTypes'
import { GraphFrame } from './GraphFrame'
import { GraphError, GraphNotes, GraphTables, Legend } from './GraphParts'
import {
  BOOK_COLOR,
  CENTRE_COLOR,
  drawNeighbourhoods,
  EXPANDED_COLOR,
  NEIGHBOUR_COLOR,
  RELATION_TYPES,
  relationMeta,
  relationPhrase,
  relationTypesIn,
} from './graphModel'

/**
 * `/concepts/:conceptId/graph`: a concept, the concepts related to it (by type and direction) and the books that speak of it.
 * A neighbour opens in place: its own neighbourhood is read and merged into the drawing. The trail above the drawing lists
 * what was opened; "Back" closes the last one.
 */
/** The most concepts opened in one drawing: each adds its neighbours and books, and the drawing has to stay readable. */
export const MAX_OPEN = 8

export default function ConceptNeighbourhoodPage() {
  const { conceptId = '' } = useParams()
  // a new concept in the address starts a new exploration
  return <Exploration key={conceptId} start={conceptId} />
}

function Exploration({ start }: { start: string }) {
  const [trail, setTrail] = useState<string[]>([start])
  const [selected, setSelected] = useState<string | null>(null)
  const [hidden, setHidden] = useState<Set<string>>(new Set())
  const [view, setView] = useState<string>('graph')
  const handle = useRef<GraphCanvasHandle | null>(null)
  const narrow = useMediaQuery('(max-width: 62em)')

  const results = useQueries({
    queries: trail.map((id) => ({
      queryKey: queryKeys.graphNeighbourhood(id),
      queryFn: () => api.conceptNeighbourhood(id),
      staleTime: 60_000,
    })),
  })
  const first = results[0]
  const read: ConceptNeighbourhood[] = results.flatMap((r) => (r.data ? [r.data] : []))
  const failedLater = results.slice(1).findIndex((r) => r.isError)
  const loadingLater = results.slice(1).some((r) => r.isPending)
  const types = useMemo(() => new Set(RELATION_TYPES.map((t) => t.type).filter((t) => !hidden.has(t))), [hidden])
  const present = relationTypesIn(read)
  // the same neighbourhoods give the same drawing: the memo is keyed by what was read, not by the array that holds it
  const readKey = results.map((r) => `${r.data?.concept.id ?? ''}@${r.dataUpdatedAt}`).join(',')
  // eslint-disable-next-line react-hooks/exhaustive-deps -- `read` is derived from `results`, which `readKey` stands for
  const drawing = useMemo(() => (read.length > 0 ? drawNeighbourhoods(read, types, selected, true) : null), [readKey, types, selected])
  const byConcept = new Map(read.map((n) => [n.concept.id, n]))

  /** Selecting only shows a concept in the panel; opening reads its neighbourhood and merges it into the drawing. */
  function open(id: string) {
    if (!id.startsWith('book:') && !trail.includes(id) && trail.length < MAX_OPEN) setTrail([...trail, id])
  }

  function names(id: string): string {
    return drawing?.concepts.get(id)?.name ?? '…'
  }

  const panel = selected ? (
    <SelectionPanel selected={selected} read={byConcept} drawing={drawing} onSelect={setSelected} onOpen={open} opened={trail} canOpen={trail.length < MAX_OPEN} />
  ) : (
    <Text size="sm" c="dimmed" data-testid="neighbourhood-panel-empty">
      Select a concept to see how it relates to the others and which books speak of it; \"Open neighbourhood\" adds its own neighbours to the drawing.
    </Text>
  )

  return (
    <Stack gap="md" data-testid="concept-neighbourhood-page">
      <Group justify="space-between" align="flex-end">
        <div>
          <Title order={2}>{first?.data ? first.data.concept.name : 'Concept'}</Title>
          <Text size="sm" c="dimmed">
            The concepts related to it in the books that are ready for discovery, and the books that speak of it.
          </Text>
        </div>
        <Button
          variant="default"
          size="compact-sm"
          disabled={trail.length <= 1}
          onClick={() => {
            setTrail(trail.slice(0, -1))
            setSelected(null)
          }}
          data-testid="neighbourhood-back"
        >
          Back
        </Button>
      </Group>

      <Breadcrumbs data-testid="neighbourhood-trail">
        {trail.map((id, index) => (
          <Anchor
            component="button"
            type="button"
            key={id}
            size="sm"
            fw={index === trail.length - 1 ? 700 : 400}
            onClick={() => {
              setTrail(trail.slice(0, index + 1))
              setSelected(id)
            }}
            data-testid="trail-item"
          >
            {names(id)}
          </Anchor>
        ))}
      </Breadcrumbs>

      {first?.isPending && (
        <Center mih={240} data-testid="neighbourhood-loading">
          <Loader />
        </Center>
      )}
      {first?.isError && <GraphError error={first.error} what="The concept" onRetry={() => void first.refetch()} />}
      {failedLater >= 0 && (
        <Alert color="red" data-testid="expand-error" title="A concept could not be opened">
          <Group gap="sm">
            <Text size="sm">The neighbourhood of {names(trail[failedLater + 1]!)} could not be read.</Text>
            <Button size="compact-sm" variant="light" onClick={() => setTrail(trail.filter((_, i) => i !== failedLater + 1))}>
              Close it
            </Button>
          </Group>
        </Alert>
      )}
      {loadingLater && <Loader size="xs" data-testid="expanding" />}
      {trail.length >= MAX_OPEN && (
        <Alert color="gray" variant="light" p="xs" data-testid="open-limit">
          <Text size="sm">{MAX_OPEN} concepts are open, the most one drawing holds. Go back to close the last one before opening another.</Text>
        </Alert>
      )}

      {first?.data && drawing && (
        <>
          <GraphNotes
            notes={first.data.notes}
            extra={first.data.relationsTotal > first.data.relations.length ? [`${first.data.relations.length} of ${first.data.relationsTotal} relations of ${first.data.concept.name} shown`] : []}
          />
          {first.data.relations.length === 0 && (
            <Alert color="gray" data-testid="neighbourhood-empty">
              No ready book states a relation of this concept to another concept.
            </Alert>
          )}
          <Group gap="md" role="group" aria-label="Kinds of relation">
            {RELATION_TYPES.filter((t) => present.includes(t.type)).map((meta) => (
              <Checkbox
                key={meta.type}
                label={meta.label}
                title={meta.help}
                checked={!hidden.has(meta.type)}
                onChange={(event) => {
                  const next = new Set(hidden)
                  if (event.currentTarget.checked) next.delete(meta.type)
                  else next.add(meta.type)
                  setHidden(next)
                }}
                data-testid={`relation-${meta.type}`}
                styles={{ label: { borderBottom: `3px ${meta.lineStyle} ${meta.color}` } }}
              />
            ))}
          </Group>
          <Tabs value={view} onChange={(v) => setView(v ?? 'graph')} keepMounted={false}>
            <Tabs.List>
              <Tabs.Tab value="graph">Drawing</Tabs.Tab>
              <Tabs.Tab value="table" data-testid="neighbourhood-table-tab">
                Table
              </Tabs.Tab>
            </Tabs.List>
            <Tabs.Panel value="graph" pt="xs">
              <Grid gap="md">
                <Grid.Col span={{ base: 12, lg: 8 }}>
                  <Paper withBorder p={0} style={{ overflow: 'hidden' }}>
                    <GraphFrame
                      graph={drawing}
                      layout="force"
                      layoutKey={`${trail.join(',')}:${[...hidden].sort().join('')}`}
                      selectedId={selected}
                      label={`Neighbourhood of ${first.data.concept.name}: ${drawing.nodes.length} nodes and ${drawing.edges.length} relations; the Table tab lists them`}
                      height="min(68vh, 640px)"
                      onSelectNode={setSelected}
                      handleRef={handle}
                      tooltip={(id) => (id.startsWith('book:') ? drawing.nodes.find((n) => n.id === id)?.label : names(id))}
                    />
                  </Paper>
                  <Group mt="xs" gap="xl" align="flex-start">
                    <Legend
                      title="Nodes"
                      items={[
                        { key: 'centre', label: 'The concept', color: CENTRE_COLOR, sample: 'dot' },
                        { key: 'opened', label: 'Opened neighbour', color: EXPANDED_COLOR, sample: 'dot' },
                        { key: 'neighbour', label: 'Neighbour (select to open)', color: NEIGHBOUR_COLOR, sample: 'dot' },
                        { key: 'book', label: 'Book that speaks of the concept', color: BOOK_COLOR, sample: 'dot' },
                      ]}
                    />
                    <Legend
                      title="Relations"
                      items={RELATION_TYPES.map((m) => ({ key: m.type, label: m.label, help: m.help, color: m.color, sample: 'line' as const, lineStyle: m.lineStyle, arrow: m.arrows !== 'none' }))}
                    />
                  </Group>
                </Grid.Col>
                {!narrow && (
                  <Grid.Col span={{ base: 12, lg: 4 }}>
                    <Paper withBorder p="sm" data-testid="neighbourhood-panel">
                      {panel}
                    </Paper>
                  </Grid.Col>
                )}
              </Grid>
              {narrow && (
                <Drawer opened={selected !== null} onClose={() => setSelected(null)} position="bottom" size="60%" title="Concept">
                  {panel}
                </Drawer>
              )}
            </Tabs.Panel>
            <Tabs.Panel value="table" pt="xs">
              <GraphTables
                nodeHeading="Concept"
                nodes={drawing.nodes.map((n) => ({ id: n.id, label: n.label, detail: n.id.startsWith('book:') ? 'book' : `${drawing.concepts.get(n.id)?.books ?? 0} books · ${drawing.concepts.get(n.id)?.mentions ?? 0} mentions` }))}
                edges={drawing.edges
                  .filter((e) => e.kind !== 'SPEAKS_OF')
                  .map((e) => ({ id: e.id, from: e.source, to: e.target, kind: relationMeta(e.kind).label, detail: relationDetail(read, e.id) }))}
                selectedId={selected}
                onSelectNode={(id) => {
                  setSelected(id)
                  setView('graph')
                }}
              />
            </Tabs.Panel>
          </Tabs>
        </>
      )}
    </Stack>
  )
}

/** What a relation says in the table: the kind, the direction as stored and how many ready books state it. */
function relationDetail(read: ConceptNeighbourhood[], edgeId: string): string {
  for (const hood of read) {
    for (const relation of hood.relations) {
      if (`${relation.type}:${relation.source}>${relation.target}` === edgeId) {
        const names = new Map([[hood.concept.id, hood.concept.name], ...hood.neighbours.map((n) => [n.id, n.name] as const)])
        return `${names.get(relation.source) ?? '…'} ${relationPhrase(relation.type, true)} ${names.get(relation.target) ?? '…'} · stated by ${relation.books} ${relation.books === 1 ? 'book' : 'books'}`
      }
    }
  }
  return ''
}

function SelectionPanel({
  selected,
  read,
  drawing,
  onSelect,
  onOpen,
  opened,
  canOpen,
}: {
  selected: string
  read: Map<string, ConceptNeighbourhood>
  drawing: ReturnType<typeof drawNeighbourhoods> | null
  onSelect: (id: string) => void
  onOpen: (id: string) => void
  opened: string[]
  canOpen: boolean
}) {
  if (selected.startsWith('book:')) {
    const id = selected.slice('book:'.length)
    const speaking = [...read.values()].flatMap((n) => n.books).find((b) => b.book.id === id)
    if (!speaking) return null
    return (
      <Stack gap={4} data-testid="neighbourhood-book-panel">
        <Anchor component={Link} to={`/books/${id}`} fw={700}>
          {speaking.book.title}
        </Anchor>
        <Text size="sm">{speaking.book.authors.join(', ')}</Text>
        <Text size="sm">
          {speaking.mentions} mentions · strongest: {speaking.kind.toLowerCase()}
          {speaking.book.partial ? ' · read in part' : ''}
        </Text>
        <Anchor component={Link} to={speaking.place.readerPath} size="sm" data-testid="neighbourhood-reader-link">
          {speaking.place.sectionTitle ? `${speaking.place.sectionTitle}, ` : ''}p. {speaking.place.pdfPage}
        </Anchor>
        <Text size="xs" c="dimmed">
          “{speaking.place.statement}”
        </Text>
      </Stack>
    )
  }
  const hood = read.get(selected)
  const info = drawing?.concepts.get(selected)
  if (!info) return null
  return (
    <Stack gap="xs" data-testid="neighbourhood-concept-panel">
      <Text fw={700}>{info.name}</Text>
      <Text size="sm" c="dimmed">
        {info.books} {info.books === 1 ? 'book' : 'books'} · {info.mentions} mentions
      </Text>
      {!hood && opened.includes(selected) && (
        <Group gap={6}>
          <Loader size="xs" />
          <Text size="sm">Reading its neighbourhood…</Text>
        </Group>
      )}
      {!hood && !opened.includes(selected) && (
        <Button size="compact-sm" variant="light" disabled={!canOpen} onClick={() => onOpen(selected)} data-testid="neighbourhood-expand">
          Open neighbourhood
        </Button>
      )}
      {hood && (
        <>
          {hood.concept.description && <Text size="sm">{hood.concept.description}</Text>}
          {hood.aliases.length > 0 && (
            <Text size="xs" c="dimmed">
              Also called: {hood.aliases.join(', ')}
            </Text>
          )}
          <Text fw={600} size="sm">
            Relations
          </Text>
          {hood.relations.length === 0 && <Text size="sm">None stated by a ready book.</Text>}
          {hood.relations.map((relation) => {
            const other = relation.outgoing ? relation.target : relation.source
            return (
              <Text size="sm" key={`${relation.type}${relation.source}${relation.target}`} data-testid="neighbourhood-relation" data-type={relation.type} data-outgoing={relation.outgoing}>
                <Text span c="dimmed">
                  {relationPhrase(relation.type, relation.outgoing)}{' '}
                </Text>
                <Anchor component="button" type="button" size="sm" onClick={() => onSelect(other)} data-testid="neighbourhood-open">
                  {drawing?.concepts.get(other)?.name ?? other}
                </Anchor>{' '}
                <Badge size="xs" variant="outline" title={relation.statedBy.map((b) => b.title).join('; ')}>
                  {relation.books} {relation.books === 1 ? 'book' : 'books'}
                </Badge>
              </Text>
            )
          })}
          <Text fw={600} size="sm">
            Books that speak of it ({hood.booksTotal})
          </Text>
          {hood.books.map((speaking) => (
            <Text size="sm" key={speaking.book.id} data-testid="neighbourhood-book">
              <Anchor component={Link} to={`/books/${speaking.book.id}`} size="sm">
                {speaking.book.title}
              </Anchor>{' '}
              <Anchor component={Link} to={speaking.place.readerPath} size="xs">
                open in reader
              </Anchor>
            </Text>
          ))}
          {hood.booksNotReady > 0 && (
            <Text size="xs" c="dimmed">
              {hood.booksNotReady} more not ready for discovery.
            </Text>
          )}
        </>
      )}
    </Stack>
  )
}
