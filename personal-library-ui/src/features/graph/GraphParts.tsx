import { Alert, Box, Button, Group, ScrollArea, Stack, Table, Text } from '@mantine/core'
import { useState, type ReactNode } from 'react'
import { ApiProblem } from '../../api/client'
import { RunNotes } from '../discovery/RunNotes'
import type { DiscoveryNote } from '../../api/client'

export interface LegendItem {
  key: string
  label: string
  help?: string
  color: string
  /** How the sample is drawn: a filled dot, a ring, or a line. */
  sample: 'dot' | 'ring' | 'line' | 'dashed-ring'
  lineStyle?: 'solid' | 'dashed' | 'dotted'
  arrow?: boolean
}

/** A line of keys: what a colour, a ring or a line style means. */
export function Legend({ title, items }: { title: string; items: LegendItem[] }) {
  if (items.length === 0) return null
  return (
    <Stack gap={4} data-testid="graph-legend" role="group" aria-label={title}>
      <Text size="xs" fw={600} c="dimmed">
        {title}
      </Text>
      {items.map((item) => (
        <Group key={item.key} gap={8} wrap="nowrap" title={item.help} data-testid="legend-item">
          <Sample item={item} />
          <Text size="xs">{item.label}</Text>
        </Group>
      ))}
    </Stack>
  )
}

function Sample({ item }: { item: LegendItem }) {
  if (item.sample === 'line') {
    return (
      <svg width="30" height="10" aria-hidden="true">
        <line x1="1" y1="5" x2={item.arrow ? 24 : 29} y2="5" stroke={item.color} strokeWidth="2.5" strokeDasharray={item.lineStyle === 'dashed' ? '6 3' : item.lineStyle === 'dotted' ? '2 3' : undefined} />
        {item.arrow && <polygon points="23,1 29,5 23,9" fill={item.color} />}
      </svg>
    )
  }
  return (
    <svg width="30" height="12" aria-hidden="true">
      <circle cx="15" cy="6" r={item.sample === 'dot' ? 5 : 4} fill={item.sample === 'dot' ? item.color : 'none'} stroke={item.color} strokeWidth={item.sample === 'dot' ? 0 : 2} strokeDasharray={item.sample === 'dashed-ring' ? '3 2' : undefined} />
    </svg>
  )
}

/** The reason a read failed, as the service gave it. */
export function GraphError({ error, onRetry, what }: { error: unknown; onRetry?: () => void; what: string }) {
  const detail = error instanceof ApiProblem ? error.message : 'The service could not be reached.'
  return (
    <Alert color="red" title={`${what} could not be loaded`} data-testid="graph-error">
      <Group gap="sm">
        <Text size="sm">{detail}</Text>
        {onRetry && (
          <Button size="compact-sm" variant="light" onClick={onRetry}>
            Try again
          </Button>
        )}
      </Group>
    </Alert>
  )
}

export function GraphNotes({ notes, extra = [] }: { notes: DiscoveryNote[]; extra?: string[] }) {
  return (
    <Stack gap={6}>
      {extra.map((line) => (
        <Alert key={line} color="gray" variant="light" p="xs" data-testid="graph-cut">
          <Text size="sm">{line}</Text>
        </Alert>
      ))}
      <RunNotes notes={notes} />
    </Stack>
  )
}

export interface TableNode {
  id: string
  label: string
  detail: ReactNode
}
export interface TableEdge {
  id: string
  from: string
  to: string
  kind: string
  detail: ReactNode
}

const ROWS = 200

/** The same nodes and edges as a pair of tables with buttons: the alternative for keyboards and screen readers. */
export function GraphTables({
  nodes,
  edges,
  selectedId,
  onSelectNode,
  onSelectEdge,
  nodeHeading = 'Book',
  edgeAction = 'Select',
}: {
  nodes: TableNode[]
  edges: TableEdge[]
  selectedId: string | null
  onSelectNode: (id: string) => void
  onSelectEdge?: (id: string) => void
  nodeHeading?: string
  edgeAction?: string
}) {
  const [moreNodes, setMoreNodes] = useState(false)
  const [moreEdges, setMoreEdges] = useState(false)
  const shownNodes = moreNodes ? nodes : nodes.slice(0, ROWS)
  const shownEdges = moreEdges ? edges : edges.slice(0, ROWS)
  const label = new Map(nodes.map((n) => [n.id, n.label]))
  return (
    <Stack gap="md" data-testid="graph-tables">
      <Box>
        <Text fw={600} size="sm" mb={4}>
          {nodeHeading}s ({nodes.length})
        </Text>
        <ScrollArea.Autosize mah={420}>
          <Table striped stickyHeader data-testid="graph-node-table">
            <Table.Thead>
              <Table.Tr>
                <Table.Th>{nodeHeading}</Table.Th>
                <Table.Th>Details</Table.Th>
              </Table.Tr>
            </Table.Thead>
            <Table.Tbody>
              {shownNodes.map((node) => (
                <Table.Tr key={node.id} data-testid="graph-node-row" data-selected={node.id === selectedId}>
                  <Table.Td>
                    <Button variant={node.id === selectedId ? 'light' : 'subtle'} size="compact-sm" onClick={() => onSelectNode(node.id)} styles={{ label: { whiteSpace: 'normal', textAlign: 'left' } }}>
                      {node.label}
                    </Button>
                  </Table.Td>
                  <Table.Td>{node.detail}</Table.Td>
                </Table.Tr>
              ))}
            </Table.Tbody>
          </Table>
        </ScrollArea.Autosize>
        {nodes.length > shownNodes.length && (
          <Button size="compact-sm" variant="subtle" onClick={() => setMoreNodes(true)}>
            Show all {nodes.length}
          </Button>
        )}
      </Box>
      <Box>
        <Text fw={600} size="sm" mb={4}>
          Links ({edges.length})
        </Text>
        <ScrollArea.Autosize mah={420}>
          <Table striped stickyHeader data-testid="graph-edge-table">
            <Table.Thead>
              <Table.Tr>
                <Table.Th>From</Table.Th>
                <Table.Th>Kind</Table.Th>
                <Table.Th>To</Table.Th>
                <Table.Th>Details</Table.Th>
              </Table.Tr>
            </Table.Thead>
            <Table.Tbody>
              {shownEdges.map((edge) => (
                <Table.Tr key={edge.id} data-testid="graph-edge-row" data-kind={edge.kind}>
                  <Table.Td>{label.get(edge.from) ?? edge.from}</Table.Td>
                  <Table.Td>{edge.kind}</Table.Td>
                  <Table.Td>{label.get(edge.to) ?? edge.to}</Table.Td>
                  <Table.Td>
                    <Group gap="xs">
                      <Text size="sm">{edge.detail}</Text>
                      {onSelectEdge && (
                        <Button size="compact-xs" variant="subtle" onClick={() => onSelectEdge(edge.id)}>
                          {edgeAction}
                        </Button>
                      )}
                    </Group>
                  </Table.Td>
                </Table.Tr>
              ))}
            </Table.Tbody>
          </Table>
        </ScrollArea.Autosize>
        {edges.length > shownEdges.length && (
          <Button size="compact-sm" variant="subtle" onClick={() => setMoreEdges(true)}>
            Show all {edges.length}
          </Button>
        )}
      </Box>
    </Stack>
  )
}
