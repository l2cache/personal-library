import { useMutation, useQuery } from '@tanstack/react-query'
import { api } from '../../api/client'
import { queryKeys } from '../../shared/queryKeys'

/** What discovery can use now: which books are ready, which are not, how many concepts the ready books share. */
export function useDiscoveryOverview() {
  return useQuery({
    queryKey: queryKeys.discoveryOverview,
    queryFn: () => api.discoveryOverview(),
    staleTime: 30_000,
  })
}

/** The three discovery queries; each creates a stored run, so they are mutations, not cached reads. */
export type DiscoveryMode = 'subject' | 'prerequisites' | 'next'

export function useDiscoveryQuery(mode: DiscoveryMode) {
  return useMutation({
    mutationFn: (text: string) =>
      mode === 'subject' ? api.subjectBooks(text) : mode === 'prerequisites' ? api.prerequisites(text) : api.nextReads(text),
  })
}

/** The concepts of the library, optionally only those of several books or those matching a name. */
export function useConcepts(query: string, shared: boolean) {
  return useQuery({
    queryKey: queryKeys.concepts(query, shared),
    queryFn: () => api.concepts(query, shared),
    staleTime: 30_000,
  })
}

/** The sections of the ready books that speak of one concept. */
export function useConceptChapters(id: string | null) {
  return useQuery({
    queryKey: queryKeys.conceptChapters(id ?? ''),
    queryFn: () => api.conceptChapters(id ?? ''),
    enabled: id !== null,
    staleTime: 30_000,
  })
}
