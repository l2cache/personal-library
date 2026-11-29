import { describe, expect, it } from 'vitest'
import { holdBackIncomplete, markerStarts, parseAnswer, withoutApplicationTags, type Block, type Inline } from './answerMarkup'

function markers(nodes: Inline[]): { label: string; index: number }[] {
  return nodes.flatMap((n): { label: string; index: number }[] => {
    if (n.t === 'marker') return [{ label: n.label, index: n.index }]
    if (n.t === 'bold' || n.t === 'em' || n.t === 'gk' || n.t === 'app' || n.t === 'unsourced') return markers(n.children)
    return []
  })
}

function allMarkers(blocks: Block[]) {
  return blocks.flatMap((b) =>
    b.t === 'list' ? b.items.flatMap(markers) : b.t === 'code' ? [] : markers(b.children),
  )
}

describe('parseAnswer', () => {
  it('reads paragraphs, headings, lists and fenced code', () => {
    const blocks = parseAnswer(
      '## Heading\n\nFirst line\nsecond line.\n\n- one\n- two\n  wrapped\n\n1. a\n2) b\n\n```\ncode [P1]\n```\n',
    )
    expect(blocks.map((b) => b.t)).toEqual(['heading', 'paragraph', 'list', 'list', 'code'])
    expect(blocks[0]).toMatchObject({ t: 'heading', level: 2 })
    expect(blocks[1]).toEqual({ t: 'paragraph', children: [{ t: 'text', text: 'First line second line.' }] })
    expect(blocks[2]).toMatchObject({ ordered: false })
    expect((blocks[2] as Extract<Block, { t: 'list' }>).items[1]).toEqual([{ t: 'text', text: 'two wrapped' }])
    expect(blocks[3]).toMatchObject({ ordered: true })
    expect(blocks[4]).toMatchObject({ t: 'code', text: 'code [P1]' })
  })

  it('reads bold, italic and inline code and leaves unclosed syntax as text', () => {
    const [block] = parseAnswer('a **b** *c* `d` **open')
    expect(block).toEqual({
      t: 'paragraph',
      children: [
        { t: 'text', text: 'a ' },
        { t: 'bold', children: [{ t: 'text', text: 'b' }] },
        { t: 'text', text: ' ' },
        { t: 'em', children: [{ t: 'text', text: 'c' }] },
        { t: 'text', text: ' ' },
        { t: 'code', text: 'd' },
        { t: 'text', text: ' **open' },
      ],
    })
  })

  it('never interprets HTML', () => {
    const [block] = parseAnswer('<script>alert(1)</script> <b>x</b>')
    expect(block).toEqual({ t: 'paragraph', children: [{ t: 'text', text: '<script>alert(1)</script> <b>x</b>' }] })
  })

  it('numbers the markers over the whole answer in reading order', () => {
    const blocks = parseAnswer('One [P3].\n\n- two **bold [P1]** [P2]\n\nThree [P3].')
    expect(allMarkers(blocks)).toEqual([
      { label: 'P3', index: 1 },
      { label: 'P1', index: 2 },
      { label: 'P2', index: 3 },
      { label: 'P3', index: 4 },
    ])
  })

  it('counts a marker inside code, as the service does, without showing it as a marker', () => {
    const blocks = parseAnswer('`[P1]` then [P2].\n\n```\n[P3]\n```\n\nand [P4].')
    expect(allMarkers(blocks).map((m) => [m.label, m.index])).toEqual([
      ['P2', 2],
      ['P4', 4],
    ])
  })

  it('splits a group into one marker per label (the text of a streaming answer)', () => {
    expect(allMarkers(parseAnswer('x [P1, P2] y [p3; P4]'))).toEqual([
      { label: 'P1', index: 1 },
      { label: 'P2', index: 2 },
      { label: 'P3', index: 3 },
      { label: 'P4', index: 4 },
    ])
  })

  it('wraps an application in app nodes, keeps citation numbering across them, and holds back half a tag while streaming', () => {
    const blocks = parseAnswer('The book says A [P1]. <app>For you, B.</app> And C [P2].')
    const paragraph = blocks[0]
    expect(paragraph?.t).toBe('paragraph')
    const nodes = paragraph!.t === 'paragraph' ? paragraph!.children : []
    expect(nodes.filter((n) => n.t === 'app')).toEqual([{ t: 'app', children: [{ t: 'text', text: 'For you, B.' }] }])
    expect(allMarkers(blocks)).toEqual([
      { label: 'P1', index: 1 },
      { label: 'P2', index: 2 },
    ])
    expect(holdBackIncomplete('For you <ap')).toBe('For you ')
    expect(holdBackIncomplete('For you </app')).toBe('For you ')
    expect(holdBackIncomplete('For you <app>B')).toBe('For you <app>B')
  })

  it('wraps general knowledge in gk nodes, also across blocks, and closes an open span at the end', () => {
    const blocks = parseAnswer('Library says [P1]. <gk>Generally, X.\n\nAnd Y.</gk> Back.\n\n<gk>unclosed')
    const gk = (b: Block) => (b.t === 'paragraph' ? b.children.filter((n) => n.t === 'gk') : [])
    expect(gk(blocks[0]!)).toHaveLength(1)
    expect(gk(blocks[1]!)).toHaveLength(1)
    expect(gk(blocks[2]!)).toHaveLength(1)
    expect(blocks[1]).toMatchObject({
      children: [{ t: 'gk', children: [{ t: 'text', text: 'And Y.' }] }, { t: 'text', text: ' Back.' }],
    })
  })
})

