import { Anchor, Group, Stack, Tabs, Text, Title } from '@mantine/core'
import { Link, useParams, useSearchParams } from 'react-router'
import { useBookDetail } from '../book/useBookDetail'
import { BookConceptMap } from './BookConceptMap'
import { ReadingOrder } from './ReadingOrder'

/** `/books/:bookId/graph?view=order|concepts`: the reading order and the concept map of one book, full width. */
export default function BookGraphPage() {
  const { bookId = '' } = useParams()
  const [params, setParams] = useSearchParams()
  const view = params.get('view') === 'concepts' ? 'concepts' : 'order'
  const book = useBookDetail(bookId)
  return (
    <Stack gap="md" data-testid="book-graph-page">
      <Group gap="xs">
        <Anchor component={Link} to={`/books/${bookId}`} size="sm" data-testid="graph-back-to-book">
          {book.data ? book.data.title : 'The book'}
        </Anchor>
        <Text size="sm" c="dimmed">
          /
        </Text>
        <Anchor component={Link} to={`/graph?book=${bookId}`} size="sm">
          Library map
        </Anchor>
      </Group>
      <Title order={2}>{view === 'order' ? 'Reading order' : 'Concept map'}</Title>
      <Tabs value={view} onChange={(v) => setParams({ view: v ?? 'order' }, { replace: true })} keepMounted={false}>
        <Tabs.List>
          <Tabs.Tab value="order" data-testid="view-order">
            Reading order
          </Tabs.Tab>
          <Tabs.Tab value="concepts" data-testid="view-concepts">
            Concept map
          </Tabs.Tab>
        </Tabs.List>
        <Tabs.Panel value="order" pt="sm">
          <ReadingOrder bookId={bookId} height="min(64vh, 620px)" showTitle={false} />
        </Tabs.Panel>
        <Tabs.Panel value="concepts" pt="sm">
          <BookConceptMap bookId={bookId} height="min(64vh, 620px)" showTitle={false} />
        </Tabs.Panel>
      </Tabs>
    </Stack>
  )
}
