export type { PDFDocumentProxy, PDFPageProxy } from 'pdfjs-dist'

/** A rectangle in fractions (0..1) of the page, measured from its top-left corner in the page's upright orientation. */
export interface NormalizedRect {
  x: number
  y: number
  width: number
  height: number
}
