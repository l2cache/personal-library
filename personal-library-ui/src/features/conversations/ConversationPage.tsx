import { ActionIcon, Alert, Button, Center, Group, Loader, Stack, Text, TextInput, Title } from '@mantine/core'
import { useQueryClient } from '@tanstack/react-query'
import { useEffect, useMemo, useRef, useState } from 'react'
import { Link, useNavigate, useParams, useSearchParams } from 'react-router'
import {
  ApiProblem,
  api,
  type ConversationDetail,
  type ConversationSettings,
  type MessageView,
  type RegenerateOverride,
} from '../../api/client'
import { scopeFromParams } from '../search/scope'
import { useGenerationModels } from '../settings/useModels'
import { AnswerCard, QuestionBubble, viewOfMessage, viewOfStream } from './AnswerCard'
import { askStream, regenerateStream } from './askStream'
import { BranchSwitcher } from './BranchSwitcher'
import { CompareAnswers } from './CompareAnswers'
import { RegenerateDialog } from './RegenerateDialog'
import { Composer } from './Composer'
import {
  capabilitiesOf,
  composerFromSettings,
  initialComposer,
  intentRequest,
  modelIntent,
  settingsChanges,
  type ComposerState,
} from './composerSettings'
import { branchPosition, branchSettings, pathToLeaf } from './messagePath'
import { problemText } from './problemText'
import { branchDifferences } from './settingsDiff'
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
  useRenameConversation,
  useSelectPath,
} from './useConversations'

interface Live {
  /** The question being asked; null while an answer is made again (the question is on the path already). */
  question: string | null
  intent: ComposerState['intent']
  answer: StreamedAnswer
  /**
   * While this answer is written the path is shown only up to this message (inclusive): the answer is another version of
   * what follows it, or a branch after it. Null: before the first message. Undefined: the whole path.
   */
  after?: string | null
}

/** What the next question is asked after, when it is not the end of the shown path: a branch. */
interface Branch {
  /** The answer the question follows; null: it is another first question. */
  parentId: string | null
  /** What the banner says. */
  label: string
}

