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
  /** Also say, below the badge, in which embedding space and since when the book is ready for questions. */
  detail?: boolean
}

const INDEXING: Record<IndexingStatus, { color: string; text: string }> = {
  PENDING: { color: 'yellow', text: 'Catalogued · processing queued' },
  RUNNING: { color: 'blue', text: 'Catalogued · processing' },
  AWAITING_BATCH: { color: 'blue', text: 'Catalogued · indexing pending (batch)' },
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
        {identificationState === 'FALLBACK' && (
          <Badge color="orange" variant="light" data-testid="identification-badge">
            Not identified
          </Badge>
        )}
      </Group>
      {ready && detail && (
        <Text size="xs" c="dimmed" data-testid="readiness-detail">
          Embedded in {questions.space} · {formatInstant(questions.readyAt)}
        </Text>
      )}
    </Stack>
  )
}
