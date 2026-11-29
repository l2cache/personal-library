import type { Citation, CitationGap } from '../../api/client'

/** Every gap of a citation in words: what is missing and what it means for the reader. */
export const GAP_TEXT: Record<CitationGap, string> = {
  NO_PRINTED_PAGE: 'The book has no printed page number here; only the PDF page is known.',
  NO_EDITION: 'The edition of the book is not known.',
  NO_AUTHOR: 'The author of the book is not known.',
  NO_CHAPTER: 'The chapter of this passage is not known.',
  SECTION_KINDS_UNKNOWN: 'It is not known whether the section around this passage is a chapter, a part or an appendix.',
  EXCERPT_NOT_PERMITTED: 'The excerpt is not shown for this book.',
}

function range(first: string, last: string | null | undefined): string {
  return last && last !== first ? `${first}–${last}` : first
}

/**
 * The pages of a passage: "p. 23 · PDF p. 41", over a page break "pp. 23–24 · PDF pp. 41–42", and only "PDF p. 41"
 * when the book has no printed number there.
 */
export function pagesText(
  printedStart: string | null | undefined,
  printedEnd: string | null | undefined,
  pdfStart: number,
  pdfEnd: number,
): string {
  const pdfMany = pdfEnd > pdfStart
  const pdf = `PDF ${pdfMany ? 'pp.' : 'p.'} ${range(String(pdfStart), String(pdfEnd))}`
  if (!printedStart) return pdf
  const many = !!printedEnd && printedEnd !== printedStart
  return `${many ? 'pp.' : 'p.'} ${range(printedStart, printedEnd)} · ${pdf}`
}

export function citationPages(c: Citation): string {
  return pagesText(c.printedPage, c.printedPageEnd, c.pdfPage, c.pdfPageEnd)
}
