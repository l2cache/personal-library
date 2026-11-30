import { setupServer } from 'msw/node'
import {
  booksHandler,
  collectionHandlers,
  conversationDefaultsHandler,
  excerptPolicyHandler,
  knowledgeHandlers,
  organizationHandlers,
  processingHandler,
  systemInfoHandler,
  userSettingsHandlers,
} from './handlers'

export const server = setupServer(
  systemInfoHandler(),
  conversationDefaultsHandler(),
  excerptPolicyHandler(),
  ...userSettingsHandlers(),
  booksHandler(),
  processingHandler(),
  ...organizationHandlers(),
  ...collectionHandlers(),
  ...knowledgeHandlers(),
)
