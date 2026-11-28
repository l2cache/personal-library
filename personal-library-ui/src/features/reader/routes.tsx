import type { Feature } from '../../app/routes'
import { ReaderPage } from './ReaderPage'

export const readerFeature: Feature = {
  routes: [{ path: 'books/:bookId/read', element: <ReaderPage /> }],
  nav: [],
}
