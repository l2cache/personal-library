import { Alert, Anchor, Badge, Button, Center, Group, Loader, Select, Stack, Table, Text, TextInput, Title } from '@mantine/core'
import { useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import type { LlmCallFilter, LlmCallSummary } from '../../api/client'
import { formatDuration, formatInstant } from '../../shared/format'
import { PAGE_SIZE, useLlmCalls } from './useLlmCalls'

const FILTER_KEYS = ['purpose', 'prompt', 'vendor', 'status', 'trace'] as const

export function StatusBadge({ status }: { status: string }) {
  return <Badge color={status === 'SUCCEEDED' ? 'green' : 'red'}>{status.toLowerCase()}</Badge>
}

/** "anthropic / claude-opus-5-5", with a badge when another vendor answered than the one requested. */
export function ModelCell({ call }: { call: Pick<LlmCallSummary, 'vendor' | 'model' | 'vendorRequested' | 'modelRequested' | 'substituted'> }) {
  return (
    <Stack gap={2}>
      <Text size="sm">
        {call.vendor} / {call.model}
      </Text>
      {call.substituted && (
        <Group gap={4}>
          <Badge color="yellow" variant="light">
            substituted
          </Badge>
          <Text size="xs" c="dimmed">
            requested {call.vendorRequested} / {call.modelRequested}
          </Text>
        </Group>
      )}
    </Stack>
  )
}

/** The call log: newest first, filterable by purpose, prompt, vendor, status and trace. Filters live in the URL. */
export function LlmCallList() {
  const [params, setParams] = useSearchParams()
  const filter: LlmCallFilter = {}
  for (const key of FILTER_KEYS) {
    const value = params.get(key)
    if (value) filter[key] = value
  }
  const [offset, setOffset] = useState(0)
  const calls = useLlmCalls(filter, offset)

  function setFilter(key: (typeof FILTER_KEYS)[number], value: string | null) {
    const next = new URLSearchParams(params)
    if (value) next.set(key, value)
    else next.delete(key)
    setParams(next)
    setOffset(0)
  }

  return (
    <Stack>
      <Title order={2}>Model calls</Title>
      <Group align="flex-end">
        <TextInput
          label="Purpose"
          value={filter.purpose ?? ''}
          onChange={(e) => setFilter('purpose', e.currentTarget.value)}
        />
        <TextInput
          label="Prompt"
          value={filter.prompt ?? ''}
          onChange={(e) => setFilter('prompt', e.currentTarget.value)}
        />
        <TextInput
          label="Vendor"
          value={filter.vendor ?? ''}
          onChange={(e) => setFilter('vendor', e.currentTarget.value)}
        />
        <Select
          label="Status"
          data={[
            { value: 'SUCCEEDED', label: 'Succeeded' },
            { value: 'ERROR', label: 'Error' },
          ]}
          value={filter.status ?? null}
          onChange={(value) => setFilter('status', value)}
          clearable
        />
        {filter.trace && (
          <Button variant="light" onClick={() => setFilter('trace', null)}>
            Clear trace filter
          </Button>
        )}
      </Group>

      {calls.isPending && (
        <Center mih={200}>
          <Loader />
        </Center>
      )}
      {calls.isError && <Alert color="red">The model calls could not be loaded.</Alert>}
      {calls.isSuccess && calls.data.items.length === 0 && <Text c="dimmed">No model calls match.</Text>}
      {calls.isSuccess && calls.data.items.length > 0 && (
        <>
          <Table data-testid="llm-call-list">
            <Table.Thead>
              <Table.Tr>
                <Table.Th>When</Table.Th>
                <Table.Th>Purpose</Table.Th>
                <Table.Th>Prompt</Table.Th>
                <Table.Th>Model</Table.Th>
                <Table.Th>Mode</Table.Th>
                <Table.Th>Tokens in / out</Table.Th>
                <Table.Th>Time</Table.Th>
                <Table.Th>Status</Table.Th>
              </Table.Tr>
            </Table.Thead>
            <Table.Tbody>
              {calls.data.items.map((call) => (
                <Table.Tr key={call.id}>
                  <Table.Td>
                    <Anchor component={Link} to={`/system/llm-calls/${call.id}`}>
                      {formatInstant(call.startedAt)}
                    </Anchor>
                  </Table.Td>
                  <Table.Td>{call.purpose}</Table.Td>
                  <Table.Td>{call.promptId ? `${call.promptId} v${call.promptVersion}` : '-'}</Table.Td>
                  <Table.Td>
                    <ModelCell call={call} />
                  </Table.Td>
                  <Table.Td>{call.mode.toLowerCase()}</Table.Td>
                  <Table.Td>
                    {call.inputTokens ?? '-'} / {call.outputTokens ?? '-'}
                  </Table.Td>
                  <Table.Td>{call.latencyMs == null ? '-' : formatDuration(call.latencyMs)}</Table.Td>
                  <Table.Td>
                    <StatusBadge status={call.status} />
                  </Table.Td>
                </Table.Tr>
              ))}
            </Table.Tbody>
          </Table>
          <Group justify="space-between">
            <Text size="sm" c="dimmed">
              {offset + 1}-{offset + calls.data.items.length} of {calls.data.total}
            </Text>
            <Group>
              <Button variant="default" disabled={offset === 0} onClick={() => setOffset(Math.max(0, offset - PAGE_SIZE))}>
                Newer
              </Button>
              <Button
                variant="default"
                disabled={offset + PAGE_SIZE >= calls.data.total}
                onClick={() => setOffset(offset + PAGE_SIZE)}
              >
                Older
              </Button>
            </Group>
          </Group>
        </>
      )}
    </Stack>
  )
}
