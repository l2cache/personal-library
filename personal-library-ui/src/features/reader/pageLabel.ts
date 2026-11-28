/** The text of the page indicator: "p. xii · PDF 14", or "PDF 14" when the page has no printed label. */
export function pageIndicatorText(pdfPage: number, label: string | null | undefined): string {
  return label ? `p. ${label} · PDF ${pdfPage}` : `PDF ${pdfPage}`
}

/** Parses the `page` query parameter; anything that is not a whole page number inside the book falls back to 1. */
export function parsePageParam(value: string | null, pageCount: number): number {
  if (value === null || !/^\d+$/.test(value)) return 1
  const page = Number(value)
  return page >= 1 && page <= pageCount ? page : 1
}
