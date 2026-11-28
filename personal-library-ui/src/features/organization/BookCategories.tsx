import { Alert, Anchor, Badge, CloseButton, Group, Select, Stack, Text } from '@mantine/core'
import { Link } from 'react-router'
import type { CategoryNode } from '../../api/client'
import { categoryPath, useBookCategories, useCategories, useSetBookCategories } from './useOrganization'

/** Select options grouped by category: the category itself, then its subcategories. */
export function categoryOptions(tree: CategoryNode[]) {
  return tree.map((top) => ({
    group: top.name,
    items: [
      { value: top.id, label: top.name },
      ...top.children.map((sub) => ({ value: sub.id, label: `${top.name} / ${sub.name}` })),
    ],
  }))
}

/** The categories and subcategories of one book: removable chips (each links to its browse page) and a picker. */
export function BookCategories({ bookId }: { bookId: string }) {
  const assigned = useBookCategories(bookId)
  const tree = useCategories()
  const save = useSetBookCategories(bookId)

  if (assigned.isPending || tree.isPending) return <Text size="sm">Loading categories…</Text>
  if (assigned.isError || tree.isError) return <Alert color="red">The categories could not be loaded.</Alert>

  const ids = assigned.data.map((c) => c.id)
  const options = categoryOptions(tree.data)
    .map((group) => ({ ...group, items: group.items.filter((i) => !ids.includes(i.value)) }))
    .filter((group) => group.items.length > 0)

  return (
    <Stack gap="xs" data-testid="book-categories">
      <Text fw={600} size="sm">
        Categories
      </Text>
      <Group gap="xs">
        {assigned.data.length === 0 && (
          <Text size="sm" c="dimmed">
            Not in a category
          </Text>
        )}
        {assigned.data.map((category) => (
          <Badge
            key={category.id}
            size="lg"
            variant="light"
            color="teal"
            data-testid="book-category"
            rightSection={
              <CloseButton
                size="xs"
                aria-label={`Remove category ${categoryPath(tree.data, category.id)}`}
                disabled={save.isPending}
                onClick={() => save.mutate(ids.filter((id) => id !== category.id))}
              />
            }
          >
            <Anchor component={Link} to={`/categories/${category.id}`} inherit>
              {categoryPath(tree.data, category.id)}
            </Anchor>
          </Badge>
        ))}
      </Group>
      <Select
        label="Add to category"
        placeholder={tree.data.length === 0 ? 'Create categories first' : 'Choose a category or subcategory'}
        data={options}
        value={null}
        searchable
        disabled={options.length === 0 || save.isPending}
        onChange={(value) => value && save.mutate([...ids, value])}
      />
      {save.isError && <Alert color="red">{save.error.message}</Alert>}
    </Stack>
  )
}
