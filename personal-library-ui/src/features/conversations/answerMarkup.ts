/**
 * The small Markdown subset an answer is written in, read into a tree the renderer can show without HTML injection:
 * paragraphs, headings, bullet and numbered lists, fenced code, and inside them bold, italic, inline code, the
 * citation markers `[P3]`, the `<gk>...</gk>` spans of general knowledge and the `<app>...</app>` spans of application
 * (what an answer says about the owner's problem: its own reading, not the books').
 *
 * Markers are counted over the whole text in reading order, also inside code: the n-th marker the parser reports is the
 * n-th marker of the raw content, whose position `markerStarts` gives. A citation belongs to a marker only when the
 * service says so (its `markerStart` is the position of that marker and its label is the marker's label).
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
  /** A stretch the model wrote as its own application of the books to the owner's problem. */
  | { t: 'app'; children: Inline[] }
  /** A sentence that states something and names no source (the service reports where it is). */
  | { t: 'unsourced'; children: Inline[] }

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

/** Stand-ins (private use characters) that mark where an unsourced sentence starts and ends while the text is read. */
const OPEN = '\uE000'
const CLOSE = '\uE001'

/** A position range of the content, UTF-16 units as the service counts them. */
export interface Range {
  start: number
  end: number
}

/** A marker of the raw content: where it starts (UTF-16 index) and what it says. */
export interface MarkerPosition {
  start: number
  label: string
}

const RAW_MARKER = new RegExp(`\\[P\\d+\\]|${GROUP.source}`, 'g')

/** The markers of the raw content in reading order, each with its position: the n-th entry is the n-th marker the parser reports. */
export function markerStarts(content: string): MarkerPosition[] {
  const found: MarkerPosition[] = []
  for (const m of content.matchAll(RAW_MARKER)) {
    for (const label of m[0].match(/[Pp]\d+/g) ?? []) found.push({ start: m.index, label: label.toUpperCase() })
  }
  return found
}

const LEADING_MARKUP = /^(?:#{1,6}\s+|[-*+]\s+|\d+[.)]\s+)/

/** The content with stand-ins around each given range (after a leading heading or list mark, which must stay first on its line). */
function withUnsourced(content: string, ranges: Range[]): string {
  const valid = ranges
    .filter((r) => r.start >= 0 && r.end > r.start && r.end <= content.length)
    .sort((a, b) => b.start - a.start)
  let text = content
  let limit = content.length
  for (const r of valid) {
    if (r.end > limit) continue
    const lead = LEADING_MARKUP.exec(content.slice(r.start, r.end))?.[0].length ?? 0
    const start = r.start + lead
    if (start >= r.end) continue
    text = text.slice(0, start) + OPEN + text.slice(start, r.end) + CLOSE + text.slice(r.end)
    limit = r.start
  }
  return text
}

/**
 * The text of an answer that is still being written, without its incomplete end: half a tag (`<g`, `</gk`) or half a
 * marker (`[P`, `[P1, P`) is held back until the rest arrives, so that it never shows on the screen.
 */
export function holdBackIncomplete(text: string): string {
  return text.replace(/(?:<\/?(?:gk?|a(?:pp?)?)?|\[\s*(?:[Pp]\d*(?:\s*[,;]\s*(?:[Pp]\d*)?)*\s*)?)$/, '')
}

/**
 * The text of an answer to which `<app>` spans do not belong (every intent but APPLY: the service removes the tags from the
 * final text): the tags are dropped, so that a draft that still has them shows no "applied to your problem" badge.
 */
export function withoutApplicationTags(text: string): string {
  return text.replace(/<\/?app>/gi, '')
}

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
function parseWithGk(text: string, counter: Counter, gk: { open: 'gk' | 'app' | null; unsourced: boolean }): Inline[] {
  const out: Inline[] = []
  let last = 0
  const emit = (s: string) => {
    if (!s) return
    let nodes = parseInline(s, counter)
    if (gk.unsourced) nodes = [{ t: 'unsourced', children: nodes }]
    if (gk.open) out.push({ t: gk.open, children: nodes })
    else out.push(...nodes)
  }
  const take = (s: string) => {
    let from = 0
    for (const m of s.matchAll(/[\uE000\uE001]/g)) {
      emit(s.slice(from, m.index))
      gk.unsourced = m[0] === OPEN
      from = m.index + 1
    }
    emit(s.slice(from))
  }
  for (const m of text.matchAll(/<(\/?)(gk|app)>/gi)) {
    take(text.slice(last, m.index))
    last = m.index + m[0].length
    gk.open = m[1] === '' ? (m[2]!.toLowerCase() as 'gk' | 'app') : null
  }
  take(text.slice(last))
  return out
}

const HEADING = /^(#{1,6})\s+(.*?)\s*#*\s*$/
const BULLET = /^\s*[-*+]\s+(.*)$/
const NUMBERED = /^\s*\d+[.)]\s+(.*)$/
const FENCE = /^\s*```/

/** The blocks of an answer text. Unknown syntax stays text: nothing in the answer is ever interpreted as HTML. */
export function parseAnswer(raw: string, unsourced: Range[] = []): Block[] {
  const content = unsourced.length > 0 ? withUnsourced(raw, unsourced) : raw
  const counter: Counter = { markers: 0 }
  const gk = { open: null as 'gk' | 'app' | null, unsourced: false }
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
