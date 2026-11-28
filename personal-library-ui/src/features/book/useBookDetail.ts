import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, type BookPatch } from '../../api/client'

/** The book with its identification, authors and tags. Shares its cache key with the reader. */
export function useBookDetail(bookId: string) {
  return useQuery({ queryKey: ['books', bookId], queryFn: () => api.book(bookId) })
}

/** Corrects metadata; the answer replaces the cached book and the library grid is refreshed. */
export function useUpdateBook(bookId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (patch: BookPatch) => api.updateBook(bookId, patch),
    onSuccess: async (book) => {
      queryClient.setQueryData(['books', bookId], book)
      await queryClient.invalidateQueries({ queryKey: ['books'], exact: true })
    },
  })
}
