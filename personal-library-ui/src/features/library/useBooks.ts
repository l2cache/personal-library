import { useInfiniteQuery } from '@tanstack/react-query'
import { api } from '../../api/client'
import { criteriaParams, type Criteria, emptyCriteria } from './criteria'
import { queryKeys } from '../../shared/queryKeys'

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
    refetchInterval: (query) =>
      query.state.data?.pages.some((page) =>
        page.items.some((book) => book.indexingStatus === 'PENDING' || book.indexingStatus === 'RUNNING'),
      )
        ? 3000
        : false,
  })
}
