import { Loader, SegmentedControl, Stack } from '@mantine/core'
import { useState } from 'react'
import { TocSidebar } from '../contents/TocSidebar'
import { useSections } from '../contents/useSections'
import { OutlineSidebar } from './OutlineSidebar'
import type { PDFDocumentProxy } from './pdfTypes'

/**
 * The reader's side panel: the contents of the book from its sections when the service found some (the table of
 * contents, the PDF outline or the headings), and the PDF's own outline. Blocks of pages made only to give a book
 * boundaries are not a contents, so a book with nothing else shows the PDF outline alone.
 */
export function ReaderSidebar({
  bookId,
  pdf,
  onNavigate,
}: {
  bookId: string
  pdf: PDFDocumentProxy
  onNavigate: (pdfPage: number) => void
}) {
  const sections = useSections(bookId)
  const [view, setView] = useState<'contents' | 'outline'>('contents')
  const list = sections.data
  // the PDF outline is not shown while the answer is on its way: it would flash and then be replaced
  if (sections.isPending) return <Loader size="xs" data-testid="sidebar-loading" />
  const hasContents = !!list && list.source !== null && list.source !== 'SYNTHETIC' && list.sections.length > 0
  if (!hasContents) return <OutlineSidebar pdf={pdf} onNavigate={onNavigate} />
  return (
    <Stack gap="xs">
      <SegmentedControl
        size="xs"
        fullWidth
        value={view}
        onChange={(value) => setView(value as 'contents' | 'outline')}
        data={[
          { label: 'Contents', value: 'contents' },
          { label: 'PDF outline', value: 'outline' },
        ]}
        data-testid="sidebar-switch"
      />
      {view === 'contents' ? (
        <TocSidebar sections={list.sections} onNavigate={onNavigate} />
      ) : (
        <OutlineSidebar pdf={pdf} onNavigate={onNavigate} />
      )}
    </Stack>
  )
}
