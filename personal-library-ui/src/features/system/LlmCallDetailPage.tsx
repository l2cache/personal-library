import { Alert, Anchor, Badge, Center, Code, Collapse, Group, Loader, Stack, Table, Text, Title } from '@mantine/core'
import { useState } from 'react'
import { Link, useParams } from 'react-router'
import type { LlmCallDetail } from '../../api/client'
import { diffLines } from '../../shared/diff'
import { formatDuration, formatInstant } from '../../shared/format'
import { LargeText } from '../../shared/LargeText'
import { DecisionAnswers } from './DecisionAnswers'
import { ModelCell, StatusBadge } from './LlmCallList'
import { useLlmCall, usePromptRevision, usePromptRevisions } from './useLlmCalls'

function Json({ value, label }: { value: unknown; label: string }) {
  if (value == null) return null
  return <LargeText title={label} text={JSON.stringify(value, null, 2)} testId={`json-${label.toLowerCase()}`} />
}

function Row({ label, children }: { label: string; children: React.ReactNode }) {
  return (
    <Table.Tr>
      <Table.Th w={200}>{label}</Table.Th>
      <Table.Td>{children}</Table.Td>
    </Table.Tr>
  )
}

const DIFF_COLORS = { same: undefined, added: 'var(--mantine-color-green-light)', removed: 'var(--mantine-color-red-light)' }
const DIFF_SIGNS = { same: ' ', added: '+', removed: '-' }

/** The prompt text the call used, and how it differs from the revision that is in use now. */
function RevisionDiff({ promptId, usedBody, usedId }: { promptId: string; usedBody: string; usedId: string }) {
  const [compare, setCompare] = useState(false)
  const revisions = usePromptRevisions(promptId, compare)
  const current = revisions.data?.find((r) => r.active)
  return (
    <Stack gap={4}>
      <Anchor component="button" type="button" size="sm" onClick={() => setCompare((v) => !v)}>
        {compare ? 'Hide' : 'Compare'} with the current prompt file
      </Anchor>
      <Collapse expanded={compare}>
        {revisions.isPending && <Loader size="sm" />}
        {revisions.isError && <Alert color="red">The revisions could not be loaded.</Alert>}
        {revisions.isSuccess && !current && <Text size="sm">The prompt file is not in use any more.</Text>}
        {current && current.id === usedId && (
          <Text size="sm" data-testid="revision-diff">
            This is the revision in use now; the file has not changed since this call.
          </Text>
        )}
        {current && current.id !== usedId && (
          <Stack gap={2}>
            <Text size="xs" c="dimmed">
              Used revision (-) against current version {current.version} (+), activated {formatInstant(current.lastActivatedAt)}
            </Text>
            <Code block data-testid="revision-diff">
              {diffLines(usedBody, current.body).map((line, index) => (
                <div key={index} style={{ background: DIFF_COLORS[line.kind], whiteSpace: 'pre-wrap' }}>
                  {DIFF_SIGNS[line.kind]} {line.text}
                </div>
              ))}
            </Code>
          </Stack>
        )}
      </Collapse>
    </Stack>
  )
}

function PromptRevision({ call }: { call: LlmCallDetail }) {
  const [open, setOpen] = useState(false)
  const revision = usePromptRevision(call.promptRevisionId, open)
  if (!call.promptId) return <>-</>
  return (
    <Stack gap={4}>
      <Text>
        {call.promptId} <Badge variant="light">version {call.promptVersion}</Badge>
      </Text>
      {call.promptRevisionId && (
        <Anchor component="button" type="button" size="sm" onClick={() => setOpen((v) => !v)}>
          {open ? 'Hide' : 'Show'} the prompt revision that was used
        </Anchor>
      )}
      <Collapse expanded={open}>
        {revision.isPending && <Loader size="sm" />}
        {revision.isError && <Alert color="red">The revision could not be loaded.</Alert>}
        {revision.isSuccess && (
          <Stack gap={4}>
            <Text size="xs" c="dimmed">
              sha256 {revision.data.sha256}, first seen {formatInstant(revision.data.firstSeenAt)}
              {revision.data.active ? ', in use now' : ''}
            </Text>
            <Code block data-testid="prompt-revision-body">
              {revision.data.body}
            </Code>
            {call.promptRevisionId && (
              <RevisionDiff promptId={call.promptId} usedBody={revision.data.body} usedId={call.promptRevisionId} />
            )}
          </Stack>
        )}
      </Collapse>
    </Stack>
  )
}

/** One logged model call: request, response, tokens, trace, prompt revision and requested vs. effective model. */
export function LlmCallDetailPage() {
  const { id = '' } = useParams()
  const call = useLlmCall(id)

  if (call.isPending) {
    return (
      <Center mih={240}>
        <Loader />
      </Center>
    )
  }
  if (call.isError) {
    return <Alert color="red">This model call could not be loaded.</Alert>
  }
  const c = call.data
  return (
    <Stack>
      <Group justify="space-between">
        <Title order={2}>Model call</Title>
        <Anchor component={Link} to="/system/llm-calls">
          Back to model calls
        </Anchor>
      </Group>
      <Table data-testid="llm-call-summary">
        <Table.Tbody>
          <Row label="Status">
            <Group gap="xs">
              <StatusBadge status={c.status} />
              {c.error && <Text c="red">{c.error}</Text>}
            </Group>
          </Row>
          <Row label="Started">{formatInstant(c.startedAt)}</Row>
          <Row label="Purpose">{c.purpose}</Row>
          <Row label="Role and mode">
            {c.role} / {c.mode.toLowerCase()}
          </Row>
          <Row label="Model">
            <ModelCell call={c} />
          </Row>
          <Row label="Prompt">
            <PromptRevision call={c} />
          </Row>
          <Row label="Tokens">
            in {c.inputTokens ?? '-'} · out {c.outputTokens ?? '-'} · cache read {c.cacheReadTokens ?? '-'} · cache
            write {c.cacheWriteTokens ?? '-'} · reasoning {c.reasoningTokens ?? '-'}
          </Row>
          <Row label="Latency">{c.latencyMs == null ? '-' : formatDuration(c.latencyMs)}</Row>
          <Row label="Trace">
            <Anchor component={Link} to={`/system/llm-calls?trace=${c.traceId}`}>
              {c.traceId}
            </Anchor>
          </Row>
          {c.parentCallId && (
            <Row label="Parent call">
              <Anchor component={Link} to={`/system/llm-calls/${c.parentCallId}`}>
                {c.parentCallId}
              </Anchor>
            </Row>
          )}
          {c.modelBatchId && (
            <Row label="Batch">
              {c.modelBatchId} ({c.batchCustomId})
            </Row>
          )}
        </Table.Tbody>
      </Table>
      {c.mode === 'DECISION' && <DecisionAnswers call={c} />}
      <Json label="Parameters" value={c.parameters} />
      <Json label="Request" value={c.request} />
      {c.responseText != null && <LargeText title="Answer" text={c.responseText} testId="response-text" />}
      <Json label="Response" value={c.response} />
      <Json label="Result" value={c.result} />
    </Stack>
  )
}
