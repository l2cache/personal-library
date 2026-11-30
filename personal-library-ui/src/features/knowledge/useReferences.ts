import { useQuery } from '@tanstack/react-query'
import { api } from '../../api/client'
import { queryKeys } from '../../shared/queryKeys'

/** The works the book refers to. They change when the knowledge stages finish, so an answer is kept for half a minute. */
export function useReferences(bookId: string) {
  return useQuery({
    queryKey: queryKeys.bookReferences(bookId),
    queryFn: () => api.references(bookId),
    staleTime: 30_000,
  })
}

/** The books of the library that refer to this one. */
export function useCitedBy(bookId: string) {
  return useQuery({
    queryKey: queryKeys.bookCitedBy(bookId),
    queryFn: () => api.citedBy(bookId),
    staleTime: 30_000,
  })
}
