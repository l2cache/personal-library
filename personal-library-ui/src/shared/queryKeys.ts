/**
 * The TanStack Query keys of the server data, in one place so a hook that refreshes data it does not own (processing
 * refreshes the library and the book page, organisation refreshes the grid) never spells another feature's key by
 * hand. A change of a key shape is made here and the refreshing code follows.
 */
export const queryKeys = {
  /** The graph views: the library map of one scope, a book's dependencies and concept map, a concept's neighbourhood. */
  graphMap: (collectionId: string, categoryId: string, perBook: number) =>
    ['graph', 'map', collectionId, categoryId, perBook] as const,
  graphDependencies: (bookId: string, depth: number) => ['graph', 'dependencies', bookId, depth] as const,
  graphConcepts: (bookId: string, limit: number) => ['graph', 'concepts', bookId, limit] as const,
  graphNeighbourhood: (conceptId: string) => ['graph', 'neighbourhood', conceptId] as const,
  /** Every query about books: lists and single books. */
  books: ['books'] as const,
  /** All cached library lists, whatever their criteria. */
  bookLists: ['books', 'list'] as const,
  /** The library list of one set of criteria, in their query-string form. */
  bookList: (params: string) => ['books', 'list', params] as const,
  /** One book. */
  book: (bookId: string) => ['books', bookId] as const,
  /** The tags of one book. */
  bookTags: (bookId: string) => ['books', bookId, 'tags'] as const,
  /** The categories of one book. */
  bookCategories: (bookId: string) => ['books', bookId, 'categories'] as const,
  /** The category suggestions of one book. */
  bookCategorySuggestions: (bookId: string) => ['books', bookId, 'category-suggestions'] as const,
  /** What the last classification run of one book found. */
  bookClassification: (bookId: string) => ['books', bookId, 'classification'] as const,
  /** The favourite flag and reading status of one book. */
  bookReadingState: (bookId: string) => ['books', bookId, 'reading-state'] as const,
  /** The processing state of one book. */
  bookProcessing: (bookId: string) => ['books', bookId, 'processing'] as const,
  /** The printed page labels of one book. */
  bookPages: (bookId: string) => ['books', bookId, 'pages'] as const,
  /** The chapters and sections of one book. */
  bookSections: (bookId: string) => ['books', bookId, 'sections'] as const,
  /** The summaries of one book, and the texts of the summaries of one section (and the sections below it). */
  bookSummaries: (bookId: string) => ['books', bookId, 'summaries'] as const,
  bookSummaryBranch: (bookId: string, sectionId: string, subtree: boolean) =>
    ['books', bookId, 'summaries', sectionId, subtree] as const,
  /** The works a book refers to, and the books that refer to it. */
  bookReferences: (bookId: string) => ['books', bookId, 'references'] as const,
  bookCitedBy: (bookId: string) => ['books', bookId, 'cited-by'] as const,
  /** The books related to a book, the books that overlap it and the overlap of two books. */
  bookRelated: (bookId: string, ready: boolean) => ['books', bookId, 'related', ready] as const,
  bookOverlaps: (bookId: string) => ['books', bookId, 'overlaps'] as const,
  bookPairOverlap: (a: string, b: string) => ['discovery', 'overlap', a, b] as const,
  /** The works a book refers to, and the books that refer to it. */
  /** One citation (the reader reads it for the rectangles and the card). */
  citation: (id: string) => ['citations', id] as const,
  /** The rectangles of a character range of a book, for a passage that is not a citation. */
  passageHighlight: (bookId: string, generation: number, start: number, end: number) =>
    ['books', bookId, 'highlight', generation, start, end] as const,
  /** Every cached tag query (vocabulary, suggestions, search, by ids). */
  tags: ['tags'] as const,
  tagSuggestions: (text: string) => ['tags', 'suggest', text] as const,
  tagSearch: (text: string) => ['tags', 'search', text] as const,
  tagsByIds: (ids: string[]) => ['tags', 'ids', ids] as const,
  /** The category tree. */
  categories: ['categories'] as const,
  /** The proposed shelves, and the books of one shelf. */
  suggestedShelves: ['category-suggestions', 'shelves'] as const,
  shelfBooks: (path: string) => ['category-suggestions', 'shelves', 'books', path] as const,
  /** Every cached collection query (list, one collection, its books). */
  collections: ['collections'] as const,
  /** Every cached list of collections, whatever the kind filter. */
  collectionLists: ['collections', 'list'] as const,
  collectionList: (kind: string) => ['collections', 'list', kind] as const,
  collection: (id: string) => ['collections', 'one', id] as const,
  collectionBooks: (id: string) => ['collections', 'books', id] as const,
  /** The manual collections that hold one book. */
  bookCollections: (bookId: string) => ['books', bookId, 'collections'] as const,
  /** What discovery can use now. */
  discoveryOverview: ['discovery', 'overview'] as const,
  concepts: (query: string, shared: boolean) => ['concepts', 'list', query, shared] as const,
  conceptChapters: (id: string) => ['concepts', 'chapters', id] as const,
  authorList: (text: string) => ['authors', 'list', text] as const,
  authorsByIds: (ids: string[]) => ['authors', 'ids', ids] as const,
  author: (id: string) => ['authors', 'one', id] as const,
}

/** Whether a query key belongs to a library list (as opposed to one book), whatever parameters the list has. */
export function isBookListKey(key: readonly unknown[]): boolean {
  return key[0] === 'books' && (key.length === 1 || key[1] === 'list')
}
