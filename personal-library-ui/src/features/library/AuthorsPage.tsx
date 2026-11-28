import { Alert, Anchor, Button, Center, Group, Loader, Stack, Table, Text, TextInput, Title } from '@mantine/core'
import { useState } from 'react'
import { Link, useParams } from 'react-router'
import { ApiProblem } from '../../api/client'
import { useDebouncedValue } from '../../shared/useDebouncedValue'
import { useAuthor, useAuthors } from '../organization/useOrganization'
import { BookResults } from './BookResults'
import { emptyCriteria } from './criteria'

/** `/authors`: every author of the library with the number of books, by surname; a name links to the author's books. */
export function AuthorsPage() {
  const [text, setText] = useState('')
  const search = useDebouncedValue(text.trim(), 300)
  const query = useAuthors(search)
  const authors = query.data?.pages.flatMap((p) => p.items) ?? []

  return (
    <Stack>
      <Title order={2}>Authors</Title>
      <TextInput
        label="Find an author"
        type="search"
        value={text}
        onChange={(e) => setText(e.currentTarget.value)}
        maw={400}
      />
      {query.isPending && (
        <Center mih={160}>
          <Loader />
        </Center>
      )}
      {query.isError && <Alert color="red">The authors could not be loaded.</Alert>}
      {query.isSuccess && authors.length === 0 && <Text c="dimmed">No authors{search ? ' match' : ' yet'}.</Text>}
      {authors.length > 0 && (
        <Table data-testid="author-list">
          <Table.Thead>
            <Table.Tr>
              <Table.Th>Author</Table.Th>
              <Table.Th ta="right">Books</Table.Th>
            </Table.Tr>
          </Table.Thead>
          <Table.Tbody>
            {authors.map((author) => (
              <Table.Tr key={author.id} data-testid="author-row">
                <Table.Td>
                  <Anchor component={Link} to={`/authors/${author.id}`}>
                    {author.displayName}
                  </Anchor>
                </Table.Td>
                <Table.Td ta="right">{author.bookCount}</Table.Td>
              </Table.Tr>
            ))}
          </Table.Tbody>
        </Table>
      )}
      {query.hasNextPage && (
        <Center>
          <Button variant="default" onClick={() => query.fetchNextPage()} loading={query.isFetchingNextPage}>
            Load more
          </Button>
        </Center>
      )}
    </Stack>
  )
}

/** `/authors/:authorId`: the books of one author. */
export function AuthorPage() {
  const { authorId = '' } = useParams()
  const author = useAuthor(authorId)
  if (author.isError) {
    const missing = author.error instanceof ApiProblem && author.error.status === 404
    return (
      <Alert color="red" title={missing ? 'Author not found' : 'The author could not be loaded'}>
        <Anchor component={Link} to="/authors">
          Back to the authors
        </Anchor>
      </Alert>
    )
  }
  return (
    <Stack>
      <Anchor component={Link} to="/authors" size="sm">
        Authors
      </Anchor>
      <Group align="baseline" gap="sm">
        <Title order={2}>{author.data?.displayName ?? ''}</Title>
        {author.data && (
          <Text c="dimmed">
            {author.data.bookCount} {author.data.bookCount === 1 ? 'book' : 'books'}
          </Text>
        )}
      </Group>
      <BookResults criteria={{ ...emptyCriteria, authorIds: [authorId] }} emptyText="This author has no books." />
    </Stack>
  )
}
