import type { Feature } from '../../app/routes'
import { CollectionPage } from './CollectionPage'

/** Collections: the sidebar section lives in the shell (`CollectionsSidebar`); this is the page of one collection. */
export const collectionsFeature: Feature = {
  routes: [{ path: 'collections/:collectionId', element: <CollectionPage /> }],
  nav: [],
}
