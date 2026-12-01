import type { BookPageSection } from '../book/bookPageSections'
import { BookOverlapSection } from './BookOverlapSection'
import { RelatedBooks } from './RelatedBooks'

/** The "Related books" section of the book page. */
export const relatedBooksBookPageSection: BookPageSection = {
  id: 'related-books',
  area: 'body',
  component: ({ book }) => <RelatedBooks bookId={book.id} ready={Boolean(book.discoveryReadyAt)} />,
}

/** The "Overlap" section of the book page. */
export const overlapBookPageSection: BookPageSection = {
  id: 'overlap',
  area: 'body',
  component: ({ book }) => <BookOverlapSection bookId={book.id} ready={Boolean(book.discoveryReadyAt)} />,
}
