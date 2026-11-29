/** What a message needs to be placed in a conversation tree. */
interface Node {
  message: { id: string; parentId?: string | null }
}

/**
 * The messages from the first question to the leaf, following `parentId` upwards from `leafId`. A conversation is a
 * tree (asking again after an earlier answer branches it); the view shows one path, and a branch switcher will show
 * another by passing another leaf. A leaf that is not in the list gives an empty path; a broken or cyclic chain stops
 * at the last message that is known.
 */
export function pathToLeaf<T extends Node>(messages: T[], leafId: string | null | undefined): T[] {
  if (!leafId) return []
  const byId = new Map(messages.map((m) => [m.message.id, m]))
  const path: T[] = []
  const seen = new Set<string>()
  let current = byId.get(leafId)
  while (current && !seen.has(current.message.id)) {
    seen.add(current.message.id)
    path.push(current)
    const parent: string | null | undefined = current.message.parentId
    current = parent ? byId.get(parent) : undefined
  }
  return path.reverse()
}

/**
 * The messages that share the parent of `id` (itself included), in the order of `messages` (the service sends the tree
 * oldest first): other questions asked after the same answer (branches), or other answers to the same question
 * (regenerations). A message that is not in the list has no siblings.
 */
export function siblingsOf<T extends Node>(messages: T[], id: string): T[] {
  const me = messages.find((m) => m.message.id === id)
  if (!me) return []
  const parent = me.message.parentId ?? null
  return messages.filter((m) => (m.message.parentId ?? null) === parent)
}

/** Where a message stands among its siblings: `index` is 0-based; `count` 1 means there is no other version. */
export function branchPosition<T extends Node>(
  messages: T[],
  id: string,
): { index: number; count: number; siblings: T[] } {
  const siblings = siblingsOf(messages, id)
  return {
    index: Math.max(
      0,
      siblings.findIndex((m) => m.message.id === id),
    ),
    count: siblings.length,
    siblings,
  }
}

/**
 * The settings the next question after the end of `path` is asked with when the path holds an answer that was made again
 * with settings of its own: those of the nearest such answer (a branch keeps how it was asked). Null: the conversation's
 * own settings. The service decides the same way (`MessageTree.branchSettings`); this is what the composer shows.
 */
export function branchSettings<
  T extends {
    message: { id: string; role: string; snapshot?: { regeneratedFrom?: string | null; settings?: unknown } | null }
  },
>(path: T[]): { answerId: string; settings: NonNullable<NonNullable<T['message']['snapshot']>['settings']> } | null {
  for (let i = path.length - 1; i >= 0; i--) {
    const m = path[i]!.message
    if (m.role === 'ASSISTANT' && m.snapshot?.regeneratedFrom && m.snapshot.settings) {
      return { answerId: m.id, settings: m.snapshot.settings as never }
    }
  }
  return null
}
