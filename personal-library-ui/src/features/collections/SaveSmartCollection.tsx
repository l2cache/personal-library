import { Button, Group, Modal, Stack, Text, TextInput } from '@mantine/core'
import { useState } from 'react'
import { useNavigate } from 'react-router'
import { ApiProblem } from '../../api/client'
import { isEmptyCriteria, type Criteria } from '../library/criteria'
import { criteriaToBody } from './criteriaBody'
import { useCollectionActions } from './useCollections'

/**
 * "Save as smart collection": keeps the current library criteria under a name. The collection stores the criteria,
 * not the books, so it keeps following the library. Not offered while nothing filters.
 */
export function SaveSmartCollection({ criteria }: { criteria: Criteria }) {
  const [opened, setOpened] = useState(false)
  const [name, setName] = useState('')
  const [error, setError] = useState<string | null>(null)
  const { create } = useCollectionActions()
  const navigate = useNavigate()

  if (isEmptyCriteria(criteria)) return null

  const close = () => {
    setOpened(false)
    setError(null)
  }
  const save = () => {
    setError(null)
    create.mutate(
      { name: name.trim(), kind: 'SMART', criteria: criteriaToBody(criteria) },
      {
        onSuccess: (created) => {
          setName('')
          close()
          void navigate(`/collections/${created.id}`)
        },
        onError: (e) => setError(e instanceof ApiProblem ? e.message : 'The collection could not be saved.'),
      },
    )
  }

  return (
    <>
      <Button variant="default" onClick={() => setOpened(true)}>
        Save as smart collection
      </Button>
      <Modal opened={opened} onClose={close} title="Save search as smart collection">
        <Stack>
          <Text size="sm" c="dimmed">
            The collection keeps this search, not the books found today: books that match later appear in it, and books
            that stop matching leave it.
          </Text>
          <TextInput
            label="Collection name"
            data-autofocus
            value={name}
            onChange={(e) => setName(e.currentTarget.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter' && name.trim()) save()
            }}
            error={error}
          />
          <Group justify="flex-end">
            <Button variant="subtle" onClick={close}>
              Cancel
            </Button>
            <Button disabled={!name.trim()} loading={create.isPending} onClick={save}>
              Save collection
            </Button>
          </Group>
        </Stack>
      </Modal>
    </>
  )
}
