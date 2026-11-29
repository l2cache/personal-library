import { Alert, Badge, Card, Group, Loader, Paper, Stack, Text } from '@mantine/core'
import type {
  AnswerReport,
  Citation,
  Comparison,
  Intent,
  IntentInputs,
  MessageSnapshot,
  MessageView,
  PassageView,
  Routing,
  SearchQuery,
  UnsupportedClaim,
} from '../../api/client'
import { AnswerBody } from './AnswerBody'
import { ComparisonView } from './ComparisonView'
import { ReportAlerts, ReportDetails, SearchLine } from './ReportInfo'
import { intentLabel } from './intents'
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
  /** What the answer was made for: the intent, who chose it (USER or ROUTED), the inputs and how it was routed. */
  intent: Intent | null
  intentSource: string | null
  intentInputs: IntentInputs | null
  routing: Routing | null
  /** What a research answer did with its tools (from the snapshot). */
  research: MessageSnapshot['research'] | null
  /** The structured result of a comparison; the text of the answer is its rendering. */
  comparison: Comparison | null
  /** Set when a comparison is stored for the answer but could not be read: the text is all there is. */
  comparisonProblem: string | null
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
    intent: message.intent ?? message.snapshot?.intent ?? null,
    intentSource: message.intentSource ?? message.snapshot?.intentSource ?? null,
    intentInputs: message.intentInputs ?? message.snapshot?.intentInputs ?? null,
    routing: message.snapshot?.routing ?? null,
    research: message.snapshot?.research ?? null,
    comparison: message.comparison ?? null,
    comparisonProblem: message.comparisonProblem ?? null,
  }
}

export function viewOfStream(answer: StreamedAnswer): AnswerView {
  return { ...answer, content: answer.text, snapshot: null, intent: null, intentSource: null, intentInputs: null, routing: null, research: null, comparison: null, comparisonProblem: null }
}

export function QuestionBubble({
  text,
  intent,
  source,
}: {
  text: string
  intent?: string | null
  source?: string | null
}) {
  return (
    <Group justify="flex-end" data-testid="question">
      <Paper bg="var(--mantine-primary-color-light)" p="sm" radius="md" maw="80%">
        <Text style={{ whiteSpace: 'pre-wrap' }}>{text}</Text>
        {intent && intent !== 'ANSWER' && intent !== 'AUTO' && (
          <Text size="xs" c="dimmed" data-testid="question-intent">
            {intentLabel(intent)}
            {source === 'ROUTED' ? ' (chosen from your question)' : ''}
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
        <IntentLine view={view} />
        {view.comparisonProblem && !streaming && (
          <Alert color="yellow" data-testid="comparison-unreadable">
            The structured comparison stored with this answer could not be read, so only its text is shown.
          </Alert>
        )}
        {view.comparison && !streaming ? (
          <ComparisonView comparison={view.comparison} citations={view.citations} />
        ) : view.content ? (
          <AnswerBody
            content={view.content}
            citations={view.citations}
            passages={view.passages}
            provisional={streaming}
            allowApplication={view.intent === 'APPLY'}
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

/**
 * What the answer was made for. A routed intent says so, with how sure the choice was; a choice that was not sure enough
 * (or could not be made) says that the question was answered directly instead.
 */
function IntentLine({ view }: { view: AnswerView }) {
  if (view.state === 'streaming' || !view.intent) return null
  const routing = view.routing
  const percent = routing?.probability != null ? ` (${Math.round(routing.probability * 100)}%)` : ''
  return (
    <Group gap="xs" data-testid="answer-intent">
      <Badge variant="light" tt="none" data-testid="intent-badge">
        {intentLabel(view.intent)}
      </Badge>
      {view.intentSource === 'ROUTED' && (
        <Text size="xs" c="dimmed" data-testid="intent-routed">
          {routing && !routing.accepted
            ? routing.chosen
              ? `Chosen from your question: ${intentLabel(routing.chosen)}${percent} was not certain enough, so it was answered directly.`
              : 'The kind of request could not be chosen, so the question was answered directly.'
            : `Chosen from your question${percent}.`}
        </Text>
      )}
      {view.research?.stoppedAtLimit && (
        <Text size="xs" c="orange" data-testid="research-limit">
          Research stopped at its limit ({view.research.toolCalls} of {view.research.callBudget} tool calls
          {view.research.refused > 0 ? `, ${view.research.refused} refused` : ''}); the answer may rest on less than was
          available.
        </Text>
      )}
      {view.intentInputs?.problem && (
        <Text size="xs" c="dimmed" lineClamp={1} title={view.intentInputs.problem} data-testid="intent-problem">
          Problem: {view.intentInputs.problem}
        </Text>
      )}
      {view.intentInputs?.language && (
        <Text size="xs" c="dimmed" data-testid="intent-language">
          In {view.intentInputs.language}
        </Text>
      )}
    </Group>
  )
}
