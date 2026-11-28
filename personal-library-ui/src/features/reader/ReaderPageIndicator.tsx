import { Text } from '@mantine/core'
import { pageIndicatorText } from './pageLabel'

/** Shows the printed label and the PDF page number of the page being read. */
export function ReaderPageIndicator({ pdfPage, label }: { pdfPage: number; label: string | null | undefined }) {
  return (
    <Text data-testid="page-indicator" fw={500} aria-live="polite">
      {pageIndicatorText(pdfPage, label)}
    </Text>
  )
}
