import { Alert } from '@mantine/core'
import { useEffect, useRef, useState, type CSSProperties } from 'react'
import { HighlightOverlay } from './HighlightOverlay'
import type { NormalizedRect, PDFDocumentProxy } from './pdfTypes'

/** Upper bound for the canvas backing store; larger pages are rendered at a lower resolution instead of failing. */
const MAX_CANVAS_PIXELS = 16 * 1024 * 1024

interface Props {
  pdf: PDFDocumentProxy
  pageNumber: number
  scale: number
  /** Rectangles normalised to the displayed page (see `HighlightOverlay`). */
  highlights?: NormalizedRect[]
  /** Called each time the page (canvas, text layer) is completely drawn, at its final size. */
  onRendered?: () => void
}

/** Renders one page: canvas, selectable text layer and the highlight overlay. */
export function PdfPageView({ pdf, pageNumber, scale, highlights = [], onRendered }: Props) {
  const canvasRef = useRef<HTMLCanvasElement>(null)
  const textRef = useRef<HTMLDivElement>(null)
  const [size, setSize] = useState({ width: 0, height: 0 })
  const [renderedKey, setRenderedKey] = useState('')
  const [failed, setFailed] = useState<{ key: string; message: string }>()
  const key = `${pageNumber}@${scale}`
  const renderedCallback = useRef(onRendered)
  useEffect(() => {
    renderedCallback.current = onRendered
  })

  useEffect(() => {
    let cancelled = false
    let cancelRender: (() => void) | undefined
    let release: (() => void) | undefined
    const text = textRef.current
    text?.replaceChildren()

    void (async () => {
      try {
        const { TextLayer } = await import('./pdfjs')
        const page = await pdf.getPage(pageNumber)
        release = () => void page.cleanup()
        if (cancelled) return
        const viewport = page.getViewport({ scale })
        const canvas = canvasRef.current
        if (!canvas || !text) return
        const ratio = Math.min(
          window.devicePixelRatio || 1,
          Math.sqrt(MAX_CANVAS_PIXELS / (viewport.width * viewport.height)),
        )
        canvas.width = Math.floor(viewport.width * ratio)
        canvas.height = Math.floor(viewport.height * ratio)
        setSize({ width: viewport.width, height: viewport.height })

        const renderTask = page.render({
          canvas,
          viewport,
          transform: ratio === 1 ? undefined : [ratio, 0, 0, ratio, 0, 0],
        })
        const textLayer = new TextLayer({ textContentSource: page.streamTextContent(), container: text, viewport })
        cancelRender = () => {
          renderTask.cancel()
          textLayer.cancel()
        }
        await Promise.all([renderTask.promise, textLayer.render()])
        if (!cancelled) {
          setRenderedKey(key)
          renderedCallback.current?.()
        }
      } catch (error) {
        // A render that was cancelled because the page or zoom changed is expected; anything else is shown.
        if (!cancelled && !isCancellation(error)) {
          setFailed({ key, message: error instanceof Error ? error.message : 'The page could not be rendered' })
        }
      }
    })()

    return () => {
      cancelled = true
      cancelRender?.()
      release?.()
    }
  }, [pdf, pageNumber, scale, key])

  // pdf.js's own stylesheet defines these variables on `.pdfViewer .page`; the text layer sizes its spans and itself
  // from them, so the page wrapper has to provide them.
  const style: CSSProperties & Record<string, unknown> = {
    position: 'relative',
    width: size.width || undefined,
    height: size.height || undefined,
    margin: '0 auto',
    background: 'white',
    boxShadow: '0 1px 6px rgba(0, 0, 0, 0.3)',
    '--scale-factor': scale,
    '--user-unit': 1,
    '--total-scale-factor': 'calc(var(--scale-factor) * var(--user-unit))',
    '--scale-round-x': '1px',
    '--scale-round-y': '1px',
  }

  return (
    <>
      {failed?.key === key && (
        <Alert color="red" mb="sm" data-testid="render-error">
          This page could not be rendered: {failed.message}
        </Alert>
      )}
      <div data-testid="pdf-page" data-page-number={pageNumber} data-rendered={renderedKey === key} style={style}>
        <canvas ref={canvasRef} style={{ width: size.width, height: size.height, display: 'block' }} />
        <div ref={textRef} className="textLayer" data-testid="text-layer" />
        {highlights.length > 0 && (
          <HighlightOverlay rects={highlights} displayWidth={size.width} displayHeight={size.height} />
        )}
      </div>
    </>
  )
}

function isCancellation(error: unknown): boolean {
  return error instanceof Error && error.name === 'RenderingCancelledException'
}