/** What `send` does: ask a question (after the shown path or after a branch point) or make an answer again. */
type SendRequest =
  | { kind: 'ask'; branch: Branch | null }
  | {
      kind: 'regenerate'
      answerId: string
      questionId: string
      settings: RegenerateOverride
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
  /** The next question starts a branch after this answer (or at the root). */
  const [branch, setBranch] = useState<Branch | null>(null)
  /** The answer whose regeneration dialog is open. */
  const [regenerating, setRegenerating] = useState<MessageView | null>(null)
  const selectPath = useSelectPath(conversationId)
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
  /** The question of the path that is shown (the newest of the owner's), which "What should I read next?" asks again. */
  const lastQuestion = useMemo(
    () => [...path].reverse().find((entry) => entry.message.role === 'USER')?.message.content.trim() || null,
    [path],
  )
  const busy = live?.answer.state === 'streaming'
  /** The settings the next question is asked with, when the path holds an answer that was made again with its own. */
  const branchBase = useMemo(() => branchSettings(path), [path])

  /** The path as it is shown: while an answer is written after an earlier message, what follows that message is hidden. */
  const shown = useMemo(() => {
    if (!live || live.after === undefined) return path
    if (live.after === null) return []
    const at = path.findIndex((e) => e.message.id === live.after)
    return at < 0 ? path : path.slice(0, at + 1)
  }, [path, live])

  async function send(
    text: string,
    state: ComposerState,
    settings: ConversationSettings,
    request: SendRequest = { kind: 'ask', branch },
  ) {
    setProblem(null)
    const controller = new AbortController()
    abort.current = controller
    let answer = startedAnswer()
    const regenerate = request.kind === 'regenerate'
    const after =
      request.kind === 'regenerate' ? request.questionId : request.branch ? request.branch.parentId : undefined
    const question = regenerate ? null : text
    setLive({ question, intent: state.intent, answer, after })
    let target = isNew ? created.current : conversationId
    /** What this question alone is asked with, over the settings of its branch (the composer stands for the branch). */
    let ownSettings: ConversationSettings | undefined
    const firstAnswer = !(detail.data?.messages ?? []).some(
      (m) => m.message.role === 'ASSISTANT' && m.message.status === 'COMPLETE',
    )
    try {
      if (regenerate) {
        // the conversation's own settings do not change: the new answer carries its own
      } else if (!target) {
        target = (await api.createConversation({ settings })).id
        created.current = target
        createdSettings.current = settings
        setAdopted(target)
      } else if (!isNew && branchBase) {
        // this branch has settings of its own: what the owner changed in the composer is for this question only
        const capsOf = (key: string) => capabilitiesOf(models.data ?? [], key, defaults, modelIntent(state.intent))
        const changes = settingsChanges(branchBase.settings, settings, capsOf, defaults)
        if (changes.length > 0) ownSettings = Object.assign({}, ...changes) as ConversationSettings
      } else {
        const current = isNew ? createdSettings.current : detail.data?.conversation.settings
        const capsOf = (key: string) => capabilitiesOf(models.data ?? [], key, defaults, modelIntent(state.intent))
        const changes = current ? settingsChanges(current, settings, capsOf, defaults) : []
        for (const change of changes) await api.updateConversation(target, { settings: change })
        if (changes.length > 0) {
          if (isNew) createdSettings.current = settings
          else
            await queryClient.invalidateQueries({
              queryKey: conversationKey(target),
            })
        }
      }
      const onFrame = (frame: Parameters<typeof decodeFrame>[0]) => {
        const event = decodeFrame(frame)
        if (!event) return
        answer = reduceAnswer(answer, event)
        setLive({ question, intent: state.intent, answer, after })
      }
      if (request.kind === 'regenerate') {
        await regenerateStream(request.answerId, { settings: request.settings }, onFrame, controller.signal)
      } else {
        const where = request.branch
          ? request.branch.parentId
            ? { parentId: request.branch.parentId }
            : { atRoot: true }
          : {}
        await askStream(
          target as string,
          { text, ...intentRequest(state), ...where, ...(ownSettings ? { settings: ownSettings } : {}) },
          onFrame,
          controller.signal,
        )
      }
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
        if (!regenerate) setRestore((previous) => ({ id: (previous?.id ?? 0) + 1, text }))
        return
      } else {
        answer = breakAnswer(answer, error instanceof Error ? error.message : 'The answer broke off.')
      }
    } finally {
      if (abort.current === controller) abort.current = null
    }
    setLive({ question, intent: state.intent, answer, after })
    if (request.kind === 'ask' && request.branch) setBranch(null)
    if (target) {
      await queryClient.invalidateQueries({ queryKey: conversationsKey })
      try {
        // the stored conversation is in the cache before the address changes to it, so nothing flashes or reloads
        await queryClient.fetchQuery({
          queryKey: conversationKey(target),
          queryFn: () => api.conversation(target),
          staleTime: 0,
        })
      } catch {
        // the page shows what the service says when it loads the conversation
      }
      setLive(null)
      if (firstAnswer && answer.state === 'complete') {
        // the title is made after the answer, in the background: look again for it a little later
        for (const ms of [3000, 9000]) {
          setTimeout(() => {
            void queryClient.invalidateQueries({ queryKey: conversationsKey })
            void queryClient.invalidateQueries({ queryKey: conversationKey(target) })
          }, ms)
        }
      }
      if (isNew) {
        created.current = null
        createdSettings.current = null
        void navigate(`/conversations/${target}`, { replace: true })
      }
    }
  }

  const composer = useMemo(() => {
    if (isNew) return initialComposer(scopeFromParams(params) ?? undefined)
    return detail.data ? composerFromSettings(branchBase?.settings ?? detail.data.conversation.settings) : null
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [isNew, conversationId, detail.data?.conversation.id, branchBase?.answerId])
  const branchNote = useMemo(
    () => (branchBase && detail.data ? branchDifferences(branchBase.settings, detail.data.conversation.settings) : []),
    [branchBase, detail.data],
  )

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
              onClick={() =>
                remove.mutate(conversationId, {
                  onSuccess: () => void navigate('/conversations'),
                })
              }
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
      <Group justify="space-between" wrap="nowrap">
        {isNew ? (
          <Title order={2}>New conversation</Title>
        ) : (
          <TitleBar id={conversationId} title={detail.data?.conversation.title ?? null} />
        )}
        <Group gap="xs" wrap="nowrap">
          {lastQuestion && (
            <Button
              component={Link}
              to={`/discovery?${new URLSearchParams({ mode: 'next', question: lastQuestion })}`}
              variant="light"
              size="xs"
              data-testid="read-next"
            >
              What should I read next?
            </Button>
          )}
          <Button component={Link} to="/conversations" variant="subtle" size="xs">
            All conversations
          </Button>
        </Group>
      </Group>

      {isNew && !live && (
        <Text c="dimmed" size="sm">
          Ask a question about your books. Choose the books and how strictly the answer must rest on them under
          Settings.
        </Text>
      )}
      <Messages
        detail={detail.data}
        path={shown}
        live={live}
        busy={!!busy}
        onSelect={(id) =>
          selectPath.mutate(id, {
            onError: (error) => setProblem(problemText('The branch could not be shown', error)),
          })
        }
        onRegenerate={(view) => setRegenerating(view)}
        onBranch={(view) =>
          setBranch({
            parentId: view.message.id,
            label: 'a new question after this answer (a branch)',
          })
        }
        onEdit={(view) => {
          setBranch({
            parentId: view.message.parentId ?? null,
            label: view.message.parentId
              ? 'another question in place of this one (a branch)'
              : 'another first question',
          })
          setRestore((previous) => ({
            id: (previous?.id ?? 0) + 1,
            text: view.message.content,
          }))
        }}
      />
      {regenerating && (
        <RegenerateDialog
          key={regenerating.message.id}
          opened
          snapshot={regenerating.message.snapshot}
          onClose={() => setRegenerating(null)}
          onRegenerate={(settings) => {
            const answerId = regenerating.message.id
            const questionId = regenerating.message.parentId ?? ''
            const state = composer ?? initialComposer()
            void send('', state, {}, { kind: 'regenerate', answerId, questionId, settings })
          }}
        />
      )}
      {problem && (
        <Alert color="red" data-testid="ask-problem" withCloseButton onClose={() => setProblem(null)}>
          {problem}
        </Alert>
      )}
      <div ref={bottom} />
      {branch && (
        <Alert color="blue" data-testid="branch-banner" withCloseButton onClose={() => setBranch(null)}>
          Your next question is {branch.label}. The conversation keeps the other branch; switch between them with the
          arrows.
        </Alert>
      )}
      {branchNote.length > 0 && (
        <Text size="sm" c="dimmed" data-testid="branch-settings">
          The next question on this branch is asked as the answer it follows was made: {branchNote.join(', ')}. The
          conversation&apos;s own settings apply to new first questions. What you change below is for the next question
          only.
        </Text>
      )}
      {composer && (
        <Composer
          key={`${isNew || conversationId === adopted ? 'draft' : conversationId}:${branchBase?.answerId ?? ''}`}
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

function TitleBar({ id, title }: { id: string; title: string | null }) {
  const rename = useRenameConversation()
  const [editing, setEditing] = useState(false)
  const [draft, setDraft] = useState('')
  if (editing) {
    return (
      <form
        style={{ flex: 1 }}
        onSubmit={(event) => {
          event.preventDefault()
          if (draft.trim()) rename.mutate({ id, title: draft.trim() }, { onSuccess: () => setEditing(false) })
        }}
      >
        <Group gap="xs" wrap="nowrap">
          <TextInput
            aria-label="Conversation title"
            value={draft}
            onChange={(event) => setDraft(event.currentTarget.value)}
            maxLength={200}
            autoFocus
            style={{ flex: 1 }}
            data-testid="title-input"
          />
          <Button type="submit" size="xs" loading={rename.isPending} disabled={!draft.trim()} data-testid="title-save">
            Save
          </Button>
          <Button size="xs" variant="subtle" onClick={() => setEditing(false)}>
            Cancel
          </Button>
        </Group>
        {rename.isError && (
          <Text c="red" size="xs">
            The title could not be saved.
          </Text>
        )}
      </form>
    )
  }
  return (
    <Group gap="xs" wrap="nowrap">
      <Title order={2} data-testid="conversation-title">
        {title ?? 'Conversation'}
      </Title>
      <ActionIcon
        variant="subtle"
        aria-label="Rename the conversation"
        onClick={() => {
          setDraft(title ?? '')
          setEditing(true)
        }}
        data-testid="title-edit"
      >
        ✎
      </ActionIcon>
    </Group>
  )
}

function Messages({
  detail,
  path,
  live,
  busy,
  onSelect,
  onRegenerate,
  onBranch,
  onEdit,
}: {
  detail: ConversationDetail | undefined
  path: ConversationDetail['messages']
  live: Live | null
  busy: boolean
  onSelect: (messageId: string) => void
  onRegenerate: (answer: MessageView) => void
  onBranch: (answer: MessageView) => void
  onEdit: (question: MessageView) => void
}) {
  const all = detail?.messages ?? []
  return (
    <Stack gap="md" data-testid="messages">
      {detail && path.length === 0 && !live && (
        <Text c="dimmed" data-testid="conversation-empty">
          No questions yet.
        </Text>
      )}
      {path.map((entry) => {
        const { index, count, siblings } = branchPosition(all, entry.message.id)
        const pick = (i: number) => {
          const sibling = siblings[i]
          if (sibling) onSelect(sibling.message.id)
        }
        return entry.message.role === 'USER' ? (
          <Stack key={entry.message.id} gap={2} align="flex-end" data-testid="question-block">
            <QuestionBubble text={entry.message.content} intent={entry.message.intent} source={entry.message.intentSource} />
            <Group gap="xs">
              <BranchSwitcher index={index} count={count} onSelect={pick} disabled={busy} label="questions" />
              <Button
                variant="subtle"
                size="compact-xs"
                disabled={busy}
                onClick={() => onEdit(entry)}
                data-testid="edit-question"
              >
                Edit and ask again
              </Button>
            </Group>
          </Stack>
        ) : (
          <Stack key={entry.message.id} gap={4} data-testid="answer-block">
            <AnswerCard view={viewOfMessage(entry)} />
            <Group gap="xs">
              <BranchSwitcher index={index} count={count} onSelect={pick} disabled={busy} label="answers" />
              <Button
                variant="subtle"
                size="compact-xs"
                disabled={busy}
                onClick={() => onRegenerate(entry)}
                data-testid="regenerate"
              >
                Regenerate…
              </Button>
              {entry.message.intentSource === 'ROUTED' && (
                <Button
                  variant="subtle"
                  size="compact-xs"
                  disabled={busy}
                  onClick={() => onRegenerate(entry)}
                  data-testid="reask-intent"
                >
                  Ask with another intent…
                </Button>
              )}
              <Button
                variant="subtle"
                size="compact-xs"
                disabled={busy}
                onClick={() => onBranch(entry)}
                data-testid="branch-from-here"
              >
                Branch from here
              </Button>
            </Group>
            {count > 1 && <CompareAnswers current={entry} versions={siblings} />}
          </Stack>
        )
      })}
      {live && (
        <>
          {live.question !== null && <QuestionBubble text={live.question} intent={live.intent} />}
          <AnswerCard view={viewOfStream(live.answer)} />
        </>
      )}
    </Stack>
  )
}
