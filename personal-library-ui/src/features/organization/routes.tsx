import type { Feature } from '../../app/routes'
import { CategoriesPage, CategoryPage } from './CategoryPages'

export const organizationFeature: Feature = {
  routes: [
    { path: 'categories', element: <CategoriesPage /> },
    { path: 'categories/:categoryId', element: <CategoryPage /> },
  ],
  nav: [{ to: '/categories', label: 'Categories', placement: 'sidebar' }],
}
