import { Alert, Loader, Radio, Stack, Text, Title } from '@mantine/core'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, type ExcerptPolicy } from '../../api/client'

const OPTIONS: { value: ExcerptPolicy; label: string; hint: string }[] = [
  { value: 'FULL', label: 'Full', hint: 'A citation quotes the supporting text as it is in the book.' },
  { value: 'SHORT', label: 'Short', hint: 'A citation quotes at most 400 characters of it.' },
  { value: 'NONE', label: 'None', hint: 'A citation names the place and quotes nothing.' },
]

/** "Excerpts in citations": how much of a passage the citations of this book may quote. */
export function ExcerptPolicyControl({ bookId }: { bookId: string }) {
  const queryClient = useQueryClient()
  const key = ['excerpt-policy', bookId]
  const policy = useQuery({ queryKey: key, queryFn: () => api.excerptPolicy(bookId) })
  const change = useMutation({
    mutationFn: (value: ExcerptPolicy) => api.setExcerptPolicy(bookId, value),
    onSuccess: (saved) => queryClient.setQueryData(key, saved),
  })
  return (
    <Stack gap="xs" data-testid="excerpt-policy">
      <Title order={4}>Excerpts in citations</Title>
      {policy.isPending && <Loader size="xs" />}
      {policy.isError && <Alert color="red">The excerpt setting could not be loaded.</Alert>}
      {policy.data && (
        <Radio.Group
          value={policy.data.policy}
          onChange={(value) => change.mutate(value as ExcerptPolicy)}
          aria-label="Excerpts in citations"
        >
          <Stack gap={6}>
            {OPTIONS.map((option) => (
              <Radio
                key={option.value}
                value={option.value}
                label={option.label}
                description={option.hint}
                disabled={change.isPending}
              />
            ))}
          </Stack>
        </Radio.Group>
      )}
      {change.isError && (
        <Text size="sm" c="red" data-testid="excerpt-policy-error">
          The excerpt setting could not be saved.
        </Text>
      )}
    </Stack>
  )
}
