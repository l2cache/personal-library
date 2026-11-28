import { Alert, Anchor, Badge, Button, Group, Stack, Text } from '@mantine/core'
import { Link } from 'react-router'
import type { CategorySuggestion } from '../../api/client'
import { useCategorySuggestionActions, useCategorySuggestions } from './useOrganization'

function path(suggestion: CategorySuggestion): string {
  return suggestion.parentName ? `${suggestion.parentName} / ${suggestion.name}` : suggestion.name
}

/**
 * The shelves the model proposed for a book because none of the owner's categories fits. Nothing is created until the
 * owner accepts: accepting creates the category (and subcategory) and puts the book in it; dismissing is remembered, so
 * the same shelf is not proposed again for this book; "never suggest" hides the path for every book.
 */
export function CategorySuggestions({ bookId }: { bookId: string }) {
  const suggestions = useCategorySuggestions(bookId)
  const actions = useCategorySuggestionActions(bookId)
  if (!suggestions.data || suggestions.data.length === 0) return null
  const busy = actions.accept.isPending || actions.dismiss.isPending || actions.never.isPending
  const error = actions.accept.error ?? actions.dismiss.error ?? actions.never.error
  return (
    <Stack gap="xs" data-testid="category-suggestions">
      <Text fw={600} size="sm">
        Suggested category
      </Text>
      {suggestions.data.map((suggestion) => (
        <Group key={suggestion.id} gap="xs" data-testid="category-suggestion">
          <Badge size="lg" variant="outline" color="grape" data-testid="category-suggestion-path">
            {path(suggestion)} · model
          </Badge>
          <Button
            size="compact-xs"
            variant="light"
            disabled={busy}
            aria-label={`Accept category ${path(suggestion)}`}
            onClick={() => actions.accept.mutate(suggestion.id)}
          >
            Accept
          </Button>
          <Button
            size="compact-xs"
            variant="subtle"
            color="gray"
            disabled={busy}
            aria-label={`Dismiss category ${path(suggestion)}`}
            onClick={() => actions.dismiss.mutate(suggestion.id)}
          >
            Dismiss
          </Button>
          <Button
            size="compact-xs"
            variant="subtle"
            color="red"
            disabled={busy}
            aria-label={`Never suggest category ${path(suggestion)}`}
            title="Hide this category for every book, now and later"
            onClick={() => actions.never.mutate(suggestion.id)}
          >
            Never suggest this category
          </Button>
          {suggestion.llmCallId && (
            <Anchor component={Link} to={`/system/llm-calls/${suggestion.llmCallId}`} size="xs">
              why
            </Anchor>
          )}
        </Group>
      ))}
      <Text size="xs" c="dimmed">
        None of your categories fits this book. Accepting creates the category and puts the book in it.
      </Text>
      {error && <Alert color="red">{error.message}</Alert>}
    </Stack>
  )
}
