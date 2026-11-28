import { Alert, Badge, Button, Group, Loader, Stack, Table, Text, Title } from '@mantine/core'
import { duration, isDegraded, stageLabel, statusColor, statusText } from './stages'
import { useProcessing, useRetryProcessing } from './useProcessing'

/** The stage list of one book: status, what each finished stage found, timings and errors. Updates while running. */
export function ProcessingPanel({ bookId }: { bookId: string }) {
  const query = useProcessing(bookId)
  const retry = useRetryProcessing(bookId)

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
  const { indexingStatus, stages } = query.data
  const failed = stages.some((s) => s.status === 'FAILED')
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
                <Table.Td w={220}>{stageLabel(stage.stage)}</Table.Td>
                <Table.Td w={160}>
                  <Group gap={6} wrap="nowrap">
                    {stage.status === 'RUNNING' && <Loader size={12} />}
                    <Badge color={statusColor(stage)} variant="light" data-testid="stage-status">
                      {statusText(stage)}
                    </Badge>
                  </Group>
                </Table.Td>
                <Table.Td>
                  <Text size="sm" data-testid="stage-detail">
                    {stage.error && stage.status !== 'DONE' ? stage.error : (stage.summary ?? '')}
                  </Text>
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
