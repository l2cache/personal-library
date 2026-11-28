import { Alert, Anchor, Badge, Button, Center, Group, Loader, Select, Stack, Table, Text, TextInput, Title } from '@mantine/core'
import { useEffect, useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import type { LlmCallFilter, LlmCallSummary } from '../../api/client'
import { formatDuration, formatInstant } from '../../shared/format'
import { useDebouncedValue } from '../../shared/useDebouncedValue'
import { useLlmCalls } from './useLlmCalls'

const TEXT_FILTERS = [
  { key: 'purpose', label: 'Purpose' },
  { key: 'prompt', label: 'Prompt' },
  { key: 'role', label: 'Role' },
  { key: 'vendor', label: 'Vendor' },
  { key: 'model', label: 'Model' },
  { key: 'trace', label: 'Trace' },
  { key: 'book', label: 'Book' },
  { key: 'conversation', label: 'Conversation' },
] as const

type FilterKey = (typeof TEXT_FILTERS)[number]['key'] | 'status' | 'from' | 'to'
const FILTER_KEYS: FilterKey[] = [...TEXT_FILTERS.map((f) => f.key), 'status', 'from', 'to']

type Inputs = Record<FilterKey, string>

function inputsFrom(params: URLSearchParams): Inputs {
  return Object.fromEntries(FILTER_KEYS.map((key) => [key, params.get(key) ?? ''])) as Inputs
}

/** `datetime-local` text to the ISO instant the service expects; invalid text is not sent. */
function toInstant(local: string): string | undefined {
  const date = new Date(local)
  return Number.isNaN(date.getTime()) ? undefined : date.toISOString()
}

function filterOf(inputs: Inputs): LlmCallFilter {
  const filter: LlmCallFilter = {}
  for (const key of FILTER_KEYS) {
    const value = inputs[key]
    if (!value) continue
    if (key === 'from' || key === 'to') {
      const instant = toInstant(value)
      if (instant) filter[key] = instant
    } else {
      filter[key] = value
    }
  }
  return filter
}

export function StatusBadge({ status }: { status: string }) {
  const color = status === 'SUCCEEDED' ? 'green' : status === 'CANCELLED' ? 'yellow' : 'red'
  return <Badge color={color}>{status.toLowerCase()}</Badge>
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

/**
 * The call log, newest first. Every service filter is an input; typing is debounced and the filters and the page
 * position (an opaque keyset cursor) live in the URL, so a view can be shared and the back button works.
 */
export function LlmCallList() {
  const [params, setParams] = useSearchParams()
  const [inputs, setInputs] = useState<Inputs>(() => inputsFrom(params))
  const debounced = useDebouncedValue(inputs, 300)
  const cursor = params.get('cursor')
  const calls = useLlmCalls(filterOf(inputsFrom(params)), cursor)

  // The debounced inputs become the filters in the address; changing a filter returns to the newest page.
  useEffect(() => {
    const current = inputsFrom(params)
    if (FILTER_KEYS.every((key) => current[key] === debounced[key])) return
    const next = new URLSearchParams()
    for (const key of FILTER_KEYS) {
      if (debounced[key]) next.set(key, debounced[key])
    }
    setParams(next, { replace: true })
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [debounced])

  function set(key: FilterKey, value: string) {
    setInputs((previous) => ({ ...previous, [key]: value }))
  }

  function goTo(nextCursor: string | null) {
    const next = new URLSearchParams(params)
    if (nextCursor) next.set('cursor', nextCursor)
    else next.delete('cursor')
    setParams(next)
  }

  return (
    <Stack>
      <Title order={2}>Model calls</Title>
      <Group align="flex-end">
        {TEXT_FILTERS.map(({ key, label }) => (
          <TextInput key={key} label={label} value={inputs[key]} onChange={(e) => set(key, e.currentTarget.value)} />
        ))}
        <Select
          label="Status"
          data={[
            { value: 'SUCCEEDED', label: 'Succeeded' },
            { value: 'ERROR', label: 'Error' },
            { value: 'CANCELLED', label: 'Cancelled' },
          ]}
          value={inputs.status || null}
          onChange={(value) => set('status', value ?? '')}
          clearable
        />
        <TextInput
          label="From"
          type="datetime-local"
          value={inputs.from}
          onChange={(e) => set('from', e.currentTarget.value)}
        />
        <TextInput label="To" type="datetime-local" value={inputs.to} onChange={(e) => set('to', e.currentTarget.value)} />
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
            <Button variant="default" disabled={!cursor} onClick={() => goTo(null)}>
              Newest
            </Button>
            <Button variant="default" disabled={!calls.data.nextCursor} onClick={() => goTo(calls.data.nextCursor ?? null)}>
              Older
            </Button>
          </Group>
        </>
      )}
    </Stack>
  )
}
