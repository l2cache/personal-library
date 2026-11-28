import type { Feature } from '../../app/routes'
import { SettingsPage } from './SettingsPage'

export const settingsFeature: Feature = {
  routes: [{ path: 'settings', element: <SettingsPage /> }],
  nav: [{ to: '/settings', label: 'Settings', placement: 'footer' }],
}
