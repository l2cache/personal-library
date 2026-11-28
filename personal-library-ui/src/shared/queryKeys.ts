/**
 * The TanStack Query keys of the server data, in one place so a hook that refreshes data it does not own (processing
 * refreshes the library and the book page) never spells another feature's key by hand. A change of a key shape is made
 * here and the refreshing code follows.
 */
export const queryKeys = {
  /** The library list. */
  bookList: ['books'] as const,
  /** One book. */
  book: (bookId: string) => ['books', bookId] as const,
  /** The processing state of one book. */
  bookProcessing: (bookId: string) => ['books', bookId, 'processing'] as const,
  /** The printed page labels of one book. */
  bookPages: (bookId: string) => ['books', bookId, 'pages'] as const,
}

/** Whether a query key belongs to a library list (as opposed to one book), whatever parameters the list has. */
export function isBookListKey(key: readonly unknown[]): boolean {
  return key[0] === 'books' && (key.length === 1 || key[1] === 'list')
}
