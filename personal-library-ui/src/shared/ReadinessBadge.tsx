import { Badge } from '@mantine/core'

interface ReadinessBadgeProps {
  /** Set once the book is catalog-ready. */
  catalogReadyAt: string | null | undefined
  indexingStatus: 'PENDING'
}

/** What a reader can do with the book yet: catalogued, and whether indexing is still pending. */
export function ReadinessBadge({ catalogReadyAt, indexingStatus }: ReadinessBadgeProps) {
  if (!catalogReadyAt) {
    return (
      <Badge color="gray" variant="light" data-testid="readiness-badge">
        Processing
      </Badge>
    )
  }
  return (
    <Badge color={indexingStatus === 'PENDING' ? 'yellow' : 'green'} variant="light" data-testid="readiness-badge">
      {indexingStatus === 'PENDING' ? 'Catalogued · indexing pending' : 'Catalogued'}
    </Badge>
  )
}
