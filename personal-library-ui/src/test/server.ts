import { setupServer } from 'msw/node'
import { booksHandler, collectionHandlers, organizationHandlers, systemInfoHandler } from './handlers'

export const server = setupServer(
  systemInfoHandler(),
  booksHandler(),
  ...organizationHandlers(),
  ...collectionHandlers(),
)
