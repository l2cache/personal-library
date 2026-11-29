import { Alert, Button, Center, Group, Loader, Stack, Text, Title } from '@mantine/core'
import { useQueryClient } from '@tanstack/react-query'
import { useEffect, useMemo, useRef, useState } from 'react'
import { Link, useNavigate, useParams, useSearchParams } from 'react-router'
import { ApiProblem, api, type ConversationDetail, type ConversationSettings } from '../../api/client'
import { scopeFromParams } from '../search/scope'
import { useGenerationModels } from '../settings/useModels'
import { AnswerCard, QuestionBubble, viewOfMessage, viewOfStream } from './AnswerCard'
import { askStream } from './askStream'
import { Composer } from './Composer'
import {
  capabilitiesOf,
  composerFromSettings,
  initialComposer,
  settingsChanges,
  type ComposerState,
} from './composerSettings'
import { pathToLeaf } from './messagePath'
import {
  breakAnswer,
  cancelAnswer,
  decodeFrame,
  reduceAnswer,
  startedAnswer,
  type StreamedAnswer,
} from './StreamedAnswer'
import {
  conversationKey,
  conversationsKey,
  useConversation,
  useConversationDefaults,
  useDeleteConversation,
} from './useConversations'

interface Live {
  question: string
  intent: ComposerState['intent']
  answer: StreamedAnswer
}

/**
 * `/conversations/:conversationId` (and `/conversations/new`): the path of messages from the first question to the
 * active leaf, the answer being written, and the composer. A new conversation is created together with its first
 * question. The composer shows the conversation's settings: what the owner changes there is sent to the conversation
 * (it stays changed whether or not the answer succeeds), and the question is asked without settings of its own.
 */
