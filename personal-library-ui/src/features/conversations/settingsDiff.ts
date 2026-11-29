import type { MessageSnapshot, RetrievalSettings } from '../../api/client'

/** The searched mode as the owner reads it. */
export const MODE_LABEL: Record<string, string> = {
  HYBRID: 'hybrid',
  VECTOR: 'vector',
  FULL_TEXT: 'full text',
}

/** What an answer's retrieval settings say, in one line: passages, per-book cap, mode, neighbours, rewriting, filter. */
export function retrievalLine(r: RetrievalSettings): string {
  const parts = [
    `top ${r.limit ?? 10} passages`,
    r.perBookMax != null ? `at most ${r.perBookMax} per book` : null,
    `${MODE_LABEL[r.mode ?? 'HYBRID'] ?? r.mode} search`,
    `${r.neighbours ?? 0} neighbour${r.neighbours === 1 ? '' : 's'}`,
    r.rewriteQuery === false ? 'question searched as typed' : null,
    r.relevance?.enabled ? 'relevance filter on' : null,
  ]
  return parts.filter(Boolean).join(' · ')
}

const modelText = (s: MessageSnapshot) =>
  `${s.model.vendor}/${s.model.model}${s.model.effort ? ` · effort ${s.model.effort}` : ''}${s.model.temperature != null ? ` · temperature ${s.model.temperature}` : ''}`

/**
 * The settings in which two answers to one question differ, as sentences ("Passages: 10 → 3"). Used when two versions of
 * an answer are shown side by side. An empty list means the same settings.
 */
export function settingsDiff(a: MessageSnapshot | null | undefined, b: MessageSnapshot | null | undefined): string[] {
  if (!a || !b) return []
  const lines: string[] = []
  const add = (name: string, x: unknown, y: unknown) => {
    if (x !== y) lines.push(`${name}: ${String(x ?? 'default')} → ${String(y ?? 'default')}`)
  }
  const ra = a.retrieval
  const rb = b.retrieval
  add('Passages', ra.limit, rb.limit)
  add('Per book at most', ra.perBookMax, rb.perBookMax)
  add('Search mode', ra.mode, rb.mode)
  add('Neighbours', ra.neighbours, rb.neighbours)
  add('Rewrite the question', ra.rewriteQuery !== false, rb.rewriteQuery !== false)
  add('Relevance filter', !!ra.relevance?.enabled, !!rb.relevance?.enabled)
  add('Grounding', a.grounding, b.grounding)
  add('Model', modelText(a), modelText(b))
  add('Books consulted', a.scope.bookCount, b.scope.bookCount)
  return lines
}
