import type { Feature } from '../../app/routes'
import { CategoriesPage, CategoryPage } from './CategoryPages'
import { SuggestedShelvesPage } from './SuggestedShelves'

export const organizationFeature: Feature = {
  routes: [
    { path: 'categories', element: <CategoriesPage /> },
    { path: 'categories/suggestions', element: <SuggestedShelvesPage /> },
    { path: 'categories/:categoryId', element: <CategoryPage /> },
  ],
  nav: [{ to: '/categories', label: 'Categories', placement: 'sidebar' }],
}
