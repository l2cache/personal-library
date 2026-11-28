import { describe, expect, it } from 'vitest'
import { diffLines } from './diff'

describe('diffLines', () => {
  it('marks added and removed lines and keeps the common ones in order', () => {
    const lines = diffLines('a\nb\nc', 'a\nx\nc\nd')

    expect(lines).toEqual([
      { kind: 'same', text: 'a' },
      { kind: 'removed', text: 'b' },
      { kind: 'added', text: 'x' },
      { kind: 'same', text: 'c' },
      { kind: 'added', text: 'd' },
    ])
  })

  it('reports no change for equal texts', () => {
    expect(diffLines('same\ntext', 'same\ntext').every((l) => l.kind === 'same')).toBe(true)
  })
})
