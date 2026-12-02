import type { SummaryNode, SummaryOverview, SummaryText } from '../../api/client'

export const BOOK = '0196a000-0000-7000-8000-000000000001'

export function summaryText(text: string, overrides: Partial<SummaryText> = {}): SummaryText {
  return {
    level: 'LEAF',
    text,
    words: text.split(/\s+/).length,
    model: 'claude-haiku-5-5',
    createdAt: '2026-12-01T10:00:00Z',
    sampled: false,
    chunksGiven: 2,
    chunksTotal: 2,
    supports: [{ chunkId: 'c1', pdfPage: 12, readerPath: `/books/${BOOK}/read?page=12&hl=100-200&gen=1` }],
    ...overrides,
  }
}

export function node(id: string, title: string, overrides: Partial<SummaryNode> = {}): SummaryNode {
  return {
    sectionId: id,
    parentId: null,
    ordinal: 0,
    depth: 0,
    kind: 'CHAPTER',
    title,
    printedPage: null,
    pdfPage: 10,
    pdfPageEnd: 12,
    coverage: 'SUMMARIZED',
    summaryLevel: 'CHAPTER',
    words: 100,
    sampled: false,
    chunksGiven: 2,
    chunksTotal: 2,
    supportCount: 1,
    gapReason: null,
    ...overrides,
  } as SummaryNode
}

/** A part with a chapter (two sections and a small one) and a chapter with a gap. */
export const overview: SummaryOverview = {
  state: 'DONE',
  detail: '3 sections, 1 chapter and the book summarised',
  waiting: false,
  book: summaryText('The book is about domain models.', { level: 'BOOK', supports: [] }),
  nodes: [
    node('part', 'The Part', { kind: 'PART', coverage: 'PART', summaryLevel: null, pdfPage: 8, pdfPageEnd: 40 }),
    node('ch1', 'Chapter One', { parentId: 'part', depth: 1, pdfPage: 10, pdfPageEnd: 25 }),
    node('s1', 'Roots', { parentId: 'ch1', depth: 2, kind: 'SECTION', summaryLevel: 'LEAF', pdfPage: 12, pdfPageEnd: 14 }),
    node('s2', 'Tiny', {
      parentId: 'ch1',
      depth: 2,
      kind: 'SECTION',
      coverage: 'FOLDED',
      summaryLevel: null,
      pdfPage: 20,
      pdfPageEnd: 21,
    }),
    node('ch2', 'Chapter Two', {
      parentId: 'part',
      depth: 1,
      pdfPage: 30,
      pdfPageEnd: 40,
      coverage: 'GAP',
      summaryLevel: null,
      gapReason: 'The model gave no usable summary',
    }),
  ],
  nodesTruncated: false,
  summarised: 2,
  gaps: 1,
  strayGaps: [],
  unplacedSummaries: 0,
} as SummaryOverview
