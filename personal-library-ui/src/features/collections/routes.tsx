import type { Feature } from '../../app/routes'
import { CollectionPage } from './CollectionPage'
import { CollectionsHint, CollectionsLayout } from './CollectionsLayout'

/** Collections: one nav item; the page is a list (always mounted) beside the selected collection. */
export const collectionsFeature: Feature = {
  routes: [
    {
      path: 'collections',
      element: <CollectionsLayout />,
      children: [
        { index: true, element: <CollectionsHint /> },
        { path: ':collectionId', element: <CollectionPage /> },
      ],
    },
  ],
  nav: [{ to: '/collections', label: 'Collections', placement: 'sidebar' }],
}
