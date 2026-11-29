import { Button } from '@mantine/core'
import { Link } from 'react-router'
import type { BookPageSection } from '../book/bookPageSections'

/** "Search inside": opens the search page with this book as the scope. */
export const searchBookPageSection: BookPageSection = {
  id: 'search',
  area: 'actions',
  component: ({ book }) => (
    <Button component={Link} to={`/search?book=${book.id}`} variant="default">
      Search inside
    </Button>
  ),
}
