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
/** Stage states in which a stage still has work to do (or waits for a vendor). */
const ACTIVE = ['PENDING', 'RUNNING', 'AWAITING_BATCH']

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
      const data = q.state.data
      if (!data) return POLL_MS
      // Only a stage that can move without the owner keeps the polling going: not one that waits for the owner's
      // decision on a batch, nor one behind a stage that failed or could not finish its batch.
      const byStage = new Map(data.stages.map((s) => [s.stage, s.status]))
      const moving = data.stages.filter(
        (s) =>
          ACTIVE.includes(s.status) &&
          !s.waitingForOwner &&
          !s.after.some((p) => ['FAILED', 'BATCH_INCOMPLETE'].includes(byStage.get(p) ?? '')),
      )
      if (data.stages.length > 0 && moving.length === 0) return false
      if (data.indexingStatus && SETTLED.includes(data.indexingStatus)) {
        // A stage that only enriches the book (tags and categories) goes on after the book is ready for questions.
        const enrichment = moving.filter((s) => s.enrichment)
        if (enrichment.length === 0) return false
        return enrichment.every((s) => s.status === 'AWAITING_BATCH') ? SLOW_POLL_MS : POLL_MS
      }
      return data.indexingStatus === 'AWAITING_BATCH' || moving.every((s) => s.status === 'AWAITING_BATCH')
        ? SLOW_POLL_MS
        : POLL_MS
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
  // The tags and categories the model assigned appear when CLASSIFY finishes, which can be after the book is ready.
  const classified = query.data?.stages.find((s) => s.stage === 'CLASSIFY' && s.status === 'DONE')?.finishedAt
  useEffect(() => {
    if (!classified) return
    void queryClient.invalidateQueries({ queryKey: queryKeys.bookTags(bookId) })
    void queryClient.invalidateQueries({ queryKey: queryKeys.bookCategories(bookId) })
    void queryClient.invalidateQueries({ queryKey: queryKeys.bookCategorySuggestions(bookId) })
    void queryClient.invalidateQueries({ queryKey: queryKeys.bookClassification(bookId) })
    void queryClient.invalidateQueries({ queryKey: queryKeys.tags })
    void queryClient.invalidateQueries({ queryKey: queryKeys.categories })
  }, [classified, bookId, queryClient])
  // The references (and who cites the book) are written when LINK_KNOWLEDGE finishes, the readiness for discovery when
  // OVERLAP does; both can be long after the book is ready for questions.
  const linked = query.data?.stages.find((s) => s.stage === 'LINK_KNOWLEDGE' && s.status === 'DONE')?.finishedAt
  useEffect(() => {
    if (!linked) return
    void queryClient.invalidateQueries({ queryKey: queryKeys.bookReferences(bookId) })
    void queryClient.invalidateQueries({ queryKey: queryKeys.bookCitedBy(bookId) })
  }, [linked, bookId, queryClient])
  const overlapped = query.data?.stages.find((s) => s.stage === 'OVERLAP' && s.status === 'DONE')?.finishedAt
  useEffect(() => {
    if (!overlapped) return
    void queryClient.invalidateQueries({ queryKey: queryKeys.book(bookId), exact: true })
    void queryClient.invalidateQueries({ predicate: (q) => isBookListKey(q.queryKey) })
  }, [overlapped, bookId, queryClient])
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
