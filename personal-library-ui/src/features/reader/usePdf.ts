import { useEffect, useState } from 'react'
import type { PDFDocumentLoadingTask } from 'pdfjs-dist'
import type { PDFDocumentProxy } from './pdfTypes'

export type PdfState =
  | { status: 'loading' }
  | { status: 'error'; message: string }
  | { status: 'ready'; pdf: PDFDocumentProxy }

/**
 * Where the build serves the pdf.js support files (`pdfjsAssets` plugin in `vite.config.ts`): Adobe CMaps for CJK
 * text, the standard 14 fonts for PDFs that do not embed them, and the wasm decoders for JPEG2000/JBIG2 scans.
 */
export const PDFJS_ASSETS = {
  cMapUrl: '/pdfjs/cmaps/',
  cMapPacked: true,
  standardFontDataUrl: '/pdfjs/standard_fonts/',
  wasmUrl: '/pdfjs/wasm/',
  iccUrl: '/pdfjs/iccs/',
}

/**
 * Opens a PDF with pdf.js. `disableAutoFetch` stops it from downloading the rest of the file in the background, and
 * `disableStream` makes it use ranged XHR requests: with fetch streaming pdf.js opens one unranged request and keeps
 * receiving the whole file (measured: 150 MiB arrived while the first page was shown).
 *
 * The loading task is created only while the effect is still current and is destroyed on cleanup, so a quick unmount
 * (StrictMode, fast navigation) leaves no worker behind.
 */
export function usePdf(url: string): PdfState {
  const [result, setResult] = useState<{ url: string; state: PdfState }>()

  useEffect(() => {
    let cancelled = false
    let task: PDFDocumentLoadingTask | undefined
    import('./pdfjs')
      .then(({ getDocument }) => {
        if (cancelled) return undefined
        task = getDocument({ url, disableAutoFetch: true, disableStream: true, ...PDFJS_ASSETS })
        return task.promise
      })
      .then((pdf) => {
        if (pdf && !cancelled) setResult({ url, state: { status: 'ready', pdf } })
      })
      .catch((error: unknown) => {
        if (!cancelled) {
          setResult({
            url,
            state: { status: 'error', message: error instanceof Error ? error.message : 'The PDF could not be opened' },
          })
        }
      })
    return () => {
      cancelled = true
      void task?.destroy()
    }
  }, [url])

  return result?.url === url ? result.state : { status: 'loading' }
}
