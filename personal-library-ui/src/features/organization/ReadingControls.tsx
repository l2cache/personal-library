import { ActionIcon, NativeSelect } from '@mantine/core'
import type { ReadingStatus } from '../../api/client'
import { READING_STATUS_LABELS } from '../../shared/readingStatus'
import { useSetReadingState } from './useOrganization'

/** A star that marks a book as a favourite; the state comes from the caller (card or book page) and follows the answer. */
export function FavoriteToggle({ bookId, title, favorite }: { bookId: string; title: string; favorite: boolean }) {
  const set = useSetReadingState(bookId)
  return (
    <ActionIcon
      variant={favorite ? 'filled' : 'default'}
      color="yellow"
      size="sm"
      aria-pressed={favorite}
      aria-label={favorite ? `Remove ${title} from favorites` : `Add ${title} to favorites`}
      loading={set.isPending}
      onClick={() => set.mutate({ favorite: !favorite })}
      data-testid="favorite-toggle"
    >
      {favorite ? '★' : '☆'}
    </ActionIcon>
  )
}

/** Where the owner stands with a book; choosing a status saves it at once. */
export function ReadingStatusMenu({
  bookId,
  title,
  status,
  size = 'xs',
}: {
  bookId: string
  title: string
  status: ReadingStatus
  size?: 'xs' | 'sm'
}) {
  const set = useSetReadingState(bookId)
  return (
    <NativeSelect
      size={size}
      aria-label={`Reading status of ${title}`}
      value={status}
      disabled={set.isPending}
      error={set.isError ? set.error.message : undefined}
      data={Object.entries(READING_STATUS_LABELS).map(([value, label]) => ({ value, label }))}
      onChange={(event) => set.mutate({ readingStatus: event.currentTarget.value as ReadingStatus })}
      data-testid="reading-status"
    />
  )
}
