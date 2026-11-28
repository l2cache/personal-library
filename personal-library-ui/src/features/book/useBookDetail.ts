import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { queryKeys } from '../../shared/queryKeys'
import { api, type BookPatch } from '../../api/client'

/** The book with its identification, authors and tags. Shares its cache key with the reader. */
export function useBookDetail(bookId: string) {
  return useQuery({ queryKey: queryKeys.book(bookId), queryFn: () => api.book(bookId) })
}

/**
 * Corrects metadata; the answer replaces the cached book and the library grid is refreshed. The correction names the
 * version of the book it was made on, so one made on a stale page is refused instead of overwriting a newer one.
 */
export function useUpdateBook(bookId: string, version: number) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (patch: BookPatch) => api.updateBook(bookId, patch, version),
    onSuccess: async (book) => {
      queryClient.setQueryData(queryKeys.book(bookId), book)
      await queryClient.invalidateQueries({ queryKey: queryKeys.bookLists })
    },
  })
}

/** Runs the identification again for a book the model could not identify; the answer replaces the cached book. */
export function useRetryIdentification(bookId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: () => api.retryIdentification(bookId),
    onSuccess: async (book) => {
      queryClient.setQueryData(queryKeys.book(bookId), book)
      await queryClient.invalidateQueries({ queryKey: queryKeys.bookLists })
    },
  })
}
