import { Alert, Button, Center, Group, Loader, Stack, Text, Title } from '@mantine/core'
import { LibraryGrid } from './LibraryGrid'
import { isEmptyCriteria, type Criteria } from './criteria'
import { useBooks } from './useBooks'

/**
 * The books that match `criteria` as a cover grid with loading, error and empty states and "Load more".
 * `emptyHint` replaces the text of the empty state when the criteria are set (a search without a match).
 */
export function BookResults({
  criteria,
  emptyText,
  onCriteriaChange,
  selection,
}: {
  criteria: Criteria
  emptyText?: string
  /** Lets the owner drop references to deleted tags, authors or categories from the search. */
  onCriteriaChange?: (next: Criteria) => void
  /** Selection mode of the grid, when the page offers it. */
  selection?: { ids: string[]; onToggle: (id: string) => void }
}) {
  const query = useBooks(criteria)
  const books = query.data?.pages.flatMap((page) => page.items) ?? []
  const filtered = !isEmptyCriteria(criteria)
  const dangling = query.data?.pages[0]?.dangling
  const deleted = dangling ? dangling.tagIds.length + dangling.authorIds.length + dangling.categoryIds.length : 0

  return (
    <Stack>
      {query.isPending && (
        <Center mih={240}>
          <Loader />
        </Center>
      )}
      {query.isError && <Alert color="red">The library could not be loaded.</Alert>}
      {dangling && deleted > 0 && (
        <Alert color="yellow" data-testid="dangling-filters" title="Part of this search refers to deleted items">
          <Group justify="space-between" wrap="nowrap">
            <Text size="sm">
              {[
                dangling.tagIds.length > 0 && `${dangling.tagIds.length} tag${dangling.tagIds.length > 1 ? 's' : ''}`,
                dangling.authorIds.length > 0 &&
                  `${dangling.authorIds.length} author${dangling.authorIds.length > 1 ? 's' : ''}`,
                dangling.categoryIds.length > 0 &&
                  `${dangling.categoryIds.length} categor${dangling.categoryIds.length > 1 ? 'ies' : 'y'}`,
              ]
                .filter(Boolean)
                .join(', ')}{' '}
              no longer exist and are ignored.
            </Text>
            {onCriteriaChange && (
              <Button
                size="xs"
                variant="default"
                onClick={() =>
                  onCriteriaChange({
                    ...criteria,
                    tagIds: criteria.tagIds.filter((id) => !dangling.tagIds.includes(id)),
                    authorIds: criteria.authorIds.filter((id) => !dangling.authorIds.includes(id)),
                    categoryIds: criteria.categoryIds.filter((id) => !dangling.categoryIds.includes(id)),
                  })
                }
              >
                Remove from search
              </Button>
            )}
          </Group>
        </Alert>
      )}
      {query.isSuccess && books.length === 0 && (
        <Center mih={240}>
          <Stack align="center" gap={4}>
            <Title order={3}>{filtered || emptyText ? 'No books match' : 'No books yet'}</Title>
            <Text c="dimmed">
              {emptyText ?? (filtered ? 'Change the search or the filters.' : 'Your library is empty.')}
            </Text>
          </Stack>
        </Center>
      )}
      {query.isSuccess && books.length > 0 && <LibraryGrid books={books} selection={selection} />}
      {query.hasNextPage && (
        <Center>
          <Button variant="default" onClick={() => query.fetchNextPage()} loading={query.isFetchingNextPage}>
            Load more
          </Button>
        </Center>
      )}
    </Stack>
  )
}
