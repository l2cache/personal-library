import type { Feature } from '../../app/routes'
import { LibraryPage } from './LibraryPage'

export const libraryFeature: Feature = {
  routes: [{ index: true, element: <LibraryPage /> }],
  nav: [{ to: '/', label: 'Library', placement: 'sidebar', end: true }],
}
