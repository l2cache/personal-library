import { Alert, Anchor, Button, Group, Stack, Text } from '@mantine/core'
import { Link } from 'react-router'
import type { ClassificationReport } from '../../api/client'
import { useClassification, useReclassify } from './useOrganization'

const PROPOSAL: Record<string, string> = {
  EXISTING: 'same as an existing tag',
  NEW: 'a new tag',
  OWNER_HAS_IT: 'you have this tag already',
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

/** Re-classify, and what the model proposed and decided in its last run, with links to the calls that decided. */
export function ClassificationPanel({ bookId }: { bookId: string }) {
  const report = useClassification(bookId)
  const reclassify = useReclassify(bookId)
  const data = report.data
  return (
    <Stack gap={4} data-testid="classification-panel">
      <Group gap="xs">
        <Button
          size="compact-xs"
          variant="default"
          loading={reclassify.isPending}
          data-testid="reclassify"
          onClick={() => reclassify.mutate()}
        >
          Re-classify
        </Button>
        <Text size="xs" c="dimmed">
          Asks the model again; its tags and categories are replaced, yours stay.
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
