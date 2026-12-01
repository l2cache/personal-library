import { Alert, Button, Group, Loader, SegmentedControl, Stack, Text, Textarea } from '@mantine/core'
import { useEffect, useRef, useState } from 'react'
import { ApiProblem } from '../../api/client'
import { RunView } from './RunView'
import { type DiscoveryMode, useDiscoveryQuery } from './useDiscovery'

const MODES: Record<DiscoveryMode, { label: string; field: string; placeholder: string; button: string }> = {
  subject: {
    label: 'Books on a subject',
    field: 'Subject',
    placeholder: 'For example: aggregate boundaries in domain-driven design',
    button: 'Find books',
  },
  prerequisites: {
    label: 'What to understand first',
    field: 'Topic that is hard for me',
    placeholder: 'For example: event sourcing',
    button: 'Find prerequisites',
  },
  next: {
    label: 'What should I read next?',
    field: 'Your question',
    placeholder: 'For example: how do I test code that uses coroutines?',
    button: 'Suggest books',
  },
}

/**
 * "Find a starting point": books that cover a subject, what to understand before a difficult topic, and what to read next
 * for a question. `initial` fills the form from a link (a conversation offers "What should I read next?" with its question)
 * and runs the query once.
 */
export function DiscoveryStartingPoint({ initial }: { initial?: { mode: DiscoveryMode; text: string } }) {
  const [mode, setMode] = useState<DiscoveryMode>(initial?.mode ?? 'subject')
  const [text, setText] = useState(initial?.text ?? '')
  const query = useDiscoveryQuery(mode)
  const { mutate, reset } = query
  const started = useRef(false)

  useEffect(() => {
    if (initial && initial.text.trim() && !started.current) {
      started.current = true
      mutate(initial.text.trim())
    }
  }, [initial, mutate])

  const spec = MODES[mode]
  return (
    <Stack gap="md" data-testid="discovery-start">
      <SegmentedControl
        value={mode}
        onChange={(value) => {
          setMode(value as DiscoveryMode)
          reset()
        }}
        data={(Object.keys(MODES) as DiscoveryMode[]).map((key) => ({ value: key, label: MODES[key].label }))}
        data-testid="discovery-mode"
      />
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
            maxLength={mode === 'next' ? 2000 : 500}
            data-testid="discovery-text"
          />
          <Group>
            <Button type="submit" loading={query.isPending} disabled={!text.trim()} data-testid="discovery-submit">
              {spec.button}
            </Button>
            {query.isPending && (
              <Text size="sm" c="dimmed">
                <Loader size="xs" mr={6} />
                Searching the books
              </Text>
            )}
          </Group>
        </Stack>
      </form>
      {query.isError && (
        <Alert color="red" data-testid="discovery-error">
          {query.error instanceof ApiProblem ? query.error.message : 'The query failed.'}
        </Alert>
      )}
      {query.data && <RunView run={query.data} />}
    </Stack>
  )
}
