import { describe, expect, it } from 'vitest'
import type { MessageSnapshot } from '../../api/client'
import { retrievalLine, settingsDiff } from './settingsDiff'

const snap = (retrieval: object, extra: object = {}) =>
  ({
    grounding: 'STRICT_LIBRARY',
    scope: { bookCount: 2 },
    model: { vendor: 'anthropic', model: 'claude-sonnet-5-5' },
    retrieval,
    ...extra,
  }) as unknown as MessageSnapshot

describe('retrievalLine', () => {
  it('says what shaped the search', () => {
    expect(retrievalLine({ limit: 3, perBookMax: 2, mode: 'FULL_TEXT', neighbours: 0, rewriteQuery: false })).toBe(
      'top 3 passages · at most 2 per book · full text search · 0 neighbours · question searched as typed',
    )
    expect(retrievalLine({ limit: 10, mode: 'HYBRID', neighbours: 1, relevance: { enabled: true } })).toBe(
      'top 10 passages · hybrid search · 1 neighbour · relevance filter on',
    )
  })
})

describe('settingsDiff', () => {
  it('lists what differs and nothing else', () => {
    const a = snap({ limit: 10, mode: 'HYBRID', neighbours: 1 })
    const b = snap({ limit: 3, mode: 'VECTOR', neighbours: 1, rewriteQuery: false }, { grounding: 'GENERAL' })

    expect(settingsDiff(a, b)).toEqual([
      'Passages: 10 → 3',
      'Search mode: HYBRID → VECTOR',
      'Rewrite the question: true → false',
      'Grounding: STRICT_LIBRARY → GENERAL',
    ])
  })

  it('is empty for the same settings and for answers whose settings were not stored', () => {
    const a = snap({ limit: 10 })
    expect(settingsDiff(a, snap({ limit: 10 }))).toEqual([])
    expect(settingsDiff(a, null)).toEqual([])
  })
})
