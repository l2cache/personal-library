import { Alert, Anchor, Badge, Group, List, Loader, Paper, Stack, Text, Title } from '@mantine/core'
import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { api } from '../../api/client'
import { queryKeys } from '../../shared/queryKeys'

const SECTIONS_SHOWN = 3

function percent(share: number): string {
  return `${Math.round(share * 100)}%`
}

/**
 * "Overlap" of the book page: the books that share content with this one, how much of each lies in the shared sections and
 * the sections with their topic; "Compare in detail" opens the pair in discovery. A book that is not ready for discovery
 * has no overlap yet, which is not the same as no overlap.
 */
export function BookOverlapSection({ bookId, ready }: { bookId: string; ready: boolean }) {
  const overlaps = useQuery({
    queryKey: queryKeys.bookOverlaps(bookId),
    queryFn: () => api.bookOverlaps(bookId),
    staleTime: 30_000,
    enabled: ready,
  })
  const list = overlaps.data?.overlaps ?? []
  return (
    <Stack gap="xs" data-testid="book-overlap-section">
      <Title order={4}>Overlap</Title>
      {!ready && (
        <Text size="sm" c="dimmed" data-testid="overlap-not-ready">
          The overlap with other books is worked out when this book is ready for discovery.
        </Text>
      )}
      {ready && overlaps.isPending && <Loader size="sm" />}
      {overlaps.isError && (
        <Alert color="red" data-testid="book-overlap-error">
          The overlaps could not be loaded.
        </Alert>
      )}
      {ready && overlaps.data && list.length === 0 && (
        <Text size="sm" c="dimmed" data-testid="overlap-none">
          No other book shares substantial content with this one.
        </Text>
      )}
      {list.map((entry) => (
        <Paper key={entry.other.id} withBorder p="xs" data-testid="book-overlap" data-other={entry.other.id}>
          <Group gap="xs" justify="space-between">
            <Anchor component={Link} to={`/books/${entry.other.id}`} fw={600}>
              {entry.other.title}
            </Anchor>
            <Badge variant="light" size="sm" data-testid="book-overlap-score">
              {percent(entry.sharedMine)} of this book · {percent(entry.sharedTheirs)} of it
            </Badge>
          </Group>
          <List size="sm" spacing={0}>
            {entry.sections.slice(0, SECTIONS_SHOWN).map((pair, index) => (
              <List.Item key={index} data-testid="book-overlap-section-pair">
                <Text component="span" size="sm" fw={500}>
                  {pair.topic}
                </Text>
                :{' '}
                <Anchor component={Link} to={pair.mine.readerPath} size="sm">
                  {pair.mine.headingPath || pair.mine.title}
                </Anchor>{' '}
                ↔{' '}
                <Anchor component={Link} to={pair.theirs.readerPath} size="sm">
                  {pair.theirs.headingPath || pair.theirs.title}
                </Anchor>
              </List.Item>
            ))}
          </List>
          {entry.sections.length > SECTIONS_SHOWN && (
            <Text size="xs" c="dimmed">
              and {entry.sections.length - SECTIONS_SHOWN} more section pairs
            </Text>
          )}
          <Anchor
            component={Link}
            to={`/discovery?tab=overlap&a=${bookId}&b=${entry.other.id}`}
            size="sm"
            data-testid="book-overlap-compare"
          >
            Compare in detail
          </Anchor>
        </Paper>
      ))}
    </Stack>
  )
}
