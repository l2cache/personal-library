import { setupServer } from 'msw/node'
import { booksHandler, systemInfoHandler } from './handlers'

export const server = setupServer(systemInfoHandler(), booksHandler())