import { Alert, Autocomplete, Badge, Button, CloseButton, Group, Stack, Text } from '@mantine/core'
import { useState, type FormEvent } from 'react'
import type { BookTag } from '../../api/client'
import { useBookTags, useSetBookTags, useTagVocabulary } from './useOrganization'

function sourceLabel(tag: BookTag): string {
  if (tag.source === 'USER') return 'you'
  return tag.confidence == null ? 'model' : `model ${Math.round(tag.confidence * 100)}%`
}

/**
 * The tags of one book. Every tag shows who attached it: "you" for the owner's, "model" (with the model's confidence)
 * for those the model identified. Any tag can be removed; a model tag the owner removed is not assigned again.
 */
export function TagEditor({ bookId }: { bookId: string }) {
  const tags = useBookTags(bookId)
  const vocabulary = useTagVocabulary()
  const save = useSetBookTags(bookId)
  const [draft, setDraft] = useState('')

  if (tags.isPending) return <Text size="sm">Loading tags…</Text>
  if (tags.isError) return <Alert color="red">The tags could not be loaded.</Alert>

  const names = tags.data.map((t) => t.name)
  const known = (vocabulary.data ?? []).map((t) => t.name).filter((n) => !names.includes(n))

  function add(event: FormEvent) {
    event.preventDefault()
    const name = draft.trim()
    if (!name || names.some((n) => n.toLowerCase() === name.toLowerCase())) {
      setDraft('')
      return
    }
    save.mutate([...names, name], { onSuccess: () => setDraft('') })
  }

  return (
    <Stack gap="xs" data-testid="tag-editor">
      <Text fw={600} size="sm">
        Tags
      </Text>
      <Group gap="xs">
        {tags.data.length === 0 && (
          <Text size="sm" c="dimmed">
            No tags yet
          </Text>
        )}
        {tags.data.map((tag) => (
          <Badge
            key={tag.id}
            size="lg"
            variant={tag.source === 'USER' ? 'light' : 'outline'}
            color={tag.source === 'USER' ? 'blue' : 'grape'}
            data-testid="book-tag"
            data-source={tag.source}
            rightSection={
              <CloseButton
                size="xs"
                aria-label={`Remove tag ${tag.name}`}
                disabled={save.isPending}
                onClick={() =>
                  save.mutate(
                    names.filter((n) => n !== tag.name),
                    {},
                  )
                }
              />
            }
          >
            {tag.name} · {sourceLabel(tag)}
          </Badge>
        ))}
      </Group>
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
          <Button type="submit" variant="default" loading={save.isPending}>
            Add
          </Button>
        </Group>
      </form>
      {save.isError && <Alert color="red">{save.error.message}</Alert>}
    </Stack>
  )
}
