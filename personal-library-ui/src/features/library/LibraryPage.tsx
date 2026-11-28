import { Alert, Button, Center, Group, Loader, Stack, Text, Title } from '@mantine/core'
import { useState } from 'react'
import { UploadDialog } from '../upload/UploadDialog'
import { LibraryGrid } from './LibraryGrid'
import { useBooks } from './useBooks'

export function LibraryPage() {
  const query = useBooks()
  const books = query.data?.pages.flatMap((page) => page.items) ?? []
  const [uploadOpen, setUploadOpen] = useState(false)

  return (
    <Stack>
      <Group justify="space-between">
        <Title order={2}>Library</Title>
        <Button onClick={() => setUploadOpen(true)}>Add book</Button>
      </Group>

      {query.isPending && (
        <Center mih={240}>
          <Loader />
        </Center>
      )}
      {query.isError && <Alert color="red">The library could not be loaded.</Alert>}
      {query.isSuccess && books.length === 0 && (
        <Center mih={240}>
          <Stack align="center" gap={4}>
            <Title order={3}>No books yet</Title>
            <Text c="dimmed">Your library is empty.</Text>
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

      <UploadDialog opened={uploadOpen} onClose={() => setUploadOpen(false)} />
    </Stack>
  )
}