describe('markerStarts', () => {
  it('gives the position and label of every marker in reading order, groups as one position per label', () => {
    const content = 'One [P1]. Two [P2][P3]. Three [P1, P4].'

    expect(markerStarts(content)).toEqual([
      { start: 4, label: 'P1' },
      { start: 14, label: 'P2' },
      { start: 18, label: 'P3' },
      { start: 30, label: 'P1' },
      { start: 30, label: 'P4' },
    ])
  })

  it('counts in UTF-16 units, as the service does', () => {
    expect(markerStarts('\u{1F600}[P1]')).toEqual([{ start: 2, label: 'P1' }])
  })

  it('lists as many markers as the parser reports', () => {
    const content = 'Text `[P1]` and **bold [P2]** and [P3, P4].\n\n```\n[P5]\n```\n- item [P6]'
    const parsed = allMarkersOf(parseAnswer(content))

    expect(markerStarts(content).map((m) => m.label)).toEqual(['P1', 'P2', 'P3', 'P4', 'P5', 'P6'])
    expect(parsed.map((m) => m.label)).toEqual(['P2', 'P3', 'P4', 'P6'])
    expect(parsed.map((m) => m.index)).toEqual([2, 3, 4, 6])
  })
})

function allMarkersOf(blocks: Block[]) {
  return blocks.flatMap((b) =>
    b.t === 'list' ? b.items.flatMap(markers) : b.t === 'code' ? [] : markers(b.children),
  )
}

describe('holdBackIncomplete', () => {
  const full = 'First <gk>general</gk> claim [P1] and then [P2][P3] and [P4, P5] end.'

  it('never ends a streamed prefix inside a tag or a marker, at any cut point', () => {
    for (let cut = 0; cut <= full.length; cut++) {
      const shown = holdBackIncomplete(full.slice(0, cut))
      expect(full.startsWith(shown)).toBe(true)
      expect(shown).not.toMatch(/<\/?g?k?$/)
      expect(shown).not.toMatch(/\[\s*(?:P\d*(?:\s*[,;]\s*P?\d*)*)?\s*$/)
    }
  })

  it('shows the text up to the incomplete token and everything once the token is complete', () => {
    expect(holdBackIncomplete('Claim [P1, P')).toBe('Claim ')
    expect(holdBackIncomplete('Claim [P')).toBe('Claim ')
    expect(holdBackIncomplete('Claim <')).toBe('Claim ')
    expect(holdBackIncomplete('Claim </gk')).toBe('Claim ')
    expect(holdBackIncomplete('Claim [P1]')).toBe('Claim [P1]')
    expect(holdBackIncomplete('Claim <gk>')).toBe('Claim <gk>')
    expect(holdBackIncomplete('Claim [P1, P2]')).toBe('Claim [P1, P2]')
    expect(holdBackIncomplete('A [see below')).toBe('A [see below')
  })
})

describe('withoutApplicationTags', () => {
  it('drops the application tags in either case and keeps the words', () => {
    expect(withoutApplicationTags('A [P1]. <app>For you.</app> <APP>Again.</APP>')).toBe('A [P1]. For you. Again.')
    expect(withoutApplicationTags('<gk>kept</gk>')).toBe('<gk>kept</gk>')
  })
})
