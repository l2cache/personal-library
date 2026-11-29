import { Button, Drawer, Group, Stack, TextInput, Title } from '@mantine/core'
import { useEffect, useMemo, useState } from 'react'
import { useNavigate, useSearchParams } from 'react-router'
import { useDebouncedValue } from '../../shared/useDebouncedValue'
import { SaveSmartCollection } from '../collections/SaveSmartCollection'
import { UploadDialog } from '../upload/UploadDialog'
import { BookResults } from './BookResults'
import { CriteriaEditor } from './CriteriaEditor'
import {
  criteriaFromParams,
  criteriaParams,
  emptyCriteria,
  filterCount,
  isEmptyCriteria,
  type Criteria,
} from './criteria'

/**
 * `/`: the library. The search bar and the filter drawer edit the criteria, which live in the address bar
 * (`?q=…&tag=…`), so a search can be bookmarked. Every change of a filter (and Clear) adds a history entry, so the back
 * button returns to the previous search; typing in the search bar keeps rewriting the current entry, so a sentence does
 * not leave one entry per pause.
 */
export function LibraryPage() {
  const [params, setParams] = useSearchParams()
  const criteria = useMemo(() => criteriaFromParams(params), [params])
  const navigate = useNavigate()
  const [uploadOpen, setUploadOpen] = useState(false)
  /** Selection mode: the books chosen for a question; they stay chosen while the search or the filters change. */
  const [selecting, setSelecting] = useState(false)
  const [selected, setSelected] = useState<string[]>([])
  const toggle = (id: string) =>
    setSelected((ids) => (ids.includes(id) ? ids.filter((x) => x !== id) : [...ids, id]))
  function askAbout() {
    const books = new URLSearchParams()
    selected.forEach((id) => books.append('books', id))
    void navigate(`/conversations/new?${books.toString()}`)
  }
  const [filtersOpen, setFiltersOpen] = useState(false)
  const [text, setText] = useState(criteria.text)
  const typed = useDebouncedValue(text, 300)

  /** A filter change is a step in the history; typed text only revises the entry that is current. */
  const update = (next: Criteria, how: 'push' | 'replace' = 'push') =>
    setParams(criteriaParams(next), { replace: how === 'replace' })

  // The typed text reaches the address bar after a pause; a text that changed there (back button, clear) is shown.
  useEffect(() => {
    if (typed.trim() !== criteria.text) update({ ...criteria, text: typed }, 'replace')
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [typed])
  const [seenText, setSeenText] = useState(criteria.text)
  if (criteria.text !== seenText) {
    setSeenText(criteria.text)
    if (text.trim() !== criteria.text) setText(criteria.text)
  }

  const filters = filterCount(criteria)
  return (
    <Stack>
      <Group justify="space-between">
        <Title order={2}>Library</Title>
        <Group gap="xs">
          {selecting && (
            <Button disabled={selected.length === 0} onClick={askAbout} data-testid="ask-about-books">
              {selected.length > 0 ? `Ask about these books (${selected.length})` : 'Ask about these books'}
            </Button>
          )}
          <Button
            variant={selecting ? 'filled' : 'default'}
            onClick={() => {
              setSelecting((on) => !on)
              setSelected([])
            }}
            data-testid="select-books-toggle"
          >
            {selecting ? 'Cancel selection' : 'Select books'}
          </Button>
          <Button onClick={() => setUploadOpen(true)}>Add book</Button>
        </Group>
      </Group>

      <Group align="flex-end" gap="xs">
        <TextInput
          style={{ flex: 1 }}
          label="Search books"
          placeholder="Title, subtitle or author"
          type="search"
          value={text}
          onChange={(e) => setText(e.currentTarget.value)}
        />
        <Button variant="default" onClick={() => setFiltersOpen(true)}>
          {filters > 0 ? `Filters (${filters})` : 'Filters'}
        </Button>
        <SaveSmartCollection criteria={criteria} />
        {!isEmptyCriteria(criteria) && (
          <Button
            variant="subtle"
            onClick={() => {
              setText('')
              update(emptyCriteria)
            }}
          >
            Clear
          </Button>
        )}
      </Group>

      <BookResults
        criteria={criteria}
        onCriteriaChange={update}
        selection={selecting ? { ids: selected, onToggle: toggle } : undefined}
      />

      <Drawer opened={filtersOpen} onClose={() => setFiltersOpen(false)} title="Filters" position="right" size="md">
        <CriteriaEditor value={criteria} onChange={(next) => update(next)} />
      </Drawer>
      <UploadDialog opened={uploadOpen} onClose={() => setUploadOpen(false)} />
    </Stack>
  )
}
