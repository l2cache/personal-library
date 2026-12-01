import { Anchor, Badge, Group, List, Paper, Stack, Text } from '@mantine/core'
import { Link } from 'react-router'
import type { Citation, DiscoveryRun } from '../../api/client'
import { CitationChip } from '../conversations/CitationChip'
import { BookLine, RunNotes } from './RunNotes'

type Places = NonNullable<DiscoveryRun['subjectBooks']>['books'][number]['places']

/** A result of a discovery query: its notes first, then the ranking, the prerequisites or the books to read next. */
export function RunView({ run }: { run: DiscoveryRun }) {
  return (
    <Stack gap="sm" data-testid="discovery-run" data-kind={run.kind}>
      <RunNotes notes={run.notes} />
      {run.subjectBooks && <SubjectBooksView run={run} />}
      {run.prerequisites && <PrerequisitesView run={run} />}
      {run.nextReads && <NextReadsView run={run} />}
    </Stack>
  )
}

/** The chips of the citations with these ordinals; an ordinal without a citation draws nothing. */
function Chips({ run, ordinals }: { run: DiscoveryRun; ordinals: number[] }) {
  const found = ordinals.map((o) => run.citations.find((c: Citation) => c.ordinal === o)).filter((c): c is Citation => !!c)
  return (
    <>
      {found.map((citation) => (
        <CitationChip key={citation.id} citation={citation} />
      ))}
    </>
  )
}

function PlaceLinks({ places }: { places: Places }) {
  if (places.length === 0) return null
  return (
    <List size="sm" spacing={2} data-testid="places">
      {places.map((place, index) => (
        <List.Item key={index}>
          {place.readerPath ? (
            <Anchor component={Link} to={place.readerPath} size="sm" data-testid="place-link">
              {place.sectionTitle || `PDF p. ${place.pdfPage}`}
            </Anchor>
          ) : (
            <Text component="span" size="sm">
              {place.sectionTitle || `PDF p. ${place.pdfPage}`}
            </Text>
          )}
          <Text component="span" size="sm" c="dimmed">
            {' '}
            · {place.kind.toLowerCase()} · {place.statement}
          </Text>
        </List.Item>
      ))}
    </List>
  )
}

function SubjectBooksView({ run }: { run: DiscoveryRun }) {
  const result = run.subjectBooks!
  return (
    <Stack gap="sm">
      {result.concepts.length > 0 && (
        <Group gap={6} data-testid="matched-concepts">
          <Text size="sm" c="dimmed">
            Concepts of the subject:
          </Text>
          {result.concepts.map((c) => (
            <Badge key={c.id} variant="outline" size="sm">
              {c.name}
            </Badge>
          ))}
        </Group>
      )}
      {result.books.map((entry) => (
        <Paper key={entry.book.id} withBorder p="sm" data-testid="subject-book">
          <Group justify="space-between" wrap="nowrap" align="flex-start">
            <div>
              <Text component="span" c="dimmed" mr="xs">
                {entry.rank}.
              </Text>
              <BookLine book={entry.book} />
            </div>
            <Badge variant="light" data-testid="subject-score" title="How strongly the book bears on the subject, 0 to 1">
              {entry.score.toFixed(2)}
            </Badge>
          </Group>
          <Text size="sm" c="dimmed" mt={4} data-testid="subject-evidence">
            {entry.passages > 0 ? `${entry.passages} passages bear on it` : 'No passage found; the graph knows it'}
            {entry.conceptMentions > 0 ? ` · speaks of ${entry.matchedConcepts.join(', ')} (${entry.conceptMentions} mentions)` : ''}
            <Chips run={run} ordinals={entry.citations} />
          </Text>
          <PlaceLinks places={entry.places} />
        </Paper>
      ))}
      {result.withoutEvidence.length > 0 && (
        <details data-testid="without-evidence">
          <summary>
            <Text component="span" size="sm" c="dimmed">
              Ready books with nothing on this subject ({result.withoutEvidence.length})
            </Text>
          </summary>
          <List size="sm">
            {result.withoutEvidence.map((book) => (
              <List.Item key={book.id}>{book.title}</List.Item>
            ))}
          </List>
        </details>
      )}
    </Stack>
  )
}

const SUPPORT_TEXT = 'not supported by the passage'
const UNCHECKED_TEXT = 'not checked'

/** The mark of a statement the passages contradict (red) or that could not be checked against them (neutral). */
function SupportBadge({ support, testId }: { support: string | undefined | null; testId?: string }) {
  if (support === 'UNSUPPORTED') {
    return (
      <Badge ml="xs" color="red" variant="light" data-testid={testId}>
        {SUPPORT_TEXT}
      </Badge>
    )
  }
  if (support === 'UNCHECKED') {
    return (
      <Badge ml="xs" color="gray" variant="outline" title="The check against the passages could not be made" data-testid={testId ? `${testId}-unchecked` : undefined}>
        {UNCHECKED_TEXT}
      </Badge>
    )
  }
  return null
}

