import { Alert, Button, Center, Loader, Stack, Text, Title } from '@mantine/core'
import { LibraryGrid } from './LibraryGrid'
import { isEmptyCriteria, type Criteria } from './criteria'
import { useBooks } from './useBooks'

/**
 * The books that match `criteria` as a cover grid with loading, error and empty states and "Load more".
 * `emptyHint` replaces the text of the empty state when the criteria are set (a search without a match).
 */
export function BookResults({ criteria, emptyText }: { criteria: Criteria; emptyText?: string }) {
  const query = useBooks(criteria)
  const books = query.data?.pages.flatMap((page) => page.items) ?? []
  const filtered = !isEmptyCriteria(criteria)

  return (
    <Stack>
      {query.isPending && (
        <Center mih={240}>
          <Loader />
        </Center>
      )}
      {query.isError && <Alert color="red">The library could not be loaded.</Alert>}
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
      {query.isSuccess && books.length > 0 && <LibraryGrid books={books} />}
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
