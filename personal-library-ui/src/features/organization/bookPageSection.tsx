import { Group, Stack } from '@mantine/core'
import type { BookDetail } from '../../api/client'
import type { BookPageSection } from '../book/bookPageSections'
import { BookCategories } from './BookCategories'
import { CategorySuggestions } from './CategorySuggestions'
import { ClassificationPanel } from './ClassificationPanel'
import { FavoriteToggle, ReadingStatusMenu } from './ReadingControls'
import { TagEditor } from './TagEditor'
import { useReadingState } from './useOrganization'

function OrganizationSection({ book }: { book: BookDetail }) {
  const state = useReadingState(book.id)
  return (
    <Stack gap="md" data-testid="book-organization">
      {state.data && (
        <Group gap="sm">
          <FavoriteToggle bookId={book.id} title={book.title} favorite={state.data.favorite} />
          <ReadingStatusMenu bookId={book.id} title={book.title} status={state.data.readingStatus} size="sm" />
        </Group>
      )}
      <TagEditor bookId={book.id} />
      <BookCategories bookId={book.id} />
      <CategorySuggestions bookId={book.id} />
      <ClassificationPanel bookId={book.id} />
    </Stack>
  )
}

/** Favourite, reading status, tags and categories of the book, below the metadata. */
export const organizationBookPageSection: BookPageSection = {
  id: 'organization',
  area: 'body',
  component: OrganizationSection,
}
