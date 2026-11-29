import { useQuery } from '@tanstack/react-query'
import { api, type Citation } from '../../api/client'
import { queryKeys } from '../../shared/queryKeys'
import type { NormalizedRect } from './pdfTypes'

/** What the reader shows of a passage it was opened for: the rectangles per page and what is to be said about them. */
export interface ReaderHighlight {
  /** `citation` when the address names a citation, `passage` for a search result (`hl` and `gen`), else `none`. */
  kind: 'citation' | 'passage' | 'none'
  loading: boolean
  /** The citation could not be read at all (unknown id, network). */
  failed: boolean
  citation: Citation | undefined
  /** `LOCATED` and `RELOCATED` have rectangles; `NOT_LOCATED` and `TEXT_CHANGED` have none. */
  status: 'LOCATED' | 'RELOCATED' | 'NOT_LOCATED' | 'TEXT_CHANGED' | undefined
  pages: { page: number; rects: NormalizedRect[] }[]
  /** Some page of the passage could not be matched to the PDF and is not marked. */
  partial: boolean
  /** Why NOT_LOCATED: NO_TEXT, NOT_FOUND, NOT_ALIGNED or PDF_UNREADABLE. */
  reason: string | undefined
  /** The citation was read but carries no highlight (the service could not work it out just now). */
  missing: boolean
}

const NONE: ReaderHighlight = {
  kind: 'none',
  loading: false,
  failed: false,
  citation: undefined,
  status: undefined,
  pages: [],
  partial: false,
  reason: undefined,
  missing: false,
}

/** `hl=<start>-<end>` of a passage link; null unless it is two whole numbers. */
export function parseHl(value: string | null): { start: number; end: number } | null {
  const m = /^(\d+)-(\d+)$/.exec(value ?? '')
  return m ? { start: Number(m[1]), end: Number(m[2]) } : null
}

export function parseGeneration(value: string | null): number | null {
  return /^\d+$/.test(value ?? '') ? Number(value) : null
}

/**
 * The highlight the address asks for. `citation=<id>`: the citation, whose rectangles the service stored (or computes on
 * the first read); the rectangles do not depend on the page the reader is on, the pages that have some are listed.
 * `hl` and `gen` without a citation (a search result): the service computes the rectangles when asked.
 */
export function useReaderHighlight(bookId: string, params: URLSearchParams): ReaderHighlight {
  const citationId = params.get('citation')
  const span = parseHl(params.get('hl'))
  const generation = parseGeneration(params.get('gen'))
  const citation = useQuery({
    queryKey: queryKeys.citation(citationId ?? ''),
    queryFn: () => api.citation(citationId ?? ''),
    enabled: !!citationId,
    staleTime: 60_000,
  })
  const passage = useQuery({
    queryKey: queryKeys.passageHighlight(bookId, generation ?? 0, span?.start ?? 0, span?.end ?? 0),
    queryFn: () => api.highlight(bookId, generation ?? 0, span?.start ?? 0, span?.end ?? 0),
    enabled: !citationId && !!span && generation !== null,
    staleTime: 60_000,
  })

  if (citationId) {
    const data = citation.data
    return {
      kind: 'citation',
      loading: citation.isPending,
      failed: citation.isError,
      citation: data,
      status: data?.highlight?.status,
      pages: data?.highlight?.pages ?? [],
      partial: data?.highlight?.partial ?? false,
      reason: data?.highlight?.reason ?? undefined,
      missing: !!data && !data.highlight,
    }
  }
  if (span && generation !== null) {
    const status = passage.data?.status
    return {
      kind: 'passage',
      loading: passage.isPending,
      failed: passage.isError,
      citation: undefined,
      status: status === 'LOCATED' || status === 'TEXT_CHANGED' ? status : status ? 'NOT_LOCATED' : undefined,
      pages: passage.data?.pages ?? [],
      partial: passage.data?.partial ?? false,
      reason: undefined,
      missing: false,
    }
  }
  return NONE
}
