import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'
import type { ConversationListItem } from '../../api/client'
import { server } from '../../test/server'
import { ConversationsPage } from './ConversationsPage'
import { renderRoutes } from './testRender'

function item(overrides: Partial<ConversationListItem>): ConversationListItem {
  return {
    id: 'c1',
    title: 'Aggregates',
    createdAt: '2026-11-29T09:00:00Z',
    updatedAt: '2026-11-29T10:00:00Z',
    questions: 2,
    grounding: 'STRICT_LIBRARY',
    scopeKind: 'BOOK',
    ...overrides,
  }
}

describe('ConversationsPage', () => {
  it('lists the conversations as the service orders them with title, questions, grounding and scope', async () => {
    server.use(
      http.get('/api/conversations', () =>
        HttpResponse.json({
          items: [
            item({ id: 'c2', title: null, questions: 0, grounding: 'GENERAL', scopeKind: 'LIBRARY' }),
            item({ id: 'c1' }),
          ],
        }),
      ),
    )
    renderRoutes({ '/conversations': <ConversationsPage /> }, '/conversations')

    const rows = await screen.findAllByTestId('conversation-row')
    expect(rows).toHaveLength(2)
    expect(within(rows[0]!).getByTestId('conversation-title')).toHaveTextContent('Untitled conversation')
    expect(rows[0]).toHaveTextContent('General')
    expect(rows[0]).toHaveTextContent('Entire library')
    expect(within(rows[1]!).getByTestId('conversation-title')).toHaveAttribute('href', '/conversations/c1')
    expect(within(rows[1]!).getByTestId('conversation-questions')).toHaveTextContent('2')
    expect(rows[1]).toHaveTextContent('Strict library')
    expect(rows[1]).toHaveTextContent('One book')
  })

  it('offers a new conversation, also when there is none yet', async () => {
    server.use(http.get('/api/conversations', () => HttpResponse.json({ items: [] })))
    renderRoutes({ '/conversations': <ConversationsPage /> }, '/conversations')

    expect(await screen.findByTestId('conversations-empty')).toBeInTheDocument()
    expect(screen.getByTestId('new-conversation')).toHaveAttribute('href', '/conversations/new')
  })

  it('deletes a conversation after confirmation and reloads the list', async () => {
    let items = [item({})]
    const deleted: string[] = []
    server.use(
      http.get('/api/conversations', () => HttpResponse.json({ items })),
      http.delete('/api/conversations/c1', () => {
        deleted.push('c1')
        items = []
        return new HttpResponse(null, { status: 204 })
      }),
    )
    const confirm = window.confirm
    window.confirm = () => true
    renderRoutes({ '/conversations': <ConversationsPage /> }, '/conversations')

    try {
      await userEvent.setup().click(await screen.findByRole('button', { name: 'Delete Aggregates' }))
      expect(await screen.findByTestId('conversations-empty')).toBeInTheDocument()
      expect(deleted).toEqual(['c1'])
    } finally {
      window.confirm = confirm
    }
  })
  it('searches by text and order: the query goes to the service, and the matching message is shown', async () => {
    const seen: string[] = []
    server.use(
      http.get('/api/conversations', ({ request }) => {
        const url = new URL(request.url)
        seen.push(url.search)
        const q = url.searchParams.get('q')
        return HttpResponse.json({
          items: q
            ? [
                item({
                  id: 'c9',
                  title: 'Repositories',
                  snippet: '…a repository loads whole aggregates…',
                  lastQuestion: 'Newest',
                }),
              ]
            : [item({ lastQuestion: 'How does an aggregate guard its boundary?' })],
        })
      }),
    )
    const user = userEvent.setup()
    renderRoutes({ '/conversations': <ConversationsPage /> }, '/conversations')

    expect(await screen.findByTestId('conversation-last-question')).toHaveTextContent('How does an aggregate')
    await user.type(screen.getByTestId('conversation-search'), 'repository')
    expect(await screen.findByTestId('conversation-snippet')).toHaveTextContent('a repository loads whole aggregates')
    await user.click(screen.getByTestId('conversation-order'))
    await user.click(await screen.findByRole('option', { name: 'Title, A to Z' }))

    await waitFor(() => expect(seen.at(-1)).toBe('?q=repository&order=TITLE'))
    expect(seen[0]).toBe('')
  })

  it('says when a search finds nothing', async () => {
    server.use(
      http.get('/api/conversations', ({ request }) =>
        HttpResponse.json({ items: new URL(request.url).searchParams.get('q') ? [] : [item({})] }),
      ),
    )
    renderRoutes({ '/conversations': <ConversationsPage /> }, '/conversations')

    await userEvent.setup().type(await screen.findByTestId('conversation-search'), 'zzz')

    expect(await screen.findByTestId('conversations-empty')).toHaveTextContent('No conversation has that text.')
  })

  it('renames a conversation from the list', async () => {
    const renamed: unknown[] = []
    server.use(
      http.get('/api/conversations', () => HttpResponse.json({ items: [item({})] })),
      http.patch('/api/conversations/c1', async ({ request }) => {
        renamed.push(await request.json())
        return HttpResponse.json({ id: 'c1' })
      }),
    )
    const user = userEvent.setup()
    renderRoutes({ '/conversations': <ConversationsPage /> }, '/conversations')

    await user.click(await screen.findByTestId('rename-conversation'))
    const input = screen.getByTestId('rename-input')
    await user.clear(input)
    await user.type(input, 'Boundaries of aggregates')
    await user.click(screen.getByTestId('rename-save'))

    await waitFor(() => expect(renamed).toEqual([{ title: 'Boundaries of aggregates' }]))
  })

  it('says so when the list is cut at what the service shows', async () => {
    server.use(http.get('/api/conversations', () => HttpResponse.json({ items: [item({})], more: true })))
    renderRoutes({ '/conversations': <ConversationsPage /> }, '/conversations')

    expect(await screen.findByTestId('conversations-more')).toHaveTextContent(
      'Only the first 1 conversations are shown',
    )
  })

  it('warns in the confirmation that the citation links of the conversation stop working', async () => {
    server.use(http.get('/api/conversations', () => HttpResponse.json({ items: [item({})], more: false })))
    const asked: string[] = []
    const confirm = window.confirm
    window.confirm = (message?: string) => {
      asked.push(message ?? '')
      return false
    }
    renderRoutes({ '/conversations': <ConversationsPage /> }, '/conversations')

    try {
      await userEvent.setup().click(await screen.findByRole('button', { name: 'Delete Aggregates' }))
      expect(asked[0]).toContain('citation link lives as long as its conversation')
    } finally {
      window.confirm = confirm
    }
  })

  it('tells the owner when deleting or renaming did not work, and why', async () => {
    server.use(
      http.get('/api/conversations', () => HttpResponse.json({ items: [item({})], more: false })),
      http.delete('/api/conversations/c1', () =>
        HttpResponse.json(
          { code: 'CONVERSATION_NOT_FOUND', detail: 'No such conversation', status: 404 },
          { status: 404 },
        ),
      ),
      http.patch('/api/conversations/c1', () => HttpResponse.error()),
    )
    const confirm = window.confirm
    window.confirm = () => true
    const user = userEvent.setup()
    renderRoutes({ '/conversations': <ConversationsPage /> }, '/conversations')

    try {
      await user.click(await screen.findByRole('button', { name: 'Delete Aggregates' }))
      expect(await screen.findByTestId('conversation-delete-problem')).toHaveTextContent('no longer there')
      await user.click(screen.getByTestId('rename-conversation'))
      await user.type(screen.getByTestId('rename-input'), ' again')
      await user.click(screen.getByTestId('rename-save'))
      expect(await screen.findByTestId('rename-problem')).toHaveTextContent('could not be reached')
    } finally {
      window.confirm = confirm
    }
  })
})
