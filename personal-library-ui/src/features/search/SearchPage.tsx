import {
  Alert,
  Button,
  Collapse,
  Group,
  NumberInput,
  Select,
  Stack,
  Switch,
  Text,
  TextInput,
  Title,
} from '@mantine/core'
import { useState, type FormEvent } from 'react'
import { useSearchParams } from 'react-router'
import { ApiProblem, type RetrievalSettings, type ScopeDocument } from '../../api/client'
import { PassageResults } from './PassageResults'
import { ScopePicker } from './ScopePicker'
import { emptyScope, isComplete, scopeFromParams } from './scope'
import { useSearchPassages } from './useSearch'

/** `/search`: the owner picks a scope, asks a question and gets passages with their place in the book. */
export function SearchPage() {
  const [params] = useSearchParams()
  const [scope, setScope] = useState<ScopeDocument>(() => scopeFromParams(params) ?? emptyScope('LIBRARY'))
  // A link to the page (from a book page, from another search) changes the scope while the page is open: honour it.
  const urlKey = params.toString()
  const [seenUrl, setSeenUrl] = useState(urlKey)
  if (seenUrl !== urlKey) {
    setSeenUrl(urlKey)
    const fromUrl = scopeFromParams(params)
    if (fromUrl) setScope(fromUrl)
  }
  const [query, setQuery] = useState('')
  /** What the shown results answer; they are marked when the question or the scope was changed since. */
  const [answered, setAnswered] = useState<string | null>(null)
  const [settingsOpen, setSettingsOpen] = useState(false)
  const [limit, setLimit] = useState<number | string>(10)
  const [mode, setMode] = useState<NonNullable<RetrievalSettings['mode']>>('HYBRID')
  const [relevance, setRelevance] = useState(false)
  const [bibliography, setBibliography] = useState(false)
  const [diversify, setDiversify] = useState(true)
  const search = useSearchPassages()

  const ready = query.trim().length > 0 && isComplete(scope)
  const stale = answered !== null && answered !== JSON.stringify([query.trim(), scope])

  function submit(event: FormEvent) {
    event.preventDefault()
    if (!ready) return
    setAnswered(JSON.stringify([query.trim(), scope]))
    search.mutate({
      query: query.trim(),
      scope,
      retrieval: {
        mode,
        limit: typeof limit === 'number' ? limit : 10,
        diversify,
        includeBibliography: bibliography,
        relevance: { enabled: relevance },
      },
    })
  }

  return (
    <Stack p="md" maw={900} data-testid="search-page">
      <Title order={2}>Search inside books</Title>
      <Text size="sm" c="dimmed">
        Find the passages of your books that bear on a question, with the chapter, section and page they are on.
      </Text>
      <form onSubmit={submit}>
        <Stack>
          <ScopePicker value={scope} onChange={setScope} />
          <TextInput
            label="Question or words"
            placeholder="What does the author say about aggregates?"
            value={query}
            onChange={(event) => setQuery(event.currentTarget.value)}
            data-testid="search-query"
          />
          <Group justify="space-between">
            <Button type="submit" disabled={!ready} loading={search.isPending} data-testid="search-submit">
              Search
            </Button>
            <Button variant="subtle" size="xs" onClick={() => setSettingsOpen((open) => !open)}>
              {settingsOpen ? 'Hide search settings' : 'Search settings'}
            </Button>
          </Group>
          <Collapse expanded={settingsOpen}>
            <Stack gap="xs" data-testid="search-settings">
              <Group align="flex-end">
                <NumberInput label="Passages" min={1} max={50} value={limit} onChange={setLimit} w={110} />
                <Select
                  label="Search by"
                  data={[
                    { value: 'HYBRID', label: 'Meaning and words' },
                    { value: 'VECTOR', label: 'Meaning only' },
                    { value: 'FULL_TEXT', label: 'Words only' },
                  ]}
                  value={mode}
                  onChange={(next) => next && setMode(next as typeof mode)}
                  allowDeselect={false}
                  w={200}
                />
              </Group>
              <Switch
                label="Judge relevance"
                description="Ask the classification model whether each passage bears on the question and drop the ones that do not"
                checked={relevance}
                onChange={(event) => setRelevance(event.currentTarget.checked)}
              />
              <Switch
                label="Take passages from every book"
                description="When several books are searched, give each book some of the places"
                checked={diversify}
                onChange={(event) => setDiversify(event.currentTarget.checked)}
              />
              <Switch
                label="Include bibliographies"
                checked={bibliography}
                onChange={(event) => setBibliography(event.currentTarget.checked)}
              />
            </Stack>
          </Collapse>
        </Stack>
      </form>
      {search.isError && (
        <Alert color="red" data-testid="search-error">
          {search.error instanceof ApiProblem ? search.error.message : 'The search failed.'}
        </Alert>
      )}
      {search.data && (
        <Stack data-testid={stale ? 'stale-results' : 'fresh-results'} style={stale ? { opacity: 0.5 } : undefined}>
          {stale && (
            <Alert color="gray" title="Earlier search">
              These passages answer the question and scope of the last search, not the ones above.
            </Alert>
          )}
          <PassageResults result={search.data} />
        </Stack>
      )}
    </Stack>
  )
}
