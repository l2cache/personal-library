import { Accordion, Alert, Anchor, Badge, Box, Card, Group, SimpleGrid, Stack, Table, Text, Title } from '@mantine/core'
import { useState, type ReactNode } from 'react'
import type { Citation, Comparison, ComparisonDisagreement, ComparisonItem, ComparisonVoice } from '../../api/client'
import { CitationChip } from './CitationChip'
import { EvidencePanel } from './EvidencePanel'

const CATEGORIES = [
  { key: 'definitions', title: 'Definitions' },
  { key: 'assumptions', title: 'Assumptions' },
  { key: 'limitations', title: 'Limitations' },
  { key: 'positions', title: 'Positions' },
] as const

const STANCE_TEXT: Record<NonNullable<ComparisonDisagreement['stance']>, string> = {
  CONFLICTING: 'conflicting',
  ALTERNATIVE: 'alternative approaches that can both hold',
  AGREEING: 'agreeing',
  UNRELATED: 'unrelated',
}

/** Why a proposed disagreement is not among the confirmed ones, in words. */
function rejectionText(d: ComparisonDisagreement): string {
  const percent = d.confidence != null ? ` (${Math.round(d.confidence * 100)}%)` : ''
  switch (d.reason) {
    case 'OTHER_STANCE':
      return `Checked against the passages, the two statements are ${d.stance ? STANCE_TEXT[d.stance] : 'not in conflict'}${percent}.`
    case 'NOT_SURE':
      return `The check leaned to a conflict but was not sure enough${percent}.`
    case 'NOT_VERIFIED':
      return `The check could not be made${d.problem ? `: ${d.problem}` : ''}; the disagreement is not confirmed.`
    case 'SIDE_UNSUPPORTED':
      return 'One of the two statements is not supported by its passage, so it cannot carry a disagreement.'
    default:
      return 'Not confirmed.'
  }
}

/** The chips of the citations an item or a side names: matched by ordinal, and only when the label is the item's own. */
function Chips({ ordinals, labels, citations }: { ordinals: number[]; labels?: string[]; citations: Map<number, Citation> }) {
  return (
    <>
      {ordinals.map((ordinal) => {
        const citation = citations.get(ordinal)
        if (!citation || (labels && !labels.includes(citation.label))) return null
        return <CitationChip key={ordinal} citation={citation} />
      })}
    </>
  )
}

function Item({ item, citations }: { item: ComparisonItem; citations: Map<number, Citation> }) {
  return (
    <Text size="sm" data-testid="comparison-item" data-support={item.support}>
      {item.term && <strong>{item.term}: </strong>}
      {item.text}
      <Chips ordinals={item.citations} labels={item.labels} citations={citations} />
      {item.support === 'UNSUPPORTED' && (
        <Badge size="xs" color="orange" variant="filled" ml={4} tt="none" data-testid="item-unsupported">
          not supported by the passage
        </Badge>
      )}
    </Text>
  )
}

function Column({
  voice,
  citations,
  leftOut,
  onShowLeftOut,
}: {
  voice: ComparisonVoice
  citations: Map<number, Citation>
  leftOut: number
  onShowLeftOut: () => void
}) {
  const hasItems = CATEGORIES.some(({ key }) => voice[key].length > 0)
  return (
    <Card withBorder padding="sm" data-testid="voice-column" data-voice={voice.key}>
      <Stack gap="xs">
        <Box>
          <Title order={5}>{voice.name}</Title>
          <Text size="xs" c="dimmed">
            {voice.books.map((b) => b.title).join('; ')}
          </Text>
        </Box>
        {!voice.hasEvidence ? (
          <Text size="sm" c="dimmed" data-testid="voice-empty">
            No relevant passage was found in this author&apos;s books.
          </Text>
        ) : !hasItems ? (
          <Text size="sm" c="dimmed" data-testid="voice-nothing-extracted">
            Nothing could be extracted from this author&apos;s passages
            {leftOut > 0 ? (
              <>
                {' '}
                (
                <Anchor component="button" type="button" size="sm" onClick={onShowLeftOut} data-testid="show-left-out">
                  {leftOut} {leftOut === 1 ? 'statement' : 'statements'} left out
                </Anchor>
                )
              </>
            ) : null}
            .
          </Text>
        ) : (
          CATEGORIES.map(({ key, title }) =>
            voice[key].length === 0 ? null : (
              <Stack gap={4} key={key} data-testid={`category-${key}`}>
                <Text size="xs" fw={700} tt="uppercase" c="dimmed">
                  {title}
                </Text>
                {voice[key].map((item) => (
                  <Item key={item.id} item={item} citations={citations} />
                ))}
              </Stack>
            ),
          )
        )}
      </Stack>
    </Card>
  )
}

