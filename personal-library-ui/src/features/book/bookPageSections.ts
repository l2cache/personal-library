import type { ComponentType } from 'react'
import type { BookDetail } from '../../api/client'
import { collectionsBookPageSection } from '../collections/bookPageSection'
import { conversationsBookPageSection } from '../conversations/bookPageSection'
import { overlapBookPageSection, relatedBooksBookPageSection } from '../discovery/bookPageSection'
import { graphBookPageSection } from '../graph/bookPageSection'
import { knowledgeBookPageSection } from '../knowledge/bookPageSection'
import { contentsBookPageSection } from '../contents/bookPageSection'
import { organizationBookPageSection } from '../organization/bookPageSection'
import { processingBookPageSection } from '../processing/bookPageSection'
import { readerBookPageSection } from '../reader/bookPageSection'
import { summariesBookPageSection } from '../summaries/bookPageSection'
import { searchBookPageSection } from '../search/bookPageSection'

/** A piece of the book page contributed by a feature. */
export interface BookPageSection {
  id: string
  /** `actions` sections sit next to the title (buttons); `body` sections are stacked below the metadata. */
  area: 'actions' | 'body'
  component: ComponentType<{ book: BookDetail }>
}

/**
 * The sections of the book page in display order, one line per contributing feature. A feature exports its section
 * from `features/<name>/bookPageSection.tsx`; nothing else in `features/book` needs to change.
 */
export const bookPageSections: BookPageSection[] = [
  readerBookPageSection,
  searchBookPageSection,
  organizationBookPageSection,
  contentsBookPageSection,
  summariesBookPageSection,
  knowledgeBookPageSection,
  relatedBooksBookPageSection,
  overlapBookPageSection,
  graphBookPageSection,
  processingBookPageSection,
  conversationsBookPageSection,
  collectionsBookPageSection,
]
