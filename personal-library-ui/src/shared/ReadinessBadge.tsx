import { Badge, Group } from '@mantine/core'
import type { IdentificationState, IndexingStatus } from '../api/client'

interface ReadinessBadgeProps {
  /** Set once the book is catalog-ready. */
  catalogReadyAt: string | null | undefined
  indexingStatus: IndexingStatus
  /** How identification ended; a book the model could not identify is flagged. */
  identificationState?: IdentificationState
}

const INDEXING: Record<IndexingStatus, { color: string; text: string }> = {
  PENDING: { color: 'yellow', text: 'Catalogued · processing queued' },
  RUNNING: { color: 'blue', text: 'Catalogued · processing' },
  AWAITING_BATCH: { color: 'blue', text: 'Catalogued · waiting for model batch' },
  READY: { color: 'green', text: 'Catalogued · text extracted' },
  FAILED: { color: 'red', text: 'Catalogued · processing failed' },
  NO_TEXT_LAYER: { color: 'orange', text: 'Catalogued · no text layer' },
}

/** What a reader can do with the book: catalogued, whether it was identified, and how far processing has come. */
export function ReadinessBadge({ catalogReadyAt, indexingStatus, identificationState }: ReadinessBadgeProps) {
  if (!catalogReadyAt) {
    return (
      <Badge color="gray" variant="light" data-testid="readiness-badge">
        Processing
      </Badge>
    )
  }
  const { color, text } = INDEXING[indexingStatus]
  return (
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
  )
}