function Side({ side, citations }: { side: ComparisonDisagreement['left']; citations: Map<number, Citation> }) {
  return (
    <Stack gap={2}>
      <Text size="xs" fw={600}>
        {side.authorName}
      </Text>
      <Text size="sm">
        {side.text}
        <Chips ordinals={side.citations} citations={citations} />
      </Text>
    </Stack>
  )
}

function names(list: string[], total: number): string {
  return list.join('; ') + (total > list.length ? `; and ${total - list.length} more` : '')
}

/** What is said before the columns about how the authors relate. */
function Banner({ comparison }: { comparison: Comparison }) {
  const named = comparison.authors.filter((v) => v.hasEvidence)
  const set = comparison.authors.filter((v) => CATEGORIES.some(({ key }) => v[key].length > 0)).map((v) => v.name)
  if (comparison.outcome === 'NOTHING_FOUND') {
    return (
      <Alert color="gray" title="Nothing to compare" data-testid="comparison-banner" data-kind="nothing">
        None of the selected books has a passage that bears on this question, so there is nothing to compare.
      </Alert>
    )
  }
  if (comparison.outcome === 'INCOMPLETE') {
    return (
      <Alert color="yellow" title="Not enough to compare" data-testid="comparison-banner" data-kind="incomplete">
        {set.length > 0 ? `Only ${set.join(', ')} could be set out` : 'No author could be set out'}: the passages of the
        other authors gave no statement that kept its citations to its own author&apos;s books, so there is nothing to set
        against.
      </Alert>
    )
  }
  if (comparison.outcome === 'ONE_SIDED') {
    return (
      <Alert color="yellow" title="Only one author addresses this" data-testid="comparison-banner" data-kind="one-sided">
        Only {named[0]?.name ?? 'one author'} has passages on this question; the other authors have none, so nothing is set
        against it. What the author says is shown below.
      </Alert>
    )
  }
  if (comparison.topicRelation === 'DIFFERENT_TOPICS') {
    return (
      <Alert color="blue" title="These authors do not address the same topic" data-testid="comparison-banner" data-kind="different">
        {comparison.relationNote ?? 'Their passages are about different subjects, so there is nothing to set side by side.'}
      </Alert>
    )
  }
  return comparison.relationNote ? (
    <Text size="sm" data-testid="comparison-banner" data-kind="relation">
      {comparison.relationNote}
    </Text>
  ) : null
}

/**
 * The structured result of a comparison of authors: what each author says (definitions, assumptions, limitations,
 * positions) in a column of its own, the disagreements the check confirmed with each side's citations, those it did not
 * confirm with the reason, what was left out, and the evidence of each author on its own. Everything comes from the stored
 * comparison and the citations of the same answer.
 */
