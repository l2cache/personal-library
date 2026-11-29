import { Anchor, Stack, Tabs, Text } from '@mantine/core'
import { Link } from 'react-router'
import type { Citation, ComparisonVoice } from '../../api/client'
import { citationPages } from './citationText'

/**
 * The evidence of a comparison, one author at a time: a tab per author that has passages, each listing only the
 * citations of that author's books (matched by book id) with the place, the pages and the excerpt, and a link that opens
 * the reader at the passage. A citation of a book that belongs to no author of the comparison is listed nowhere.
 */
export function EvidencePanel({ voices, citations }: { voices: ComparisonVoice[]; citations: Citation[] }) {
  const withEvidence = voices.filter((v) => v.hasEvidence)
  const first = withEvidence[0]
  if (!first) return null
  return (
    <Tabs defaultValue={first.key} data-testid="evidence-panel" keepMounted={false}>
      <Tabs.List>
        {withEvidence.map((voice) => (
          <Tabs.Tab key={voice.key} value={voice.key} data-testid={`evidence-tab-${voice.key}`}>
            {voice.name}
          </Tabs.Tab>
        ))}
      </Tabs.List>
      {withEvidence.map((voice) => {
        const books = new Set(voice.books.map((b) => b.id))
        const own = citations.filter((c) => books.has(c.bookId))
        return (
          <Tabs.Panel key={voice.key} value={voice.key} pt="xs" data-testid={`evidence-panel-${voice.key}`}>
            <Stack gap="xs">
              {own.length === 0 && (
                <Text size="sm" c="dimmed">
                  This author has no citation in this comparison.
                </Text>
              )}
              {own.map((c) => (
                <Stack key={c.id} gap={2} data-testid="evidence-citation">
                  <Text size="sm" fw={500}>
                    {c.ordinal}. {c.title} · {citationPages(c)}
                  </Text>
                  {c.claim && (
                    <Text size="xs" c="dimmed">
                      Supports: {c.claim}
                    </Text>
                  )}
                  {c.excerpt && (
                    <Text size="sm" fs="italic">
                      “{c.excerpt}”
                    </Text>
                  )}
                  <Anchor component={Link} to={c.readerPath} size="sm" data-testid="evidence-open">
                    Open in the reader
                  </Anchor>
                </Stack>
              ))}
            </Stack>
          </Tabs.Panel>
        )
      })}
    </Tabs>
  )
}
