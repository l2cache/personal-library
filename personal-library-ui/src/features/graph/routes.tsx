import { Center, Loader } from '@mantine/core'
import { lazy, Suspense, type ReactNode } from 'react'
import type { Feature } from '../../app/routes'

// each graph screen is a chunk of its own: the drawing library is not part of the main bundle
const LibraryMapPage = lazy(() => import('./LibraryMapPage'))
const BookGraphPage = lazy(() => import('./BookGraphPage'))
const ConceptNeighbourhoodPage = lazy(() => import('./ConceptNeighbourhoodPage'))

function Loading({ children }: { children: ReactNode }) {
  return (
    <Suspense
      fallback={
        <Center mih={240}>
          <Loader />
        </Center>
      }
    >
      {children}
    </Suspense>
  )
}

/** The knowledge-graph screens: the library map, the reading order and concept map of a book, the neighbourhood of a concept. */
export const graphFeature: Feature = {
  routes: [
    {
      path: 'graph',
      element: (
        <Loading>
          <LibraryMapPage />
        </Loading>
      ),
    },
    {
      path: 'books/:bookId/graph',
      element: (
        <Loading>
          <BookGraphPage />
        </Loading>
      ),
    },
    {
      path: 'concepts/:conceptId/graph',
      element: (
        <Loading>
          <ConceptNeighbourhoodPage />
        </Loading>
      ),
    },
  ],
  nav: [{ to: '/graph', label: 'Library map', placement: 'sidebar' }],
}
