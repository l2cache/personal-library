import { Alert, Anchor, Button, Loader, Stack, Text, Title } from '@mantine/core'
import { Link } from 'react-router'
import { SummaryBlock } from './SummaryBlock'
import { nodeAtPage, stateMessage, summarisedFrom, useSummaries, useSummaryBranch } from './useSummaries'

function SectionSummary({ bookId, sectionId }: { bookId: string; sectionId: string }) {
  const branch = useSummaryBranch(bookId, sectionId, false)
  if (branch.isPending) return <Loader size="xs" aria-label="Loading the summary" />
  if (branch.isError) return <Alert color="red">{branch.error.message}</Alert>
  const summary = branch.data.items.find((i) => i.sectionId === sectionId)?.summary
  return summary ? <SummaryBlock summary={summary} /> : <Text size="xs">This summary is not available.</Text>
}

/**
 * The summary of the part of the book the reader is on: the section that holds the page, or, when it is too small to
 * have one, the chapter above it. Reads what the service stored; no model is asked.
 */
export function ReaderSummaryPanel({ bookId, page, onClose }: { bookId: string; page: number; onClose: () => void }) {
  const query = useSummaries(bookId)
  let body: React.ReactNode
  if (query.isPending) {
    body = <Loader size="xs" />
  } else if (query.isError) {
    body = <Alert color="red">{query.error.message}</Alert>
  } else {
    const overview = query.data
    const here = nodeAtPage(overview.nodes, page)
    const summarised = summarisedFrom(overview.nodes, here)
    const message = stateMessage(overview)
    if (summarised) {
      body = (
        <Stack gap="xs">
          <Text fw={600} size="sm" data-testid="reader-summary-title">
            {summarised.title}
          </Text>
          {here && here.sectionId !== summarised.sectionId && (
            <Text size="xs" c="dimmed" data-testid="reader-summary-covering">
              {here.title} is read in the summary of {summarised.title}.
            </Text>
          )}
          <SectionSummary bookId={bookId} sectionId={summarised.sectionId} />
        </Stack>
      )
    } else if (message !== null) {
      body = (
        <Text size="sm" data-testid="reader-summary-state">
          {message}
        </Text>
      )
    } else if (here?.coverage === 'GAP') {
      body = (
        <Text size="sm" data-testid="reader-summary-none">
          The model could not summarise {here.title}
          {here.gapReason ? `: ${here.gapReason}` : '.'}
        </Text>
      )
    } else {
      body = (
        <Text size="sm" data-testid="reader-summary-none">
          This part of the book has no summary.
        </Text>
      )
    }
    if (overview.book && !summarised && message === null) {
      body = (
        <Stack gap="xs">
          {body}
          <Text fw={600} size="sm">
            The whole book
          </Text>
          <SummaryBlock summary={overview.book} />
        </Stack>
      )
    }
  }
  return (
    <Stack gap="xs" p="sm" data-testid="reader-summary" role="region" aria-label="Summary">
      <Title order={5}>Summary</Title>
      {body}
      <Anchor component={Link} to={`/books/${bookId}`} size="xs">
        All summaries of this book
      </Anchor>
      <Button variant="default" size="xs" onClick={onClose}>
        Close summary
      </Button>
    </Stack>
  )
}
