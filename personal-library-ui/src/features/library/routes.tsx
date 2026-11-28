import type { Feature } from '../../app/routes'
import { AuthorPage, AuthorsPage } from './AuthorsPage'
import { LibraryPage } from './LibraryPage'

export const libraryFeature: Feature = {
  routes: [
    { index: true, element: <LibraryPage /> },
    { path: 'authors', element: <AuthorsPage /> },
    { path: 'authors/:authorId', element: <AuthorPage /> },
  ],
  nav: [
    { to: '/', label: 'Library', placement: 'sidebar', end: true },
    { to: '/authors', label: 'Authors', placement: 'sidebar' },
  ],
}
