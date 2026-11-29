import type { Feature } from '../../app/routes'
import { ConversationPage } from './ConversationPage'
import { ConversationsPage } from './ConversationsPage'

/** Conversations: ask about the books, see the answer with its citations, open the passage behind each claim. */
export const conversationsFeature: Feature = {
  routes: [
    { path: 'conversations', element: <ConversationsPage /> },
    { path: 'conversations/:conversationId', element: <ConversationPage /> },
  ],
  nav: [{ to: '/conversations', label: 'Conversations', placement: 'sidebar' }],
}
