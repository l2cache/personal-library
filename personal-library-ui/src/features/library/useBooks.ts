import { useInfiniteQuery } from '@tanstack/react-query'
import { api } from '../../api/client'
import { queryKeys } from '../../shared/queryKeys'

/** The catalog, one page at a time; `fetchNextPage` loads older books. */
export function useBooks() {
  return useInfiniteQuery({
    queryKey: queryKeys.bookList,
    queryFn: ({ pageParam }) => api.books(pageParam),
    initialPageParam: null as string | null,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
    // While a listed book is still being processed the catalog is refreshed, so its badge follows.
    refetchInterval: (query) =>
      query.state.data?.pages.some((page) =>
        page.items.some((book) => book.indexingStatus === 'PENDING' || book.indexingStatus === 'RUNNING'),
      )
        ? 3000
        : false,
  })
}
