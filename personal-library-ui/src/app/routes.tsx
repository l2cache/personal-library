import type { RouteObject } from 'react-router'
import { bookFeature } from '../features/book/routes'
import { collectionsFeature } from '../features/collections/routes'
import { conversationsFeature } from '../features/conversations/routes'
import { discoveryFeature } from '../features/discovery/routes'
import { graphFeature } from '../features/graph/routes'
import { libraryFeature } from '../features/library/routes'
import { organizationFeature } from '../features/organization/routes'
import { readerFeature } from '../features/reader/routes'
import { searchFeature } from '../features/search/routes'
import { llmCallsFeature } from '../features/system/routes'
import { settingsFeature } from '../features/settings/routes'

/** A link in the sidebar or the footer of the shell. */
export interface NavItem {
  to: string
  label: string
  placement: 'sidebar' | 'footer'
  /** Match the link only on the exact path. */
  end?: boolean
}

/** What a feature contributes to the application: its routes and its navigation entries. */
export interface Feature {
  routes: RouteObject[]
  nav: NavItem[]
}

/**
 * The features of the application, one line each. A feature owns its routes and nav items in
 * `features/<name>/routes.tsx`; nothing else in `app/` needs to change when a feature is added.
 */
const features: Feature[] = [
  libraryFeature,
  organizationFeature,
  collectionsFeature,
  bookFeature,
  readerFeature,
  searchFeature,
  conversationsFeature,
  discoveryFeature,
  graphFeature,
  llmCallsFeature,
  settingsFeature,
]

export const featureRoutes: RouteObject[] = features.flatMap((feature) => feature.routes)
export const navItems: NavItem[] = features.flatMap((feature) => feature.nav)
