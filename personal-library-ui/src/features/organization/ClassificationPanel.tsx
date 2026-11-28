import { Alert, Anchor, Button, Group, Stack, Text } from '@mantine/core'
import { Link } from 'react-router'
import type { ClassificationReport } from '../../api/client'
import { useClassification, useReclassify } from './useOrganization'

const PROPOSAL: Record<string, string> = {
  EXISTING: 'same as an existing tag',
  NEW: 'a new tag',
  OWNER_HAS_IT: 'you have this tag already',
  DELETED_BY_OWNER: 'you deleted this tag from your library',
  REJECTED: 'you removed this tag from the book',
  CAPPED: 'not added: a book may introduce only a few new tags',
}

function categoryText(category: ClassificationReport['category']): string {
  switch (category.state) {
    case 'ASSIGNED':
      return `Assigned to ${category.subcategory ? `${category.category} / ${category.subcategory}` : category.category}`
    case 'OWNER_CATEGORISED':
      return 'You put the book in a category, so the model leaves categories alone'
    case 'NO_TAXONOMY':
      return 'You have no categories yet'
    default:
      return 'None of your categories fits'
  }
}

function when(iso: string | null | undefined): string {
  return iso ? new Date(iso).toLocaleString() : ''
}

/** Re-classify, and what the model proposed and decided in its last run, with links to the calls that decided. */
export function ClassificationPanel({ bookId }: { bookId: string }) {
  const report = useClassification(bookId)
  const reclassify = useReclassify(bookId)
  const data = report.data?.report ?? null
  const completedAt = report.data?.completedAt
  const running = report.data?.running ?? false
  const nextForceAt = report.data?.nextForceAt
  // the server reports nextForceAt only while the cooldown lasts
  const forceBlocked = running || nextForceAt != null
  return (
    <Stack gap={4} data-testid="classification-panel">
      <Group gap="xs">
        <Button
          size="compact-xs"
          variant="default"
          loading={reclassify.isPending}
          disabled={running}
          data-testid="reclassify"
          onClick={() => reclassify.mutate(false)}
        >
          Re-classify
        </Button>
        <Text size="xs" c="dimmed">
          Reuses the model's earlier answers where nothing changed (no cost); its tags and categories are replaced,
          yours stay.
        </Text>
      </Group>
      <Group gap="xs">
        <Button
          size="compact-xs"
          variant="default"
          color="red"
          disabled={forceBlocked}
          data-testid="reclassify-force"
          onClick={() => reclassify.mutate(true)}
        >
          Ask the model again
        </Button>
        <Text size="xs" c="dimmed" data-testid="reclassify-force-note">
          Forgets the earlier answers and asks every model again: these are paid calls.
          {running ? ' A run is in progress.' : ''}
          {!running && nextForceAt != null && forceBlocked ? ` Available again at ${when(nextForceAt)}.` : ''}
        </Text>
      </Group>
      {reclassify.isSuccess && (
        <Text size="xs" c="dimmed" data-testid="reclassify-queued">
          {reclassify.data.queued ? 'Classification queued.' : 'Classification is running already.'}
        </Text>
      )}
      {reclassify.isError && <Alert color="red">{reclassify.error.message}</Alert>}
      {data && (
        <details data-testid="classification-details">
          <summary>How the model decided</summary>
          <Text size="xs" c="dimmed" data-testid="classification-completed">
            {running ? 'Last completed run' : 'Run'} of {when(completedAt)}
            {running ? '; a new run is in progress and will replace this.' : ''}
          </Text>
          <Stack gap={2} mt={4}>
            {data.proposals.map((p) => (
              <Text size="xs" key={p.label} data-testid="classification-proposal">
                <b>{p.label}</b>: {PROPOSAL[p.outcome] ?? p.outcome}
                {p.outcome === 'EXISTING' ? ` (${p.tag})` : ''}
              </Text>
            ))}
            <Text size="xs">
              Asked about {data.tagsAsked} tag{data.tagsAsked === 1 ? '' : 's'}; {data.tags.length} accepted.
            </Text>
            <Text size="xs" data-testid="classification-category">
              {categoryText(data.category)}
            </Text>
            <Group gap="xs">
              {(
                [
                  ['proposal', data.calls.propose],
                  ['same-as', data.calls.canonical],
                  ['tags', data.calls.applies],
                  ['category', data.calls.category],
                  ['subcategory', data.calls.subcategory],
                ] as const
              )
                .filter(([, id]) => id)
                .map(([label, id]) => (
                  <Anchor key={label} component={Link} to={`/system/llm-calls/${id}`} size="xs">
                    call: {label}
                  </Anchor>
                ))}
            </Group>
          </Stack>
        </details>
      )}
    </Stack>
  )
}
