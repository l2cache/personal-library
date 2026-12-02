import { Accordion, Alert, Anchor, Badge, Group, Loader, Stack, Text, Title } from '@mantine/core'
import { useState } from 'react'
import { Link } from 'react-router'
import type { SummaryNode, SummaryOverview } from '../../api/client'
import { SummaryBlock } from './SummaryBlock'
import { stateMessage, useSummaries, useSummaryBranch } from './useSummaries'

/** The section tree grouped for reading: a part is a heading, every other top section opens as one group. */
interface SectionGroup {
  node: SummaryNode
  /** The sections below the group's top section, in reading order. */
  below: SummaryNode[]
}

interface Heading {
  node: SummaryNode
  groups: SectionGroup[]
}

/** Groups the flat, ordered nodes: sections below a part are the part's groups, the rest are groups of their own. */
export function groupNodes(nodes: SummaryNode[]): (Heading | SectionGroup)[] {
  const byId = new Map(nodes.map((n) => [n.sectionId, n]))
  const topOf = (node: SummaryNode): SummaryNode => {
    let current = node
    for (let guard = 0; guard < 64; guard++) {
      const parent = current.parentId ? byId.get(current.parentId) : undefined
      if (!parent || parent.kind === 'PART') return current
      current = parent
    }
    return current
  }
  const result: (Heading | SectionGroup)[] = []
  const groups = new Map<string, SectionGroup>()
  const headings = new Map<string, Heading>()
  for (const node of nodes) {
    if (node.kind === 'PART') {
      const heading: Heading = { node, groups: [] }
      headings.set(node.sectionId, heading)
      // a part inside a part is rare; it is shown as a heading of its own
      result.push(heading)
      continue
    }
    const top = topOf(node)
    if (top.sectionId === node.sectionId) {
      const group: SectionGroup = { node, below: [] }
      groups.set(node.sectionId, group)
      const parent = node.parentId ? headings.get(node.parentId) : undefined
      if (parent) parent.groups.push(group)
      else result.push(group)
    } else {
      groups.get(top.sectionId)?.below.push(node)
    }
  }
  return result
}

function pageText(node: SummaryNode): string {
  if (node.pdfPage == null) return ''
  return node.printedPage ? `p. ${node.printedPage} · PDF ${node.pdfPage}` : `PDF ${node.pdfPage}`
}

function ReadLink({ bookId, node }: { bookId: string; node: SummaryNode }) {
  if (node.pdfPage == null) return null
  return (
    <Anchor component={Link} to={`/books/${bookId}/read?page=${node.pdfPage}`} size="xs" data-testid="read-section">
      Read this section
    </Anchor>
  )
}

/** Why a section has no summary of its own, in words. */
function absenceText(node: SummaryNode): string {
  switch (node.coverage) {
    case 'GAP':
      return `The model could not summarise this section${node.gapReason ? `: ${node.gapReason}` : '.'}`
    case 'FOLDED':
      return 'Too little text for a summary of its own: it is read in the summary of the chapter above.'
    case 'PART':
      return 'A part is not summarised itself; its chapters are.'
    default:
      return 'No summary.'
  }
}

/** The opened group: the summary of its top section and of every section below it. */
/** One section's own summary, read when the group's branch did not hold it. */
function AloneBody({ bookId, sectionId }: { bookId: string; sectionId: string }) {
  const alone = useSummaryBranch(bookId, sectionId, false)
  if (alone.isPending) return <Loader size="xs" aria-label="Loading the summary" />
  const summary = alone.data?.items.find((i) => i.sectionId === sectionId)?.summary
  return summary ? (
    <SummaryBlock summary={summary} />
  ) : (
    <Text size="xs" c="dimmed" data-testid="summary-absent">
      Summary not loaded.
    </Text>
  )
}

/** A section with a summary of its own that the group's branch did not bring: it was cut off or the branch is older. */
function NotLoaded({ bookId, node, truncated }: { bookId: string; node: SummaryNode; truncated: boolean }) {
  const [open, setOpen] = useState(false)
  if (open) return <AloneBody bookId={bookId} sectionId={node.sectionId} />
  return (
    <Group gap="xs">
      <Text size="xs" c="dimmed" data-testid="summary-absent">
        Summary not loaded{truncated ? ': the group is longer than one answer can hold.' : '.'}
      </Text>
      <Anchor component="button" type="button" size="xs" onClick={() => setOpen(true)} data-testid="summary-load-alone">
        Load this summary
      </Anchor>
    </Group>
  )
}

function GroupBody({ bookId, group }: { bookId: string; group: SectionGroup }) {
  const branch = useSummaryBranch(bookId, group.node.sectionId, true)
  if (branch.isPending) return <Loader size="sm" aria-label="Loading summaries" />
  if (branch.isError) {
    return (
      <Alert color="red" title="Summaries unavailable" data-testid="summaries-branch-error">
        {branch.error.message}
      </Alert>
    )
  }
  const items = new Map(branch.data.items.map((i) => [i.sectionId, i]))
  const nodes = [group.node, ...group.below]
  const rootDepth = group.node.depth
  return (
    <Stack gap="md" data-testid="summary-group">
      {nodes.map((node) => {
        const item = items.get(node.sectionId)
        return (
          <Stack key={node.sectionId} gap={4} pl={Math.min((node.depth - rootDepth) * 16, 64)} data-testid="summary-section"
            data-coverage={node.coverage}>
            <Group gap="xs" align="baseline">
              <Text fw={node.depth === rootDepth ? 600 : 500} size="sm" component="h6" m={0}>
                {node.title}
              </Text>
              {node.summaryLevel === 'CHAPTER' && (
                <Badge size="xs" variant="light">
                  Chapter summary
                </Badge>
              )}
              <Text size="xs" c="dimmed">
                {pageText(node)}
              </Text>
              <ReadLink bookId={bookId} node={node} />
            </Group>
            {item?.summary ? (
              <SummaryBlock summary={item.summary} />
            ) : node.coverage === 'SUMMARIZED' ? (
              <NotLoaded bookId={bookId} node={node} truncated={branch.data.truncated} />
            ) : (
              <Text size="xs" c="dimmed" data-testid="summary-absent">
                {absenceText(node)}
              </Text>
            )}
          </Stack>
        )
      })}
      {branch.data.truncated && (
        <Text size="xs" c="dimmed">
          Only the first sections of this group are shown.
        </Text>
      )}
    </Stack>
  )
}

