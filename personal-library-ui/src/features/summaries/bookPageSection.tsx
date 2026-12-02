import type { BookPageSection } from '../book/bookPageSections'
import { SummariesPanel } from './SummariesPanel'

/** The "Summaries" section of the book page: the summary of the book and of its chapters and sections, to read. */
export const summariesBookPageSection: BookPageSection = {
  id: 'summaries',
  area: 'body',
  component: ({ book }) => <SummariesPanel bookId={book.id} />,
}
