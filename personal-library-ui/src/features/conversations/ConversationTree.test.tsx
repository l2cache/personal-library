import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'
import type { AskBody, ConversationSettings, MessageSnapshot, MessageView, ScopeDocument } from '../../api/client'
import { server } from '../../test/server'
import { resolutionFor } from '../search/fixtures'
import { ConversationPage } from './ConversationPage'
import { answerEvents, citation, detail, message, report, sseResponse } from './fixtures'
import { renderRoutes } from './testRender'

function snapshot(limit: number, overrides: Partial<MessageSnapshot> = {}): MessageSnapshot {
  return {
    version: 1,
    intent: 'ANSWER',
    grounding: 'STRICT_LIBRARY',
    scope: {
      spaceKey: 'k',
      resolvedAt: '2026-11-29T10:00:00Z',
      usable: true,
      books: [],
      bookCount: 2,
      excluded: [],
      excludedCount: 0,
    },
    model: {
      vendor: 'anthropic',
      model: 'claude-sonnet-5-5',
      effortApplied: null,
      temperatureApplied: null,
      ignored: {},
    },
    retrieval: { limit, mode: 'HYBRID', neighbours: 1, perBookMax: Math.ceil(limit / 2) },
    promptVersions: {},
    settings: { grounding: 'STRICT_LIBRARY', retrieval: { limit } },
    ...overrides,
  } as MessageSnapshot
}

const q = (id: string, parentId: string | null, content: string): MessageView => ({
  message: message({ id, parentId, content }),
  citations: [],
  passages: [],
})
const a = (
  id: string,
  parentId: string,
  content: string,
  extra: Partial<MessageView['message']> = {},
): MessageView => ({
  message: message({ id, parentId, role: 'ASSISTANT', intent: null, content, report: report(), ...extra }),
  citations: [citation({ id: `c-${id}`, messageId: id, markerStart: content.length - 5 })],
  passages: [],
})

/**
 * q1 - a1 (limit 10) - q2 - a2          q1 - a1b (a regeneration, limit 3)
 *                    \- q3 - a3         (q3 is a branch after a1)
 */
const tree = [
  q('q1', null, 'What is an aggregate?'),
  a('a1', 'q1', 'First version [P1].', { snapshot: snapshot(10) }),
  a('a1b', 'q1', 'Second version [P1].', { snapshot: snapshot(3, { regeneratedFrom: 'a1' }) }),
  q('q2', 'a1', 'And repositories?'),
  a('a2', 'q2', 'Repositories load aggregates [P1].'),
  q('q3', 'a1', 'And factories?'),
  a('a3', 'q3', 'Factories build aggregates [P1].'),
]

function renderTree(activeLeafId: string) {
  server.use(
    http.get('/api/models', () =>
      HttpResponse.json({
        profile: 'stub',
        strictVendors: false,
        vendors: [],
        roleSwitches: [],
    roleEffects: [],
        substitutions: [],
        models: [],
        classification: { substituted: false },
      }),
    ),
    http.post('/api/scopes/resolve', async ({ request }) =>
      HttpResponse.json(resolutionFor((await request.json()) as ScopeDocument)),
    ),
  )
  let leaf = activeLeafId
  const selected: string[] = []
  server.use(
    http.get('/api/conversations/conv-1', () => HttpResponse.json(detail(tree, { activeLeafId: leaf }))),
    http.put('/api/conversations/conv-1/active-leaf', async ({ request }) => {
      const { messageId } = (await request.json()) as { messageId: string }
      selected.push(messageId)
      // the service shows the newest leaf below the chosen message
      leaf = { q2: 'a2', q3: 'a3', a1: 'a3', a1b: 'a1b' }[messageId] ?? messageId
      return HttpResponse.json({ ...detail(tree).conversation, activeLeafId: leaf })
    }),
  )
  renderRoutes({ '/conversations/:conversationId': <ConversationPage /> }, '/conversations/conv-1')
  return { selected }
}

