import { useQuery } from '@tanstack/react-query'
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
  return useQuery({
    queryKey: queryKeys.bookSummaries(bookId),
    queryFn: () => api.summaries(bookId),
    refetchInterval: (q) => {
      const data = q.state.data
      if (!data || (data.state !== 'QUEUED' && data.state !== 'RUNNING')) return false
      return data.detail?.startsWith('Waiting for') ? SLOW_POLL_MS : POLL_MS
    },
  })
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

/** The node that holds a PDF page: the last section, in reading order, that starts on or before it. */
export function nodeAtPage(nodes: SummaryNode[], page: number): SummaryNode | undefined {
  let found: SummaryNode | undefined
  for (const node of nodes) {
    if (node.pdfPage != null && node.pdfPage <= page) found = node
  }
  return found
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
