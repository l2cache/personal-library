import { Button, MultiSelect, Stack } from '@mantine/core'
import { useState } from 'react'
import { useDebouncedValue } from '../../shared/useDebouncedValue'
import { useAuthorsByIds, useAuthors, useTagSearch, useTagsByIds } from '../organization/useOrganization'

interface Option {
  value: string
  label: string
}

/** What a searchable select needs from a paged source: the options for a typed text and a way to load more. */
interface Source {
  options: Option[]
  hasNextPage: boolean
  isFetchingNextPage: boolean
  fetchNextPage: () => void
}

/**
 * A multi-select whose options come from the service, filtered by what is typed and loaded page by page ("More"), so
 * it works for any number of items. The labels of the ids already chosen (for example from the address bar) are
 * resolved separately; an id that no longer exists is shown as such so it can be removed.
 */
function AsyncMultiSelect({
  label,
  description,
  placeholder,
  moreLabel,
  value,
  onChange,
  useSource,
  useChosen,
}: {
  label: string
  description?: string
  placeholder: string
  moreLabel: string
  value: string[]
  onChange: (value: string[]) => void
  useSource: (text: string) => Source
  useChosen: (ids: string[]) => Option[]
}) {
  const [typed, setTyped] = useState('')
  const text = useDebouncedValue(typed.trim(), 250)
  const source = useSource(text)
  const resolved = useChosen(value)

  const labels = new Map<string, string>()
  for (const option of [...source.options, ...resolved]) labels.set(option.value, option.label)
  const selected = value.map((id) => ({
    value: id,
    label: labels.get(id) ?? 'Deleted or unknown',
  }))
  const data = [...selected, ...source.options.filter((o) => !value.includes(o.value))]

  return (
    <Stack gap={4}>
      <MultiSelect
        label={label}
        description={description}
        placeholder={placeholder}
        searchable
        clearable
        // the service has already filtered by the typed text
        filter={({ options }) => options}
        searchValue={typed}
        onSearchChange={setTyped}
        data={data}
        value={value}
        onChange={onChange}
      />
      {source.hasNextPage && (
        <Button
          variant="subtle"
          size="compact-xs"
          style={{ alignSelf: 'flex-start' }}
          loading={source.isFetchingNextPage}
          onClick={() => source.fetchNextPage()}
        >
          {moreLabel}
        </Button>
      )}
    </Stack>
  )
}

function useTagSource(text: string): Source {
  const query = useTagSearch(text)
  return {
    options: (query.data?.pages.flatMap((p) => p.items) ?? []).map((t) => ({
      value: t.id,
      label: t.name,
    })),
    hasNextPage: query.hasNextPage,
    isFetchingNextPage: query.isFetchingNextPage,
    fetchNextPage: () => void query.fetchNextPage(),
  }
}

function useAuthorSource(text: string): Source {
  const query = useAuthors(text)
  return {
    options: (query.data?.pages.flatMap((p) => p.items) ?? []).map((a) => ({
      value: a.id,
      label: a.displayName,
    })),
    hasNextPage: query.hasNextPage,
    isFetchingNextPage: query.isFetchingNextPage,
    fetchNextPage: () => void query.fetchNextPage(),
  }
}

/** Tag filter: search the whole vocabulary as you type; a book needs all chosen tags. */
export function TagSelect({ value, onChange }: { value: string[]; onChange: (value: string[]) => void }) {
  return (
    <AsyncMultiSelect
      label="Tags"
      description="Books that have all of them"
      placeholder="Search tags"
      moreLabel="More tags"
      value={value}
      onChange={onChange}
      useSource={useTagSource}
      useChosen={useChosenTags}
    />
  )
}

/** Author filter: search all authors as you type. */
export function AuthorSelect({ value, onChange }: { value: string[]; onChange: (value: string[]) => void }) {
  return (
    <AsyncMultiSelect
      label="Authors"
      placeholder="Search authors"
      moreLabel="More authors"
      value={value}
      onChange={onChange}
      useSource={useAuthorSource}
      useChosen={useChosenAuthors}
    />
  )
}

function useChosenTags(ids: string[]): Option[] {
  return (useTagsByIds(ids).data ?? []).map((t) => ({
    value: t.id,
    label: t.name,
  }))
}

function useChosenAuthors(ids: string[]): Option[] {
  return (useAuthorsByIds(ids).data ?? []).map((a) => ({
    value: a.id,
    label: a.displayName,
  }))
}