function PrerequisitesView({ run }: { run: DiscoveryRun }) {
  const result = run.prerequisites!
  return (
    <Stack gap="sm">
      {result.targets.length > 0 && (
        <Group gap={6} data-testid="matched-concepts">
          <Text size="sm" c="dimmed">
            Concepts of the topic:
          </Text>
          {result.targets.map((c) => (
            <Badge key={c.id} variant="outline" size="sm">
              {c.name}
            </Badge>
          ))}
        </Group>
      )}
      {result.overview && (
        <Text data-testid="prerequisites-overview">
          {result.overview}
          <Chips run={run} ordinals={result.overviewCitations} />
          <SupportBadge support={result.overviewSupport} testId="overview-support" />
        </Text>
      )}
      {!result.overview && result.overviewStatus === 'NOT_NEEDED' && (
        <Text size="sm" c="dimmed" data-testid="overview-not-needed">
          There is a single prerequisite, so there is no order of learning to describe.
        </Text>
      )}
      {!result.overview && result.overviewStatus === 'NOT_SUPPORTED' && (
        <Text size="sm" c="dimmed" data-testid="overview-not-supported">
          The passages do not support an order of learning, so none is given.
        </Text>
      )}
      {result.steps.map((step) => (
        <Paper key={step.conceptId} withBorder p="sm" ml={(step.depth - 1) * 24} data-testid="prerequisite-step" data-depth={step.depth}>
          <Group gap="xs">
            <Text fw={600} data-testid="step-concept">
              {step.concept}
            </Text>
            <Text size="sm" c="dimmed">
              needed for {step.requiredFor}
              {step.statedBy.length > 0 ? ` · stated by ${step.statedBy.map((b) => b.title).join('; ')}` : ''}
            </Text>
          </Group>
          {step.explanation ? (
            <Text size="sm" mt={4} data-testid="step-explanation">
              {step.explanation}
              <Chips run={run} ordinals={step.citations} />
              <SupportBadge support={step.support} testId="step-unsupported" />
            </Text>
          ) : (
            <Text size="sm" c="dimmed" mt={4}>
              No explanation was written for this step.
            </Text>
          )}
          <PlaceLinks places={step.readIn} />
        </Paper>
      ))}
      {result.steps.length === 0 && result.targetPlaces.length > 0 && (
        <Stack gap={4} data-testid="target-places">
          <Text size="sm" fw={500}>
            Where the topic is explained
          </Text>
          <PlaceLinks places={result.targetPlaces} />
        </Stack>
      )}
    </Stack>
  )
}

const NO_REASON: Record<string, string> = {
  NO_PASSAGE: 'No passage of this book bears on your question; it is listed for the concepts it speaks of.',
  NOT_WRITTEN: 'No reason that its passages support could be written for this book.',
  SYNTHESIS_UNAVAILABLE: 'The reason could not be written because the model could not be asked.',
}

function NextReadsView({ run }: { run: DiscoveryRun }) {
  const result = run.nextReads!
  return (
    <Stack gap="sm">
      {result.reads.map((read) => (
        <Paper key={read.book.id} withBorder p="sm" data-testid="next-read">
          <Group justify="space-between" wrap="nowrap" align="flex-start">
            <div>
              <Text component="span" c="dimmed" mr="xs">
                {read.rank}.
              </Text>
              <BookLine book={read.book} />
            </div>
            <Badge variant="light" title="How strongly the book bears on the question, 0 to 1">
              {read.score.toFixed(2)}
            </Badge>
          </Group>
          {read.reason ? (
            <Text size="sm" mt={4} data-testid="next-read-reason">
              {read.reason}
              <Chips run={run} ordinals={read.citations} />
              <SupportBadge support={read.support} testId="reason-unsupported" />
            </Text>
          ) : (
            <Text size="sm" c="dimmed" mt={4} data-testid="next-read-no-reason" data-status={read.reasonStatus}>
              {NO_REASON[read.reasonStatus] ?? 'No reason was written for this book.'}
            </Text>
          )}
          {read.basis.length > 0 && (
            <Text size="xs" c="dimmed" data-testid="next-read-basis">
              {read.basis.join(' · ')}
            </Text>
          )}
          {read.cautions.map((caution) => (
            <Text key={caution} size="xs" c="orange.8" data-testid="next-read-caution">
              {caution}
            </Text>
          ))}
        </Paper>
      ))}
      {result.withoutEvidence.length > 0 && (
        <details data-testid="next-without-evidence">
          <summary>
            <Text component="span" size="sm" c="dimmed">
              Unfinished books that bear on nothing in your question ({result.withoutEvidence.length})
            </Text>
          </summary>
          <List size="sm">
            {result.withoutEvidence.map((book) => (
              <List.Item key={book.id}>{book.title}</List.Item>
            ))}
          </List>
        </details>
      )}
      {result.excluded.length > 0 && (
        <details data-testid="finished-books">
          <summary>
            <Text component="span" size="sm" c="dimmed">
              Books you finished are not suggested ({result.excluded.length})
            </Text>
          </summary>
          <List size="sm">
            {result.excluded.map((book) => (
              <List.Item key={book.id}>{book.title}</List.Item>
            ))}
          </List>
        </details>
      )}
    </Stack>
  )
}
