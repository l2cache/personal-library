import type { Feature } from '../../app/routes'
import { DiscoveryPage } from './DiscoveryPage'

/** Discovery: where to start for a subject, what to read next and where the books speak of the same concept. */
export const discoveryFeature: Feature = {
  routes: [{ path: 'discovery', element: <DiscoveryPage /> }],
  nav: [{ to: '/discovery', label: 'Discovery', placement: 'sidebar' }],
}
