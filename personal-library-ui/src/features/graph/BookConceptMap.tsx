import { Alert, Anchor, Badge, Button, Center, Checkbox, Group, Loader, Paper, Select, Stack, Tabs, Text } from '@mantine/core'
import { useMemo, useRef, useState } from 'react'
import { Link } from 'react-router'
import type { BookConceptNode } from '../../api/client'
import type { GraphCanvasHandle } from './canvasTypes'
import { GraphFrame } from './GraphFrame'
import { GraphError, GraphNotes, GraphTables, Legend } from './GraphParts'
import { drawConceptMap, OWN_CONCEPT_COLOR, RELATION_TYPES, relationMeta, SHARED_CONCEPT_COLOR } from './graphModel'
import { useBookConceptGraph } from './useGraph'

const LIMITS = ['30', '60', '120', '200']

/**
 * The concept map of a book: its most mentioned concepts (size by mentions, an orange ring when other books speak of them too)
 * and the relations the book states between them. A concept opens its place in the reader and the graph of its neighbourhood.
 */
export function BookConceptMap(props: { bookId: string; height?: number | string; showTitle?: boolean }) {
  // another book starts again: no selection of the previous one stays
  return <BookConceptMapOf key={props.bookId} {...props} />
}

function BookConceptMapOf({ bookId, height = 460, showTitle = true }: { bookId: string; height?: number | string; showTitle?: boolean }) {
  const [limit, setLimit] = useState('60')
  const [types, setTypes] = useState<Set<string>>(() => new Set(RELATION_TYPES.map((t) => t.type)))
  const [selected, setSelected] = useState<string | null>(null)
  const [view, setView] = useState<string>('graph')
  const handle = useRef<GraphCanvasHandle | null>(null)
  const query = useBookConceptGraph(bookId, Number(limit))
  const data = query.data
  const drawing = useMemo(() => (data ? drawConceptMap(data, types, selected) : null), [data, types, selected])
  const concepts = useMemo(() => new Map((data?.nodes ?? []).map((c) => [c.id, c])), [data])
  const concept = selected ? concepts.get(selected) : undefined
  const shown = drawing?.edges.length ?? 0

  return (
    <Stack gap="sm" data-testid="book-concept-map">
      <Group justify="space-between" align="flex-end">
        {showTitle && <Text fw={600}>Concept map</Text>}
        <Select
          label="Concepts shown"
          size="xs"
          w={130}
          data={LIMITS}
          value={limit}
          allowDeselect={false}
          onChange={(v) => {
            setLimit(v ?? '60')
            setSelected(null)
          }}
          data-testid="concept-limit"
        />
      </Group>
      {query.isPending && (
        <Center mih={160}>
          <Loader size="sm" />
        </Center>
      )}
      {query.isError && <GraphError error={query.error} what="The concept map" onRetry={() => void query.refetch()} />}
      {data && !data.ready && (
        <Alert color="gray" title="Not ready for discovery yet" data-testid="concepts-not-ready">
          <GraphNotes notes={data.notes} />
        </Alert>
      )}
      {data && data.ready && (
        <>
          <GraphNotes notes={data.notes} />
          {data.nodes.length === 0 ? (
            <Alert color="gray" data-testid="concepts-empty">
              No concept was found in this book.
            </Alert>
          ) : (
            <>
              <Group gap="md" role="group" aria-label="Kinds of relation">
                {RELATION_TYPES.map((meta) => (
                  <Checkbox
                    key={meta.type}
                    label={meta.label}
                    title={meta.help}
                    checked={types.has(meta.type)}
                    onChange={(event) => {
                      const next = new Set(types)
                      if (event.currentTarget.checked) next.add(meta.type)
                      else next.delete(meta.type)
                      setTypes(next)
                    }}
                    data-testid={`relation-${meta.type}`}
                    styles={{ label: { borderBottom: `3px ${meta.lineStyle} ${meta.color}` } }}
                  />
                ))}
              </Group>
              <Text size="sm" c="dimmed" data-testid="concept-counts">
                {data.nodes.length} of {data.concepts} concepts · {shown} of {data.edges.length} relations shown ({data.relations} stated by the book)
              </Text>
              <Tabs value={view} onChange={(v) => setView(v ?? 'graph')} keepMounted={false}>
                <Tabs.List>
                  <Tabs.Tab value="graph">Drawing</Tabs.Tab>
                  <Tabs.Tab value="table" data-testid="concepts-table-tab">
                    Table
                  </Tabs.Tab>
                </Tabs.List>
                <Tabs.Panel value="graph" pt="xs">
                  <Paper withBorder p={0} style={{ overflow: 'hidden' }}>
                    {drawing && (
                      <GraphFrame
                        graph={drawing}
                        layout="force"
                        layoutKey={`${bookId}:${limit}:${[...types].sort().join('')}:${data.nodes.length}`}
                        selectedId={selected}
                        label={`Concept map of the book: ${data.nodes.length} concepts and ${shown} relations; the Table tab lists them`}
                        height={height}
                        onSelectNode={setSelected}
                        handleRef={handle}
                        tooltip={(id) => concepts.get(id)?.name}
                      />
                    )}
                  </Paper>
                  <Group mt="xs" gap="xl" align="flex-start">
                    <Legend
                      title="Concepts"
                      items={[
                        { key: 'own', label: 'Only this book speaks of it', color: OWN_CONCEPT_COLOR, sample: 'dot' },
                        { key: 'shared', label: 'Other books speak of it too (ring)', color: SHARED_CONCEPT_COLOR, sample: 'ring' },
                        { key: 'size', label: 'Larger: more mentions', color: OWN_CONCEPT_COLOR, sample: 'ring' },
                      ]}
                    />
                    <Legend
                      title="Relations"
                      items={RELATION_TYPES.map((m) => ({
                        key: m.type,
                        label: m.label,
                        help: m.help,
                        color: m.color,
                        sample: 'line' as const,
                        lineStyle: m.lineStyle,
                        arrow: m.arrows !== 'none',
                      }))}
                    />
                  </Group>
                </Tabs.Panel>
                <Tabs.Panel value="table" pt="xs">
                  <GraphTables
                    nodeHeading="Concept"
                    nodes={data.nodes.map((c) => ({ id: c.id, label: c.name, detail: `${c.mentions} mentions${c.otherBooks > 0 ? ` · ${c.otherBooks} other books` : ''}` }))}
                    edges={data.edges
                      .filter((e) => types.has(e.type))
                      .map((e) => ({ id: `${e.type}:${e.source}>${e.target}`, from: e.source, to: e.target, kind: relationMeta(e.type).label, detail: e.statedByOthers > 0 ? `also stated by ${e.statedByOthers} other books` : 'stated by this book only' }))}
                    selectedId={selected}
                    onSelectNode={(id) => {
                      setSelected(id)
                      setView('graph')
                    }}
                  />
                </Tabs.Panel>
              </Tabs>
              {concept && <ConceptPanel concept={concept} />}
            </>
          )}
        </>
      )}
    </Stack>
  )
}