describe('ConversationPage: the message tree', () => {
  it('shows a switcher on the question that has another branch and on the answer that has another version', async () => {
    renderTree('a2')

    await screen.findAllByTestId('answer')
    const positions = screen.getAllByTestId('branch-position').map((p) => p.textContent)
    // q1 has no sibling; a1 has a regeneration (1 / 2); q2 is the first of two branches (1 / 2); a2 stands alone
    expect(positions).toEqual(['1 / 2', '1 / 2'])
    const answers = screen.getAllByTestId('answer-block')
    expect(within(answers[0]!).getByTestId('branch-position')).toHaveTextContent('1 / 2')
    expect(within(answers[1]!).queryByTestId('branch-switcher')).not.toBeInTheDocument()
    const questions = screen.getAllByTestId('question-block')
    expect(within(questions[1]!).getByTestId('branch-position')).toHaveTextContent('1 / 2')
  })

  it('switching to the other branch asks the service for that path and shows it', async () => {
    const user = userEvent.setup()
    const { selected } = renderTree('a2')
    await screen.findAllByTestId('answer')

    await user.click(within(screen.getAllByTestId('question-block')[1]!).getByTestId('branch-next'))

    await waitFor(() => expect(selected).toEqual(['q3']))
    expect(await screen.findByText('And factories?')).toBeInTheDocument()
    expect(screen.queryByText('And repositories?')).not.toBeInTheDocument()
    expect(screen.getAllByTestId('branch-position').map((p) => p.textContent)).toEqual(['1 / 2', '2 / 2'])
  })

  it('switching to another version of an answer shows that version', async () => {
    const user = userEvent.setup()
    const { selected } = renderTree('a2')
    await screen.findAllByTestId('answer')

    await user.click(within(screen.getAllByTestId('answer-block')[0]!).getByTestId('branch-next'))

    await waitFor(() => expect(selected).toEqual(['a1b']))
    expect(await screen.findByText(/Second version/)).toBeInTheDocument()
    expect(screen.queryByText(/First version/)).not.toBeInTheDocument()
    expect(screen.queryByText('And repositories?')).not.toBeInTheDocument()
  })

  it('compares two versions with the settings each was made with and what differs', async () => {
    const user = userEvent.setup()
    renderTree('a1b')
    await screen.findAllByTestId('answer')

    await user.click(screen.getByTestId('compare-toggle'))

    expect(screen.getByTestId('compare-diff')).toHaveTextContent('Passages: 3 → 10')
    const versions = screen.getAllByTestId('compare-version')
    expect(versions).toHaveLength(2)
    expect(versions[0]).toHaveTextContent('Version 2 (shown above)')
    expect(versions[0]).toHaveTextContent('top 3 passages')
    expect(versions[1]).toHaveTextContent('Version 1')
    expect(versions[1]).toHaveTextContent('top 10 passages')
    expect(versions[1]).toHaveTextContent('First version')
  })

  it('"Branch from here" asks the next question after that answer, as a new branch', async () => {
    const user = userEvent.setup()
    const asked: AskBody[] = []
    server.use(
      http.post('/api/conversations/conv-1/messages', async ({ request }) => {
        asked.push((await request.json()) as AskBody)
        return sseResponse(answerEvents(), 11)
      }),
    )
    renderTree('a2')
    await screen.findAllByTestId('answer')

    await user.click(within(screen.getAllByTestId('answer-block')[0]!).getByTestId('branch-from-here'))
    expect(screen.getByTestId('branch-banner')).toHaveTextContent('a new question after this answer')
    await user.type(screen.getByTestId('composer-text'), 'A different direction?')
    await user.click(screen.getByTestId('composer-send'))

    await waitFor(() => expect(asked).toHaveLength(1))
    expect(asked[0]).toMatchObject({ text: 'A different direction?', parentId: 'a1' })
    await waitFor(() => expect(screen.queryByTestId('branch-banner')).not.toBeInTheDocument())
  })

  it('"Edit and ask again" on the first question starts another first question at the root', async () => {
    const user = userEvent.setup()
    const asked: AskBody[] = []
    server.use(
      http.post('/api/conversations/conv-1/messages', async ({ request }) => {
        asked.push((await request.json()) as AskBody)
        return sseResponse(answerEvents(), 11)
      }),
    )
    renderTree('a2')
    await screen.findAllByTestId('answer')

    await user.click(within(screen.getAllByTestId('question-block')[0]!).getByTestId('edit-question'))
    expect(screen.getByTestId('composer-text')).toHaveValue('What is an aggregate?')
    await user.clear(screen.getByTestId('composer-text'))
    await user.type(screen.getByTestId('composer-text'), 'What is a value object?')
    await user.click(screen.getByTestId('composer-send'))

    await waitFor(() => expect(asked).toHaveLength(1))
    expect(asked[0]).toMatchObject({ text: 'What is a value object?', atRoot: true })
    expect(asked[0]!.parentId).toBeUndefined()
  })

  it('"Edit and ask again" on a later question asks after the answer before it', async () => {
    const user = userEvent.setup()
    const asked: AskBody[] = []
    server.use(
      http.post('/api/conversations/conv-1/messages', async ({ request }) => {
        asked.push((await request.json()) as AskBody)
        return sseResponse(answerEvents(), 11)
      }),
    )
    renderTree('a2')
    await screen.findAllByTestId('answer')

    await user.click(within(screen.getAllByTestId('question-block')[1]!).getByTestId('edit-question'))
    await user.click(screen.getByTestId('composer-send'))

    await waitFor(() => expect(asked).toHaveLength(1))
    expect(asked[0]).toMatchObject({ text: 'And repositories?', parentId: 'a1' })
  })

  it('regenerating sends only what the owner changed to the answer, and shows the new answer being written', async () => {
    const user = userEvent.setup()
    const bodies: { settings?: ConversationSettings }[] = []
    server.use(
      http.post('/api/messages/a1/regenerate', async ({ request }) => {
        bodies.push((await request.json()) as never)
        return sseResponse(answerEvents(), 11)
      }),
    )
    renderTree('a1')
    await screen.findAllByTestId('answer')

    await user.click(within(screen.getAllByTestId('answer-block')[0]!).getByTestId('regenerate'))
    const dialog = await screen.findByTestId('regenerate-dialog')
    const limit = within(dialog).getByTestId('regen-limit')
    await user.clear(limit)
    await user.type(limit, '4')
    await user.click(within(dialog).getByTestId('regen-submit'))

    await waitFor(() => expect(bodies).toHaveLength(1))
    expect(bodies[0]!.settings?.retrieval?.limit).toBe(4)
    // nothing else changed: grounding and model are not sent, so they stay as the answer had them
    expect(bodies[0]!.settings?.grounding).toBeUndefined()
    expect(bodies[0]!.settings?.model).toBeUndefined()
    // the stream's answer is shown without a second question bubble
    await waitFor(() => expect(screen.getAllByTestId('answer').length).toBeGreaterThan(0))
    expect(screen.getAllByTestId('question')).toHaveLength(1)
  })

  it('says when another answer is being written and disables the switchers meanwhile', async () => {
    const user = userEvent.setup()
    server.use(http.post('/api/messages/a1/regenerate', () => sseResponse(answerEvents().slice(0, 5), 11, true)))
    renderTree('a2')
    await screen.findAllByTestId('answer')

    await user.click(within(screen.getAllByTestId('answer-block')[0]!).getByTestId('regenerate'))
    await user.click(await screen.findByTestId('regen-submit'))

    await screen.findByTestId('answer-phase')
    expect(screen.getByTestId('edit-question')).toBeDisabled()
    expect(screen.queryByTestId('regenerate')).not.toBeInTheDocument() // the old answer is hidden while the new one is written
    expect(screen.queryByText('And repositories?')).not.toBeInTheDocument() // the path ends at the question being answered again
  })

  it('says when switching to another branch did not work, and why', async () => {
    const user = userEvent.setup()
    renderTree('a2')
    server.use(
      http.put('/api/conversations/conv-1/active-leaf', () =>
        HttpResponse.json({ code: 'ANSWER_IN_PROGRESS', detail: 'busy', status: 409 }, { status: 409 }),
      ),
    )
    await screen.findAllByTestId('answer')

    await user.click(within(screen.getAllByTestId('question-block')[1]!).getByTestId('branch-next'))

    expect(await screen.findByTestId('ask-problem')).toHaveTextContent('still answering')
    expect(screen.getByText('And repositories?')).toBeInTheDocument() // nothing moved
  })
})