function GroupItem({ bookId, group, open }: { bookId: string; group: SectionGroup; open: boolean }) {
  const node = group.node
  return (
    <Accordion.Item value={node.sectionId} data-testid="summary-group-item">
      <Accordion.Control>
        <Group gap="xs">
          <Text size="sm" fw={500}>
            {node.title}
          </Text>
          {node.coverage === 'GAP' && (
            <Badge size="xs" color="orange" variant="light">
              Not summarised
            </Badge>
          )}
          {node.coverage === 'SUMMARIZED' && node.sampled && (
            <Badge size="xs" color="yellow" variant="light">
              Sample
            </Badge>
          )}
        </Group>
      </Accordion.Control>
      <Accordion.Panel>{open && <GroupBody bookId={bookId} group={group} />}</Accordion.Panel>
    </Accordion.Item>
  )
}

function Tree({ bookId, entries }: { bookId: string; entries: (Heading | SectionGroup)[] }) {
  const [opened, setOpened] = useState<string[]>([])
  const rows: React.ReactNode[] = []
  let pending: SectionGroup[] = []
  const flush = () => {
    if (pending.length === 0) return
    const groups = pending
    pending = []
    rows.push(
      <Accordion
        key={`g-${groups[0]!.node.sectionId}`}
        multiple
        variant="separated"
        order={5}
        value={opened}
        onChange={setOpened}
      >
        {groups.map((g) => (
          <GroupItem key={g.node.sectionId} bookId={bookId} group={g} open={opened.includes(g.node.sectionId)} />
        ))}
      </Accordion>,
    )
  }
  for (const entry of entries) {
    if ('groups' in entry) {
      flush()
      rows.push(
        <Stack key={entry.node.sectionId} gap="xs">
          <Title order={5} data-testid="summary-part">
            {entry.node.title}
          </Title>
          {entry.groups.length > 0 && (
            <Accordion multiple variant="separated" order={5} value={opened} onChange={setOpened}>
              {entry.groups.map((g) => (
                <GroupItem key={g.node.sectionId} bookId={bookId} group={g} open={opened.includes(g.node.sectionId)} />
              ))}
            </Accordion>
          )}
        </Stack>,
      )
    } else {
      pending.push(entry)
    }
  }
  flush()
  return <Stack gap="sm">{rows}</Stack>
}

function Counts({ overview }: { overview: SummaryOverview }) {
  return (
    <Text size="xs" c="dimmed" data-testid="summary-counts">
      {overview.summarised} sections with a summary
      {overview.gaps > 0 ? ` · ${overview.gaps} the model could not summarise` : ''}
    </Text>
  )
}

/**
 * The summaries of a book for reading: the summary of the whole book, then the sections as groups that open to the
 * summary of the chapter and of every section in it. What the stage is doing explains an absence.
 */
export function SummariesPanel({ bookId }: { bookId: string }) {
  const query = useSummaries(bookId)
  if (query.isPending) return <Loader size="sm" />
  if (query.isError) {
    return (
      <Alert color="red" title="Summaries unavailable" data-testid="summaries-error">
        {query.error.message}
      </Alert>
    )
  }
  const overview = query.data
  const message = stateMessage(overview)
  const hasAny = overview.book != null || overview.summarised > 0
  const nothingToShow =
    !hasAny &&
    message === null &&
    overview.gaps === 0 &&
    overview.unplacedSummaries === 0 &&
    overview.strayGaps.length === 0
  if (nothingToShow) return null
  return (
    <Stack gap="sm" data-testid="summaries-section" data-state={overview.state}>
      <Group justify="space-between">
        <Title order={4}>Summaries</Title>
        {hasAny && <Counts overview={overview} />}
      </Group>
      {message !== null && (
        <Alert
          color={overview.state === 'FAILED' ? 'red' : 'blue'}
          variant="light"
          data-testid="summaries-state"
          role="status"
        >
          {message}
        </Alert>
      )}
      {overview.book && (
        <Stack gap={4} data-testid="book-summary">
          <Text fw={600} size="sm">
            The whole book
          </Text>
          <SummaryBlock summary={overview.book} />
        </Stack>
      )}
      {overview.unplacedSummaries > 0 && (
        <Text size="xs" c="dimmed" data-testid="summaries-unplaced">
          {overview.unplacedSummaries} stored summaries belong to an earlier reading of the book and are not shown.
        </Text>
      )}
      {overview.nodes.length > 0 && (hasAny || overview.gaps > 0) && <Tree bookId={bookId} entries={groupNodes(overview.nodes)} />}
      {overview.nodesTruncated && (
        <Text size="xs" c="dimmed">
          The book has more sections than are listed here.
        </Text>
      )}
      {overview.strayGaps.length > 0 && (
        <Text size="xs" c="dimmed" data-testid="summaries-stray-gaps">
          Not summarised: {overview.strayGaps.map((g) => g.title).join(', ')}
        </Text>
      )}
    </Stack>
  )
}
