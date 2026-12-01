import { Anchor, Badge, Group, List, Paper, SimpleGrid, Stack, Text } from '@mantine/core'
import { Link } from 'react-router'
import type { ApproachItem, ApproachSide, DiscoveryRun } from '../../api/client'
import { Chips, SupportBadge } from './runParts'

const STANCE_TEXT: Record<string, string> = {
  conflicting: 'judged conflicting',
  alternative: 'judged an alternative',
  agreeing: 'judged agreeing',
  unrelated: 'judged unrelated',
}

const REASON_TEXT: Record<string, string> = {
  OTHER_STANCE: 'another relation',
  NOT_SURE: 'not sure enough',
  NOT_VERIFIED: 'could not be judged',
}

/** One author's side of a pair: what the author holds and takes for granted, each with the passages it rests on. */
function Side({ run, side }: { run: DiscoveryRun; side: ApproachSide }) {
  return (
    <Stack gap={4} data-testid="approach-side" data-voice={side.voice.name}>
      <Text fw={600} data-testid="approach-author">
        {side.voice.name}
      </Text>
      <Text size="sm" c="dimmed">
        <Anchor component={Link} to={`/books/${side.book.id}`} size="sm" data-testid="approach-book">
          {side.book.title}
        </Anchor>
        {side.book.partial ? ' · read in part' : ''}
      </Text>
      {side.position ? (
        <Text size="sm" data-testid="approach-position">
          {side.position}
          <Chips run={run} ordinals={side.citations} />
          <SupportBadge support={side.support} testId="position-unsupported" />
        </Text>
      ) : (
        <Text size="sm" c="dimmed" data-testid="approach-no-position">
          No position the passage supports was written for this author; the statement recorded from the book is below.
        </Text>
      )}
      {side.assumptions.length > 0 && (
        <div data-testid="approach-assumptions">
          <Text size="xs" c="dimmed" fw={500}>
            Takes for granted
          </Text>
          <List size="sm" spacing={2}>
            {side.assumptions.map((assumption, index) => (
              <List.Item key={index} data-testid="approach-assumption">
                {assumption.text}
                <Chips run={run} ordinals={assumption.citations} />
                <SupportBadge support={assumption.support} testId="assumption-unsupported" />
              </List.Item>
            ))}
          </List>
        </div>
      )}
      <Text size="xs" c="dimmed" data-testid="approach-statement">
        Recorded from the book ({side.kind.toLowerCase()}): {side.statement}
        {side.readerPath && (
          <>
            {' '}
            <Anchor component={Link} to={side.readerPath} size="xs" data-testid="approach-open">
              open the place
            </Anchor>
          </>
        )}
      </Text>
    </Stack>
  )
}

function Item({ run, item }: { run: DiscoveryRun; item: ApproachItem }) {
  return (
    <Paper withBorder p="sm" data-testid="approach-item">
      <Group justify="space-between" mb="xs">
        <Text fw={600} data-testid="approach-title">
          {item.title || item.concept}
        </Text>
        <Badge variant="light" size="sm" title="Confidence of the judgement of the two statements">
          {item.concept} · {Math.round(item.confidence * 100)}%
        </Badge>
      </Group>
      <SimpleGrid cols={{ base: 1, sm: item.sides.length }} spacing="md">
        {item.sides.map((side) => (
          <Side key={`${side.book.id}-${side.voice.name}`} run={run} side={side} />
        ))}
      </SimpleGrid>
    </Paper>
  )
}

/** Alternative solutions or conflicting opinions: the confirmed pairs, then the pairs that were judged and are not shown as such. */
export function ApproachesView({ run }: { run: DiscoveryRun }) {
  const result = run.approaches!
  const conflicts = result.relation === 'CONFLICTING'
  return (
    <Stack gap="sm" data-testid="approaches">
      <Text size="sm" c="dimmed" data-testid="approach-summary">
        {result.voices.length} authors in the ready books · {result.pairsFound} pairs of statements on the same concept ·{' '}
        {result.pairsJudged} judged · {result.items.length} {conflicts ? 'conflicts' : 'alternatives'} confirmed
      </Text>
      {result.items.map((item, index) => (
        <Item key={`${item.conceptId}-${index}`} run={run} item={item} />
      ))}
      {result.rejected.length > 0 && (
        <details data-testid="rejected-pairs">
          <summary>
            <Text component="span" size="sm" c="dimmed">
              Pairs judged and not shown as {conflicts ? 'conflicts' : 'alternatives'} ({result.rejected.length})
            </Text>
          </summary>
          <List size="sm" spacing="xs">
            {result.rejected.map((pair, index) => (
              <List.Item key={index} data-testid="rejected-pair" data-reason={pair.reason}>
                <Text component="span" size="sm" fw={500}>
                  {pair.concept}:
                </Text>{' '}
                <Text component="span" size="sm">
                  {pair.leftVoice}: {pair.leftStatement} — {pair.rightVoice}: {pair.rightStatement}
                </Text>{' '}
                <Badge size="xs" variant="outline" color="gray">
                  {(pair.stance && STANCE_TEXT[pair.stance]) || 'no judgement'} · {REASON_TEXT[pair.reason] ?? pair.reason}
                </Badge>
              </List.Item>
            ))}
          </List>
        </details>
      )}
    </Stack>
  )
}
