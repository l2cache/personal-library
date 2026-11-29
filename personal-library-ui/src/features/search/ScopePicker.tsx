import { Alert, Group, Radio, Select, Stack, Text } from '@mantine/core'
import { useState } from 'react'
import type { ScopeDocument, ScopeKind } from '../../api/client'
import { useCollections } from '../collections/useCollections'
import { BookMultiSelect, BookSingleSelect } from './BookSelect'
import { SCOPE_KINDS, emptyScope } from './scope'
import { ScopeSummary } from './ScopeSummary'
import { SectionPicker } from './SectionPicker'

/**
 * Chooses which books a question may consult: the entire library, a collection, selected books, one book, or a chapter
 * or section of one book (picked from the book's contents). It is a controlled component whose value is the scope as
 * the service stores it (`ScopeDocument`); the search page and the conversation composer both use it. With
 * `showSummary` it also asks the service what the scope means now and shows "This question will consult: ...".
 */
export function ScopePicker({
  value: controlled,
  initialScope,
  onChange: notify,
  showSummary = true,
}: {
  /** The scope, when the parent owns it. Without it the picker keeps the scope itself, starting at `initialScope`. */
  value?: ScopeDocument
  initialScope?: ScopeDocument
  onChange?: (scope: ScopeDocument) => void
  showSummary?: boolean
}) {
  const [own, setOwn] = useState<ScopeDocument>(initialScope ?? emptyScope('LIBRARY'))
  const value = controlled ?? own
  const onChange = (scope: ScopeDocument) => {
    setOwn(scope)
    notify?.(scope)
  }

  function changeKind(kind: ScopeKind) {
    if (kind === value.kind) return
    // a book that was chosen stays chosen when the kind still needs one
    const book = value.bookId ?? value.bookIds?.[0] ?? null
    if ((kind === 'BOOK' || kind === 'SECTION') && book) {
      onChange({ kind, bookId: book })
    } else if (kind === 'SELECTED_BOOKS' && book) {
      onChange({ kind, bookIds: value.bookIds ?? [book] })
    } else {
      onChange(emptyScope(kind))
    }
  }

  return (
    <Stack gap="sm" data-testid="scope-picker">
      <Radio.Group label="Search in" value={value.kind} onChange={(kind) => changeKind(kind as ScopeKind)}>
        <Group mt={6} gap="md">
          {SCOPE_KINDS.map(({ kind, label, hint }) => (
            <Radio key={kind} value={kind} label={label} title={hint} />
          ))}
        </Group>
      </Radio.Group>
      <ScopeChoice value={value} onChange={onChange} />
      {showSummary && <ScopeSummary scope={value} />}
    </Stack>
  )
}

function ScopeChoice({ value, onChange }: { value: ScopeDocument; onChange: (scope: ScopeDocument) => void }) {
  switch (value.kind) {
    case 'LIBRARY':
      return null
    case 'COLLECTION':
      return <CollectionChoice value={value.collectionId ?? null} onChange={(id) => onChange({ kind: 'COLLECTION', collectionId: id })} />
    case 'SELECTED_BOOKS':
      return (
        <BookMultiSelect
          value={value.bookIds ?? []}
          onChange={(ids) => onChange({ kind: 'SELECTED_BOOKS', bookIds: ids })}
          label="Books to search"
        />
      )
    case 'BOOK':
      return (
        <BookSingleSelect
          value={value.bookId ?? null}
          onChange={(id) => onChange(id ? { kind: 'BOOK', bookId: id } : { kind: 'BOOK' })}
          label="Book to search"
        />
      )
    case 'SECTION':
      return (
        <Stack gap="xs">
          <BookSingleSelect
            value={value.bookId ?? null}
            onChange={(id) => onChange(id ? { kind: 'SECTION', bookId: id } : { kind: 'SECTION' })}
            label="Book"
          />
          {value.bookId && (
            <>
              <Text size="sm" fw={500}>
                Chapter or section
              </Text>
              <SectionPicker
                bookId={value.bookId}
                value={value.sectionId ?? null}
                onChange={(sectionId) => onChange({ kind: 'SECTION', bookId: value.bookId, sectionId })}
              />
            </>
          )}
        </Stack>
      )
  }
}

function CollectionChoice({ value, onChange }: { value: string | null; onChange: (id: string) => void }) {
  const query = useCollections()
  const collections = query.data ?? []
  if (query.isSuccess && collections.length === 0) {
    return <Alert color="gray">There are no collections yet.</Alert>
  }
  return (
    <Select
      label="Collection"
      placeholder="Choose a collection"
      data={collections.map((c) => ({
        value: c.id,
        label: c.state === 'OK' ? `${c.name} (${c.bookCount})` : `${c.name} — ${c.state === 'UNREADABLE' ? 'unreadable' : 'needs attention'}`,
      }))}
      value={value}
      onChange={(id) => id && onChange(id)}
      nothingFoundMessage="No collection"
      data-testid="collection-select"
    />
  )
}
