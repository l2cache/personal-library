import { setupServer } from 'msw/node'
import { booksHandler, organizationHandlers, processingHandler, systemInfoHandler } from './handlers'

export const server = setupServer(systemInfoHandler(), booksHandler(), processingHandler(), ...organizationHandlers())
