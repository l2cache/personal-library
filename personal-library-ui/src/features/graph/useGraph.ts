import { useQuery } from '@tanstack/react-query'
import { api, type GraphMapParams } from '../../api/client'
import { queryKeys } from '../../shared/queryKeys'

/** The library map of one scope (a collection and/or a category, filtered by the service). */
export function useLibraryMap(params: GraphMapParams) {
  return useQuery({
    queryKey: queryKeys.graphMap(params.collectionId ?? '', params.categoryId ?? '', params.perBook ?? 0),
    queryFn: () => api.graphBooks(params),
    staleTime: 60_000,
    placeholderData: (previous) => previous,
  })
}

/** The books a book builds on and the books that build on it, one or two layers each way. */
export function useDependencies(bookId: string, depth: number) {
  return useQuery({
    queryKey: queryKeys.graphDependencies(bookId, depth),
    queryFn: () => api.bookDependencies(bookId, depth),
    staleTime: 60_000,
  })
}

/** A book's most mentioned concepts and the relations it states between them. */
export function useBookConceptGraph(bookId: string, limit: number) {
  return useQuery({
    queryKey: queryKeys.graphConcepts(bookId, limit),
    queryFn: () => api.bookConceptGraph(bookId, limit),
    staleTime: 60_000,
  })
}

/** The relations of a concept in the ready books and the books that speak of it. */
export function useNeighbourhood(conceptId: string | null) {
  return useQuery({
    queryKey: queryKeys.graphNeighbourhood(conceptId ?? ''),
    queryFn: () => api.conceptNeighbourhood(conceptId ?? ''),
    enabled: conceptId !== null,
    staleTime: 60_000,
  })
}
