import { setupServer } from 'msw/node'
import {
  booksHandler,
  collectionHandlers,
  conversationDefaultsHandler,
  excerptPolicyHandler,
  organizationHandlers,
  processingHandler,
  systemInfoHandler,
} from './handlers'

export const server = setupServer(
  systemInfoHandler(),
  conversationDefaultsHandler(),
  excerptPolicyHandler(),
  booksHandler(),
  processingHandler(),
  ...organizationHandlers(),
  ...collectionHandlers(),
)
