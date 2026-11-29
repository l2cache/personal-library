import { describe, expect, it } from 'vitest'
import { parseAnswer, type Block, type Inline } from './answerMarkup'

function markers(nodes: Inline[]): { label: string; index: number }[] {
  return nodes.flatMap((n): { label: string; index: number }[] => {
    if (n.t === 'marker') return [{ label: n.label, index: n.index }]
    if (n.t === 'bold' || n.t === 'em' || n.t === 'gk') return markers(n.children)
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
