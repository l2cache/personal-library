import { Accordion, Alert, Anchor, Badge, Button, Card, Group, List, Spoiler, Stack, Text } from '@mantine/core'
import { Link } from 'react-router'
import type { FoundPassage, PassageSearchResult } from '../../api/client'
import { formatDuration } from '../../shared/format'
import { ScopeResolutionView } from './ScopeSummary'

const GAP_TEXT: Record<FoundPassage['gaps'][number], string> = {
  NO_PRINTED_PAGE: 'no printed page number',
  NO_EDITION: 'edition not recorded',
  NO_AUTHOR: 'author not recorded',
  NO_CHAPTER: 'not in a chapter',
  SECTION_KINDS_UNKNOWN: 'contents not available',
}

const NOTE_TEXT: Record<PassageSearchResult['notes'][number], string> = {
  QUERY_TRUNCATED: 'The question was long and was cut before searching.',
  FULL_TEXT_TERMS_LIMITED: 'Only the first 32 different words of the question were used for the word search.',
  BIBLIOGRAPHY_INCLUDED_BY_SCOPE: 'The bibliography is included because you chose it.',
  PUBLISHER_MATTER_INCLUDED_BY_SCOPE: 'Publisher matter (copyright, credits, advertisements) is included because you chose it.',
  NO_RELEVANT_PASSAGE_IN_BOOKS: 'Some books of the scope have no passage that bears on the question (listed below).',
  RELEVANCE_PARTLY_UNJUDGED: 'The relevance filter could not judge some passages; they are kept and marked.',
  RELEVANCE_UNAVAILABLE: 'The relevance filter could not run, so the passages are not filtered.',
  BOOKS_EXCLUDED: 'Some books of the scope were not searched (see above).',
  RELEVANCE_CANDIDATES_BOUNDED: 'Only the best-ranked passages were judged for relevance.',
  RERANKER_UNAVAILABLE: 'The reranker could not run, so the passages are in the order of the plain search.',
}

/** "p. 23 · PDF 41" or, over a page break, "pp. 23–24 · PDF 41–42"; the printed number is left out when the book has none. */
export function passagePages(passage: FoundPassage): string {
  const pdf =
    passage.pdfPageEnd !== passage.pdfPageStart
      ? `PDF ${passage.pdfPageStart}–${passage.pdfPageEnd}`
      : `PDF ${passage.pdfPageStart}`
  if (!passage.printedPageStart) return pdf
  const printed =
    passage.printedPageEnd && passage.printedPageEnd !== passage.printedPageStart
      ? `pp. ${passage.printedPageStart}–${passage.printedPageEnd}`
      : `p. ${passage.printedPageStart}`
  return `${printed} · ${pdf}`
}

/**
 * Where the reader opens a passage: its first PDF page. The link also carries the character range of the passage and
 * the text generation it refers to (`hl=<start>-<end>`, `gen`); the reader does not read them yet and drops them when
 * the owner goes to another page.
 */
export function readerLink(passage: FoundPassage): string {
  return (
    `/books/${passage.book.id}/read?page=${passage.pdfPageStart}` +
    `&hl=${passage.coreStart}-${passage.charEnd}&gen=${passage.textGeneration}`
  )
}

