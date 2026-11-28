import { ActionIcon, Alert, Anchor, Button, Center, Group, Loader, NumberInput, Stack, Text, Title } from '@mantine/core'
import { useCallback, useState } from 'react'
import { Link, useParams, useSearchParams } from 'react-router'
import { bookFileUrl } from '../../api/client'
import { OutlineSidebar } from './OutlineSidebar'
import { PdfPageView } from './PdfPageView'
import { ReaderPageIndicator } from './ReaderPageIndicator'
import { parsePageParam } from './pageLabel'
import { useBook, usePageLabels } from './useBookData'
import { usePdf } from './usePdf'

const ZOOM_STEPS = [0.5, 0.75, 1, 1.25, 1.5, 2, 3]

/** `/books/:bookId/read?page=N`: the integrated reader. The page lives in the URL so every page is a deep link. */
export function ReaderPage() {
  const { bookId = '' } = useParams()
  const book = useBook(bookId)
  const labels = usePageLabels(bookId)
  const pdf = usePdf(bookFileUrl(bookId))
  const [params, setParams] = useSearchParams()
  const [zoomIndex, setZoomIndex] = useState(2)
  const [outlineOpen, setOutlineOpen] = useState(true)

  const pageCount = pdf.status === 'ready' ? pdf.pdf.numPages : (book.data?.pageCount ?? 0)
  const page = parsePageParam(params.get('page'), pageCount)
  const goTo = useCallback(
    (target: number) => {
      const next = new URLSearchParams(params)
      next.set('page', String(Math.min(Math.max(1, target), Math.max(pageCount, 1))))
      setParams(next, { replace: true })
    },
    [params, setParams, pageCount],
  )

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
  const scale = (ZOOM_STEPS[zoomIndex] ?? 1) * 1.5

  return (
    <Stack gap="sm">
      <Group justify="space-between" wrap="nowrap">
        <Title order={3} lineClamp={1}>
          {book.data?.originalFilename ?? 'Reader'}
        </Title>
        <Group gap="xs">
          <Button variant="default" size="xs" onClick={() => setOutlineOpen((open) => !open)}>
            Outline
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
        <NumberInput
          aria-label="Go to PDF page"
          size="xs"
          w={80}
          min={1}
          max={pageCount}
          hideControls
          value={page}
          onChange={(value) => typeof value === 'number' && goTo(value)}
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
          <Text size="sm" w={48} ta="center" data-testid="zoom-level">
            {Math.round((ZOOM_STEPS[zoomIndex] ?? 1) * 100)}%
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
        {outlineOpen && (
          <div style={{ width: 260, flexShrink: 0, maxHeight: '75vh', overflow: 'auto' }}>
            <OutlineSidebar pdf={pdf.pdf} onNavigate={goTo} />
          </div>
        )}
        <div style={{ flex: 1, overflow: 'auto', maxHeight: '75vh', minWidth: 0 }}>
          <PdfPageView pdf={pdf.pdf} pageNumber={page} scale={scale} />
        </div>
      </Group>
    </Stack>
  )
}
