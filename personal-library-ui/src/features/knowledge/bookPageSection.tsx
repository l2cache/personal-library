import type { BookPageSection } from '../book/bookPageSections'
import { ReferencesTab } from './ReferencesTab'

/** The "References" tabs of the book page: the works the author refers to, and the books that refer to this one. */
export const knowledgeBookPageSection: BookPageSection = {
  id: 'references',
  area: 'body',
  component: ({ book }) => <ReferencesTab bookId={book.id} />,
}
