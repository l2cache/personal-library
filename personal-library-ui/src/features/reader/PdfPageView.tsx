import { useEffect, useRef, useState, type CSSProperties } from 'react'
import { HighlightOverlay, type Rotation } from './HighlightOverlay'
import type { NormalizedRect, PDFDocumentProxy } from './pdfTypes'

interface Props {
  pdf: PDFDocumentProxy
  pageNumber: number
  scale: number
  highlights?: NormalizedRect[]
}

/** Renders one page: canvas, selectable text layer and the highlight overlay. */
export function PdfPageView({ pdf, pageNumber, scale, highlights = [] }: Props) {
  const canvasRef = useRef<HTMLCanvasElement>(null)
  const textRef = useRef<HTMLDivElement>(null)
  const [size, setSize] = useState({ width: 0, height: 0, rotation: 0 as Rotation })
  const [renderedKey, setRenderedKey] = useState('')
  const key = `${pageNumber}@${scale}`

  useEffect(() => {
    let cancelled = false
    let cancelRender: (() => void) | undefined
    const text = textRef.current
    text?.replaceChildren()

    void (async () => {
      const { TextLayer } = await import('./pdfjs')
      const page = await pdf.getPage(pageNumber)
      if (cancelled) return
      const viewport = page.getViewport({ scale })
      const canvas = canvasRef.current
      if (!canvas || !text) return
      const ratio = window.devicePixelRatio || 1
      canvas.width = Math.floor(viewport.width * ratio)
      canvas.height = Math.floor(viewport.height * ratio)
      setSize({ width: viewport.width, height: viewport.height, rotation: normalizeRotation(viewport.rotation) })

      const renderTask = page.render({
        canvas,
        viewport,
        transform: ratio === 1 ? undefined : [ratio, 0, 0, ratio, 0, 0],
      })
      const textLayer = new TextLayer({
        textContentSource: page.streamTextContent(),
        container: text,
        viewport,
      })
      cancelRender = () => {
        renderTask.cancel()
        textLayer.cancel()
      }
      try {
        await Promise.all([renderTask.promise, textLayer.render()])
        if (!cancelled) setRenderedKey(key)
      } catch {
        // A cancelled render rejects; the render that replaced it reports its own result.
      }
    })()

    return () => {
      cancelled = true
      cancelRender?.()
    }
  }, [pdf, pageNumber, scale, key])

  const style: CSSProperties & Record<string, unknown> = {
    position: 'relative',
    width: size.width || undefined,
    height: size.height || undefined,
    margin: '0 auto',
    background: 'white',
    boxShadow: '0 1px 6px rgba(0, 0, 0, 0.3)',
    '--scale-factor': scale,
  }

  return (
    <div data-testid="pdf-page" data-page-number={pageNumber} data-rendered={renderedKey === key} style={style}>
      <canvas ref={canvasRef} style={{ width: size.width, height: size.height, display: 'block' }} />
      <div ref={textRef} className="textLayer" data-testid="text-layer" />
      {highlights.length > 0 && (
        <HighlightOverlay
          rects={highlights}
          displayWidth={size.width}
          displayHeight={size.height}
          rotation={size.rotation}
        />
      )}
    </div>
  )
}

function normalizeRotation(rotation: number): Rotation {
  return (((rotation % 360) + 360) % 360) as Rotation
}
