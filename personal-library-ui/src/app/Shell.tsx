import { Anchor, AppShell, Group, NavLink, Stack, Text, Title } from '@mantine/core'
import { Link, NavLink as RouterNavLink, Outlet } from 'react-router'
import { CollectionsSidebar } from '../features/collections/CollectionsSidebar'
import { SystemFooter } from '../features/system/SystemFooter'
import { navItems } from './routes'

const PLACEHOLDERS = ['Conversations', 'Discovery']

export function Shell() {
  const sidebar = navItems.filter((item) => item.placement === 'sidebar')
  const footer = navItems.filter((item) => item.placement === 'footer')
  return (
    <AppShell navbar={{ width: 240, breakpoint: 'sm' }} footer={{ height: 44 }} padding="md">
      <AppShell.Navbar p="md">
        <Title order={3} mb="md">
          Personal Library
        </Title>
        <Stack gap={4} component="nav" aria-label="Main">
          {sidebar.map((item) => (
            <NavLink key={item.to} component={RouterNavLink} to={item.to} label={item.label} end={item.end} />
          ))}
          {PLACEHOLDERS.map((label) => (
            <NavLink key={label} label={label} disabled />
          ))}
        </Stack>
        <CollectionsSidebar />
      </AppShell.Navbar>
      <AppShell.Main>
        <Outlet />
      </AppShell.Main>
      <AppShell.Footer px="md">
        <Group h="100%" justify="space-between">
          <SystemFooter />
          <Group gap="md" component="nav" aria-label="System">
            {footer.map((item) => (
              <Anchor key={item.to} component={Link} to={item.to} size="sm">
                {item.label}
              </Anchor>
            ))}
            <Text size="xs" c="dimmed">
              Single reader, local
            </Text>
          </Group>
        </Group>
      </AppShell.Footer>
    </AppShell>
  )
}
