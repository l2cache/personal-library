import { setupServer } from 'msw/node'
import { booksHandler, processingHandler, systemInfoHandler } from './handlers'

export const server = setupServer(systemInfoHandler(), booksHandler(), processingHandler())