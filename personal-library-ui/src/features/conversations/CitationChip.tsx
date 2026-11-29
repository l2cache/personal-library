import { Anchor, Badge, Popover, Stack, Text } from '@mantine/core'
import { Link } from 'react-router'
import type { Citation, PassageView } from '../../api/client'
import { GAP_TEXT, citationPages, pagesText } from './citationText'

/**
 * A citation inside an answer: a small numbered chip that opens a card with the book, its place, the pages (printed
 * and PDF), the excerpt the claim rests on (or the statement that it is not permitted), every gap of the metadata in
 * words, and a link that opens the reader at the page.
 */
export function CitationChip({ citation }: { citation: Citation }) {
  const pages = citationPages(citation)
  const place = [citation.chapterTitle, citation.sectionTitle && citation.sectionTitle !== citation.chapterTitle ? citation.sectionTitle : null]
    .filter(Boolean)
    .join(' › ')
  return (
    <Popover width={360} position="bottom" withArrow shadow="md" trapFocus={false}>
      <Popover.Target>
        <Badge
          component="button"
          type="button"
          size="sm"
          radius="sm"
          variant="light"
          mx={2}
          style={{ cursor: 'pointer', verticalAlign: 'baseline' }}
          aria-label={`Citation ${citation.ordinal}: ${citation.title}, ${pages}`}
          title={`${citation.title} · ${pages}`}
          data-testid="citation-chip"
        >
          {citation.ordinal}
        </Badge>
      </Popover.Target>
      <Popover.Dropdown data-testid="citation-card">
        <Stack gap={6}>
          <Text fw={600} data-testid="citation-title">
            {citation.title}
          </Text>
          <Text size="sm" data-testid="citation-authors">
            {citation.authors.length > 0 ? citation.authors.join(', ') : 'Author unknown'}
            {citation.edition ? ` · ${citation.edition}` : ''}
          </Text>
          {place && (
            <Text size="sm" c="dimmed" data-testid="citation-place">
              {place}
            </Text>
          )}
          <Text size="sm" fw={500} data-testid="citation-pages">
            {pages}
          </Text>
          {citation.excerpt ? (
            <Text size="sm" fs="italic" data-testid="citation-excerpt">
              “{citation.excerpt}”
            </Text>
          ) : (
            <Text size="sm" c="dimmed" data-testid="citation-excerpt">
              {citation.gaps.includes('EXCERPT_NOT_PERMITTED') ? 'excerpt not permitted' : 'no excerpt'}
            </Text>
          )}
          {citation.gaps.map((gap) => (
            <Text key={gap} size="xs" c="orange.8" data-testid="citation-gap">
              {GAP_TEXT[gap]}
            </Text>
          ))}
          <Anchor component={Link} to={citation.readerPath} size="sm" data-testid="citation-open">
            Open in the reader
          </Anchor>
        </Stack>
      </Popover.Dropdown>
    </Popover>
  )
}

/** A marker while the answer is still being written: the passage it names, before the service has made the citation. */
export function ProvisionalChip({ passage, label }: { passage: PassageView | undefined; label: string }) {
  const pages = passage ? pagesText(passage.printedPageStart, passage.printedPageEnd, passage.pdfPageStart, passage.pdfPageEnd) : null
  return (
    <Badge
      size="sm"
      radius="sm"
      variant="outline"
      color="gray"
      mx={2}
      title={passage ? `${passage.book.title} · ${pages}` : 'Passage of this answer'}
      data-testid="provisional-chip"
    >
      {label}
    </Badge>
  )
}
