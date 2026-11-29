import { Alert, Badge, Card, Group, Loader, Paper, Stack, Text } from '@mantine/core'
import type {
  AnswerReport,
  Citation,
  MessageSnapshot,
  MessageView,
  PassageView,
  SearchQuery,
  UnsupportedClaim,
} from '../../api/client'
import { AnswerBody } from './AnswerBody'
import { ReportAlerts, ReportDetails, SearchLine } from './ReportInfo'
import { PHASE_TEXT, type AnswerPhase, type StreamedAnswer } from './StreamedAnswer'

/** What the card shows of an answer, whether it is stored or still arriving. */
export interface AnswerView {
  content: string
  state: 'streaming' | 'complete' | 'failed' | 'cancelled'
  phase: string | null
  citations: Citation[]
  passages: PassageView[]
  unsupportedClaims: UnsupportedClaim[]
  report: AnswerReport | null
  snapshot: MessageSnapshot | null
  /** The query the passages were searched with (from the snapshot, or from the stream while the answer is written). */
  search: SearchQuery | null
  error: { code: string; message: string } | null
}

export function viewOfMessage({ message, citations, passages }: MessageView): AnswerView {
  return {
    content: message.content,
    state: { STREAMING: 'streaming', COMPLETE: 'complete', FAILED: 'failed', CANCELLED: 'cancelled' }[message.status] as AnswerView['state'],
    phase: null,
    citations,
    passages,
    unsupportedClaims: message.unsupportedClaims,
    report: message.report ?? null,
    snapshot: message.snapshot ?? null,
    search: message.snapshot?.search ?? null,
    error: message.errorCode ? { code: message.errorCode, message: message.errorMessage ?? '' } : null,
  }
}

export function viewOfStream(answer: StreamedAnswer): AnswerView {
  return { ...answer, content: answer.text, snapshot: null }
}

export function QuestionBubble({ text, intent }: { text: string; intent?: string | null }) {
  return (
    <Group justify="flex-end" data-testid="question">
      <Paper bg="var(--mantine-primary-color-light)" p="sm" radius="md" maw="80%">
        <Text style={{ whiteSpace: 'pre-wrap' }}>{text}</Text>
        {intent === 'EXPLAIN' && (
          <Text size="xs" c="dimmed">
            Explain
          </Text>
        )}
      </Paper>
    </Group>
  )
}

/** One answer: the text with its citation chips, what is happening, what went wrong, and what the check found. */
export function AnswerCard({ view }: { view: AnswerView }) {
  const streaming = view.state === 'streaming'
  const phase = view.phase && view.phase in PHASE_TEXT ? PHASE_TEXT[view.phase as AnswerPhase] : view.phase
  return (
    <Card withBorder padding="md" data-testid="answer" data-state={view.state}>
      <Stack gap="xs">
        {streaming && (
          <Group gap="xs" data-testid="answer-phase">
            <Loader size="xs" />
            <Text size="sm" c="dimmed">
              {phase ?? 'Starting'}
              …
            </Text>
          </Group>
        )}
        {view.content ? (
          <AnswerBody
            content={view.content}
            citations={view.citations}
            passages={view.passages}
            provisional={streaming}
            unsourced={view.report?.unsourced ?? []}
          />
        ) : (
          !streaming && (
            <Text c="dimmed" data-testid="answer-empty">
              No text was written.
            </Text>
          )
        )}
        {view.state === 'failed' && (
          <Alert color="red" title="The answer failed" data-testid="answer-failed">
            <Text size="sm">
              <Badge color="red" variant="light" tt="none" mr={6}>
                {view.error?.code ?? 'UNKNOWN'}
              </Badge>
              {view.error?.message}
            </Text>
            {view.content && (
              <Text size="xs" c="dimmed">
                The text above is what was written before the failure.
              </Text>
            )}
          </Alert>
        )}
        {view.state === 'cancelled' && (
          <Alert color="gray" title="Stopped" data-testid="answer-cancelled">
            The answer was stopped{view.content ? '; the text above is what had been written.' : ' before any text was written.'}
          </Alert>
        )}
        {view.unsupportedClaims.length > 0 && (
          <Alert color="orange" title="Claims the check could not support" data-testid="unsupported-claims">
            <Stack gap={4}>
              {view.unsupportedClaims.map((claim, i) => (
                <Text size="sm" key={i} data-testid="unsupported-claim">
                  <Badge color="orange" variant="filled" tt="none" mr={6}>
                    unsupported
                  </Badge>
                  {claim.sentence}
                  {claim.labels.length > 0 && <Text span c="dimmed">{` (${claim.labels.join(', ')})`}</Text>}
                </Text>
              ))}
            </Stack>
          </Alert>
        )}
        <SearchLine search={view.search} />
        <ReportAlerts report={view.report} />
        {!streaming && <ReportDetails report={view.report} snapshot={view.snapshot} />}
      </Stack>
    </Card>
  )
}
