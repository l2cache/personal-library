import { Text } from '@mantine/core'
import { useSystemInfo } from './useSystemInfo'

export function SystemFooter() {
  const { data, isPending, isError } = useSystemInfo()

  if (isPending) {
    return <Text size="xs">Connecting to the service...</Text>
  }
  if (isError) {
    return (
      <Text size="xs" c="red">
        Service unavailable
      </Text>
    )
  }
  return (
    <Text size="xs" data-testid="system-info">
      {data.applicationName} {data.applicationVersion} · PostgreSQL {data.databaseVersion} · pgvector{' '}
      {data.pgvectorVersion} · model profile {data.modelProfile}
    </Text>
  )
}