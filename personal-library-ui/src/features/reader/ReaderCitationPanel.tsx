import { Alert, Anchor, Button, Group, Stack, Text } from '@mantine/core'
import { GAP_TEXT, citationPages } from '../conversations/citationText'
import type { ReaderHighlight } from './useReaderHighlight'

interface Props {
  highlight: ReaderHighlight
  /** The PDF page shown now. */
  page: number
  onGoToPage: (page: number) => void
  onClose: () => void
}

/** What the reader says about the passage it was opened for, beside the page (not on it, so nothing hides the text). */
export function ReaderCitationPanel({ highlight, page, onGoToPage, onClose }: Props) {
  const citation = highlight.citation
  const marked = highlight.pages.map((p) => p.page)
  const elsewhere = marked.filter((p) => p !== page)
  return (
    <Stack gap={6} p="xs" style={{ border: '1px solid var(--mantine-color-default-border)', borderRadius: 6 }} data-testid="reader-citation-panel" role="region" aria-label="Cited passage">
      <Group justify="space-between" wrap="nowrap" align="flex-start">
        <Text fw={600} size="sm" data-testid="reader-citation-title">
          {citation ? citation.title : highlight.kind === 'citation' ? 'Citation' : 'Passage'}
        </Text>
        <Button variant="subtle" size="compact-xs" onClick={onClose} aria-label="Close the citation">
          Close
        </Button>
      </Group>
      {highlight.loading && (
        <Text size="xs" c="dimmed">
          Looking for the passage…
        </Text>
      )}
      {highlight.failed && (
        <Alert color="red" p="xs" data-testid="reader-citation-error">
          {highlight.kind === 'citation' ? 'This citation could not be read.' : 'The passage could not be looked up.'}
        </Alert>
      )}
      {citation && (
        <>
          <Text size="xs" data-testid="reader-citation-authors">
            {citation.authors.length > 0 ? citation.authors.join(', ') : 'Author unknown'}
            {citation.edition ? ` · ${citation.edition}` : ''}
          </Text>
          {(citation.chapterTitle || citation.sectionTitle) && (
            <Text size="xs" c="dimmed">
              {[citation.chapterTitle, citation.sectionTitle && citation.sectionTitle !== citation.chapterTitle ? citation.sectionTitle : null]
                .filter(Boolean)
                .join(' › ')}
            </Text>
          )}
          <Text size="sm" fw={500} data-testid="reader-citation-pages">
            {citationPages(citation)}
          </Text>
          {citation.excerpt ? (
            <Text size="xs" fs="italic" data-testid="reader-citation-excerpt">
              “{citation.excerpt}”
            </Text>
          ) : (
            <Text size="xs" c="dimmed" data-testid="reader-citation-excerpt">
              {citation.gaps.includes('EXCERPT_NOT_PERMITTED') ? 'excerpt not permitted' : 'no excerpt'}
            </Text>
          )}
          {citation.gaps
            .filter((gap) => gap !== 'EXCERPT_NOT_PERMITTED')
            .map((gap) => (
              <Text key={gap} size="xs" c="orange.8">
                {GAP_TEXT[gap]}
              </Text>
            ))}
        </>
      )}
      {(highlight.status === 'LOCATED' || highlight.status === 'RELOCATED') && (
        <Stack gap={2} data-testid="reader-highlight-pages">
          <Text size="xs" data-testid="reader-highlight-marked">
            Marked on PDF {marked.length > 1 ? 'pages' : 'page'} {marked.join(', ')}
            {highlight.status === 'RELOCATED' ? ' (found again in the current text of the book)' : ''}
          </Text>
          {highlight.partial && (
            <Text size="xs" c="orange.8" data-testid="reader-highlight-partial">
              Partly marked: some of the passage could not be matched to the page, so only the rest is marked.
            </Text>
          )}
          {elsewhere.length > 0 && (
            <Group gap={6}>
              {elsewhere.map((p) => (
                <Anchor key={p} component="button" type="button" size="xs" onClick={() => onGoToPage(p)}>
                  Go to PDF page {p}
                </Anchor>
              ))}
            </Group>
          )}
        </Stack>
      )}
      {highlight.status === 'NOT_LOCATED' && (
        <Alert color="yellow" p="xs" data-testid="reader-highlight-note">
          {highlight.reason === 'PDF_UNREADABLE'
            ? 'The PDF of this book could not be read just now, so nothing is marked on the page. It is tried again later. The page is the one the citation was made from.'
            : highlight.reason === 'NOT_ALIGNED'
              ? 'The passage was found in the text of this book, but it could not be matched to the page (a scan or a figure), so nothing is marked. The page is the one the citation was made from.'
              : 'The passage could not be located in the current text of this book, so nothing is marked on the page. The page is the one the citation was made from.'}
        </Alert>
      )}
      {highlight.missing && (
        <Alert color="yellow" p="xs" data-testid="reader-highlight-note">
          Where the passage stands on the page has not been worked out yet, so nothing is marked. The page is the one the
          citation was made from; reopening the link tries again.
        </Alert>
      )}
      {highlight.status === 'TEXT_CHANGED' && (
        <Alert color="yellow" p="xs" data-testid="reader-highlight-note">
          The text of this book was extracted again since this link was made, so the passage cannot be marked. The page is
          the one the link points at.
        </Alert>
      )}
    </Stack>
  )
}
