import { setupServer } from 'msw/node'
import { booksHandler, organizationHandlers, systemInfoHandler } from './handlers'

export const server = setupServer(systemInfoHandler(), booksHandler(), ...organizationHandlers())