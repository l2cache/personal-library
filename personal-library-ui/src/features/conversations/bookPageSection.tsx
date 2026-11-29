import type { BookPageSection } from '../book/bookPageSections'
import { ExcerptPolicyControl } from './ExcerptPolicyControl'

/** "Excerpts in citations": how much of this book a citation may quote. */
export const conversationsBookPageSection: BookPageSection = {
  id: 'excerpt-policy',
  area: 'body',
  component: ({ book }) => <ExcerptPolicyControl bookId={book.id} />,
}
