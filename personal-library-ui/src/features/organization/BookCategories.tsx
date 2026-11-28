import { Alert, Anchor, Badge, Button, CloseButton, Group, Select, Stack, Text } from '@mantine/core'
import { Link } from 'react-router'
import type { CategoryNode } from '../../api/client'
import { categoryPath, useBookCategories, useBookCategoryActions, useCategories } from './useOrganization'

/** Select options grouped by category: the category itself, then its subcategories. */
export function categoryOptions(tree: CategoryNode[]) {
  return tree.map((top) => ({
    group: top.name,
    items: [
      { value: top.id, label: top.name },
      ...top.children.map((sub) => ({
        value: sub.id,
        label: `${top.name} / ${sub.name}`,
      })),
    ],
  }))
}

/**
 * The categories and subcategories of one book: removable chips (each links to its browse page) and a picker. Each
 * action touches one category; a model assignment the owner removed is listed and can be restored.
 */
export function BookCategories({ bookId }: { bookId: string }) {
  const assigned = useBookCategories(bookId)
  const tree = useCategories()
  const actions = useBookCategoryActions(bookId)

  if (assigned.isPending || tree.isPending) return <Text size="sm">Loading categories…</Text>
  if (assigned.isError || tree.isError) return <Alert color="red">The categories could not be loaded.</Alert>

  const shown = assigned.data.categories
  const rejected = assigned.data.rejected
  const ids = shown.map((c) => c.id)
  const busy = actions.assign.isPending || actions.unassign.isPending || actions.restore.isPending
  const error = actions.assign.error ?? actions.unassign.error ?? actions.restore.error
  const options = categoryOptions(tree.data)
    .map((group) => ({
      ...group,
      items: group.items.filter((i) => !ids.includes(i.value)),
    }))
    .filter((group) => group.items.length > 0)

  return (
    <Stack gap="xs" data-testid="book-categories">
      <Text fw={600} size="sm">
        Categories
      </Text>
      <Group gap="xs">
        {shown.length === 0 && (
          <Text size="sm" c="dimmed">
            Not in a category
          </Text>
        )}
        {shown.map((category) => (
          <Badge
            key={category.id}
            size="lg"
            variant="light"
            color="teal"
            data-testid="book-category"
            data-source={category.source}
            rightSection={
              <CloseButton
                size="xs"
                aria-label={`Remove category ${categoryPath(tree.data, category.id)}`}
                disabled={busy}
                onClick={() => actions.unassign.mutate(category.id)}
              />
            }
          >
            <Anchor component={Link} to={`/categories/${category.id}`} inherit>
              {categoryPath(tree.data, category.id)}
            </Anchor>
          </Badge>
        ))}
      </Group>
      {rejected.length > 0 && (
        <Group gap="xs" data-testid="rejected-categories">
          <Text size="sm" c="dimmed">
            Removed model categories:
          </Text>
          {rejected.map((category) => (
            <Button
              key={category.id}
              size="compact-xs"
              variant="subtle"
              disabled={busy}
              aria-label={`Restore category ${categoryPath(tree.data, category.id)}`}
              onClick={() => actions.restore.mutate(category.id)}
            >
              Restore {categoryPath(tree.data, category.id)}
            </Button>
          ))}
        </Group>
      )}
      <Select
        label="Add to category"
        placeholder={tree.data.length === 0 ? 'Create categories first' : 'Choose a category or subcategory'}
        data={options}
        value={null}
        searchable
        disabled={options.length === 0 || busy}
        onChange={(value) => value && actions.assign.mutate(value)}
      />
      {error && <Alert color="red">{error.message}</Alert>}
    </Stack>
  )
}
