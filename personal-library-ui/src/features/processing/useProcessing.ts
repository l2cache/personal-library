import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useEffect } from 'react'
import { api, type IndexingMode, type IndexingStatus } from '../../api/client'
import { isBookListKey, queryKeys } from '../../shared/queryKeys'

const POLL_MS = 2000
/** A model batch takes hours; asking every two seconds for that long helps nobody. */
const SLOW_POLL_MS = 30_000
/**
 * The server reports these only when every stage has finished or failed, or one waits for the owner's decision on
 * batch indexing (which does not change by itself), so polling can stop.
 */
const SETTLED: IndexingStatus[] = ['READY', 'FAILED', 'NO_TEXT_LAYER', 'BATCH_INCOMPLETE']

/**
 * The processing state of a book, polled every two seconds (every 30 seconds while a model batch is awaited) until it
 * settles. When the aggregated status changes, the
 * cached book and the library are refreshed so the readiness badges follow.
 */
export function useProcessing(bookId: string) {
  const queryClient = useQueryClient()
  const query = useQuery({
    queryKey: queryKeys.bookProcessing(bookId),
    queryFn: () => api.processing(bookId),
    refetchInterval: (q) => {
      const state = q.state.data?.indexingStatus
      if (state && SETTLED.includes(state)) return false
      return state === 'AWAITING_BATCH' ? SLOW_POLL_MS : POLL_MS
    },
  })
  const status = query.data?.indexingStatus
  useEffect(() => {
    if (status === undefined) return
    void queryClient.invalidateQueries({ queryKey: queryKeys.book(bookId), exact: true })
    void queryClient.invalidateQueries({ predicate: (q) => isBookListKey(q.queryKey) })
    void queryClient.invalidateQueries({ queryKey: queryKeys.bookPages(bookId) })
    void queryClient.invalidateQueries({ queryKey: queryKeys.bookSections(bookId) })
  }, [status, bookId, queryClient])
  return query
}

/** Queues the failed stages again; the answer replaces the cached state and polling resumes. */
export function useRetryProcessing(bookId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: () => api.retryProcessing(bookId),
    onSuccess: (state) => queryClient.setQueryData(queryKeys.bookProcessing(bookId), state),
  })
}

/**
 * Switches how the rest of the book is indexed. Going to SYNC releases a stage that waits for a vendor batch, so the
 * processing state, the book (its mode) and the library cards are refreshed.
 */
export function useSwitchIndexingMode(bookId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (mode: IndexingMode) => api.setIndexingMode(bookId, mode),
    onSuccess: (state) => {
      queryClient.setQueryData(queryKeys.bookProcessing(bookId), state)
      void queryClient.invalidateQueries({ queryKey: queryKeys.book(bookId), exact: true })
      void queryClient.invalidateQueries({ predicate: (q) => isBookListKey(q.queryKey) })
    },
  })
}
