import { useState } from 'react'
import { Alert, Anchor, Badge, Button, Center, Group, Loader, Modal, Progress, Stack, Table, Text, Title } from '@mantine/core'
import { Link } from 'react-router'
import { ApiProblem, type EmbeddingBackfill, type EmbeddingSpace } from '../../api/client'
import { useActivateSpace, useCancelSwitch, useDeleteSpace, useEmbeddingSpaces } from './useEmbeddingSpaces'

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

function megabytes(bytes: number) {
  return bytes < 1_000_000 ? `${Math.max(1, Math.round(bytes / 1000))} KB` : `${(bytes / 1_000_000).toFixed(1)} MB`
}

function vectorCount(space: EmbeddingSpace) {
  const h = space.holdings
  return h == null ? 0 : h.chunkVectors + h.conceptVectors + h.tagVectors
}

function Row({
  space,
  anyBackfilling,
  onActivate,
  onCancel,
  onDelete,
  busy,
}: {
  space: EmbeddingSpace
  anyBackfilling: boolean
  onActivate: () => void
  onCancel: () => void
  onDelete: () => void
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
            {space.status === 'INACTIVE' && space.holdings != null && vectorCount(space) > 0 && (
              <>
                <Text size="xs" c="dimmed" data-testid={`holdings-${space.key}`}>
                  Holds {space.holdings.chunkVectors.toLocaleString('en')} chunk and{' '}
                  {space.holdings.conceptVectors.toLocaleString('en')} concept vectors, about{' '}
                  {megabytes(space.holdings.approxBytes)}
                </Text>
                <Button
                  size="xs"
                  variant="light"
                  color="red"
                  disabled={busy}
                  onClick={onDelete}
                  data-testid={`delete-${space.key}`}
                >
                  Delete
                </Button>
              </>
            )}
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
  const remove = useDeleteSpace()
  const [toDelete, setToDelete] = useState<EmbeddingSpace | null>(null)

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
  const failure = activate.error ?? cancel.error ?? (toDelete == null ? remove.error : null)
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
      {remove.data != null && toDelete == null && (
        <Alert color="green" data-testid="delete-result" withCloseButton onClose={() => remove.reset()}>
          Deleted {remove.data.key}: {remove.data.deleted.chunkVectors.toLocaleString('en')} chunk vectors,{' '}
          {remove.data.deleted.conceptVectors.toLocaleString('en')} concept vectors and{' '}
          {remove.data.deleted.tagVectors.toLocaleString('en')} tag vectors, about {megabytes(remove.data.deleted.approxBytes)}{' '}
          freed.
        </Alert>
      )}
      <Modal
        opened={toDelete != null}
        onClose={() => remove.isPending || setToDelete(null)}
        title="Delete this embedding space?"
        data-testid="delete-dialog"
      >
        {toDelete != null && (
          <Stack>
            <Text>
              This deletes {toDelete.holdings?.chunkVectors.toLocaleString('en')} chunk vectors and{' '}
              {toDelete.holdings?.conceptVectors.toLocaleString('en')} concept vectors of{' '}
              <strong>{toDelete.key}</strong> (about {megabytes(toDelete.holdings?.approxBytes ?? 0)}). Questions are not
              affected: they are answered from the active space.
            </Text>
            <Text size="sm">
              Switching back to it later means embedding the whole library again, at the vendor's cost.
            </Text>
            {remove.isError && (
              <Alert color="red" data-testid="delete-error">
                {remove.error instanceof ApiProblem ? remove.error.message : 'The space could not be deleted.'}
              </Alert>
            )}
            {remove.isPending && <Text size="sm">Deleting, this can take a while for a large space...</Text>}
            <Group justify="flex-end">
              <Button variant="default" disabled={remove.isPending} onClick={() => setToDelete(null)}>
                Cancel
              </Button>
              <Button
                color="red"
                loading={remove.isPending}
                data-testid="confirm-delete"
                onClick={() =>
                  remove.mutate(
                    { vendor: toDelete.vendor, model: toDelete.model },
                    { onSuccess: () => setToDelete(null) },
                  )
                }
              >
                Delete the vectors
              </Button>
            </Group>
          </Stack>
        )}
      </Modal>
      <Table data-testid="spaces-table">
        <Table.Tbody>
          {data.spaces.map((space) => (
            <Row
              key={space.key}
              space={space}
              anyBackfilling={data.backfillingKey != null}
              busy={activate.isPending || cancel.isPending || remove.isPending}
              onDelete={() => {
                remove.reset()
                setToDelete(space)
              }}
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
