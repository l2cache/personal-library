import { Anchor, Card, Group, SimpleGrid, Stack, Text } from '@mantine/core'
import type { ReactNode } from 'react'
import { Link } from 'react-router'
import { bookFileUrl, type BookCard } from '../../api/client'
import { BookCover } from '../../shared/BookCover'
import { ReadinessBadge } from '../../shared/ReadinessBadge'
import { AddToCollectionMenu } from '../collections/AddToCollectionMenu'
import { FavoriteToggle, ReadingStatusMenu } from '../organization/ReadingControls'

/** The catalog as a grid of covers; each card links to the book page and offers the favourite star, the reading status, Read and Download. */
export function LibraryGrid({
  books,
  extra,
}: {
  books: BookCard[]
  /** Page-specific controls under a card (the collection page puts move and remove here). */
  extra?: (book: BookCard, index: number) => ReactNode
}) {
  return (
    <SimpleGrid cols={{ base: 2, sm: 3, md: 4, xl: 6 }} spacing="md" data-testid="book-grid">
      {books.map((book, index) => (
        <Card key={book.id} withBorder padding="sm" data-testid="book-card">
          <Stack gap="xs" h="100%">
            <Link to={`/books/${book.id}`} aria-label={`Open ${book.title}`}>
              <BookCover bookId={book.id} title={book.title} hasCover={book.hasCover} size="thumb" />
            </Link>
            <Anchor component={Link} to={`/books/${book.id}`} fw={600} lineClamp={2} data-testid="book-title">
              {book.title}
            </Anchor>
            <Text size="sm" c="dimmed" lineClamp={2} data-testid="book-authors">
              {book.authors.length > 0 ? book.authors.join(', ') : 'Author unknown'}
            </Text>
            <ReadinessBadge
              catalogReadyAt={book.catalogReadyAt}
              questions={book.questions}
              batch={book.batch}
              indexingStatus={book.indexingStatus}
              identificationState={book.identificationState}
            />
            <Group gap="xs" wrap="nowrap" justify="space-between">
              <FavoriteToggle bookId={book.id} title={book.title} favorite={book.favorite} />
              <ReadingStatusMenu bookId={book.id} title={book.title} status={book.readingStatus} />
            </Group>
            <AddToCollectionMenu bookId={book.id} title={book.title} />
            {extra?.(book, index)}
            <Group gap="md" mt="auto" wrap="nowrap">
              <Anchor component={Link} to={`/books/${book.id}/read`} size="sm" aria-label={`Read ${book.title}`}>
                Read
              </Anchor>
              <Anchor href={bookFileUrl(book.id, true)} download size="sm" aria-label={`Download ${book.title}`}>
                Download
              </Anchor>
            </Group>
          </Stack>
        </Card>
      ))}
    </SimpleGrid>
  )
}
