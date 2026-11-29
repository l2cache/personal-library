import type { ScopeDocument, ScopeKind, ScopeResolution } from '../../api/client'

/** The five ways to say which books a question may consult, in the order the picker offers them. */
export const SCOPE_KINDS: { kind: ScopeKind; label: string; hint: string }[] = [
  { kind: 'LIBRARY', label: 'Entire library', hint: 'every book that is ready for questions' },
  { kind: 'COLLECTION', label: 'Collection', hint: 'the books of one collection, as they are when you ask' },
  { kind: 'SELECTED_BOOKS', label: 'Selected books', hint: 'books you pick' },
  { kind: 'BOOK', label: 'One book', hint: 'a single book' },
  { kind: 'SECTION', label: 'Chapter or section', hint: 'a chapter or section of one book, with what is below it' },
]

/** A scope of the kind with nothing chosen yet. */
export function emptyScope(kind: ScopeKind): ScopeDocument {
  return { kind }
}

/** Whether the scope names everything its kind needs, so the service can be asked what it means. */
export function isComplete(scope: ScopeDocument): boolean {
  switch (scope.kind) {
    case 'LIBRARY':
      return true
    case 'COLLECTION':
      return !!scope.collectionId
    case 'SELECTED_BOOKS':
      return (scope.bookIds?.length ?? 0) > 0
    case 'BOOK':
      return !!scope.bookId
    case 'SECTION':
      return !!scope.bookId && (!!scope.sectionId || !!scope.locator)
  }
}

/** Why a book of the scope is not consulted, in words. */
export const EXCLUSION_LABEL: Record<NonNullable<ScopeResolution['excluded']>[number]['reason'], string> = {
  NOT_IN_LIBRARY: 'not in the library',
  INDEXING_IN_PROGRESS: 'still being processed',
  INDEXING_FAILED: 'indexing failed',
  NO_TEXT_LAYER: 'no text layer',
  NOT_EMBEDDED_IN_SPACE: 'not embedded for questions yet',
  NOTHING_TO_INDEX: 'nothing to search',
  PASSAGES_OUTDATED: 'being rebuilt',
}

/**
 * The scope as a link parameter set (the search page and the composer can be opened already scoped): `?book=<id>`,
 * `?book=<id>&section=<id>`, `?collection=<id>` or `?books=<id>&books=<id>`.
 */
export function scopeFromParams(params: URLSearchParams): ScopeDocument | null {
  const book = params.get('book')
  const section = params.get('section')
  if (book && section) return { kind: 'SECTION', bookId: book, sectionId: section }
  if (book) return { kind: 'BOOK', bookId: book }
  const collection = params.get('collection')
  if (collection) return { kind: 'COLLECTION', collectionId: collection }
  const books = params.getAll('books')
  if (books.length > 0) return { kind: 'SELECTED_BOOKS', bookIds: books }
  return null
}
