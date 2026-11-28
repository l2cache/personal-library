import type { BookPageSection } from '../book/bookPageSections'
import { ContentsPanel } from './ContentsPanel'

/** The "Contents" list of the book page: the chapters and sections with printed and PDF pages. */
export const contentsBookPageSection: BookPageSection = {
  id: 'contents',
  area: 'body',
  component: ({ book }) => <ContentsPanel bookId={book.id} />,
}
