import { useQuery, useQueryClient } from '@tanstack/react-query'
import { useEffect } from 'react'
import { api, type SummaryNode, type SummaryOverview } from '../../api/client'
import { queryKeys } from '../../shared/queryKeys'

const POLL_MS = 3000
/** A model batch takes hours; asking every three seconds for that long helps nobody. */
const SLOW_POLL_MS = 30_000

/**
 * The summaries of a book: the book's own and which section has one. Polled while the stage that writes them is queued
 * or running, so the page follows "Summaries are being written" to the summaries without a reload.
 */
export function useSummaries(bookId: string) {
  const queryClient = useQueryClient()
  const query = useQuery({
    queryKey: queryKeys.bookSummaries(bookId),
    queryFn: () => api.summaries(bookId),
    refetchInterval: (q) => {
      const data = q.state.data
      if (!data || (data.state !== 'QUEUED' && data.state !== 'RUNNING')) return false
      return data.waiting ? SLOW_POLL_MS : POLL_MS
    },
  })
  // A group that was opened while the stage was writing must not keep what it read then: when the overview changes
  // (more summaries, more gaps, another state) the texts read so far are read again.
  const data = query.data
  const signature = data ? `${data.state}:${data.summarised}:${data.gaps}:${data.book ? 1 : 0}` : ''
  useEffect(() => {
    if (!signature) return
    void queryClient.invalidateQueries({
      predicate: (q) =>
        q.queryKey[0] === 'books' && q.queryKey[1] === bookId && q.queryKey[2] === 'summaries' && q.queryKey.length > 3,
    })
  }, [signature, bookId, queryClient])
  return query
}

/** The texts of the summaries of a section (and, with `subtree`, of the sections below it), read when asked for. */
export function useSummaryBranch(bookId: string, sectionId: string, subtree: boolean, enabled = true) {
  return useQuery({
    queryKey: queryKeys.bookSummaryBranch(bookId, sectionId, subtree),
    queryFn: () => api.summaryBranch(bookId, sectionId, subtree),
    enabled,
    staleTime: 30_000,
  })
}

/** What to tell the reader when the stage has not (yet) produced summaries; null when it is done. */
export function stateMessage(overview: SummaryOverview): string | null {
  const detail = overview.detail ? ` ${overview.detail}` : ''
  switch (overview.state) {
    case 'NOT_RUN':
      return 'Summaries have not been written for this book.'
    case 'QUEUED':
      return `Summaries will be written soon.${detail}`
    case 'RUNNING':
      return `Summaries are being written.${detail}`
    case 'SKIPPED':
      return `This book has no summaries: ${overview.detail ?? 'nothing to summarise'}`
    case 'FAILED':
      return `Writing the summaries failed${overview.detail ? `: ${overview.detail}` : '.'}`
    default:
      return null
  }
}

/**
 * The deepest section that holds a PDF page: the last section, in reading order, that starts on or before it, or the
 * nearest section above that one that still reaches the page. Undefined for a page after the end of every such section
 * (the index, the bibliography, back matter, text between chapters that no listed section holds).
 */
export function nodeAtPage(nodes: SummaryNode[], page: number): SummaryNode | undefined {
  let candidate: SummaryNode | undefined
  for (const node of nodes) {
    if (node.pdfPage != null && node.pdfPage <= page) candidate = node
  }
  const byId = new Map(nodes.map((n) => [n.sectionId, n]))
  for (let guard = 0; candidate && guard < 64; guard++) {
    if (candidate.pdfPageEnd == null || candidate.pdfPageEnd >= page) return candidate
    candidate = candidate.parentId ? byId.get(candidate.parentId) : undefined
  }
  return undefined
}

/** The node itself or the nearest section above it that has a summary of its own. */
export function summarisedFrom(nodes: SummaryNode[], node: SummaryNode | undefined): SummaryNode | undefined {
  const byId = new Map(nodes.map((n) => [n.sectionId, n]))
  let current = node
  for (let guard = 0; current && guard < 64; guard++) {
    if (current.coverage === 'SUMMARIZED') return current
    current = current.parentId ? byId.get(current.parentId) : undefined
  }
  return undefined
}
