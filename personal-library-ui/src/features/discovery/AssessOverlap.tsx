import { Alert, Loader, Stack, Text } from '@mantine/core'
import { useQuery } from '@tanstack/react-query'
import { useSearchParams } from 'react-router'
import { api, ApiProblem } from '../../api/client'
import { queryKeys } from '../../shared/queryKeys'
import { BookSingleSelect } from '../search/BookSelect'
import { OverlapView } from './OverlapView'

/**
 * "Assess overlap": two books chosen, how much of them is the same. The two books are in the address
 * (`?tab=overlap&a=...&b=...`), so the book page can link to the pair.
 */
export function AssessOverlap() {
  const [params, setParams] = useSearchParams()
  const a = params.get('a')
  const b = params.get('b')
  const choose = (key: 'a' | 'b', id: string | null) => {
    const next = new URLSearchParams(params)
    if (id) next.set(key, id)
    else next.delete(key)
    setParams(next, { replace: true })
  }
  const same = a !== null && a === b
  const overlap = useQuery({
    queryKey: queryKeys.bookPairOverlap(a ?? '', b ?? ''),
    queryFn: () => api.overlap(a ?? '', b ?? ''),
    enabled: a !== null && b !== null && !same,
    staleTime: 30_000,
  })
  return (
    <Stack gap="md" data-testid="assess-overlap">
      <Text size="sm" c="dimmed">
        Choose two books to see which of their topics and chapters say much the same, with a passage from each.
      </Text>
      <BookSingleSelect value={a} onChange={(id) => choose('a', id)} label="First book" />
      <BookSingleSelect value={b} onChange={(id) => choose('b', id)} label="Second book" />
      {same && (
        <Alert color="gray" variant="light" data-testid="overlap-same">
          Choose two different books.
        </Alert>
      )}
      {overlap.isPending && a !== null && b !== null && !same && <Loader size="sm" />}
      {overlap.isError && (
        <Alert color="red" data-testid="overlap-error">
          {overlap.error instanceof ApiProblem ? overlap.error.message : 'The overlap could not be loaded.'}
        </Alert>
      )}
      {overlap.data && <OverlapView overlap={overlap.data} />}
    </Stack>
  )
}
