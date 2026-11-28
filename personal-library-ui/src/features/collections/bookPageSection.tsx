import { Anchor, Group, Stack, Text } from '@mantine/core'
import { Link } from 'react-router'
import type { BookDetail } from '../../api/client'
import type { BookPageSection } from '../book/bookPageSections'
import { AddToCollectionMenu } from './AddToCollectionMenu'
import { useBookCollections } from './useCollections'

function CollectionsSection({ book }: { book: BookDetail }) {
  const held = useBookCollections(book.id)
  return (
    <Stack gap={4} data-testid="book-collections">
      <Group gap="sm">
        <Text fw={600} size="sm">
          Collections
        </Text>
        <AddToCollectionMenu bookId={book.id} title={book.title} />
      </Group>
      <Group gap="sm">
        {held.data?.map((c) => (
          <Anchor key={c.id} component={Link} to={`/collections/${c.id}`} size="sm" data-testid="book-collection">
            {c.name}
          </Anchor>
        ))}
        {held.data?.length === 0 && (
          <Text size="sm" c="dimmed">
            Not in any collection.
          </Text>
        )}
      </Group>
    </Stack>
  )
}

/** The manual collections that hold the book, and the menu that changes them. */
export const collectionsBookPageSection: BookPageSection = {
  id: 'collections',
  area: 'body',
  component: CollectionsSection,
}
