import { Badge, Group, Stack, Text } from '@mantine/core'
import type { IdentificationState, IndexingStatus } from '../api/client'
import { formatInstant } from './format'

interface ReadinessBadgeProps {
  /** Set once the book is catalog-ready. */
  catalogReadyAt: string | null | undefined
  indexingStatus: IndexingStatus
  /** How identification ended; a book the model could not identify is flagged. */
  identificationState?: IdentificationState
  /** Set when every passage of the book is embedded in the space that questions are answered from. */
  questions?: { space: string; readyAt: string; empty?: boolean } | null
  /** Set when the book's concepts, references and overlaps are computed: it can be used for discovery. */
  discoveryReadyAt?: string | null
  /** Parts of the book that could not be read when it became ready for discovery; above zero it is ready in part. */
  discoveryGaps?: number | null
  /** Parts left unread because the book has more parts than the extraction reads, of `discoveryParts` in all. */
  discoverySkipped?: number | null
  discoveryParts?: number | null
  /** What the card says while a vendor batch is awaited: when it was submitted and how many requests are answered. */
  batch?: { submittedAt?: string | null; done: number; requests: number } | null
  /** Also say, below the badge, in which embedding space and since when the book is ready for questions. */
  detail?: boolean
}

const INDEXING: Record<IndexingStatus, { color: string; text: string }> = {
  PENDING: { color: 'yellow', text: 'Catalogued · processing queued' },
  RUNNING: { color: 'blue', text: 'Catalogued · processing' },
  AWAITING_BATCH: { color: 'blue', text: 'Catalogued · indexing pending (batch)' },
  BATCH_INCOMPLETE: { color: 'orange', text: 'Catalogued · batch indexing needs your decision' },
  READY: { color: 'yellow', text: 'Catalogued · indexed, not ready for questions' },
  FAILED: { color: 'red', text: 'Catalogued · processing failed' },
  NO_TEXT_LAYER: { color: 'orange', text: 'Catalogued · no text layer' },
}

/** What a reader can do with the book: catalogued, whether it was identified, and how far processing has come. */
export function ReadinessBadge({
  catalogReadyAt,
  indexingStatus,
  identificationState,
  questions,
  discoveryReadyAt,
  discoveryGaps,
  discoverySkipped,
  discoveryParts,
  batch,
  detail,
}: ReadinessBadgeProps) {
  if (!catalogReadyAt) {
    return (
      <Badge color="gray" variant="light" data-testid="readiness-badge">
        Processing
      </Badge>
    )
  }
  const finished = indexingStatus === 'READY' && questions != null
  const nothing = finished && questions.empty === true
  const ready = finished && !nothing
  const gaps = discoveryGaps ?? 0
  const skipped = discoverySkipped ?? 0
  const partial = gaps > 0 || skipped > 0
  const coverage = [
    skipped > 0
      ? `partly read: ${skipped} of ${discoveryParts ?? skipped} parts not read (limit of ${(discoveryParts ?? skipped) - skipped} parts)`
      : '',
    gaps > 0 ? `${gaps} part${gaps === 1 ? '' : 's'} could not be read` : '',
  ].filter(Boolean)
  const { color, text } = nothing
    ? { color: 'gray', text: 'Catalogued · nothing to index' }
    : ready
      ? { color: 'green', text: 'Ready for questions' }
      : INDEXING[indexingStatus]
  return (
    <Stack gap={2}>
      <Group gap={4}>
        <Badge color={color} variant="light" data-testid="readiness-badge">
          {text}
        </Badge>
        {ready && discoveryReadyAt && (
          <Badge
            color={partial ? 'yellow' : 'teal'}
            variant="light"
            data-testid="discovery-badge"
            data-partial={partial ? 'true' : 'false'}
          >
            {partial ? 'Ready for discovery · partly read' : 'Ready for discovery'}
          </Badge>
        )}
        {ready && !discoveryReadyAt && (
          <Badge color="gray" variant="light" data-testid="discovery-pending">
            Discovery pending
          </Badge>
        )}
        {identificationState === 'FALLBACK' && (
          <Badge color="orange" variant="light" data-testid="identification-badge">
            Not identified
          </Badge>
        )}
      </Group>
      {indexingStatus === 'AWAITING_BATCH' && !ready && batch != null && (
        <Text size="xs" c="dimmed" data-testid="batch-hint">
          {batch.submittedAt ? `Batch submitted ${formatInstant(batch.submittedAt)}` : 'Batch submit being confirmed'} ·{' '}
          {batch.done} of {batch.requests} request{batch.requests === 1 ? '' : 's'} done
        </Text>
      )}
      {ready && detail && (
        <Text size="xs" c="dimmed" data-testid="readiness-detail">
          Embedded in {questions.space} · {formatInstant(questions.readyAt)}
          {discoveryReadyAt ? ` · discovery ready ${formatInstant(discoveryReadyAt)}` : ''}
          {discoveryReadyAt && partial ? ` · ${coverage.join('; ')}` : ''}
        </Text>
      )}
    </Stack>
  )
}
