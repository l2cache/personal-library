import { screen, within } from '@testing-library/react'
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
})