/** The passages of a search with their place in the book, then what the relevance filter dropped. */
export function PassageResults({ result }: { result: PassageSearchResult }) {
  if (result.outcome === 'SCOPE_UNUSABLE') {
    return <ScopeResolutionView resolution={result.scope} />
  }
  return (
    <Stack data-testid="passage-results">
      {result.notes.map((note) => (
        <Text key={note} size="sm" c="dimmed">
          {NOTE_TEXT[note]}
        </Text>
      ))}
      {result.relevance.requested && !result.relevance.applied && (
        <Alert color="yellow" data-testid="relevance-unavailable" title="Not filtered by relevance">
          The relevance filter could not run{result.relevance.reason ? `: ${result.relevance.reason}` : '.'} The passages
          below are the search result without it.
        </Alert>
      )}
      {result.rerank.requested && !result.rerank.applied && (
        <Alert color="yellow" data-testid="rerank-unavailable" title="Reranker unavailable">
          The reranker could not run{result.rerank.reason ? `: ${result.rerank.reason}` : '.'} The passages below are in
          the order of the plain search.
        </Alert>
      )}
      {result.passages.length === 0 && (
        <Alert color="gray" data-testid="no-matches" title="No passage found">
          {result.dropped.length > 0
            ? `${result.dropped.length} passage${result.dropped.length === 1 ? ' was' : 's were'} found but judged not relevant to the question.`
            : 'Nothing in the searched books matches the question.'}
        </Alert>
      )}
      {result.passages.map((passage) => (
        <PassageCard key={passage.chunkId} passage={passage} />
      ))}
      {result.booksWithoutEvidence.length > 0 && (
        <Alert color="gray" data-testid="books-without-evidence" title="No relevant passage found in">
          <List size="sm" spacing={2}>
            {result.booksWithoutEvidence.map((book) => (
              <List.Item key={book.bookId}>{book.title}</List.Item>
            ))}
          </List>
          {result.stats.missingBookCount > result.booksWithoutEvidence.length && (
            <Text size="xs">and {result.stats.missingBookCount - result.booksWithoutEvidence.length} more books</Text>
          )}
        </Alert>
      )}
      {result.dropped.length > 0 && (
        <Accordion variant="contained" data-testid="dropped">
          <Accordion.Item value="dropped">
            <Accordion.Control>
              {result.dropped.length} passage{result.dropped.length === 1 ? '' : 's'} judged not relevant
            </Accordion.Control>
            <Accordion.Panel>
              <Stack gap="xs">
                {result.dropped.map((d) => (
                  <Text key={d.chunkId} size="sm">
                    <b>{d.bookTitle}</b>, {d.headingPath}
                    {d.probability != null && ` (${Math.round(d.probability * 100)} %)`}: {d.excerpt}
                  </Text>
                ))}
              </Stack>
            </Accordion.Panel>
          </Accordion.Item>
        </Accordion>
      )}
      <Text size="xs" c="dimmed" data-testid="search-stats">
        Searched in {formatDuration(result.stats.totalMs)}
        {result.stats.embeddingCallId && ' · question embedded'}
        {result.stats.judged > 0 && ` · ${result.stats.judged} passages judged`}
        {result.stats.memoised > 0 && ` · ${result.stats.memoised} verdicts remembered`}
        {' · '}
        <Anchor component={Link} to={`/system/llm-calls?trace=${result.stats.traceId}`} size="xs">
          model calls
        </Anchor>
      </Text>
    </Stack>
  )
}

export function PassageCard({ passage }: { passage: FoundPassage }) {
  const trail = passage.place.trail.map((step) => step.title).join(' › ')
  return (
    <Card withBorder padding="sm" data-testid="passage">
      <Stack gap={6}>
        <Group justify="space-between" align="flex-start" wrap="nowrap">
          <div>
            <Anchor component={Link} to={`/books/${passage.book.id}`} fw={600} data-testid="passage-book">
              {passage.book.title}
            </Anchor>
            <Text size="sm" c="dimmed" data-testid="passage-authors">
              {passage.book.authors.join(', ')}
              {passage.book.edition && ` · ${passage.book.edition}`}
            </Text>
          </div>
          <Button component={Link} to={readerLink(passage)} size="xs" variant="light" data-testid="passage-open">
            Open in reader
          </Button>
        </Group>
        <Text size="sm" data-testid="passage-place">
          {trail}
          {' · '}
          <span data-testid="passage-pages">{passagePages(passage)}</span>
        </Text>
        <Spoiler maxHeight={120} showLabel="Show more" hideLabel="Show less">
          <Text size="sm" style={{ whiteSpace: 'pre-wrap' }} data-testid="passage-text">
            {passage.text}
          </Text>
        </Spoiler>
        <Group gap={6}>
          {passage.relevance?.status === 'NOT_JUDGED' && (
            <Badge color="orange" variant="light" tt="none" title={passage.relevance.reason ?? undefined} data-testid="not-judged">
              not judged
            </Badge>
          )}
          {passage.relevance && passage.relevance.status !== 'NOT_JUDGED' && passage.relevance.probability != null && (
            <Badge color={passage.relevance.status === 'RELEVANT' ? 'green' : 'yellow'} variant="light">
              {passage.relevance.status === 'RELEVANT' ? 'relevant' : 'kept anyway'}{' '}
              {Math.round(passage.relevance.probability * 100)} %
            </Badge>
          )}
          {passage.vectorRank != null && (
            <Badge variant="outline" color="gray" tt="none">
              meaning #{passage.vectorRank}
            </Badge>
          )}
          {passage.textRank != null && (
            <Badge variant="outline" color="gray" tt="none">
              words #{passage.textRank}
            </Badge>
          )}
          {passage.chunkIds.length > 1 && (
            <Badge variant="outline" color="gray" tt="none">
              {passage.chunkIds.length} passages joined
            </Badge>
          )}
          {passage.gaps.map((gap) => (
            <Badge key={gap} color="orange" variant="light" tt="none" data-testid="passage-gap">
              {GAP_TEXT[gap]}
            </Badge>
          ))}
        </Group>
      </Stack>
    </Card>
  )
}
