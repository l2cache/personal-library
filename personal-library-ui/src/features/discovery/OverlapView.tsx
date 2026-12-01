import { Anchor, Badge, Group, Paper, SimpleGrid, Stack, Text } from '@mantine/core'
import { Link } from 'react-router'
import type { BookPairOverlap, OverlapSection } from '../../api/client'
import { RunNotes } from './RunNotes'

function percent(share: number): string {
  return `${Math.round(share * 100)}%`
}

function Passage({ passage, label }: { passage: OverlapSection['samples'][number]['a']; label: string }) {
  return (
    <Stack gap={2} data-testid="overlap-passage">
      <Text size="xs" c="dimmed">
        {label}
        {passage.headingPath ? ` · ${passage.headingPath}` : ''} · PDF p. {passage.pdfPage}
      </Text>
      {passage.text ? (
        <Text size="sm" data-testid="overlap-passage-text">
          {passage.text}
        </Text>
      ) : (
        <Text size="sm" c="dimmed" data-testid="overlap-passage-withheld">
          The excerpt of this book is not permitted; open the book to read the passage.
        </Text>
      )}
      <Anchor component={Link} to={passage.readerPath} size="xs" data-testid="overlap-passage-open">
        Open in the reader
      </Anchor>
    </Stack>
  )
}

function Section({ section, titleA, titleB }: { section: OverlapSection; titleA: string; titleB: string }) {
  return (
    <Paper withBorder p="sm" data-testid="overlap-section" data-level={section.level}>
      <Group justify="space-between" mb={4}>
        <Text fw={600} data-testid="overlap-section-topic">
          {section.topic}
        </Text>
        <Badge variant="light" size="sm" title="How much the two sections say the same">
          {section.level} · {percent(section.similarity)}
        </Badge>
      </Group>
      <Text size="sm" c="dimmed">
        <Anchor component={Link} to={section.a.readerPath} size="sm" data-testid="overlap-section-a">
          {section.a.headingPath || section.a.title}
        </Anchor>{' '}
        ({titleA}) ↔{' '}
        <Anchor component={Link} to={section.b.readerPath} size="sm" data-testid="overlap-section-b">
          {section.b.headingPath || section.b.title}
        </Anchor>{' '}
        ({titleB})
      </Text>
      {section.samples.map((sample, index) => (
        <SimpleGrid key={index} cols={{ base: 1, sm: 2 }} spacing="md" mt="xs" data-testid="overlap-sample">
          <Passage passage={sample.a} label={titleA} />
          <Passage passage={sample.b} label={titleB} />
        </SimpleGrid>
      ))}
    </Paper>
  )
}

/** What two books share: the score, the shared topics, the pairs of sections with a sample passage from each book. */
export function OverlapView({ overlap }: { overlap: BookPairOverlap }) {
  const { a, b } = overlap
  return (
    <Stack gap="sm" data-testid="overlap-result" data-compared={overlap.compared}>
      <RunNotes notes={overlap.notes} />
      {overlap.compared && (
        <Text data-testid="overlap-score">
          {overlap.score ? `${percent(overlap.score)} overlap` : 'No overlap'}: {percent(overlap.sharedA)} of "{a.title}" and{' '}
          {percent(overlap.sharedB)} of "{b.title}" lie in sections that say much the same.
        </Text>
      )}
      {overlap.topics.length > 0 && (
        <Group gap={6} data-testid="overlap-topics">
          <Text size="sm" c="dimmed">
            Shared topics:
          </Text>
          {overlap.topics.map((topic) => (
            <Badge key={topic.topic} variant="outline" size="sm" data-testid="overlap-topic">
              {topic.topic} ({topic.sectionPairs})
            </Badge>
          ))}
        </Group>
      )}
      {overlap.sections.map((section, index) => (
        <Section key={index} section={section} titleA={a.title} titleB={b.title} />
      ))}
    </Stack>
  )
}
