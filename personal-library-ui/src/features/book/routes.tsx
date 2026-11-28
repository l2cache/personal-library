import type { Feature } from '../../app/routes'
import { BookPage } from './BookPage'

export const bookFeature: Feature = {
  routes: [{ path: 'books/:bookId', element: <BookPage /> }],
  nav: [],
}
