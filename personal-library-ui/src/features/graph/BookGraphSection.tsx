import { Anchor, Button, Group, Stack, Tabs, Text, Title } from '@mantine/core'
import { useState } from 'react'
import { Link } from 'react-router'
import { BookConceptMap } from './BookConceptMap'
import { ReadingOrder } from './ReadingOrder'

/**
 * The "Knowledge graph" section of the book page: the reading order and the concept map of the book. The graph code and
 * the data are loaded when the reader opens the section, not with the page.
 */
export function BookGraphSection({ bookId }: { bookId: string }) {
  const [open, setOpen] = useState(false)
  const [tab, setTab] = useState<string>('order')
  return (
    <Stack gap="xs" data-testid="book-graph-section">
      <Group justify="space-between">
        <Title order={4}>Knowledge graph</Title>
        <Button size="compact-sm" variant="light" onClick={() => setOpen(!open)} aria-expanded={open} data-testid="graph-section-toggle">
          {open ? 'Hide' : 'Show reading order and concept map'}
        </Button>
      </Group>
      {open && (
        <>
          <Tabs value={tab} onChange={(v) => setTab(v ?? 'order')} keepMounted={false}>
            <Tabs.List>
              <Tabs.Tab value="order" data-testid="section-tab-order">
                Reading order
              </Tabs.Tab>
              <Tabs.Tab value="concepts" data-testid="section-tab-concepts">
                Concept map
              </Tabs.Tab>
            </Tabs.List>
            <Tabs.Panel value="order" pt="sm">
              <ReadingOrder bookId={bookId} height={380} showTitle={false} />
            </Tabs.Panel>
            <Tabs.Panel value="concepts" pt="sm">
              <BookConceptMap bookId={bookId} height={420} showTitle={false} />
            </Tabs.Panel>
          </Tabs>
          <Text size="sm">
            <Anchor component={Link} to={`/books/${bookId}/graph?view=${tab}`} data-testid="graph-section-large">
              Open larger
            </Anchor>
            {' · '}
            <Anchor component={Link} to={`/graph?book=${bookId}`} data-testid="graph-section-map">
              Show on the library map
            </Anchor>
          </Text>
        </>
      )}
    </Stack>
  )
}
