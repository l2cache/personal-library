import { useQuery } from '@tanstack/react-query'
import { api } from '../../api/client'
import { queryKeys } from '../../shared/queryKeys'

export function useBook(bookId: string) {
  return useQuery({ queryKey: queryKeys.book(bookId), queryFn: () => api.book(bookId) })
}

/**
 * Printed page labels of a book. They change only while the book is being processed (inferred labels arrive when
 * processing finishes), so an answer is kept for half a minute. The reader still works when they are unavailable.
 */
export function usePageLabels(bookId: string) {
  return useQuery({
    queryKey: queryKeys.bookPages(bookId),
    queryFn: () => api.pageLabels(bookId),
    staleTime: 30_000,
  })
}
