import { Anchor, Box, Center, Group, Text } from '@mantine/core'
import { Link, Outlet, useParams } from 'react-router'
import { CollectionList } from './CollectionList'

/** What the right column shows while no collection is selected. */
export function CollectionsHint() {
  return (
    <Center mih={240}>
      <Text c="dimmed">Select a collection to see its books.</Text>
    </Center>
  )
}

/**
 * `/collections` and `/collections/:collectionId`: the list on the left (it stays mounted while the selection changes)
 * and the selected collection on the right. Below the `sm` breakpoint only one of them shows: the list on
 * `/collections`, the collection with a link back to the list on `/collections/:collectionId`.
 */
export function CollectionsLayout() {
  const { collectionId } = useParams()
  const selected = collectionId !== undefined
  return (
    <Group align="flex-start" wrap="nowrap" gap="lg">
      <Box
        component="aside"
        w={{ base: '100%', sm: 280 }}
        style={{
          flex: 'none',
          position: 'sticky',
          top: 'var(--mantine-spacing-md)',
          height: 'calc(100dvh - 44px - 2 * var(--mantine-spacing-md))',
        }}
        visibleFrom={selected ? 'sm' : undefined}
        data-testid="collections-column"
      >
        <CollectionList />
      </Box>
      <Box flex={1} miw={0} visibleFrom={selected ? undefined : 'sm'}>
        {selected && (
          <Anchor component={Link} to="/collections" size="sm" hiddenFrom="sm" display="block" mb="sm">
            Back to the collections
          </Anchor>
        )}
        <Outlet />
      </Box>
    </Group>
  )
}
