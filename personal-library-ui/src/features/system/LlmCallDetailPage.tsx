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
  return <LargeText title={label} text={JSON.stringify(value, null, 2)} testId={`json-${label.toLowerCase().replaceAll(' ', '-')}`} />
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

type Dict = Record<string, unknown>
const isDict = (v: unknown): v is Dict => typeof v === 'object' && v !== null && !Array.isArray(v)

/** The logical request, and the JSON bodies the vendor was sent (media replaced by descriptors) when logged. */
function RequestSection({ request }: { request: unknown }) {
  if (!isDict(request) || request.vendorRequests == null) return <Json label="Request" value={request} />
  const { vendorRequests, ...logical } = request
  return (
    <>
      <Json label="Request" value={logical} />
      <Json label="Vendor request" value={vendorRequests} />
    </>
  )
}

/** The vendor's HTTP answers as received (a stream as its event text) and the mapped view beside them. */
function ResponseSection({ response }: { response: unknown }) {
  if (!isDict(response) || !Array.isArray(response.exchanges)) return <Json label="Response" value={response} />
  return (
    <>
      {response.exchanges.map((exchange, index) => {
        const e = isDict(exchange) ? exchange : {}
        const { body, ...meta } = e
        const label = `Vendor response ${index + 1}`
        return (
          <Stack key={index} gap="xs">
            <Json label={`${label} status`} value={meta} />
            {typeof body === 'string' ? (
              <LargeText title={`${label} body`} text={body} testId={`json-vendor-response-${index + 1}-body`} />
            ) : (
              <Json label={`${label} body`} value={body} />
            )}
          </Stack>
        )
      })}
      <Json label="Mapped response" value={response.mapped} />
    </>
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
      <RequestSection request={c.request} />
      {c.responseText != null && <LargeText title="Answer" text={c.responseText} testId="response-text" />}
      <ResponseSection response={c.response} />
      <Json label="Result" value={c.result} />
    </Stack>
  )
}
