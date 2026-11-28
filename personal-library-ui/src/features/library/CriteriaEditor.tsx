import { Button, Group, MultiSelect, NativeSelect, NumberInput, Stack, TagsInput } from '@mantine/core'
import type { IndexingStatus, ReadingStatus } from '../../api/client'
import { READING_STATUS_LABELS } from '../../shared/readingStatus'
import { categoryOptions } from '../organization/BookCategories'
import { useAuthors, useCategories, useTagVocabulary } from '../organization/useOrganization'
import { emptyCriteria, INDEXING_STATUS_LABELS, type Criteria } from './criteria'

/**
 * The filters of the library search (everything but the text): tags (a book needs all), categories, authors, reading
 * status, favourites, languages, publication years and indexing. Every change is reported at once.
 */
export function CriteriaEditor({ value, onChange }: { value: Criteria; onChange: (next: Criteria) => void }) {
  const tags = useTagVocabulary()
  const categories = useCategories()
  const authors = useAuthors()
  const set = (patch: Partial<Criteria>) => onChange({ ...value, ...patch })

  return (
    <Stack gap="sm" data-testid="criteria-editor">
      <MultiSelect
        label="Tags"
        description="Books that have all of them"
        placeholder="Choose tags"
        searchable
        clearable
        data={(tags.data ?? []).map((t) => ({ value: t.id, label: t.name }))}
        value={value.tagIds}
        onChange={(tagIds) => set({ tagIds })}
      />
      <MultiSelect
        label="Categories"
        description="Books in any of them, or in their subcategories"
        placeholder="Choose categories"
        searchable
        clearable
        data={categoryOptions(categories.data ?? [])}
        value={value.categoryIds}
        onChange={(categoryIds) => set({ categoryIds })}
      />
      <MultiSelect
        label="Authors"
        placeholder="Choose authors"
        searchable
        clearable
        data={(authors.data?.pages.flatMap((p) => p.items) ?? []).map((a) => ({ value: a.id, label: a.displayName }))}
        value={value.authorIds}
        onChange={(authorIds) => set({ authorIds })}
      />
      <MultiSelect
        label="Reading status"
        placeholder="Any"
        clearable
        data={Object.entries(READING_STATUS_LABELS).map(([v, label]) => ({ value: v, label }))}
        value={value.readingStatuses}
        onChange={(statuses) => set({ readingStatuses: statuses as ReadingStatus[] })}
      />
      <NativeSelect
        label="Favorites"
        value={value.favorite === null ? 'any' : String(value.favorite)}
        data={[
          { value: 'any', label: 'All books' },
          { value: 'true', label: 'Only favorites' },
          { value: 'false', label: 'Not favorites' },
        ]}
        onChange={(e) => {
          const v = e.currentTarget.value
          set({ favorite: v === 'any' ? null : v === 'true' })
        }}
      />
      <TagsInput
        label="Languages"
        description="Language codes such as en or pt"
        placeholder="Type a code and press Enter"
        splitChars={[]}
        value={value.languages}
        onChange={(languages) => set({ languages })}
      />
      <Group grow align="flex-start">
        <NumberInput
          label="Published from"
          value={value.yearFrom ?? ''}
          allowDecimal={false}
          allowNegative={false}
          thousandSeparator=""
          onChange={(v) => set({ yearFrom: typeof v === 'number' ? v : null })}
        />
        <NumberInput
          label="Published until"
          value={value.yearTo ?? ''}
          allowDecimal={false}
          allowNegative={false}
          thousandSeparator=""
          onChange={(v) => set({ yearTo: typeof v === 'number' ? v : null })}
        />
      </Group>
      <MultiSelect
        label="Indexing"
        placeholder="Any"
        clearable
        data={Object.entries(INDEXING_STATUS_LABELS).map(([v, label]) => ({ value: v, label }))}
        value={value.indexingStatuses}
        onChange={(statuses) => set({ indexingStatuses: statuses as IndexingStatus[] })}
      />
      <Button variant="default" onClick={() => onChange({ ...emptyCriteria, text: value.text })}>
        Clear filters
      </Button>
    </Stack>
  )
}
