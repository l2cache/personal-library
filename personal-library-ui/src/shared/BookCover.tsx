import { Center, Image, Paper, Text } from '@mantine/core'
import { bookCoverUrl } from '../api/client'

interface BookCoverProps {
  bookId: string
  title: string
  /** False when the service could not render the first page; a placeholder with the title is shown instead. */
  hasCover: boolean
  size?: 'cover' | 'thumbnail'
}

/** The cover image of a book (page 1 of its PDF), or a placeholder bearing the title. */
export function BookCover({ bookId, title, hasCover, size = 'cover' }: BookCoverProps) {
  if (!hasCover) {
    return (
      <Paper withBorder radius="sm" p="sm" style={{ aspectRatio: '3 / 4' }} data-testid="book-cover-placeholder">
        <Center h="100%">
          <Text size="sm" ta="center" fw={600} lineClamp={6}>
            {title}
          </Text>
        </Center>
      </Paper>
    )
  }
  return (
    <Image
      src={bookCoverUrl(bookId, size)}
      alt={`Cover of ${title}`}
      radius="sm"
      loading="lazy"
      fit="contain"
      style={{ aspectRatio: '3 / 4', border: '1px solid var(--mantine-color-default-border)' }}
      data-testid="book-cover"
    />
  )
}