describe('ConversationPage: a branch that was made again keeps how it was made', () => {
  const regenerated = [
    q('q1', null, 'What is an aggregate?'),
    a('a1', 'q1', 'First version [P1].', { snapshot: snapshot(10) }),
    a('a1b', 'q1', 'Second version [P1].', {
      snapshot: snapshot(3, {
        regeneratedFrom: 'a1',
        grounding: 'GENERAL',
        settings: { scope: { kind: 'LIBRARY' }, grounding: 'GENERAL', retrieval: { limit: 3 } },
      }),
    }),
  ]

  function renderBranch() {
    const asked: AskBody[] = []
    const patched: unknown[] = []
    server.use(
      http.get('/api/models', () =>
        HttpResponse.json({
          profile: 'stub',
          strictVendors: false,
          vendors: [],
          roleSwitches: [],
          substitutions: [],
          models: [],
          classification: { substituted: false },
        }),
      ),
      http.post('/api/scopes/resolve', async ({ request }) =>
        HttpResponse.json(resolutionFor((await request.json()) as ScopeDocument)),
      ),
      http.get('/api/conversations/conv-1', () => HttpResponse.json(detail(regenerated, { activeLeafId: 'a1b' }))),
      http.patch('/api/conversations/conv-1', async ({ request }) => {
        patched.push(await request.json())
        return HttpResponse.json(detail(regenerated).conversation)
      }),
      http.post('/api/conversations/conv-1/messages', async ({ request }) => {
        asked.push((await request.json()) as AskBody)
        return sseResponse(answerEvents(), 11)
      }),
    )
    renderRoutes({ '/conversations/:conversationId': <ConversationPage /> }, '/conversations/conv-1')
    return { asked, patched }
  }

  it('says beside the composer what the next question is asked with, and the composer stands for it', async () => {
    const user = userEvent.setup()
    renderBranch()

    const note = await screen.findByTestId('branch-settings')
    expect(note).toHaveTextContent('grounding general')
    expect(note).toHaveTextContent('top 3 passages')
    await user.click(screen.getByTestId('composer-settings-toggle'))
    expect(await screen.findByRole('radio', { name: /General/ })).toBeChecked()
  })

  it('asks without settings of its own when the owner changes nothing, and does not change the conversation', async () => {
    const user = userEvent.setup()
    const { asked, patched } = renderBranch()
    await screen.findByTestId('branch-settings')

    await user.type(screen.getByTestId('composer-text'), 'And factories?')
    await user.click(screen.getByTestId('composer-send'))

    await waitFor(() => expect(asked).toHaveLength(1))
    expect(asked[0]!.settings).toBeUndefined()
    expect(patched).toEqual([])
  })

  it('what the owner changes in the composer is for that question only: it goes with the question, not to the conversation', async () => {
    const user = userEvent.setup()
    const { asked, patched } = renderBranch()
    await screen.findByTestId('branch-settings')

    await user.click(screen.getByTestId('composer-settings-toggle'))
    await user.click(await screen.findByRole('radio', { name: /Strict library/ }))
    await user.type(screen.getByTestId('composer-text'), 'And factories?')
    await user.click(screen.getByTestId('composer-send'))

    await waitFor(() => expect(asked).toHaveLength(1))
    expect(asked[0]!.settings?.grounding).toBe('STRICT_LIBRARY')
    expect(patched).toEqual([])
  })
})
