import { Alert, Stack, Tabs, Text, Title } from '@mantine/core'
import { useSearchParams } from 'react-router'
import type { DiscoveryOverview } from '../../api/client'
import { DiscoveryStartingPoint } from './DiscoveryStartingPoint'
import { AssessOverlap } from './AssessOverlap'
import { CompareApproaches } from './CompareApproaches'
import { TraceConnections } from './ConceptChapters'
import { RunNotes } from './RunNotes'
import { type DiscoveryMode, useDiscoveryOverview } from './useDiscovery'

const MODES: DiscoveryMode[] = ['subject', 'prerequisites', 'next']
const TABS = ['start', 'trace', 'compare', 'overlap'] as const

/**
 * `/discovery`: what discovery can use (the books ready for it) and the tabs "Find a starting point", "Trace connections",
 * "Compare approaches" and "Assess overlap" (`?tab=trace|compare|overlap`). `?mode=next&question=...` opens the first tab with that question asked (the link of a conversation).
 */
export function DiscoveryPage() {
  const [params, setParams] = useSearchParams()
  const tab = TABS.find((t) => t === params.get('tab')) ?? 'start'
  const mode = MODES.find((m) => m === params.get('mode'))
  const question = params.get('question')
  const overview = useDiscoveryOverview()
  const initial = mode && question ? { mode, text: question } : undefined

  return (
    <Stack p="md" maw={900} data-testid="discovery-page">
      <Title order={2}>Discovery</Title>
      <Coverage overview={overview.data} failed={overview.isError} />
      <Tabs
        value={tab}
        onChange={(value) => setParams(value && value !== 'start' ? { tab: value } : {}, { replace: true })}
        keepMounted={false}
      >
        <Tabs.List>
          <Tabs.Tab value="start" data-testid="tab-start">
            Find a starting point
          </Tabs.Tab>
          <Tabs.Tab value="trace" data-testid="tab-trace">
            Trace connections
          </Tabs.Tab>
          <Tabs.Tab value="compare" data-testid="tab-compare">
            Compare approaches
          </Tabs.Tab>
          <Tabs.Tab value="overlap" data-testid="tab-overlap">
            Assess overlap
          </Tabs.Tab>
        </Tabs.List>
        <Tabs.Panel value="start" pt="md">
          <DiscoveryStartingPoint key={initial ? `${initial.mode}:${initial.text}` : 'plain'} initial={initial} />
        </Tabs.Panel>
        <Tabs.Panel value="trace" pt="md">
          <TraceConnections />
        </Tabs.Panel>
        <Tabs.Panel value="compare" pt="md">
          <CompareApproaches />
        </Tabs.Panel>
        <Tabs.Panel value="overlap" pt="md">
          <AssessOverlap />
        </Tabs.Panel>
      </Tabs>
    </Stack>
  )
}

/** How many books discovery can use, and why the others are not used: shown before anything is asked. */
function Coverage({ overview, failed }: { overview: DiscoveryOverview | undefined; failed: boolean }) {
  if (failed) {
    return (
      <Alert color="red" data-testid="coverage-error">
        What discovery can use could not be loaded.
      </Alert>
    )
  }
  if (!overview) return null
  const { coverage } = overview
  return (
    <Stack gap={6} data-testid="discovery-coverage">
      <Text size="sm" data-testid="coverage-line">
        {coverage.readyBooks} of {coverage.libraryBooks} books are ready for discovery
        {coverage.readyBooks > 0
          ? `; they speak of ${overview.concepts} concepts, ${overview.sharedConcepts} of them in more than one book.`
          : '.'}
      </Text>
      <RunNotes notes={overview.notes} />
      {coverage.readyBooks > 0 && overview.sharedConcepts === 0 && (
        <Alert color="gray" variant="light" data-testid="coverage-sparse">
          <Text size="sm">
            The ready books share no concept, so the links between books are few: "Find a starting point" still searches
            the passages of each book, and "Trace connections" shows where one book speaks of a concept.
          </Text>
        </Alert>
      )}
    </Stack>
  )
}
