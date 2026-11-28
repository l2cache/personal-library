import type { QueryClient } from '@tanstack/react-query'
import type { Collection } from '../api/client'
import { queryKeys } from './queryKeys'

/**
 * Call after a change of library content that a saved search can see (tags, categories, favourite and reading status,
 * book metadata, an upload). Only smart collections follow such changes: when no cached list holds one, nothing is
 * refetched. Otherwise the lists (sidebar counts) refetch and the pages of the smart collections are marked stale
 * (they reload when shown), so counts stay correct without reloading pages nobody looks at.
 */
export function refreshSmartCollections(queryClient: QueryClient): void {
  const smart = queryClient
    .getQueriesData<{ items: Collection[] }>({ queryKey: queryKeys.collectionLists })
    .flatMap(([, data]) => data?.items ?? [])
    .filter((c) => c.kind === 'SMART')
  if (smart.length === 0) return
  void queryClient.invalidateQueries({ queryKey: queryKeys.collectionLists })
  for (const c of smart) {
    void queryClient.invalidateQueries({ queryKey: queryKeys.collection(c.id), refetchType: 'none' })
    void queryClient.invalidateQueries({ queryKey: queryKeys.collectionBooks(c.id), refetchType: 'none' })
  }
}
