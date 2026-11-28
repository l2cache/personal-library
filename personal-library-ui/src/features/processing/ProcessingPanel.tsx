import { Alert, Badge, Button, Group, Loader, Stack, Table, Text, Title } from '@mantine/core'
import { batchText, duration, isDegraded, stageLabel, statusColor, statusText } from './stages'
import { useProcessing, useRetryProcessing, useSwitchIndexingMode } from './useProcessing'

/** The stage list of one book: status, what each finished stage found, timings and errors. Updates while running. */
export function ProcessingPanel({ bookId }: { bookId: string }) {
  const query = useProcessing(bookId)
  const retry = useRetryProcessing(bookId)
  const switchMode = useSwitchIndexingMode(bookId)

  if (query.isPending) {
    return <Loader size="sm" />
  }
  if (query.isError) {
    return (
      <Alert color="red" title="Processing state unavailable" data-testid="processing-error">
        {query.error.message}
      </Alert>
    )
  }
  const { indexingStatus, indexingMode, stages } = query.data
  const finished = indexingStatus === 'READY' || indexingStatus === 'NO_TEXT_LAYER'
  const failed = stages.some((s) => s.status === 'FAILED')
  const undecided = stages.find((s) => s.status === 'BATCH_INCOMPLETE')
  const degraded = stages.some(isDegraded)
  const done = stages.filter((s) => s.status === 'DONE' || s.status === 'SKIPPED').length
  return (
    <Stack gap="xs" data-testid="processing-panel">
      <Group justify="space-between">
        <Title order={4}>Processing</Title>
        <Text size="sm" c="dimmed" data-testid="processing-progress">
          {stages.length === 0 ? 'Not started' : `${done} of ${stages.length} stages finished`}
        </Text>
      </Group>
      <Group gap="xs" data-testid="indexing-mode">
        <Text size="sm">
          Indexing:{' '}
          <Text span fw={600} data-testid="indexing-mode-value">
            {indexingMode === 'BATCH' ? 'batch' : 'synchronous'}
          </Text>
        </Text>
        {!finished && undecided == null && (
          <Button
            size="compact-xs"
            variant="default"
            data-testid="switch-indexing-mode"
            loading={switchMode.isPending}
            onClick={() => switchMode.mutate(indexingMode === 'BATCH' ? 'SYNC' : 'BATCH')}
          >
            {indexingMode === 'BATCH' ? 'Switch to synchronous indexing' : 'Switch to batch indexing'}
          </Button>
        )}
        {switchMode.isError && (
          <Text size="sm" c="red">
            {switchMode.error.message}
          </Text>
        )}
      </Group>
      {undecided != null && (
        <Stack gap="xs" data-testid="batch-decision">
          <Text size="sm" c="orange" data-testid="batch-decision-text">
            {undecided.summary}
          </Text>
          <Text size="xs" c="dimmed">
            Nothing was sent online and everything the vendor already answered is kept. Choose how to go on.
          </Text>
          <Group gap="xs">
            <Button
              size="xs"
              variant="default"
              data-testid="batch-try-again"
              loading={retry.isPending}
              onClick={() => retry.mutate()}
            >
              Try the batch again
            </Button>
            <Button
              size="xs"
              color="orange"
              variant="light"
              data-testid="batch-finish-sync"
              loading={switchMode.isPending}
              onClick={() => switchMode.mutate('SYNC')}
            >
              Finish with synchronous indexing (full price)
            </Button>
          </Group>
        </Stack>
      )}
      {indexingMode === 'BATCH' && !finished && undecided == null && (
        <Text size="xs" c="dimmed">
          Batch indexing is cheaper and can take up to a day. The book can be read and downloaded meanwhile; chat and
          discovery become available when the vendor has answered. Switching to synchronous indexing finishes the rest
          now, reusing every answer already received.
        </Text>
      )}
      {indexingStatus === 'NO_TEXT_LAYER' && (
        <Alert color="orange" title="This PDF has no text layer" data-testid="no-text-layer">
          The pages are images (a scan), so there is no text to extract. The book can be read but not searched.
        </Alert>
      )}
      {stages.length > 0 && (
        <Table withRowBorders={false} verticalSpacing={4}>
          <Table.Tbody>
            {stages.map((stage) => (
              <Table.Tr key={stage.stage} data-testid={`stage-${stage.stage}`}>
                <Table.Td w={220}>
                  {stageLabel(stage.stage)}
                  {stage.enrichment && (
                    <Text size="xs" c="dimmed" data-testid="stage-enrichment">
                      does not hold up questions
                    </Text>
                  )}
                </Table.Td>
                <Table.Td w={160}>
                  <Group gap={6} wrap="nowrap">
                    {stage.status === 'RUNNING' && <Loader size={12} />}
                    <Badge color={statusColor(stage)} variant="light" data-testid="stage-status">
                      {statusText(stage)}
                    </Badge>
                  </Group>
                </Table.Td>
                <Table.Td>
                  {stage.stage === 'CLASSIFY' && indexingMode === 'BATCH' && (
                    <Text size="xs" c="dimmed" data-testid="stage-classify-online">
                      Tag and category decisions run online (about 4 small calls), even for a batch book.
                    </Text>
                  )}
                  {stage.waitingForOwner && (
                    <Text size="xs" c="orange" data-testid="stage-waiting-owner">
                      Waiting for your decision on the batch indexing above; nothing is sent to the vendor until then.
                    </Text>
                  )}
                  <Text size="sm" data-testid="stage-detail">
                    {stage.error && stage.status !== 'DONE' ? stage.error : (stage.summary ?? '')}
                  </Text>
                  {stage.batch != null && stage.status === 'AWAITING_BATCH' && (
                    <Text size="xs" c="blue" data-testid="stage-batch">
                      {batchText(stage)}
                    </Text>
                  )}
                  {stage.batch?.detail != null && (
                    <Text size="xs" c="orange" data-testid="stage-batch-detail">
                      {stage.batch.detail}
                    </Text>
                  )}
                  {stage.degradedReason != null && (
                    <Text size="xs" c="orange" data-testid="stage-degraded">
                      Fallback result: {stage.degradedReason}
                    </Text>
                  )}
                </Table.Td>
                <Table.Td w={90}>
                  <Text size="xs" c="dimmed">
                    {duration(stage)}
                  </Text>
                </Table.Td>
              </Table.Tr>
            ))}
          </Table.Tbody>
        </Table>
      )}
      {(failed || degraded) && (
        <Group>
          <Button size="xs" variant="default" onClick={() => retry.mutate()} loading={retry.isPending}>
            {failed ? 'Retry failed stages' : 'Retry degraded stages'}
          </Button>
          {retry.isError && (
            <Text size="sm" c="red">
              {retry.error.message}
            </Text>
          )}
        </Group>
      )}
    </Stack>
  )
}
