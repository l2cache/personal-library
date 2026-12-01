import { Alert, Button, Group, Loader, SegmentedControl, Stack, Text, Textarea } from '@mantine/core'
import { useState } from 'react'
import { useMutation } from '@tanstack/react-query'
import { api, ApiProblem } from '../../api/client'
import { RunView } from './RunView'

type Kind = 'conflicts' | 'alternatives'

const KINDS: Record<Kind, { label: string; field: string; placeholder: string; button: string; hint: string }> = {
  conflicts: {
    label: 'Conflicting opinions',
    field: 'Topic',
    placeholder: 'For example: event sourcing',
    button: 'Find conflicts',
    hint: 'Authors whose statements on the same concept cannot both hold, each with the passages of that author.',
  },
  alternatives: {
    label: 'Alternative solutions',
    field: 'Problem or topic',
    placeholder: 'For example: keeping the history of an aggregate',
    button: 'Find alternatives',
    hint: 'Different ways authors solve the same problem, each with the assumptions the author states.',
  },
}

/** "Compare approaches": the conflicting opinions and the alternative solutions of different authors on a topic. */
export function CompareApproaches() {
  const [kind, setKind] = useState<Kind>('conflicts')
  const [text, setText] = useState('')
  const query = useMutation({ mutationFn: (topic: string) => api.approaches(kind, topic) })
  const { mutate, reset } = query
  const spec = KINDS[kind]
  return (
    <Stack gap="md" data-testid="compare-approaches">
      <SegmentedControl
        value={kind}
        onChange={(value) => {
          setKind(value as Kind)
          reset()
        }}
        data={(Object.keys(KINDS) as Kind[]).map((key) => ({ value: key, label: KINDS[key].label }))}
        data-testid="compare-kind"
      />
      <Text size="sm" c="dimmed">
        {spec.hint}
      </Text>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          if (text.trim()) mutate(text.trim())
        }}
      >
        <Stack gap="xs">
          <Textarea
            label={spec.field}
            placeholder={spec.placeholder}
            value={text}
            onChange={(event) => setText(event.currentTarget.value)}
            rows={2}
            maxLength={500}
            data-testid="compare-text"
          />
          <Group>
            <Button type="submit" loading={query.isPending} disabled={!text.trim()} data-testid="compare-submit">
              {spec.button}
            </Button>
            {query.isPending && (
              <Text size="sm" c="dimmed">
                <Loader size="xs" mr={6} />
                Comparing the authors
              </Text>
            )}
          </Group>
        </Stack>
      </form>
      {query.isError && (
        <Alert color="red" data-testid="compare-error">
          {query.error instanceof ApiProblem ? query.error.message : 'The query failed.'}
        </Alert>
      )}
      {query.data && <RunView run={query.data} />}
    </Stack>
  )
}
