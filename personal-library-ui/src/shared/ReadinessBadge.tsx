import { Badge, Group } from '@mantine/core'
import type { IdentificationState } from '../api/client'

interface ReadinessBadgeProps {
  /** Set once the book is catalog-ready. */
  catalogReadyAt: string | null | undefined
  indexingStatus: 'PENDING'
  /** How identification ended; a book the model could not identify is flagged. */
  identificationState?: IdentificationState
}

/** What a reader can do with the book: catalogued, whether it was identified, and whether indexing is pending. */
export function ReadinessBadge({ catalogReadyAt, indexingStatus, identificationState }: ReadinessBadgeProps) {
  if (!catalogReadyAt) {
    return (
      <Badge color="gray" variant="light" data-testid="readiness-badge">
        Processing
      </Badge>
    )
  }
  return (
    <Group gap={4}>
      <Badge color={indexingStatus === 'PENDING' ? 'yellow' : 'green'} variant="light" data-testid="readiness-badge">
        {indexingStatus === 'PENDING' ? 'Catalogued · indexing pending' : 'Catalogued'}
      </Badge>
      {identificationState === 'FALLBACK' && (
        <Badge color="orange" variant="light" data-testid="identification-badge">
          Not identified
        </Badge>
      )}
    </Group>
  )
}
