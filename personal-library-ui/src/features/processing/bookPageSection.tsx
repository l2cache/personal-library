import type { BookPageSection } from '../book/bookPageSections'
import { ProcessingPanel } from './ProcessingPanel'

/** The "Processing" panel of the book page: the stages of the pipeline with live status. */
export const processingBookPageSection: BookPageSection = {
  id: 'processing',
  area: 'body',
  component: ({ book }) => <ProcessingPanel bookId={book.id} />,
}
