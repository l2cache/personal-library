import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useEffect } from 'react'
import { api, type IndexingStatus } from '../../api/client'

const POLL_MS = 2000
const SETTLED: IndexingStatus[] = ['READY', 'FAILED', 'NO_TEXT_LAYER']

/**
 * The processing state of a book, polled every two seconds until it settles. When the aggregated status changes, the
 * cached book and the library are refreshed so the readiness badges follow.
 */
export function useProcessing(bookId: string) {
  const queryClient = useQueryClient()
  const query = useQuery({
    queryKey: ['books', bookId, 'processing'],
    queryFn: () => api.processing(bookId),
    refetchInterval: (q) => (q.state.data && SETTLED.includes(q.state.data.indexingStatus) ? false : POLL_MS),
  })
  const status = query.data?.indexingStatus
  useEffect(() => {
    if (status === undefined) return
    void queryClient.invalidateQueries({ queryKey: ['books', bookId], exact: true })
    void queryClient.invalidateQueries({ queryKey: ['books'], exact: true })
    void queryClient.invalidateQueries({ queryKey: ['books', bookId, 'pages'] })
  }, [status, bookId, queryClient])
  return query
}

/** Queues the failed stages again; the answer replaces the cached state and polling resumes. */
export function useRetryProcessing(bookId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: () => api.retryProcessing(bookId),
    onSuccess: (state) => queryClient.setQueryData(['books', bookId, 'processing'], state),
  })
}
