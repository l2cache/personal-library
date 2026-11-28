import { Alert, Button, Group, NumberInput, Stack, TagsInput, TextInput, Textarea } from '@mantine/core'
import { useState } from 'react'
import type { BookDetail, BookPatch } from '../../api/client'
import { provenanceLabel } from './provenance'
import { useUpdateBook } from './useBookDetail'

interface Draft {
  title: string
  subtitle: string
  authors: string[]
  edition: string
  publisher: string
  publicationYear: number | ''
  isbn: string
  language: string
  description: string
  tags: string[]
}

function draftOf(book: BookDetail): Draft {
  return {
    title: book.title,
    subtitle: book.subtitle ?? '',
    authors: book.authors.map((a) => a.name),
    edition: book.edition ?? '',
    publisher: book.publisher ?? '',
    publicationYear: book.publicationYear ?? '',
    isbn: book.isbn ?? '',
    language: book.language ?? '',
    description: book.description ?? '',
    tags: book.tags.filter((t) => t.source === 'USER').map((t) => t.name),
  }
}

const sameList = (a: string[], b: string[]) => a.length === b.length && a.every((v, i) => v === b[i])

/** Only what the owner changed; an emptied optional field is sent as an empty string (the service clears it). */
export function patchOf(book: BookDetail, draft: Draft): BookPatch {
  const before = draftOf(book)
  const patch: BookPatch = {}
  for (const key of ['title', 'subtitle', 'edition', 'publisher', 'isbn', 'language', 'description'] as const) {
    if (draft[key].trim() !== before[key]) patch[key] = draft[key].trim()
  }
  if (!sameList(draft.authors, before.authors)) patch.authors = draft.authors
  if (!sameList(draft.tags, before.tags)) patch.tags = draft.tags
  if (draft.publicationYear !== before.publicationYear) patch.publicationYear = draft.publicationYear || 0
  return patch
}

/** Editable identification of a book; saving marks the changed fields as entered by the owner. */
export function MetadataForm({ book }: { book: BookDetail }) {
  const [draft, setDraft] = useState<Draft>(() => draftOf(book))
  const update = useUpdateBook(book.id, book.version)
  const patch = patchOf(book, draft)
  const changed = Object.keys(patch).length > 0
  const set = <K extends keyof Draft>(key: K, value: Draft[K]) => {
    setDraft((current) => ({ ...current, [key]: value }))
    update.reset()
  }

  function save() {
    update.mutate(patch, {
      onSuccess: (saved) => setDraft(draftOf(saved)),
    })
  }

  return (
    <Stack gap="sm" data-testid="metadata-form">
      <TextInput
        label="Title"
        value={draft.title}
        onChange={(e) => set('title', e.currentTarget.value)}
        description={provenanceLabel(book.sources.TITLE)}
        required
      />
      <TextInput
        label="Subtitle"
        value={draft.subtitle}
        onChange={(e) => set('subtitle', e.currentTarget.value)}
        description={provenanceLabel(book.sources.SUBTITLE)}
      />
      <TagsInput
        label="Authors"
        value={draft.authors}
        onChange={(value) => set('authors', value)}
        description={provenanceLabel(book.sources.AUTHORS)}
        placeholder="Type a name and press Enter"
        splitChars={[]}
      />
      <Group grow align="flex-start">
        <TextInput
          label="Edition"
          value={draft.edition}
          onChange={(e) => set('edition', e.currentTarget.value)}
          description={provenanceLabel(book.sources.EDITION)}
        />
        <TextInput
          label="Publisher"
          value={draft.publisher}
          onChange={(e) => set('publisher', e.currentTarget.value)}
          description={provenanceLabel(book.sources.PUBLISHER)}
        />
      </Group>
      <Group grow align="flex-start">
        <NumberInput
          label="Year"
          value={draft.publicationYear}
          onChange={(value) => set('publicationYear', typeof value === 'number' ? value : '')}
          min={0}
          max={new Date().getFullYear() + 1}
          allowDecimal={false}
          allowNegative={false}
          thousandSeparator=""
          description={provenanceLabel(book.sources.YEAR)}
        />
        <TextInput
          label="ISBN"
          value={draft.isbn}
          onChange={(e) => set('isbn', e.currentTarget.value)}
          description={provenanceLabel(book.sources.ISBN)}
        />
        <TextInput
          label="Language"
          value={draft.language}
          onChange={(e) => set('language', e.currentTarget.value)}
          description={provenanceLabel(book.sources.LANGUAGE)}
        />
      </Group>
      <Textarea
        label="Description"
        value={draft.description}
        onChange={(e) => set('description', e.currentTarget.value)}
        description={provenanceLabel(book.sources.DESCRIPTION)}
        rows={3}
      />
      <TagsInput
        label="Tags"
        value={draft.tags}
        onChange={(value) => set('tags', value)}
        description="Your own labels for this book"
        placeholder="Type a tag and press Enter"
        splitChars={[]}
      />
      {update.isError && (
        <Alert color="red" title="The changes were not saved" data-testid="metadata-error">
          {update.error.message}
        </Alert>
      )}
      {update.isSuccess && (
        <Alert color="green" data-testid="metadata-saved">
          Saved.
        </Alert>
      )}
      <Group justify="flex-end">
        <Button onClick={save} disabled={!changed || draft.title.trim() === ''} loading={update.isPending}>
          Save changes
        </Button>
      </Group>
    </Stack>
  )
}
