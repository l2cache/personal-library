import { Button, Group, MultiSelect, NativeSelect, NumberInput, Stack, TagsInput } from '@mantine/core'
import type { CategoryNode, IndexingStatus, ReadingStatus } from '../../api/client'
import { READING_STATUS_LABELS } from '../../shared/readingStatus'
import { categoryOptions } from '../organization/BookCategories'
import { useCategories } from '../organization/useOrganization'
import { AuthorSelect, TagSelect } from './AsyncMultiSelect'
import { emptyCriteria, INDEXING_STATUS_LABELS, type Criteria } from './criteria'

function hasCategory(tree: CategoryNode[], id: string): boolean {
  return tree.some((top) => top.id === id || top.children.some((sub) => sub.id === id))
}

/**
 * The filters of the library search (everything but the text): tags (a book needs all), categories, authors, reading
 * status, favourites, languages, publication years and indexing. Tags and authors are searched on the service as you
 * type, so any number of them can be found. Every change is reported at once.
 */
export function CriteriaEditor({ value, onChange }: { value: Criteria; onChange: (next: Criteria) => void }) {
  const categories = useCategories()
  const set = (patch: Partial<Criteria>) => onChange({ ...value, ...patch })

  return (
    <Stack gap="sm" data-testid="criteria-editor">
      <TagSelect value={value.tagIds} onChange={(tagIds) => set({ tagIds })} />
      <MultiSelect
        label="Categories"
        description="Books in any of them, or in their subcategories"
        placeholder="Choose categories"
        searchable
        clearable
        data={[
          ...categoryOptions(categories.data ?? []),
          // a category that was deleted but is still in the address bar can be seen and removed
          ...(categories.data ? value.categoryIds.filter((id) => !hasCategory(categories.data, id)) : []).map((id) => ({
            value: id,
            label: 'Deleted category',
          })),
        ]}
        value={value.categoryIds}
        onChange={(categoryIds) => set({ categoryIds })}
      />
      <AuthorSelect value={value.authorIds} onChange={(authorIds) => set({ authorIds })} />
      <MultiSelect
        label="Reading status"
        placeholder="Any"
        clearable
        data={Object.entries(READING_STATUS_LABELS).map(([v, label]) => ({
          value: v,
          label,
        }))}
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
        data={Object.entries(INDEXING_STATUS_LABELS).map(([v, label]) => ({
          value: v,
          label,
        }))}
        value={value.indexingStatuses}
        onChange={(statuses) => set({ indexingStatuses: statuses as IndexingStatus[] })}
      />
      <Button variant="default" onClick={() => onChange({ ...emptyCriteria, text: value.text })}>
        Clear filters
      </Button>
    </Stack>
  )
}
