import { Button } from '@mantine/core'
import { Link } from 'react-router'
import type { BookPageSection } from '../book/bookPageSections'

/** The "Read" action of the book page: opens the integrated reader on the first page. */
export const readerBookPageSection: BookPageSection = {
  id: 'reader',
  area: 'actions',
  component: ({ book }) => (
    <Button component={Link} to={`/books/${book.id}/read`}>
      Read
    </Button>
  ),
}
