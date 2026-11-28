import { useInfiniteQuery } from '@tanstack/react-query'
import { api } from '../../api/client'
import { criteriaParams, type Criteria, emptyCriteria } from './criteria'
import { queryKeys } from '../../shared/queryKeys'

/** How often the grid is refreshed while a listed book waits for a vendor batch. */
export const BATCH_REFRESH_MS = 30_000

/** How long to wait before the listed books are fetched again; false when nothing listed changes by itself. */
export function booksRefetchInterval(books: { indexingStatus: string }[]): number | false {
  if (books.some((book) => book.indexingStatus === 'PENDING' || book.indexingStatus === 'RUNNING')) return 3000
  // A model batch takes hours: the card ("indexing pending, submitted ..., N of M") is refreshed now and then.
  // A book that waits for the owner's decision (BATCH_INCOMPLETE) does not change by itself.
  return books.some((book) => book.indexingStatus === 'AWAITING_BATCH') ? BATCH_REFRESH_MS : false
}

/**
 * The catalog that matches `criteria`, one page at a time; `fetchNextPage` loads the following page. The order is the
 * service's default: best match first for a text search, newest upload first otherwise.
 */
export function useBooks(criteria: Criteria = emptyCriteria) {
  const params = criteriaParams(criteria)
  return useInfiniteQuery({
    queryKey: queryKeys.bookList(params.toString()),
    queryFn: ({ pageParam }) => api.books(pageParam, undefined, params),
    initialPageParam: null as string | null,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
    // While a listed book is still being processed the catalog is refreshed, so its badge follows.
    refetchInterval: (query) => booksRefetchInterval(query.state.data?.pages.flatMap((page) => page.items) ?? []),
  })
}
