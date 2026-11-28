// The only module that imports pdf.js at run time. It is loaded on demand (dynamic import) so the library screens
// do not pay for it, and tests replace it with vi.mock('./pdfjs').
import 'pdfjs-dist/web/pdf_viewer.css'
import * as pdfjs from 'pdfjs-dist'
import workerUrl from 'pdfjs-dist/build/pdf.worker.min.mjs?url'

pdfjs.GlobalWorkerOptions.workerSrc = workerUrl

export const { getDocument, TextLayer } = pdfjs
