import { Alert, Anchor, Autocomplete, Badge, Button, CloseButton, Group, Stack, Text } from '@mantine/core'
import { useState, type FormEvent } from 'react'
import { Link } from 'react-router'
import type { BookTag } from '../../api/client'
import { useBookTagActions, useBookTags, useTagVocabulary } from './useOrganization'

function sourceLabel(tag: BookTag): string {
  if (tag.source === 'USER') return 'you'
  return tag.confidence == null ? 'model' : `model ${Math.round(tag.confidence * 100)}%`
}

/**
 * The tags of one book. Every tag shows who attached it: "you" for the owner's, "model" (with the model's confidence)
 * for those the model identified. Adding and removing act on one tag each, so a list that is out of date cannot undo a
 * change made meanwhile. A model tag the owner removed is not assigned again; it is listed below and can be restored.
 * "keep" makes a model tag the owner's (a later classification run then leaves it alone); "why" opens the model call
 * that decided it.
 */
export function TagEditor({ bookId }: { bookId: string }) {
  const tags = useBookTags(bookId)
  const vocabulary = useTagVocabulary()
  const actions = useBookTagActions(bookId)
  const [draft, setDraft] = useState('')

  if (tags.isPending) return <Text size="sm">Loading tags…</Text>
  if (tags.isError) return <Alert color="red">The tags could not be loaded.</Alert>

  const shown = tags.data.tags
  const rejected = tags.data.rejected
  const busy = actions.add.isPending || actions.remove.isPending || actions.restore.isPending
  const error = actions.add.error ?? actions.remove.error ?? actions.restore.error
  const names = shown.map((t) => t.name)
  const known = (vocabulary.data ?? []).map((t) => t.name).filter((n) => !names.includes(n))

  function add(event: FormEvent) {
    event.preventDefault()
    const name = draft.trim()
    if (!name || names.some((n) => n.toLowerCase() === name.toLowerCase())) {
      setDraft('')
      return
    }
    actions.add.mutate(name, { onSuccess: () => setDraft('') })
  }

  return (
    <Stack gap="xs" data-testid="tag-editor">
      <Text fw={600} size="sm">
        Tags
      </Text>
      <Group gap="xs">
        {shown.length === 0 && (
          <Text size="sm" c="dimmed">
            No tags yet
          </Text>
        )}
        {shown.map((tag) => (
          <Group key={tag.id} gap={4} wrap="nowrap">
            <Badge
              size="lg"
              variant={tag.source === 'USER' ? 'light' : 'outline'}
              color={tag.source === 'USER' ? 'blue' : 'grape'}
              data-testid="book-tag"
              data-source={tag.source}
              rightSection={
                <CloseButton
                  size="xs"
                  aria-label={`Remove tag ${tag.name}`}
                  disabled={busy}
                  onClick={() => actions.remove.mutate(tag.id)}
                />
              }
            >
              {tag.name} · {sourceLabel(tag)}
            </Badge>
            {tag.source === 'MODEL' && (
              <>
                <Button
                  size="compact-xs"
                  variant="subtle"
                  disabled={busy}
                  aria-label={`Keep tag ${tag.name}`}
                  onClick={() => actions.add.mutate(tag.name)}
                >
                  keep
                </Button>
                {tag.llmCallId && (
                  <Anchor
                    component={Link}
                    to={`/system/llm-calls/${tag.llmCallId}`}
                    size="xs"
                    aria-label={`Why tag ${tag.name}`}
                  >
                    why
                  </Anchor>
                )}
              </>
            )}
          </Group>
        ))}
      </Group>
      {rejected.length > 0 && (
        <Group gap="xs" data-testid="rejected-tags">
          <Text size="sm" c="dimmed">
            Removed model tags:
          </Text>
          {rejected.map((tag) => (
            <Button
              key={tag.id}
              size="compact-xs"
              variant="subtle"
              disabled={busy}
              aria-label={`Restore tag ${tag.name}`}
              onClick={() => actions.restore.mutate(tag.id)}
            >
              Restore {tag.name}
            </Button>
          ))}
        </Group>
      )}
      <form onSubmit={add}>
        <Group align="flex-end" gap="xs">
          <Autocomplete
            label="Add tag"
            placeholder="Type a tag"
            value={draft}
            onChange={setDraft}
            data={known}
            limit={8}
            style={{ flex: 1 }}
          />
          <Button type="submit" variant="default" loading={actions.add.isPending}>
            Add
          </Button>
        </Group>
      </form>
      {error && <Alert color="red">{error.message}</Alert>}
    </Stack>
  )
}
