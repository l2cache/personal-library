import { Alert, Anchor, Badge, Button, Group, NativeSelect, Stack, Text, TextInput } from '@mantine/core'
import { useState, type FormEvent } from 'react'
import { Link } from 'react-router'
import type { CategoryNode } from '../../api/client'
import { useCategories, useCategoryActions } from './useOrganization'

type Actions = ReturnType<typeof useCategoryActions>
type Mode = 'view' | 'rename' | 'add' | 'delete'

/** One line of a small inline form: a text input with Save and Cancel. */
function NameForm({
  label,
  initial,
  submit,
  onDone,
}: {
  label: string
  initial: string
  submit: (name: string) => void
  onDone: () => void
}) {
  const [name, setName] = useState(initial)
  function onSubmit(event: FormEvent) {
    event.preventDefault()
    if (name.trim()) {
      submit(name.trim())
      onDone()
    }
  }
  return (
    <form onSubmit={onSubmit}>
      <Group gap="xs" align="flex-end">
        <TextInput size="xs" label={label} value={name} onChange={(e) => setName(e.currentTarget.value)} autoFocus />
        <Button size="xs" type="submit" disabled={!name.trim()}>
          Save
        </Button>
        <Button size="xs" variant="default" onClick={onDone}>
          Cancel
        </Button>
      </Group>
    </form>
  )
}

function CategoryRow({
  node,
  siblings,
  tops,
  actions,
}: {
  node: CategoryNode
  siblings: CategoryNode[]
  tops: CategoryNode[]
  actions: Actions
}) {
  const [mode, setMode] = useState<Mode>('view')
  const isTop = !node.parentId
  const back = () => setMode('view')
  // A subcategory can move to another category or to the top level; a category with subcategories cannot move.
  const targets = tops.filter((t) => t.id !== node.id && t.id !== node.parentId)
  const position = siblings.findIndex((s) => s.id === node.id)
  return (
    <Stack gap={4} data-testid="category-row" data-name={node.name}>
      <Group gap="sm" wrap="wrap">
        <Anchor component={Link} to={`/categories/${node.id}`} fw={isTop ? 600 : 400}>
          {node.name}
        </Anchor>
        <Badge variant="light" color="gray" aria-label={`${node.bookCount} books in ${node.name}`}>
          {node.bookCount}
        </Badge>
        {mode === 'view' && (
          <>
            <Button
              size="compact-xs"
              variant="subtle"
              disabled={position <= 0 || actions.shift.isPending}
              onClick={() => actions.shift.mutate({ id: node.id, direction: 'UP' })}
              aria-label={`Move ${node.name} up`}
            >
              ↑
            </Button>
            <Button
              size="compact-xs"
              variant="subtle"
              disabled={position < 0 || position >= siblings.length - 1 || actions.shift.isPending}
              onClick={() => actions.shift.mutate({ id: node.id, direction: 'DOWN' })}
              aria-label={`Move ${node.name} down`}
            >
              ↓
            </Button>
            <Button
              size="compact-xs"
              variant="subtle"
              onClick={() => setMode('rename')}
              aria-label={`Rename ${node.name}`}
            >
              Rename
            </Button>
            {isTop && (
              <Button
                size="compact-xs"
                variant="subtle"
                onClick={() => setMode('add')}
                aria-label={`Add subcategory to ${node.name}`}
              >
                Add subcategory
              </Button>
            )}
            {(!isTop || node.children.length === 0) && (
              <NativeSelect
                size="xs"
                aria-label={`Move ${node.name}`}
                value=""
                data={[
                  { value: '', label: 'Move to…' },
                  ...(isTop ? [] : [{ value: 'top', label: 'Top level' }]),
                  ...targets.map((t) => ({ value: t.id, label: t.name })),
                ]}
                onChange={(e) => {
                  const value = e.currentTarget.value
                  if (value)
                    actions.move.mutate({
                      id: node.id,
                      parentId: value === 'top' ? null : value,
                    })
                }}
              />
            )}
            <Button
              size="compact-xs"
              variant="subtle"
              color="red"
              onClick={() => setMode('delete')}
              aria-label={`Delete ${node.name}`}
            >
              Delete
            </Button>
          </>
        )}
        {mode === 'delete' && (
          <Group gap="xs">
            <Text size="sm">
              Delete{node.children.length > 0 ? ' with its subcategories' : ''}? The books stay in the library.
            </Text>
            <Button
              size="compact-xs"
              color="red"
              onClick={() => actions.remove.mutate(node.id, { onSettled: back })}
              aria-label={`Confirm delete ${node.name}`}
            >
              Delete
            </Button>
            <Button size="compact-xs" variant="default" onClick={back}>
              Cancel
            </Button>
          </Group>
        )}
      </Group>
      {mode === 'rename' && (
        <NameForm
          label="Name"
          initial={node.name}
          submit={(name) => actions.rename.mutate({ id: node.id, name })}
          onDone={back}
        />
      )}
      {mode === 'add' && (
        <NameForm
          label={`Subcategory of ${node.name}`}
          initial=""
          submit={(name) => actions.create.mutate({ name, parentId: node.id })}
          onDone={back}
        />
      )}
      {node.children.length > 0 && (
        <Stack gap={4} pl="lg">
          {node.children.map((child) => (
            <CategoryRow key={child.id} node={child} siblings={node.children} tops={tops} actions={actions} />
          ))}
        </Stack>
      )}
    </Stack>
  )
}

/** The category taxonomy (two levels): create, rename, reorder (up and down among the siblings), move and delete. */
export function CategoryTree() {
  const tree = useCategories()
  const actions = useCategoryActions()
  const [name, setName] = useState('')
  const failure = [actions.create, actions.rename, actions.move, actions.shift, actions.remove].find((m) => m.isError)

  function add(event: FormEvent) {
    event.preventDefault()
    if (name.trim()) {
      actions.create.mutate({ name: name.trim() }, { onSuccess: () => setName('') })
    }
  }

  return (
    <Stack data-testid="category-tree">
      <form onSubmit={add}>
        <Group align="flex-end" gap="xs">
          <TextInput label="New category" value={name} onChange={(e) => setName(e.currentTarget.value)} />
          <Button type="submit" disabled={!name.trim()} loading={actions.create.isPending}>
            Add category
          </Button>
        </Group>
      </form>
      {failure?.error && (
        <Alert color="red" data-testid="category-error" onClose={() => failure.reset()} withCloseButton>
          {failure.error.message}
        </Alert>
      )}
      {tree.isPending && <Text size="sm">Loading…</Text>}
      {tree.isError && <Alert color="red">The categories could not be loaded.</Alert>}
      {tree.isSuccess && tree.data.length === 0 && (
        <Text c="dimmed">No categories yet. Add one above, then add subcategories to it.</Text>
      )}
      {tree.isSuccess &&
        tree.data.map((node) => (
          <CategoryRow key={node.id} node={node} siblings={tree.data} tops={tree.data} actions={actions} />
        ))}
    </Stack>
  )
}
