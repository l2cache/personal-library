import { Alert, Anchor, Group, Stack, Text, Title } from '@mantine/core'
import { Link, useParams } from 'react-router'
import { BookResults } from '../library/BookResults'
import { emptyCriteria } from '../library/criteria'
import { CategoryTree } from './CategoryTree'
import { categoryPath, useCategories, useSuggestedShelfTotals } from './useOrganization'

/** `/categories`: the taxonomy editor. */
export function CategoriesPage() {
  const totals = useSuggestedShelfTotals()
  return (
    <Stack>
      <Title order={2}>Categories</Title>
      <Text c="dimmed" size="sm">
        Organize your subjects in categories and subcategories. Assign books to them on the book page.
      </Text>
      {totals.data && totals.data.shelves > 0 && (
        <Anchor component={Link} to="/categories/suggestions" data-testid="suggested-categories-link">
          Review suggested categories ({totals.data.shelves} shelves, {totals.data.books} books)
        </Anchor>
      )}
      <CategoryTree />
    </Stack>
  )
}

/** `/categories/:categoryId`: the books of a category, or of a subcategory; a category includes its subcategories. */
export function CategoryPage() {
  const { categoryId = '' } = useParams()
  const tree = useCategories()
  const top = tree.data?.find((t) => t.id === categoryId || t.children.some((c) => c.id === categoryId))
  if (tree.isSuccess && !top) {
    return (
      <Alert color="red" title="Category not found">
        <Anchor component={Link} to="/categories">
          Back to the categories
        </Anchor>
      </Alert>
    )
  }
  return (
    <Stack>
      <Anchor component={Link} to="/categories" size="sm">
        Categories
      </Anchor>
      <Group align="baseline" gap="sm">
        <Title order={2}>{tree.data ? categoryPath(tree.data, categoryId) : ''}</Title>
      </Group>
      {top && top.id === categoryId && top.children.length > 0 && (
        <Group gap="xs" data-testid="subcategory-links">
          <Text size="sm" c="dimmed">
            Subcategories:
          </Text>
          {top.children.map((sub) => (
            <Anchor key={sub.id} component={Link} to={`/categories/${sub.id}`} size="sm">
              {sub.name} ({sub.bookCount})
            </Anchor>
          ))}
        </Group>
      )}
      <BookResults
        criteria={{ ...emptyCriteria, categoryIds: [categoryId] }}
        emptyText="No books in this category yet."
      />
    </Stack>
  )
}
