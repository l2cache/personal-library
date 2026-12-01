import { Alert, Badge, Stack, Text } from '@mantine/core'
import { Link } from 'react-router'
import type { DiscoveryBook, DiscoveryNote } from '../../api/client'

/** What the reader needs to know about a result: why it is empty, what was left out, what is partial. */
export function RunNotes({ notes }: { notes: DiscoveryNote[] }) {
  if (notes.length === 0) return null
  return (
    <Stack gap={6} data-testid="run-notes">
      {notes.map((note, index) => (
        <Alert key={`${note.code}-${index}`} color="gray" variant="light" p="xs" data-testid="run-note" data-code={note.code}>
          <Text size="sm">{note.message}</Text>
        </Alert>
      ))}
    </Stack>
  )
}

/** The title of a book as a link to its page, with a badge when the book was read only in part for the graph. */
export function BookLine({ book }: { book: DiscoveryBook }) {
  return (
    <>
      <Text component={Link} to={`/books/${book.id}`} fw={600} data-testid="discovery-book">
        {book.title}
      </Text>
      {book.authors.length > 0 && (
        <Text component="span" size="sm" c="dimmed">
          {' '}
          · {book.authors.join(', ')}
        </Text>
      )}
      {book.partial && (
        <Badge ml="xs" size="sm" color="orange" variant="light" data-testid="partial-badge" title={partialText(book)}>
          Read in part
        </Badge>
      )}
    </>
  )
}

export function partialText(book: DiscoveryBook): string {
  return `${book.gaps} parts could not be read and ${book.skipped} were left unread of ${book.parts}`
}
