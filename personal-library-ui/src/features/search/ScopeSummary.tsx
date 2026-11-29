import { Alert, Badge, Group, List, Loader, Stack, Text } from '@mantine/core'
import type { ScopeDocument, ScopeResolution } from '../../api/client'
import { ApiProblem } from '../../api/client'
import { EXCLUSION_LABEL, isComplete } from './scope'
import { useScopeResolution } from './useSearch'

const LISTED = 8

/** "This question will consult: ..." for a resolution: the books, the section, and what is left out and why. */
export function ScopeResolutionView({ resolution }: { resolution: ScopeResolution }) {
  if (!resolution.usable) {
    return (
      <Alert color="red" title="This scope cannot be used" data-testid="scope-problem">
        {resolution.problem?.message ?? 'Nothing can be consulted.'}
        {resolution.excluded.length > 0 && <ExcludedList resolution={resolution} />}
      </Alert>
    )
  }
  const span = resolution.section
  const more = resolution.bookCount - Math.min(resolution.books.length, LISTED)
  return (
    <Stack gap={6} data-testid="scope-summary">
      <Text size="sm" fw={500}>
        This question will consult:
      </Text>
      {resolution.collection && (
        <Text size="sm">
          Collection <b>{resolution.collection.name}</b> (it holds {resolution.bookCount} book
          {resolution.bookCount === 1 ? '' : 's'} ready now)
        </Text>
      )}
      {span && (
        <Text size="sm" data-testid="scope-section">
          {span.kind === 'CHAPTER' ? 'Chapter' : 'Section'} <b>{span.headingPath.join(' › ')}</b>
          {span.pdfPageStart != null &&
            ` (${span.printedPageLabel ? `p. ${span.printedPageLabel} · ` : ''}PDF ${span.pdfPageStart}${
              span.pdfPageEnd != null && span.pdfPageEnd !== span.pdfPageStart ? `–${span.pdfPageEnd}` : ''
            })`}{' '}
          with everything below it
          {span.reboundBy === 'HEADING_PATH' && ' (found again by its title: the contents of the book were read again)'}
        </Text>
      )}
      <Group gap={6} data-testid="scope-books">
        {resolution.books.slice(0, LISTED).map((book) => (
          <Badge key={book.bookId} variant="light" color="blue" tt="none" title={book.authors.join(', ')}>
            {book.title}
          </Badge>
        ))}
        {more > 0 && (
          <Badge variant="outline" color="gray" tt="none">
            and {more} more
          </Badge>
        )}
      </Group>
      {resolution.excludedCount > 0 && <ExcludedList resolution={resolution} />}
    </Stack>
  )
}

function ExcludedList({ resolution }: { resolution: ScopeResolution }) {
  return (
    <Alert color="yellow" mt={6} p="xs" title={`Not consulted (${resolution.excludedCount})`} data-testid="scope-excluded">
      <List size="sm" spacing={2}>
        {resolution.excluded.slice(0, LISTED).map((item) => (
          <List.Item key={item.bookId}>
            {item.title ?? 'A book'} — {EXCLUSION_LABEL[item.reason]}
            <Text span size="xs" c="dimmed">
              {' '}
              {item.detail}
            </Text>
          </List.Item>
        ))}
      </List>
      {resolution.excludedCount > LISTED && <Text size="xs">and {resolution.excludedCount - LISTED} more</Text>}
    </Alert>
  )
}

/** Asks the service what `scope` means and shows it; nothing while the scope is incomplete. */
export function ScopeSummary({ scope }: { scope: ScopeDocument }) {
  const query = useScopeResolution(scope)
  if (!isComplete(scope)) {
    return (
      <Text size="sm" c="dimmed" data-testid="scope-incomplete">
        Choose what to search to see which books will be consulted.
      </Text>
    )
  }
  if (query.isPending) return <Loader size="xs" />
  if (query.isError) {
    return (
      <Alert color="red" data-testid="scope-error">
        {query.error instanceof ApiProblem ? query.error.message : 'The scope could not be resolved.'}
      </Alert>
    )
  }
  return <ScopeResolutionView resolution={query.data} />
}
