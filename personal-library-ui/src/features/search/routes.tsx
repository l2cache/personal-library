import type { Feature } from '../../app/routes'
import { SearchPage } from './SearchPage'

/** Search inside books: pick a scope, ask, and get passages with their place in the book. */
export const searchFeature: Feature = {
  routes: [{ path: 'search', element: <SearchPage /> }],
  nav: [{ to: '/search', label: 'Search inside books', placement: 'sidebar' }],
}
