import { Alert, Anchor, Badge, Button, Group, Loader, Paper, Stack, Switch, Text, TextInput } from '@mantine/core'
import { useState } from 'react'
import { Link } from 'react-router'
import { useConceptChapters, useConcepts } from './useDiscovery'
import { BookLine, RunNotes } from './RunNotes'

/**
 * "Trace connections": the concepts of the library (by default those of several books, the links between them) and, for
 * the one chosen, the sections of the books that speak of it, book by book, each opening the reader at the place.
 */
export function TraceConnections() {
  const [draft, setDraft] = useState('')
  const [query, setQuery] = useState('')
  const [shared, setShared] = useState(true)
  const [selected, setSelected] = useState<string | null>(null)
  const concepts = useConcepts(query, shared)

  return (
    <Stack gap="md" data-testid="trace-connections">
      <form
        onSubmit={(event) => {
          event.preventDefault()
          setQuery(draft.trim())
        }}
      >
        <Group align="flex-end">
          <TextInput
            label="Concept"
            placeholder="A concept or one of its other names"
            value={draft}
            onChange={(event) => setDraft(event.currentTarget.value)}
            style={{ flex: 1 }}
            data-testid="concept-query"
          />
          <Button type="submit" data-testid="concept-search">
            Search
          </Button>
        </Group>
      </form>
      <Switch
        label="Only concepts that several books speak of"
        checked={shared}
        onChange={(event) => setShared(event.currentTarget.checked)}
        data-testid="concept-shared"
      />
      {concepts.isPending && <Loader size="sm" />}
      {concepts.isError && (
        <Alert color="red" data-testid="concepts-error">
          The concepts could not be loaded.
        </Alert>
      )}
      {concepts.data && concepts.data.concepts.length === 0 && (
        <Alert color="gray" variant="light" data-testid="concepts-empty">
          {shared
            ? 'No concept is spoken of by more than one ready book yet, so there are no links between books to trace. Switch the filter off to see every concept of a single book, or add books on related subjects.'
            : 'No concept matches.'}
        </Alert>
      )}
      <Group gap="xs" data-testid="concept-list">
        {concepts.data?.concepts.map((concept) => (
          <Button
            key={concept.id}
            size="compact-sm"
            variant={selected === concept.id ? 'filled' : 'light'}
            onClick={() => setSelected(concept.id)}
            data-testid="concept-option"
          >
            {concept.name} · {concept.books} {concept.books === 1 ? 'book' : 'books'}
          </Button>
        ))}
      </Group>
      {selected && <ChaptersOfConcept id={selected} />}
    </Stack>
  )
}

function ChaptersOfConcept({ id }: { id: string }) {
  const chapters = useConceptChapters(id)
  if (chapters.isPending) return <Loader size="sm" />
  if (chapters.isError) {
    return (
      <Alert color="red" data-testid="chapters-error">
        The chapters of this concept could not be loaded.
      </Alert>
    )
  }
  const result = chapters.data
  return (
    <Stack gap="sm" data-testid="concept-chapters">
      <Group gap="sm">
        <Text fw={600} size="lg">
          {result.name}
        </Text>
        <Anchor component={Link} to={`/concepts/${id}/graph`} size="sm" data-testid="explore-as-graph">
          Explore as a graph
        </Anchor>
      </Group>
      {result.description && <Text size="sm">{result.description}</Text>}
      {result.aliases.length > 0 && (
        <Text size="sm" c="dimmed">
          Also called: {result.aliases.join(', ')}
        </Text>
      )}
      <RunNotes notes={result.notes} />
      {result.books.map((entry) => (
        <Paper key={entry.book.id} withBorder p="sm" data-testid="chapters-book">
          <Group justify="space-between">
            <div>
              <BookLine book={entry.book} />
            </div>
            <Badge variant="light">{entry.mentions} mentions</Badge>
          </Group>
          <Stack gap={6} mt="xs">
            {entry.chapters.map((chapter, index) => (
              <div key={`${chapter.sectionId ?? 'page'}-${index}`} data-testid="chapter">
                {chapter.readerPath ? (
                  <Anchor component={Link} to={chapter.readerPath} size="sm" fw={500} data-testid="chapter-link">
                    {chapter.headingPath}
                  </Anchor>
                ) : (
                  <Text size="sm" fw={500}>
                    {chapter.headingPath}
                  </Text>
                )}
                <Text size="xs" c="dimmed">
                  PDF p. {chapter.pdfPage} · {chapter.mentions} {chapter.mentions === 1 ? 'mention' : 'mentions'} ·{' '}
                  {chapter.kinds.map((k) => k.toLowerCase()).join(', ')}
                </Text>
                <Text size="sm">{chapter.statement}</Text>
              </div>
            ))}
          </Stack>
        </Paper>
      ))}
      {result.notReady.length > 0 && (
        <Text size="sm" c="dimmed" data-testid="chapters-not-ready">
          Not used, not ready for discovery: {result.notReady.map((b) => b.title).join('; ')}
        </Text>
      )}
    </Stack>
  )
}
