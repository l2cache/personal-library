import { useInfiniteQuery } from '@tanstack/react-query'
import { api } from '../../api/client'

/** The catalog, one page at a time; `fetchNextPage` loads older books. */
export function useBooks() {
  return useInfiniteQuery({
    queryKey: ['books'],
    queryFn: ({ pageParam }) => api.books(pageParam),
    initialPageParam: null as string | null,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
  })
}
