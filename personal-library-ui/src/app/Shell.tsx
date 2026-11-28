import { AppShell, Group, NavLink, Stack, Text, Title } from '@mantine/core'
import { NavLink as RouterNavLink, Outlet } from 'react-router'
import { SystemFooter } from '../features/system/SystemFooter'

const PLACEHOLDERS = ['Conversations', 'Discovery', 'Collections']

export function Shell() {
  return (
    <AppShell navbar={{ width: 240, breakpoint: 'sm' }} footer={{ height: 44 }} padding="md">
      <AppShell.Navbar p="md">
        <Title order={3} mb="md">
          Personal Library
        </Title>
        <Stack gap={4} component="nav" aria-label="Main">
          <NavLink component={RouterNavLink} to="/" label="Library" end />
          {PLACEHOLDERS.map((label) => (
            <NavLink key={label} label={label} disabled />
          ))}
        </Stack>
      </AppShell.Navbar>
      <AppShell.Main>
        <Outlet />
      </AppShell.Main>
      <AppShell.Footer px="md">
        <Group h="100%" justify="space-between">
          <SystemFooter />
          <Text size="xs" c="dimmed">
            Single reader, local
          </Text>
        </Group>
      </AppShell.Footer>
    </AppShell>
  )
}