function ConceptPanel({ concept }: { concept: BookConceptNode }) {
  return (
    <Paper withBorder p="sm" data-testid="concept-panel">
      <Stack gap={6}>
        <Group justify="space-between" align="flex-start">
          <Text fw={700} data-testid="concept-panel-name">
            {concept.name}
          </Text>
          <Button component={Link} to={`/concepts/${concept.id}/graph`} size="compact-sm" variant="light" data-testid="explore-concept">
            Explore concept
          </Button>
        </Group>
        {concept.description && <Text size="sm">{concept.description}</Text>}
        <Group gap={6}>
          {Object.entries(concept.kinds).map(([kind, count]) => (
            <Badge key={kind} size="sm" variant="light">
              {kind.toLowerCase()} {count}
            </Badge>
          ))}
          <Badge size="sm" variant={concept.otherBooks > 0 ? 'filled' : 'outline'} color={concept.otherBooks > 0 ? 'orange' : 'gray'} data-testid="concept-other-books">
            {concept.otherBooks > 0 ? `also in ${concept.otherBooks} other ${concept.otherBooks === 1 ? 'book' : 'books'}` : 'only in this book'}
          </Badge>
        </Group>
        <Text size="sm">
          <Anchor component={Link} to={concept.place.readerPath} data-testid="concept-reader-link">
            {concept.place.sectionTitle ? `${concept.place.sectionTitle}, ` : ''}p. {concept.place.pdfPage}
          </Anchor>{' '}
          <Text span size="xs" c="dimmed">
            ({concept.place.kind.toLowerCase()}) “{concept.place.statement}”
          </Text>
        </Text>
      </Stack>
    </Paper>
  )
}
