/**
 * The small Markdown subset an answer is written in, read into a tree the renderer can show without HTML injection:
 * paragraphs, headings, bullet and numbered lists, fenced code, and inside them bold, italic, inline code, the
 * citation markers `[P3]` and the `<gk>...</gk>` spans of general knowledge.
 *
 * The n-th `[Pn]` marker of the text (counted over the whole text, in reading order, also inside code) is citation
 * ordinal n: the service numbers the citations of an answer by the markers that remain in its stored content.
 */

export type Inline =
  | { t: 'text'; text: string }
  | { t: 'bold'; children: Inline[] }
  | { t: 'em'; children: Inline[] }
  | { t: 'code'; text: string }
  /** `index` is the 1-based position among all markers of the answer; `label` is what the text says (`P3`). */
  | { t: 'marker'; label: string; index: number }
  /** A stretch the model wrote from general knowledge. */
  | { t: 'gk'; children: Inline[] }

export type Block =
  | { t: 'heading'; level: number; children: Inline[] }
  | { t: 'paragraph'; children: Inline[] }
  | { t: 'list'; ordered: boolean; items: Inline[][] }
  | { t: 'code'; text: string; children: Inline[] }

const SINGLE = /\[P(\d+)\]/g
const GROUP = /\[\s*[Pp]\d+(?:\s*[,;]\s*[Pp]\d+)+\s*\]/
const INLINE_SOURCE = (
  [
    '(`[^`\\n]+`)', // 1 code
    '(\\*\\*[^*\\n]+\\*\\*)', // 2 bold
    '(\\*[^*\\s][^*\\n]*\\*)', // 3 italic
    `(${GROUP.source})`, // 4 group of markers
    '(\\[P\\d+\\])', // 5 marker
  ].join('|')
)

interface Counter {
  markers: number
}

function countMarkers(text: string, counter: Counter) {
  counter.markers += text.match(SINGLE)?.length ?? 0
}

function parseInline(text: string, counter: Counter): Inline[] {
  const out: Inline[] = []
  let last = 0
  const push = (s: string) => s && out.push({ t: 'text', text: s })
  // a regular expression of its own: the recursion below must not share the position of this scan
  const inline = new RegExp(INLINE_SOURCE, 'g')
  for (let m = inline.exec(text); m; m = inline.exec(text)) {
    push(text.slice(last, m.index))
    last = m.index + m[0].length
    if (m[1]) {
      countMarkers(m[1], counter)
      out.push({ t: 'code', text: m[1].slice(1, -1) })
    } else if (m[2]) {
      out.push({ t: 'bold', children: parseInline(m[2].slice(2, -2), counter) })
    } else if (m[3]) {
      out.push({ t: 'em', children: parseInline(m[3].slice(1, -1), counter) })
    } else if (m[4]) {
      for (const label of m[4].match(/[Pp]\d+/g) ?? []) {
        out.push({ t: 'marker', label: label.toUpperCase(), index: ++counter.markers })
      }
    } else if (m[5]) {
      out.push({ t: 'marker', label: m[5].slice(1, -1), index: ++counter.markers })
    }
  }
  push(text.slice(last))
  return out
}

/** Inline content with `<gk>` tags: the open state is carried from one block to the next, as the service balances the tags over the whole answer. */
function parseWithGk(text: string, counter: Counter, gk: { open: boolean }): Inline[] {
  const out: Inline[] = []
  let last = 0
  const take = (s: string) => {
    if (!s) return
    const nodes = parseInline(s, counter)
    if (gk.open) out.push({ t: 'gk', children: nodes })
    else out.push(...nodes)
  }
  for (const m of text.matchAll(/<(\/?)gk>/gi)) {
    take(text.slice(last, m.index))
    last = m.index + m[0].length
    gk.open = m[1] === ''
  }
  take(text.slice(last))
  return out
}

const HEADING = /^(#{1,6})\s+(.*?)\s*#*\s*$/
const BULLET = /^\s*[-*+]\s+(.*)$/
const NUMBERED = /^\s*\d+[.)]\s+(.*)$/
const FENCE = /^\s*```/

/** The blocks of an answer text. Unknown syntax stays text: nothing in the answer is ever interpreted as HTML. */
export function parseAnswer(content: string): Block[] {
  const counter: Counter = { markers: 0 }
  const gk = { open: false }
  const blocks: Block[] = []
  const lines = content.replace(/\r\n?/g, '\n').split('\n')
  let paragraph: string[] = []
  let list = null as { ordered: boolean; items: string[] } | null

  const flushParagraph = () => {
    if (paragraph.length > 0) {
      blocks.push({ t: 'paragraph', children: parseWithGk(paragraph.join(' '), counter, gk) })
      paragraph = []
    }
  }
  const flushList = () => {
    if (list) {
      blocks.push({
        t: 'list',
        ordered: list.ordered,
        items: list.items.map((item) => parseWithGk(item, counter, gk)),
      })
      list = null
    }
  }

  for (let i = 0; i < lines.length; i++) {
    const line = lines[i]!
    if (FENCE.test(line)) {
      flushParagraph()
      flushList()
      const body: string[] = []
      for (i++; i < lines.length && !FENCE.test(lines[i]!); i++) body.push(lines[i]!)
      const text = body.join('\n')
      countMarkers(text, counter)
      blocks.push({ t: 'code', text, children: [] })
      continue
    }
    if (line.trim() === '') {
      flushParagraph()
      flushList()
      continue
    }
    const heading = HEADING.exec(line)
    if (heading) {
      flushParagraph()
      flushList()
      blocks.push({ t: 'heading', level: heading[1]!.length, children: parseWithGk(heading[2]!, counter, gk) })
      continue
    }
    const bullet = BULLET.exec(line)
    const numbered = bullet ? null : NUMBERED.exec(line)
    const item = bullet ?? numbered
    if (item) {
      flushParagraph()
      const ordered = !bullet
      if (list && list.ordered !== ordered) flushList()
      list ??= { ordered, items: [] }
      list.items.push(item[1]!)
      continue
    }
    if (list && /^\s+\S/.test(line)) {
      // a wrapped line of a list item
      list.items[list.items.length - 1] += ' ' + line.trim()
      continue
    }
    flushList()
    paragraph.push(line.trim())
  }
  flushParagraph()
  flushList()
  return blocks
}
