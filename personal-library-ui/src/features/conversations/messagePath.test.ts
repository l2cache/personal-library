import { describe, expect, it } from 'vitest'
import { pathToLeaf } from './messagePath'

const m = (id: string, parentId: string | null) => ({ message: { id, parentId } })

describe('pathToLeaf', () => {
  const tree = [m('q1', null), m('a1', 'q1'), m('q2', 'a1'), m('a2', 'q2'), m('q2b', 'a1'), m('a2b', 'q2b')]

  it('follows parents from the leaf to the first question and returns them in reading order', () => {
    expect(pathToLeaf(tree, 'a2').map((x) => x.message.id)).toEqual(['q1', 'a1', 'q2', 'a2'])
  })

  it('shows another branch when another leaf is given', () => {
    expect(pathToLeaf(tree, 'a2b').map((x) => x.message.id)).toEqual(['q1', 'a1', 'q2b', 'a2b'])
  })

  it('gives an empty path without a leaf or for a leaf that is not there', () => {
    expect(pathToLeaf(tree, null)).toEqual([])
    expect(pathToLeaf(tree, undefined)).toEqual([])
    expect(pathToLeaf(tree, 'nope')).toEqual([])
    expect(pathToLeaf([], 'a1')).toEqual([])
  })

  it('stops at a missing parent and does not loop on a cycle', () => {
    expect(pathToLeaf([m('a1', 'gone')], 'a1').map((x) => x.message.id)).toEqual(['a1'])
    expect(pathToLeaf([m('a', 'b'), m('b', 'a')], 'a').map((x) => x.message.id)).toEqual(['b', 'a'])
  })
})
