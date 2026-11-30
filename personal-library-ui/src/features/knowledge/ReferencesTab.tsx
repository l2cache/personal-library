import { Alert, Anchor, Badge, Group, Loader, Stack, Tabs, Text, Title } from '@mantine/core'
import { Link } from 'react-router'
import type { ReferenceMention, WorkReference } from '../../api/client'
import { useCitedBy, useReferences } from './useReferences'

function authorsText(authors: string[]): string {
  return authors.length > 0 ? authors.join(', ') : 'author not given'
}

/** Where the work is named: each place opens the reader at the words (at the page, when the words were not found). */
function Mentions({ mentions }: { mentions: ReferenceMention[] }) {
  return (
    <Group gap="xs" data-testid="reference-mentions">
      {mentions.map((m, i) => (
        <Anchor
          key={`${m.readerPath}-${i}`}
          component={Link}
          to={m.readerPath}
          size="xs"
          data-testid="reference-mention"
          title={m.quote}
        >
          PDF p. {m.pdfPage}
          {m.exact ? '' : ' (passage)'}
        </Anchor>
      ))}
    </Group>
  )
}

function Reference({ reference }: { reference: WorkReference }) {
  const owned = reference.resolvedBook
  return (
    <Stack gap={2} data-testid="reference" data-resolution={reference.resolution}>
      <Group gap="xs">
        <Text fw={600} data-testid="reference-title">
          {reference.title}
        </Text>
        <Text size="sm" c="dimmed">
          {authorsText(reference.authors)}
          {reference.year ? ` · ${reference.year}` : ''}
        </Text>
        {owned ? (
          <Badge color="green" variant="light" data-testid="reference-owned">
            In your library
          </Badge>
        ) : (
          <Badge color="gray" variant="light" data-testid="reference-not-owned">
            {reference.resolution === 'UNDECIDED' ? 'Not sure it is in your library' : 'Not in your library'}
          </Badge>
        )}
      </Group>
      {owned && (
        <Anchor component={Link} to={`/books/${owned.id}`} size="sm" data-testid="reference-book">
          {owned.title}
        </Anchor>
      )}
      <Mentions mentions={reference.mentions} />
    </Stack>
  )
}

/**
 * The works the author of the book refers to (each once, the ones in the library linked, every place where the author
 * names it opening the reader there) and the books of the library that refer to this one.
 */
export function ReferencesTab({ bookId }: { bookId: string }) {
  const references = useReferences(bookId)
  const citedBy = useCitedBy(bookId)
  const works = references.data?.references ?? []
  const citing = citedBy.data?.citedBy ?? []
  return (
    <Stack gap="xs" data-testid="references-section">
      <Title order={4}>References</Title>
      <Tabs defaultValue="references">
        <Tabs.List>
          <Tabs.Tab value="references" data-testid="references-tab">
            Works referenced{references.data ? ` (${works.length})` : ''}
          </Tabs.Tab>
          <Tabs.Tab value="cited-by" data-testid="cited-by-tab">
            Cited by{citedBy.data ? ` (${citing.length})` : ''}
          </Tabs.Tab>
        </Tabs.List>
        <Tabs.Panel value="references" pt="sm">
          {references.isPending && <Loader size="sm" />}
          {references.isError && (
            <Alert color="red" data-testid="references-error">
              The references could not be loaded.
            </Alert>
          )}
          {references.data && works.length === 0 && (
            <Text size="sm" c="dimmed" data-testid="references-empty">
              No referenced works found in this book (yet).
            </Text>
          )}
          <Stack gap="sm">
            {works.map((w) => (
              <Reference key={w.id} reference={w} />
            ))}
          </Stack>
        </Tabs.Panel>
        <Tabs.Panel value="cited-by" pt="sm">
          {citedBy.isPending && <Loader size="sm" />}
          {citedBy.isError && (
            <Alert color="red" data-testid="cited-by-error">
              The books that refer to this one could not be loaded.
            </Alert>
          )}
          {citedBy.data && citing.length === 0 && (
            <Text size="sm" c="dimmed" data-testid="cited-by-empty">
              No book of your library refers to this one.
            </Text>
          )}
          <Stack gap="sm">
            {citing.map((c, i) => (
              <Stack gap={2} key={`${c.citingBook.id}-${i}`} data-testid="cited-by-entry">
                <Anchor component={Link} to={`/books/${c.citingBook.id}`} fw={600} data-testid="cited-by-book">
                  {c.citingBook.title}
                </Anchor>
                <Text size="sm" c="dimmed">
                  names it as &quot;{c.title}&quot;
                </Text>
                <Mentions mentions={c.mentions} />
              </Stack>
            ))}
          </Stack>
        </Tabs.Panel>
      </Tabs>
    </Stack>
  )
}
