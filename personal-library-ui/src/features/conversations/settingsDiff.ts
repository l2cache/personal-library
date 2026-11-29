import type { ConversationSettings, MessageSnapshot, RetrievalSettings } from '../../api/client'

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
  scopeDiff(a, b, add)
  return lines
}

const names = (books: { title: string }[]) => {
  const shown = books.slice(0, 3).map((x) => x.title)
  return shown.join(', ') + (books.length > 3 ? ` and ${books.length - 3} more` : '') || 'none'
}

/**
 * What differs in the books two answers consulted. An answer made again has the scope of the first (regeneration cannot
 * change it), so this matters for older data, for answers to different questions on one branch, and for versions made
 * after the scope of the conversation changed: the kind of scope, the books, the section and the collection are named,
 * not only how many books there were.
 */
function scopeDiff(a: MessageSnapshot, b: MessageSnapshot, add: (name: string, x: unknown, y: unknown) => void) {
  const sa = a.scope
  const sb = b.scope
  add('Scope', sa.scope?.kind, sb.scope?.kind)
  add('Section', sa.section?.title, sb.section?.title)
  add('Collection', sa.collection?.name ?? sa.collection?.id, sb.collection?.name ?? sb.collection?.id)
  const idsA = new Set((sa.books ?? []).map((x) => x.bookId))
  const idsB = new Set((sb.books ?? []).map((x) => x.bookId))
  const sameBooks = idsA.size === idsB.size && [...idsA].every((id) => idsB.has(id))
  if (sa.books && sb.books && !sameBooks) {
    add('Books consulted', names(sa.books), names(sb.books))
  } else {
    add('Books consulted', sa.bookCount, sb.bookCount)
  }
}

/**
 * What the settings of a branch (those of the answer it continues) change against the conversation's own settings, as
 * short phrases; empty when they are the same. The composer says it beside the text field.
 */
export function branchDifferences(branch: ConversationSettings, conversation: ConversationSettings): string[] {
  const lines: string[] = []
  const was = conversation.retrieval ?? {}
  const now = branch.retrieval ?? {}
  if ((branch.grounding ?? 'STRICT_LIBRARY') !== (conversation.grounding ?? 'STRICT_LIBRARY'))
    lines.push(`grounding ${GROUNDING_NAME[branch.grounding ?? 'STRICT_LIBRARY']}`)
  const modelOf = (m: ConversationSettings['model']) => (m?.vendor && m.model ? `${m.vendor}/${m.model}` : '')
  if (modelOf(branch.model) !== modelOf(conversation.model) || branch.model?.effort !== conversation.model?.effort)
    lines.push(
      `model ${modelOf(branch.model) || 'the default'}${branch.model?.effort ? ` (effort ${branch.model.effort.toLowerCase()})` : ''}`,
    )
  if ((now.limit ?? 10) !== (was.limit ?? 10)) lines.push(`top ${now.limit ?? 10} passages`)
  if ((now.mode ?? 'HYBRID') !== (was.mode ?? 'HYBRID')) lines.push(`${MODE_LABEL[now.mode ?? 'HYBRID']} search`)
  if ((now.neighbours ?? 1) !== (was.neighbours ?? 1)) lines.push(`${now.neighbours ?? 1} neighbours`)
  if ((now.perBookMax ?? null) !== (was.perBookMax ?? null)) lines.push(`at most ${now.perBookMax ?? 'half'} per book`)
  if ((now.rewriteQuery !== false) !== (was.rewriteQuery !== false))
    lines.push(now.rewriteQuery === false ? 'the question searched as typed' : 'the question rewritten for the search')
  const filterOf = (c: ConversationSettings) =>
    c.relevanceFilter ?? (c.grounding ?? 'STRICT_LIBRARY') === 'STRICT_LIBRARY'
  if (filterOf(branch) !== filterOf(conversation)) lines.push(`relevance filter ${filterOf(branch) ? 'on' : 'off'}`)
  return lines
}

const GROUNDING_NAME: Record<string, string> = {
  STRICT_LIBRARY: 'strict library',
  LIBRARY_FIRST: 'library first',
  GENERAL: 'general',
}
