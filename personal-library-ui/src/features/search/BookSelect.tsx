import { MultiSelect, Select } from '@mantine/core'
import { useEffect, useState } from 'react'
import { useBooks } from '../library/useBooks'
import { emptyCriteria } from '../library/criteria'
import { useDebouncedValue } from '../../shared/useDebouncedValue'

interface Option {
  value: string
  label: string
}

/**
 * The books to choose from, found by what is typed (title and author, on the service) and remembered by id, so a
 * chosen book keeps its label while the list changes with the text.
 */
function useBookOptions(selected: string[]) {
  const [typed, setTyped] = useState('')
  const text = useDebouncedValue(typed.trim(), 250)
  const books = useBooks({ ...emptyCriteria, text })
  const [known, setKnown] = useState<Record<string, string>>({})
  const found = books.data?.pages.flatMap((page) => page.items) ?? []
  useEffect(() => {
    if (found.length === 0) return
    // eslint-disable-next-line react-hooks/set-state-in-effect -- labels of the books seen, kept by id
    setKnown((previous) => {
      const next = { ...previous }
      for (const book of found) {
        next[book.id] = book.authors.length > 0 ? `${book.title} — ${book.authors.join(', ')}` : book.title
      }
      return next
    })
  }, [found.map((b) => b.id).join(',')]) // eslint-disable-line react-hooks/exhaustive-deps
  const options = new Map<string, Option>()
  for (const id of selected) options.set(id, { value: id, label: known[id] ?? 'A book' })
  for (const book of found) options.set(book.id, { value: book.id, label: known[book.id] ?? book.title })
  return { options: [...options.values()], setTyped, loading: books.isPending }
}

/** Several books, searched by title or author. */
export function BookMultiSelect({
  value,
  onChange,
  label = 'Books',
}: {
  value: string[]
  onChange: (ids: string[]) => void
  label?: string
}) {
  const { options, setTyped } = useBookOptions(value)
  return (
    <MultiSelect
      label={label}
      placeholder="Type a title or an author"
      searchable
      clearable
      data={options}
      value={value}
      onChange={onChange}
      onSearchChange={setTyped}
      filter={({ options }) => options}
      nothingFoundMessage="No book found"
      maxValues={200}
      data-testid="book-multi-select"
    />
  )
}

/** One book, searched by title or author. */
export function BookSingleSelect({
  value,
  onChange,
  label = 'Book',
}: {
  value: string | null
  onChange: (id: string | null) => void
  label?: string
}) {
  const { options, setTyped } = useBookOptions(value ? [value] : [])
  return (
    <Select
      label={label}
      placeholder="Type a title or an author"
      searchable
      data={options}
      value={value}
      onChange={onChange}
      onSearchChange={setTyped}
      filter={({ options }) => options}
      nothingFoundMessage="No book found"
      data-testid="book-select"
    />
  )
}
