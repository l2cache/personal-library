import { ActionIcon, Alert, Anchor, Button, Center, Group, Loader, Stack, Text, TextInput, Title } from '@mantine/core'
import { useCallback, useEffect, useRef, useState } from 'react'
import { Link, useParams, useSearchParams } from 'react-router'
import { bookFileUrl } from '../../api/client'
import { ReaderSummaryPanel } from '../summaries/ReaderSummaryPanel'
import { PdfPageView } from './PdfPageView'
import { ReaderCitationPanel } from './ReaderCitationPanel'
import { ReaderPageIndicator } from './ReaderPageIndicator'
import { ReaderSidebar } from './ReaderSidebar'
import { parsePageParam } from './pageLabel'
import { useBook, usePageLabels } from './useBookData'
import { usePdf } from './usePdf'
import { useReaderHighlight } from './useReaderHighlight'
import { DEFAULT_ZOOM_INDEX, ZOOM_STEPS, viewportScale } from './zoom'

/** True when a key press belongs to a form control and must not be taken as page navigation. */
function isTyping(target: EventTarget | null): boolean {
  return (
    target instanceof HTMLElement &&
    (target.isContentEditable || ['INPUT', 'TEXTAREA', 'SELECT'].includes(target.tagName))
  )
}

/**
 * `/books/:bookId/read?page=N`: the integrated reader. The page lives in the URL so every page is a deep link; moving
 * to another page adds a history entry (Back returns to the previous page), while correcting an invalid `page` value
 * replaces the current entry.
 */