export function ConversationPage() {
  const { conversationId = 'new' } = useParams()
  const isNew = conversationId === 'new'
  const [params] = useSearchParams()
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const detail = useConversation(isNew ? null : conversationId)
  const [live, setLive] = useState<Live | null>(null)
  const [problem, setProblem] = useState<string | null>(null)
  /** A question that was refused goes back to the text field. */
  const [restore, setRestore] = useState<{ id: number; text: string } | null>(null)
  /** The conversation this page created for its first question: the composer stays as it is when the address changes to it. */
  const [adopted, setAdopted] = useState<string | null>(null)
  const models = useGenerationModels()
  const defaults = useConversationDefaults().data
  const remove = useDeleteConversation()
  const abort = useRef<AbortController | null>(null)
  /** The conversation created for the first question; a retry after a refusal asks in it instead of creating another. */
  const created = useRef<string | null>(null)
  /** The settings of that conversation as the owner last made them. */
  const createdSettings = useRef<ConversationSettings | null>(null)
  const bottom = useRef<HTMLDivElement>(null)

  useEffect(() => () => abort.current?.abort(), [])
  useEffect(() => {
    bottom.current?.scrollIntoView?.({ block: 'end' })
  }, [live?.answer.text, detail.data])

  const path = useMemo(
    () => (detail.data ? pathToLeaf(detail.data.messages, detail.data.conversation.activeLeafId) : []),
    [detail.data],
  )
  const busy = live?.answer.state === 'streaming'

  async function send(text: string, state: ComposerState, settings: ConversationSettings) {
    setProblem(null)
    const controller = new AbortController()
    abort.current = controller
    let answer = startedAnswer()
    setLive({ question: text, intent: state.intent, answer })
    let target = isNew ? created.current : conversationId
    try {
      if (!target) {
        target = (await api.createConversation({ settings })).id
        created.current = target
        createdSettings.current = settings
        setAdopted(target)
      } else {
        const current = isNew ? createdSettings.current : detail.data?.conversation.settings
        const capsOf = (key: string) => capabilitiesOf(models.data ?? [], key, defaults, state.intent)
        const changes = current ? settingsChanges(current, settings, capsOf, defaults) : []
        for (const change of changes) await api.updateConversation(target, { settings: change })
        if (changes.length > 0) {
          if (isNew) createdSettings.current = settings
          else await queryClient.invalidateQueries({ queryKey: conversationKey(target) })
        }
      }
      await askStream(
        target,
        { text, intent: state.intent },
        (frame) => {
          const event = decodeFrame(frame)
          if (!event) return
          answer = reduceAnswer(answer, event)
          setLive({ question: text, intent: state.intent, answer })
        },
        controller.signal,
      )
      answer = breakAnswer(answer, 'The answer stream ended before the answer was complete.')
    } catch (error) {
      if (controller.signal.aborted) {
        answer = cancelAnswer(answer)
      } else if (error instanceof ApiProblem && error.status > 0 && answer.questionId === null) {
        // refused before the stream: nothing was stored, and the question can be sent again
        setLive(null)
        setProblem(
          error.code === 'ANSWER_IN_PROGRESS'
            ? 'The conversation is still answering the previous question.'
            : `${error.code}: ${error.message}`,
        )
        setRestore((previous) => ({ id: (previous?.id ?? 0) + 1, text }))
        return
      } else {
        answer = breakAnswer(answer, error instanceof Error ? error.message : 'The answer broke off.')
      }
    } finally {
      if (abort.current === controller) abort.current = null
    }
    setLive({ question: text, intent: state.intent, answer })
    if (target) {
      await queryClient.invalidateQueries({ queryKey: conversationsKey })
      try {
        // the stored conversation is in the cache before the address changes to it, so nothing flashes or reloads
        await queryClient.fetchQuery({ queryKey: conversationKey(target), queryFn: () => api.conversation(target), staleTime: 0 })
      } catch {
        // the page shows what the service says when it loads the conversation
      }
      setLive(null)
      if (isNew) {
        created.current = null
        createdSettings.current = null
        void navigate(`/conversations/${target}`, { replace: true })
      }
    }
  }

  const composer = useMemo(() => {
    if (isNew) return initialComposer(scopeFromParams(params) ?? undefined)
    return detail.data ? composerFromSettings(detail.data.conversation.settings) : null
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [isNew, conversationId, detail.data?.conversation.id])

  if (!isNew && detail.isPending) {
    return (
      <Center mih={240}>
        <Loader />
      </Center>
    )
  }
  if (!isNew && detail.isError) {
    const code = detail.error instanceof ApiProblem ? detail.error.code : ''
    const corrupt = code === 'CONVERSATION_SETTINGS_CORRUPT'
    return (
      <Stack>
        <Alert color="red" data-testid="conversation-error">
          {detail.error instanceof ApiProblem && detail.error.status === 404
            ? 'This conversation could not be found.'
            : corrupt
              ? 'The settings stored with this conversation cannot be read, so it cannot be opened or continued. Deleting it removes it with its messages.'
              : 'The conversation could not be loaded.'}
        </Alert>
        {corrupt && (
          <Group>
            <Button
              color="red"
              variant="light"
              loading={remove.isPending}
              data-testid="conversation-delete"
              onClick={() => remove.mutate(conversationId, { onSuccess: () => void navigate('/conversations') })}
            >
              Delete this conversation
            </Button>
          </Group>
        )}
        <Text component={Link} to="/conversations">
          Back to the conversations
        </Text>
      </Stack>
    )
  }

  return (
    <Stack p="md" maw={900} data-testid="conversation-page">
      <Group justify="space-between">
        <Title order={2}>{isNew ? 'New conversation' : (detail.data?.conversation.title ?? 'Conversation')}</Title>
        <Button component={Link} to="/conversations" variant="subtle" size="xs">
          All conversations
        </Button>
      </Group>

      {isNew && !live && (
        <Text c="dimmed" size="sm">
          Ask a question about your books. Choose the books and how strictly the answer must rest on them under Settings.
        </Text>
      )}
      <Messages detail={detail.data} path={path} live={live} />
      {problem && (
        <Alert color="red" data-testid="ask-problem" withCloseButton onClose={() => setProblem(null)}>
          {problem}
        </Alert>
      )}
      <div ref={bottom} />
      {composer && (
        <Composer
          key={isNew || conversationId === adopted ? 'draft' : conversationId}
          restore={restore}
          initial={composer}
          busy={!!busy}
          onSend={(text, state, settings) => void send(text, state, settings)}
          onStop={() => abort.current?.abort()}
          settingsOpen={isNew}
        />
      )}
    </Stack>
  )
}

function Messages({
  detail,
  path,
  live,
}: {
  detail: ConversationDetail | undefined
  path: ConversationDetail['messages']
  live: Live | null
}) {
  return (
    <Stack gap="md" data-testid="messages">
      {detail && path.length === 0 && !live && (
        <Text c="dimmed" data-testid="conversation-empty">
          No questions yet.
        </Text>
      )}
      {path.map((entry) =>
        entry.message.role === 'USER' ? (
          <QuestionBubble key={entry.message.id} text={entry.message.content} intent={entry.message.intent} />
        ) : (
          <AnswerCard key={entry.message.id} view={viewOfMessage(entry)} />
        ),
      )}
      {live && (
        <>
          <QuestionBubble text={live.question} intent={live.intent} />
          <AnswerCard view={viewOfStream(live.answer)} />
        </>
      )}
    </Stack>
  )
}
