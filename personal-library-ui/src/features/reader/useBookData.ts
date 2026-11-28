import { useQuery } from '@tanstack/react-query'
import { api } from '../../api/client'

export function useBook(bookId: string) {
  return useQuery({ queryKey: ['books', bookId], queryFn: () => api.book(bookId) })
}

/** Printed page labels of a book; the reader still works when they are unavailable. */
export function usePageLabels(bookId: string) {
  return useQuery({ queryKey: ['books', bookId, 'pages'], queryFn: () => api.pageLabels(bookId) })
}