export function ComparisonView({ comparison, citations }: { comparison: Comparison; citations: Citation[] }) {
  const byOrdinal = new Map(citations.map((c) => [c.ordinal, c]))
  const cover = comparison.coverage
  const checks = comparison.checks
  const columns = Math.min(Math.max(comparison.authors.length, 1), 3)
  const [open, setOpen] = useState<string[]>([])
  const showLeftOut = () => setOpen((current) => (current.includes('dropped') ? current : [...current, 'dropped']))
  const notes: ReactNode[] = []
  if (cover.omittedCount > 0) {
    notes.push(
      <Text size="sm" key="omitted" data-testid="coverage-omitted">
        Not compared, because one comparison holds at most {cover.maxAuthors} authors: {names(cover.omitted, cover.omittedCount)}.
      </Text>,
    )
  }
  if (cover.withoutEvidenceCount > 0) {
    notes.push(
      <Text size="sm" key="without" data-testid="coverage-without">
        No relevant passage was found in the books of: {names(cover.withoutEvidence, cover.withoutEvidenceCount)}.
      </Text>,
    )
  }
  return (
    <Stack gap="sm" data-testid="comparison-view" data-outcome={comparison.outcome}>
      {comparison.topic && comparison.outcome !== 'NOTHING_FOUND' && <Title order={4}>{comparison.topic}</Title>}
      <Banner comparison={comparison} />
      {comparison.outcome !== 'NOTHING_FOUND' && (
        <SimpleGrid cols={{ base: 1, md: columns }} data-testid="voice-columns">
          {comparison.authors.map((voice) => (
            <Column
              key={voice.key}
              voice={voice}
              citations={byOrdinal}
              leftOut={comparison.droppedItems.filter((d) => d.author === voice.key).length}
              onShowLeftOut={showLeftOut}
            />
          ))}
        </SimpleGrid>
      )}
      {notes}
      {comparison.outcome === 'COMPARED' && (
        <Stack gap={4} data-testid="disagreements">
          <Title order={5}>Disagreements</Title>
          {checks.claimCheck !== 'DONE' && (
            <Text size="xs" c="orange.8" data-testid="disagreements-unchecked">
              The statements were not checked against their passages in this grounding mode, so a disagreement rests on the
              check of the two statements alone.
            </Text>
          )}
          {comparison.disagreements.length === 0 ? (
            <Text size="sm" c="dimmed" data-testid="no-disagreements">
              {checks.stanceCheck === 'UNAVAILABLE'
                ? 'No disagreement could be confirmed: the check was not available.'
                : 'No disagreement between these authors was confirmed.'}
            </Text>
          ) : (
            <Table withTableBorder>
              <Table.Thead>
                <Table.Tr>
                  <Table.Th>Point</Table.Th>
                  <Table.Th>One side</Table.Th>
                  <Table.Th>The other side</Table.Th>
                </Table.Tr>
              </Table.Thead>
              <Table.Tbody>
                {comparison.disagreements.map((d) => (
                  <Table.Tr key={d.id} data-testid="disagreement-row">
                    <Table.Td>
                      <Text size="sm" fw={500}>
                        {d.topic}
                      </Text>
                      <Text size="xs" c="dimmed">
                        {d.summary}
                      </Text>
                    </Table.Td>
                    <Table.Td>
                      <Side side={d.left} citations={byOrdinal} />
                    </Table.Td>
                    <Table.Td>
                      <Side side={d.right} citations={byOrdinal} />
                    </Table.Td>
                  </Table.Tr>
                ))}
              </Table.Tbody>
            </Table>
          )}
        </Stack>
      )}
      {(comparison.rejectedDisagreements.length > 0 || comparison.droppedItems.length > 0) && (
        <Accordion variant="contained" multiple value={open} onChange={setOpen} data-testid="comparison-left-out">
          {comparison.rejectedDisagreements.length > 0 && (
            <Accordion.Item value="rejected">
              <Accordion.Control data-testid="rejected-control">
                Proposed disagreements that were not confirmed ({comparison.rejectedDisagreements.length})
              </Accordion.Control>
              <Accordion.Panel>
                <Stack gap="sm">
                  {comparison.rejectedDisagreements.map((d) => (
                    <Stack gap={2} key={d.id} data-testid="rejected-disagreement" data-reason={d.reason ?? ''}>
                      <Text size="sm" fw={500}>
                        {d.topic}
                      </Text>
                      <Side side={d.left} citations={byOrdinal} />
                      <Side side={d.right} citations={byOrdinal} />
                      <Text size="xs" c="orange.8">
                        {rejectionText(d)}
                      </Text>
                    </Stack>
                  ))}
                </Stack>
              </Accordion.Panel>
            </Accordion.Item>
          )}
          {comparison.droppedItems.length > 0 && (
            <Accordion.Item value="dropped">
              <Accordion.Control data-testid="dropped-control">
                Statements left out ({comparison.droppedItems.length})
              </Accordion.Control>
              <Accordion.Panel>
                <Stack gap={4}>
                  {comparison.droppedItems.map((d, i) => (
                    <Text size="sm" key={i} data-testid="dropped-item">
                      {d.text || '(no text)'}{' '}
                      <Text span size="xs" c="dimmed">
                        {DROP_TEXT[d.reason]}
                        {d.detail ? ` (${d.detail})` : ''}
                      </Text>
                    </Text>
                  ))}
                </Stack>
              </Accordion.Panel>
            </Accordion.Item>
          )}
        </Accordion>
      )}
      {comparison.outcome !== 'NOTHING_FOUND' && (
        <Stack gap={4}>
          <Title order={5}>Evidence by author</Title>
          <EvidencePanel voices={comparison.authors} citations={citations} />
        </Stack>
      )}
      <Group gap="xs" data-testid="comparison-checks">
        <Text size="xs" c="dimmed">
          {checks.claimCheck === 'DONE'
            ? `${checks.itemsChecked} statements checked against their passages${checks.repaired ? ', one repair pass made' : ''}`
            : checks.claimCheck === 'UNAVAILABLE'
              ? `The statements could not be checked against their passages${checks.claimCheckReason ? ` (${checks.claimCheckReason})` : ''}`
              : 'The statements were not checked by a model in this grounding mode'}
          {checks.foreignCitationsRemoved > 0 ? `; ${checks.foreignCitationsRemoved} citation(s) of another author's book removed` : ''}.
        </Text>
      </Group>
    </Stack>
  )
}

const DROP_TEXT: Record<Comparison['droppedItems'][number]['reason'], string> = {
  NO_OWN_CITATION: 'cited no passage of its own author',
  UNKNOWN_AUTHOR: 'named no author of this comparison',
  EMPTY_TEXT: 'had no text',
  INVALID: 'named no author of this comparison or had no text',
  OVER_LIMIT: 'beyond the number of statements one author keeps in a category',
  REMOVED_BY_REPAIR: 'removed because the passages do not support it',
  DUPLICATE: 'repeats another statement of the same author',
}
