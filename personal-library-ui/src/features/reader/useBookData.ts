import { useQuery } from '@tanstack/react-query'
import { api } from '../../api/client'

export function useBook(bookId: string) {
  return useQuery({ queryKey: ['books', bookId], queryFn: () => api.book(bookId) })
}

/**
 * Printed page labels of a book. They change only while the book is being processed (inferred labels arrive when
 * processing finishes), so an answer is kept for half a minute. The reader still works when they are unavailable.
 */
export function usePageLabels(bookId: string) {
  return useQuery({
    queryKey: ['books', bookId, 'pages'],
    queryFn: () => api.pageLabels(bookId),
    staleTime: 30_000,
  })
}
