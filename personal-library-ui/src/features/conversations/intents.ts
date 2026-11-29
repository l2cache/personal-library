import type { Intent, IntentInputs, ScopeKind } from '../../api/client'

/** What the composer shows for the intent: "Auto" lets the service choose from the question. */
export type ComposerIntent = Intent | 'AUTO'

/** What an intent asks of the owner besides the question. */
export type IntentInput = 'problem' | 'language'

export interface IntentInfo {
  value: ComposerIntent
  label: string
  hint: string
  /** The extra input the intent needs (a problem to apply the books to, the language to explain in). */
  input?: IntentInput
  /** The kinds of scope the intent can be asked about; all when left out. */
  scopes?: ScopeKind[]
  /** What the selector says when the scope is not one of `scopes`. */
  blocked?: string
}

/**
 * Every way of asking, in the order the selector offers them. A new intent is one more entry here (and its input, when it
 * needs one); the selector, the question bubble and the dialog that asks again read this list.
 */
export const INTENTS: IntentInfo[] = [
  { value: 'AUTO', label: 'Auto', hint: 'The kind of request is chosen from your question; you can ask again with another.' },
  { value: 'ANSWER', label: 'Answer', hint: 'A direct answer from the passages that bear on the question.' },
  { value: 'EXPLAIN', label: 'Explain', hint: 'The same, in plain language for a reader new to the subject.' },
  {
    value: 'SUMMARIZE',
    label: 'Summarize',
    hint: 'A summary of the chapter, section or book that is selected.',
    scopes: ['BOOK', 'SECTION'],
    blocked: 'Summarize needs the scope to be one book or one chapter or section.',
  },
  {
    value: 'TRANSLATE_EXPLAIN',
    label: 'Translate and explain',
    hint: 'What the passages say, written in your language.',
    input: 'language',
  },
  { value: 'APPLY', label: 'Apply to a problem', hint: 'How the ideas of the books bear on a problem you describe.', input: 'problem' },
  { value: 'RESEARCH', label: 'Research', hint: 'Searches, reads the outline and several passages, then answers (slower).' },
  {
    value: 'COMPARE',
    label: 'Compare authors',
    hint: 'What each author says: definitions, assumptions, limitations, positions and where they disagree.',
    scopes: ['SELECTED_BOOKS', 'COLLECTION', 'LIBRARY'],
    blocked: 'Compare authors needs several books by at least two authors: select books, a collection or the library.',
  },
]

export function intentInfo(intent: string | null | undefined): IntentInfo | undefined {
  return INTENTS.find((i) => i.value === intent)
}

/** The intent in the words the owner reads. */
export function intentLabel(intent: string | null | undefined): string {
  return intentInfo(intent)?.label ?? (intent ?? 'Answer')
}

/** Why the intent cannot be asked about this kind of scope, or null when it can. */
export function intentBlocked(intent: ComposerIntent, scope: ScopeKind | undefined): string | null {
  const info = intentInfo(intent)
  if (!info?.scopes || !scope || info.scopes.includes(scope)) return null
  return info.blocked ?? `${info.label} cannot be asked about this scope.`
}

/** The inputs of the intent as the service takes them; null when it needs none or they are empty. */
export function inputsOf(intent: ComposerIntent, problem: string, language: string): IntentInputs | undefined {
  const input = intentInfo(intent)?.input
  if (input === 'problem' && problem.trim()) return { problem: problem.trim() }
  if (input === 'language' && language.trim()) return { language: language.trim() }
  return undefined
}

/** Whether what the intent needs is there. */
export function inputsReady(intent: ComposerIntent, problem: string): boolean {
  return intentInfo(intent)?.input !== 'problem' || problem.trim().length > 0
}
