import { useEffect, useState } from 'react'
import type { PDFDocumentProxy } from './pdfTypes'

export type PdfState =
  | { status: 'loading' }
  | { status: 'error'; message: string }
  | { status: 'ready'; pdf: PDFDocumentProxy }

/**
 * Opens a PDF with pdf.js. pdf.js reads it with HTTP Range requests, so only the parts needed for the visible page
 * are fetched. `disableAutoFetch` stops it from downloading the rest of the file in the background, and
 * `disableStream` makes it use ranged XHR requests: with fetch streaming pdf.js opens one unranged request and keeps
 * receiving the whole file (measured: 150 MiB arrived while the first page was shown).
 */
export function usePdf(url: string): PdfState {
  const [result, setResult] = useState<{ url: string; state: PdfState }>()

  useEffect(() => {
    let cancelled = false
    let destroy: (() => Promise<void>) | undefined
    import('./pdfjs')
      .then(({ getDocument }) => {
        const task = getDocument({ url, disableAutoFetch: true, disableStream: true })
        destroy = () => task.destroy()
        return task.promise
      })
      .then((pdf) => {
        if (!cancelled) setResult({ url, state: { status: 'ready', pdf } })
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
      void destroy?.()
    }
  }, [url])

  return result?.url === url ? result.state : { status: 'loading' }
}
