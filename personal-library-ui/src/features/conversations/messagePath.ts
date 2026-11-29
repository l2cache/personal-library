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
