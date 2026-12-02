import type { BookPageSection } from '../book/bookPageSections'
import { BookGraphSection } from './BookGraphSection'

/** The "Knowledge graph" section of the book page. */
export const graphBookPageSection: BookPageSection = {
  id: 'knowledge-graph',
  area: 'body',
  component: ({ book }) => <BookGraphSection bookId={book.id} />,
}
