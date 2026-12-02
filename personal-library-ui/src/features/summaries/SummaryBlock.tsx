import { Anchor, Badge, Group, Stack, Text } from '@mantine/core'
import { Link } from 'react-router'
import type { SummaryText } from '../../api/client'

/** "180 words · written by claude-haiku-5-5 · 2 Dec 2026": how a summary was made. */
function madeText(summary: SummaryText): string {
  const parts = [`${summary.words} words`]
  if (summary.model) parts.push(`written by ${summary.model}`)
  const created = new Date(summary.createdAt)
  if (!Number.isNaN(created.getTime())) parts.push(created.toLocaleDateString())
  return parts.join(' · ')
}

/**
 * One summary: its text, the note that the model saw a sample only, how it was made and the passages it rests on, each
 * a link that opens the reader at the passage.
 */
export function SummaryBlock({ summary }: { summary: SummaryText }) {
  return (
    <Stack gap={6} data-testid="summary-block">
      <Text size="sm" style={{ whiteSpace: 'pre-wrap' }} data-testid="summary-text">
        {summary.text}
      </Text>
      {summary.sampled && (
        <Badge variant="light" color="yellow" w="fit-content" data-testid="summary-sampled">
          Summary of a sample of {summary.chunksGiven} of {summary.chunksTotal} passages
        </Badge>
      )}
      <Text size="xs" c="dimmed" data-testid="summary-made">
        {madeText(summary)}
      </Text>
      {summary.supports.length > 0 && (
        <Group gap="xs" data-testid="summary-supports" aria-label="Passages this summary rests on">
          <Text size="xs" c="dimmed">
            Rests on:
          </Text>
          {summary.supports.map((support) => (
            <Anchor
              key={support.chunkId}
              component={Link}
              to={support.readerPath}
              size="xs"
              data-testid="summary-support"
            >
              PDF p. {support.pdfPage}
            </Anchor>
          ))}
        </Group>
      )}
    </Stack>
  )
}