export function ReaderPage() {
  const { bookId = '' } = useParams()
  const book = useBook(bookId)
  const labels = usePageLabels(bookId)
  const pdf = usePdf(bookFileUrl(bookId))
  const [params, setParams] = useSearchParams()
  const highlight = useReaderHighlight(bookId, params)
  const [renderCount, setRenderCount] = useState(0)
  const [zoomIndex, setZoomIndex] = useState(DEFAULT_ZOOM_INDEX)
  const [outlineOpen, setOutlineOpen] = useState(true)
  const [summaryOpen, setSummaryOpen] = useState(false)
  const [draft, setDraft] = useState<string | null>(null)
  const scrollRef = useRef<HTMLDivElement>(null)

  const ready = pdf.status === 'ready'
  const pageCount = ready ? pdf.pdf.numPages : (book.data?.pageCount ?? 0)
  const rawPage = params.get('page')
  const page = parsePageParam(rawPage, pageCount)

  const goTo = useCallback(
    (target: number) => {
      const next = new URLSearchParams(params)
      const to = Math.min(Math.max(1, target), Math.max(pageCount, 1))
      next.set('page', String(to))
      setParams(next) // `citation`, `hl` and `gen` stay: the passage may run over a page break
    },
    [params, setParams, pageCount],
  )

  const closePassage = useCallback(() => {
    const next = new URLSearchParams(params)
    next.delete('citation')
    next.delete('hl')
    next.delete('gen')
    setParams(next, { replace: true })
  }, [params, setParams])

  // Show the page that is actually displayed in the URL (missing, non-numeric or out-of-range values become valid).
  useEffect(() => {
    if (ready && rawPage !== String(page)) {
      const next = new URLSearchParams(params)
      next.set('page', String(page))
      setParams(next, { replace: true })
    }
  }, [ready, rawPage, page, params, setParams])

  const rects = highlight.pages.find((p) => p.page === page)?.rects ?? []
  const firstRect = rects[0]
  const firstRectKey = firstRect ? `${page}:${firstRect.x}:${firstRect.y}` : ''

  // A new page starts at its top; a page with a marked passage starts with the passage in view, once the page is drawn
  // (before that the rectangles have no size) and again after every zoom.
  useEffect(() => {
    if (scrollRef.current) scrollRef.current.scrollTop = 0
  }, [page])
  useEffect(() => {
    if (!firstRectKey) return
    const mark = scrollRef.current?.querySelector('[data-testid="highlight-rect"]')
    mark?.scrollIntoView?.({ block: 'center', inline: 'nearest' })
  }, [firstRectKey, renderCount])

  useEffect(() => {
    if (!ready) return
    function onKeyDown(event: KeyboardEvent) {
      if (event.defaultPrevented || event.altKey || event.ctrlKey || event.metaKey || isTyping(event.target)) return
      if (event.key === 'ArrowLeft' || event.key === 'PageUp') {
        event.preventDefault()
        if (page > 1) goTo(page - 1)
      } else if (event.key === 'ArrowRight' || event.key === 'PageDown') {
        event.preventDefault()
        if (page < pageCount) goTo(page + 1)
      }
    }
    window.addEventListener('keydown', onKeyDown)
    return () => window.removeEventListener('keydown', onKeyDown)
  }, [ready, page, pageCount, goTo])

  function commitDraft() {
    if (draft !== null && /^\d+$/.test(draft.trim())) {
      const target = Number(draft.trim())
      if (target >= 1 && target <= pageCount) goTo(target)
    }
    setDraft(null)
  }

  if (book.isError || pdf.status === 'error') {
    return (
      <Stack>
        <Alert color="red" data-testid="reader-error">
          {book.isError ? 'This book could not be found.' : 'The PDF could not be opened.'}
        </Alert>
        <Anchor component={Link} to="/">
          Back to the library
        </Anchor>
      </Stack>
    )
  }
  if (pdf.status === 'loading') {
    return (
      <Center mih={240}>
        <Loader />
      </Center>
    )
  }

  const label = labels.data?.labels[page - 1] ?? null
  const zoom = ZOOM_STEPS[zoomIndex] ?? 1

  return (
    <Stack gap="sm">
      <Group justify="space-between" wrap="wrap" gap="xs">
        <Title order={3} lineClamp={1} style={{ minWidth: 0 }}>
          {book.data?.originalFilename ?? 'Reader'}
        </Title>
        <Group gap="xs" wrap="wrap">
          <Button variant="default" size="xs" onClick={() => setOutlineOpen((open) => !open)}>
            Outline
          </Button>
          <Button
            variant={summaryOpen ? 'filled' : 'default'}
            size="xs"
            aria-pressed={summaryOpen}
            onClick={() => setSummaryOpen((open) => !open)}
            data-testid="reader-summary-toggle"
          >
            Summary
          </Button>
          <Button component="a" href={bookFileUrl(bookId, true)} download variant="default" size="xs">
            Download
          </Button>
          <Anchor component={Link} to="/" size="sm">
            Library
          </Anchor>
        </Group>
      </Group>

      <Group gap="md" align="center" data-testid="reader-toolbar">
        <Button variant="default" size="xs" disabled={page <= 1} onClick={() => goTo(page - 1)}>
          Previous
        </Button>
        <TextInput
          aria-label="Go to PDF page"
          size="xs"
          w={80}
          inputMode="numeric"
          value={draft ?? String(page)}
          onChange={(event) => setDraft(event.currentTarget.value)}
          onFocus={(event) => event.currentTarget.select()}
          onBlur={commitDraft}
          onKeyDown={(event) => {
            if (event.key === 'Enter') commitDraft()
            if (event.key === 'Escape') setDraft(null)
          }}
        />
        <Text size="sm" c="dimmed">
          / {pageCount}
        </Text>
        <Button variant="default" size="xs" disabled={page >= pageCount} onClick={() => goTo(page + 1)}>
          Next
        </Button>
        <ReaderPageIndicator pdfPage={page} label={label} />
        <Group gap={4} ml="auto">
          <ActionIcon
            variant="default"
            aria-label="Zoom out"
            disabled={zoomIndex === 0}
            onClick={() => setZoomIndex((i) => i - 1)}
          >
            −
          </ActionIcon>
          <Text size="sm" w={48} ta="center" data-testid="zoom-level" title="100% is actual size (96 dpi)">
            {Math.round(zoom * 100)}%
          </Text>
          <ActionIcon
            variant="default"
            aria-label="Zoom in"
            disabled={zoomIndex === ZOOM_STEPS.length - 1}
            onClick={() => setZoomIndex((i) => i + 1)}
          >
            +
          </ActionIcon>
        </Group>
      </Group>

      <Group align="flex-start" wrap="nowrap" gap="md">
        {(outlineOpen || summaryOpen || highlight.kind !== 'none') && (
          <Stack gap="sm" style={{ width: 260, flexShrink: 0, maxHeight: '75vh', overflow: 'auto' }}>
            {highlight.kind !== 'none' && (
              <ReaderCitationPanel highlight={highlight} page={page} onGoToPage={goTo} onClose={closePassage} />
            )}
            {summaryOpen && <ReaderSummaryPanel bookId={bookId} page={page} onClose={() => setSummaryOpen(false)} />}
            {outlineOpen && <ReaderSidebar bookId={bookId} pdf={pdf.pdf} onNavigate={goTo} />}
          </Stack>
        )}
        <div
          ref={scrollRef}
          data-testid="reader-scroll"
          style={{ flex: 1, overflow: 'auto', maxHeight: '75vh', minWidth: 0 }}
        >
          <PdfPageView
            pdf={pdf.pdf}
            pageNumber={page}
            scale={viewportScale(zoom)}
            highlights={rects}
            onRendered={() => setRenderCount((n) => n + 1)}
          />
        </div>
      </Group>
    </Stack>
  )
}
