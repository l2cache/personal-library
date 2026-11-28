import { setupServer } from 'msw/node'
import { systemInfoHandler } from './handlers'

export const server = setupServer(systemInfoHandler())