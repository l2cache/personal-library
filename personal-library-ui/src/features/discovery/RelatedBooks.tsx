import { Alert, Anchor, Badge, Group, List, Loader, Paper, Stack, Text, Title } from '@mantine/core'
import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { api } from '../../api/client'
import { queryKeys } from '../../shared/queryKeys'
import { RunNotes } from './RunNotes'

/**
 * "Related books" of the book page: books that overlap this one, speak of the same concepts, refer to it or are referred to
 * by it, share its author or category, each with the reasons (read again when the book becomes ready). Before the book is ready for discovery only author and
 * category relate books, and the section says so.
 */
export function RelatedBooks({ bookId, ready }: { bookId: string; ready: boolean }) {
  const related = useQuery({
    queryKey: queryKeys.bookRelated(bookId, ready),
    queryFn: () => api.relatedBooks(bookId),
    staleTime: 30_000,
  })
  return (
    <Stack gap="xs" data-testid="related-books-section">
      <Title order={4}>Related books</Title>
      {related.isPending && <Loader size="sm" />}
      {related.isError && (
        <Alert color="red" data-testid="related-error">
          The related books could not be loaded.
        </Alert>
      )}
      {related.data && (
        <>
          <RunNotes notes={related.data.notes} />
          {related.data.related.map((book) => (
            <Paper key={book.id} withBorder p="xs" data-testid="related-book">
              <Group gap="xs">
                <Anchor component={Link} to={`/books/${book.id}`} fw={600} data-testid="related-book-link">
                  {book.title}
                </Anchor>
                {book.authors.length > 0 && (
                  <Text size="sm" c="dimmed">
                    {book.authors.join(', ')}
                  </Text>
                )}
                {!book.ready && (
                  <Badge size="xs" variant="outline" color="gray" title="Its concepts and overlaps are not worked out yet">
                    not ready for discovery
                  </Badge>
                )}
              </Group>
              <List size="sm" spacing={0} data-testid="related-reasons">
                {book.reasons.map((reason) => (
                  <List.Item key={`${reason.kind}-${reason.text}`} data-kind={reason.kind} data-testid="related-reason">
                    {reason.text}
                  </List.Item>
                ))}
              </List>
            </Paper>
          ))}
        </>
      )}
    </Stack>
  )
}
