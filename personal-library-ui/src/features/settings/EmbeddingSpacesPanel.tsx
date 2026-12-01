import { Alert, Anchor, Badge, Button, Center, Group, Loader, Progress, Stack, Table, Text, Title } from '@mantine/core'
import { Link } from 'react-router'
import { ApiProblem, type EmbeddingBackfill, type EmbeddingSpace } from '../../api/client'
import { useActivateSpace, useCancelSwitch, useEmbeddingSpaces } from './useEmbeddingSpaces'

const STATUS_COLOR: Record<string, string> = { ACTIVE: 'green', BACKFILLING: 'yellow', INACTIVE: 'gray', AVAILABLE: 'blue' }

function percent(done: number, total: number) {
  return total === 0 ? 100 : Math.round((100 * done) / total)
}

function Backfill({ backfill }: { backfill: EmbeddingBackfill }) {
  return (
    <Stack gap={4} data-testid="backfill-progress">
      <Progress value={percent(backfill.booksReady, backfill.booksTotal)} aria-label="Books embedded in the new space" />
      <Text size="sm">
        {backfill.booksReady} of {backfill.booksTotal} books ready, {backfill.chunksEmbedded.toLocaleString('en')} of{' '}
        {backfill.chunksTotal.toLocaleString('en')} chunk vectors in the library. Questions are still answered from the
        active space.
      </Text>
      {backfill.parts.map((part) => (
        <Text size="sm" key={part.name}>
          {part.name}: {part.done} of {part.total} embedded
        </Text>
      ))}
      <Text size="sm" data-testid="backfill-cost">
        Cost so far: {backfill.tokensSpent.toLocaleString('en')} tokens sent to the vendor; about{' '}
        {backfill.tokensToEmbed.toLocaleString('en')} tokens still to embed.
      </Text>
      {backfill.booksFailed > 0 && (
        <Alert color="orange" data-testid="backfill-failed">
          {backfill.booksFailed} book{backfill.booksFailed === 1 ? '' : 's'} failed to embed; the switch waits for them.
          Retry them from their book page:{' '}
          {backfill.failedBookIds.map((id, index) => (
            <span key={id}>
              {index > 0 && ', '}
              <Anchor component={Link} to={`/books/${id}`}>
                {id.slice(0, 8)}
              </Anchor>
            </span>
          ))}
        </Alert>
      )}
      {backfill.problem != null && (
        <Alert color="red" data-testid="backfill-problem">
          {backfill.problem}
        </Alert>
      )}
    </Stack>
  )
}

function Row({
  space,
  anyBackfilling,
  onActivate,
  onCancel,
  busy,
}: {
  space: EmbeddingSpace
  anyBackfilling: boolean
  onActivate: () => void
  onCancel: () => void
  busy: boolean
}) {
  return (
    <Table.Tr data-testid={`space-${space.key}`}>
      <Table.Td>
        <Text>{space.key}</Text>
        <Text size="xs" c="dimmed">
          {space.dimensions} dimensions
        </Text>
        {space.backfill && <Backfill backfill={space.backfill} />}
      </Table.Td>
      <Table.Td>
        <Badge color={STATUS_COLOR[space.status] ?? 'gray'} data-testid={`space-status-${space.key}`}>{space.status.toLowerCase()}</Badge>
      </Table.Td>
      <Table.Td>
        {space.booksReady} of {space.booksTotal} books ready for questions
      </Table.Td>
      <Table.Td>
        {space.status === 'BACKFILLING' && (
          <Button size="xs" variant="light" color="red" loading={busy} onClick={onCancel} data-testid="cancel-switch">
            Cancel the switch
          </Button>
        )}
        {(space.status === 'INACTIVE' || space.status === 'AVAILABLE') && (
          <Stack gap={2}>
            <Button
              size="xs"
              variant="light"
              disabled={!space.callable}
              loading={busy}
              onClick={onActivate}
              data-testid={`activate-${space.key}`}
            >
              {space.status === 'INACTIVE' ? 'Switch back to this space' : 'Switch to this space'}
            </Button>
            {anyBackfilling && space.callable && (
              <Text size="xs" c="dimmed">
                replaces the switch under way
              </Text>
            )}
            {!space.callable && (
              <Text size="xs" c="dimmed" data-testid={`unavailable-${space.key}`}>
                {space.unavailableReason}
              </Text>
            )}
          </Stack>
        )}
      </Table.Td>
    </Table.Tr>
  )
}

/** The embedding spaces: which one answers questions, the others that keep their vectors, and a switch with its progress and cost. */
export function EmbeddingSpacesPanel() {
  const spaces = useEmbeddingSpaces()
  const activate = useActivateSpace()
  const cancel = useCancelSwitch()

  if (spaces.isPending) {
    return (
      <Center mih={120}>
        <Loader />
      </Center>
    )
  }
  if (spaces.isError) {
    return <Alert color="red">The embedding spaces could not be loaded.</Alert>
  }
  const data = spaces.data
  const failure = activate.error ?? cancel.error
  return (
    <Stack>
      <Title order={3}>Embedding spaces</Title>
      <Text size="sm" c="dimmed" data-testid="spaces-cost-note">
        {data.costNote}
      </Text>
      {data.fellBackFrom != null && (
        <Alert color="orange" title="The embedding space fell back" data-testid="spaces-fallback">
          {data.fellBackFrom} cannot be called (its API key is missing), so {data.activeKey} was made the active space
          and the books are embedded there with that vendor's key. Restore the key, then switch back to{' '}
          {data.fellBackFrom} below.
        </Alert>
      )}
      {data.problem != null && (
        <Alert color="red" data-testid="spaces-problem">
          No embedding model can be called: {data.problem}
        </Alert>
      )}
      {failure && (
        <Alert color="red" data-testid="spaces-error">
          {failure instanceof ApiProblem ? failure.message : 'The change could not be made.'}
        </Alert>
      )}
      <Table data-testid="spaces-table">
        <Table.Tbody>
          {data.spaces.map((space) => (
            <Row
              key={space.key}
              space={space}
              anyBackfilling={data.backfillingKey != null}
              busy={activate.isPending || cancel.isPending}
              onActivate={() => activate.mutate({ vendor: space.vendor, model: space.model })}
              onCancel={() => cancel.mutate()}
            />
          ))}
        </Table.Tbody>
      </Table>
      <Group>
        <Text size="sm">Active space: {data.activeKey ?? 'none'}</Text>
      </Group>
    </Stack>
  )
}
