import { describe, expect, it } from 'vitest'
import { branchPosition, branchSettings, pathToLeaf, siblingsOf } from './messagePath'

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

describe('siblingsOf and branchPosition', () => {
  const node = (id: string, parentId: string | null) => ({ message: { id, parentId } })
  const tree = [
    node('q1', null),
    node('a1', 'q1'),
    node('a1b', 'q1'),
    node('q2', 'a1'),
    node('q3', 'a1'),
    node('r1', null),
  ]

  it('lists the messages that share a parent, in the order of the list, itself included', () => {
    expect(siblingsOf(tree, 'q3').map((m) => m.message.id)).toEqual(['q2', 'q3'])
    expect(siblingsOf(tree, 'a1').map((m) => m.message.id)).toEqual(['a1', 'a1b'])
    expect(siblingsOf(tree, 'q1').map((m) => m.message.id)).toEqual(['q1', 'r1'])
    expect(siblingsOf(tree, 'nope')).toEqual([])
  })

  it('says where a message stands among them', () => {
    expect(branchPosition(tree, 'q3')).toMatchObject({ index: 1, count: 2 })
    expect(branchPosition(tree, 'q2')).toMatchObject({ index: 0, count: 2 })
    expect(branchPosition(tree, 'a1b')).toMatchObject({ index: 1, count: 2 })
  })
})

describe('branchSettings', () => {
  const answer = (id: string, snapshot: object | null) => ({
    message: { id, role: 'ASSISTANT', snapshot: snapshot as never },
  })
  const question = (id: string) => ({ message: { id, role: 'USER' } })

  it('is the settings of the nearest answer on the path that was made again', () => {
    const path = [
      question('q1'),
      answer('a1', { settings: { grounding: 'STRICT_LIBRARY' } }),
      question('q2'),
      answer('a2', { regeneratedFrom: 'a1', settings: { grounding: 'GENERAL' } }),
      question('q3'),
      answer('a3', { settings: { grounding: 'GENERAL', retrieval: { limit: 1 } } }),
    ]

    expect(branchSettings(path)).toEqual({ answerId: 'a2', settings: { grounding: 'GENERAL' } })
  })

  it('is nothing for a path without such an answer, or whose such answer kept no settings', () => {
    expect(branchSettings([question('q1'), answer('a1', { settings: { grounding: 'GENERAL' } })])).toBeNull()
    expect(branchSettings([question('q1'), answer('a1', { regeneratedFrom: 'a0' })])).toBeNull()
    expect(branchSettings([])).toBeNull()
  })
})
