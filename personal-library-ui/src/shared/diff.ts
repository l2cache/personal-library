export type DiffLine = { kind: 'same' | 'added' | 'removed'; text: string }

/**
 * Line diff of two texts (longest common subsequence). `removed` lines exist only in `before`, `added` lines only in
 * `after`. Meant for prompt files, which are a few dozen to a few hundred lines.
 */
export function diffLines(before: string, after: string): DiffLine[] {
  const a = before.split('\n')
  const b = after.split('\n')
  const rows = a.length + 1
  const cols = b.length + 1
  const lcs = new Array<number>(rows * cols).fill(0)
  for (let i = a.length - 1; i >= 0; i--) {
    for (let j = b.length - 1; j >= 0; j--) {
      lcs[i * cols + j] =
        a[i] === b[j] ? lcs[(i + 1) * cols + j + 1]! + 1 : Math.max(lcs[(i + 1) * cols + j]!, lcs[i * cols + j + 1]!)
    }
  }
  const result: DiffLine[] = []
  let i = 0
  let j = 0
  while (i < a.length && j < b.length) {
    if (a[i] === b[j]) {
      result.push({ kind: 'same', text: a[i]! })
      i++
      j++
    } else if (lcs[(i + 1) * cols + j]! >= lcs[i * cols + j + 1]!) {
      result.push({ kind: 'removed', text: a[i++]! })
    } else {
      result.push({ kind: 'added', text: b[j++]! })
    }
  }
  while (i < a.length) result.push({ kind: 'removed', text: a[i++]! })
  while (j < b.length) result.push({ kind: 'added', text: b[j++]! })
  return result
}
