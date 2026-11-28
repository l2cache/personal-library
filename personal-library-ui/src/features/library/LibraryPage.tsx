import { Center, Stack, Text, Title } from '@mantine/core'

export function LibraryPage() {
  return (
    <Stack>
      <Title order={2}>Library</Title>
      <Center mih={240}>
        <Stack align="center" gap={4}>
          <Title order={3}>No books yet</Title>
          <Text c="dimmed">Your library is empty.</Text>
        </Stack>
      </Center>
    </Stack>
  )
}