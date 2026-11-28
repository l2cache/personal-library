import { Alert, Anchor, Button, Center, Group, Loader, Stack, Table, Text, Title } from '@mantine/core'
import { useState } from 'react'
import { Link } from 'react-router'
import { bookFileUrl } from '../../api/client'
import { formatBytes } from '../../shared/format'
import { UploadDialog } from '../upload/UploadDialog'
import { useBooks } from './useBooks'

export function LibraryPage() {
  const books = useBooks()
  const [uploadOpen, setUploadOpen] = useState(false)

  return (
    <Stack>
      <Group justify="space-between">
        <Title order={2}>Library</Title>
        <Button onClick={() => setUploadOpen(true)}>Add book</Button>
      </Group>

      {books.isPending && (
        <Center mih={240}>
          <Loader />
        </Center>
      )}
      {books.isError && <Alert color="red">The library could not be loaded.</Alert>}
      {books.isSuccess && books.data.length === 0 && (
        <Center mih={240}>
          <Stack align="center" gap={4}>
            <Title order={3}>No books yet</Title>
            <Text c="dimmed">Your library is empty.</Text>
          </Stack>
        </Center>
      )}
      {books.isSuccess && books.data.length > 0 && (
        <Table data-testid="book-list">
          <Table.Thead>
            <Table.Tr>
              <Table.Th>File</Table.Th>
              <Table.Th>Pages</Table.Th>
              <Table.Th>Size</Table.Th>
              <Table.Th />
            </Table.Tr>
          </Table.Thead>
          <Table.Tbody>
            {books.data.map((book) => (
              <Table.Tr key={book.id}>
                <Table.Td>{book.originalFilename}</Table.Td>
                <Table.Td>{book.pageCount}</Table.Td>
                <Table.Td>{formatBytes(book.sizeBytes)}</Table.Td>
                <Table.Td>
                  <Group gap="md" wrap="nowrap">
                  <Anchor component={Link} to={`/books/${book.id}/read`} aria-label={`Read ${book.originalFilename}`}>
                    Read
                  </Anchor>
                  <Anchor href={bookFileUrl(book.id, true)} download aria-label={`Download ${book.originalFilename}`}>
                    Download
                  </Anchor>
                  </Group>
                </Table.Td>
              </Table.Tr>
            ))}
          </Table.Tbody>
        </Table>
      )}

      <UploadDialog opened={uploadOpen} onClose={() => setUploadOpen(false)} />
    </Stack>
  )
}
