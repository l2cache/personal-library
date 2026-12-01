import { defineConfig } from '@playwright/test'

// Never a default: a spec run that forgot its target must not hit the real stack on 8080. e2e.ps1 sets PL_BASE_URL
// (the isolated stack of the instance) and PL_E2E_SCRIPT; whoever runs Playwright by hand sets PL_BASE_URL to an e2e
// stack explicitly.
const baseURL = process.env.PL_BASE_URL
if (!baseURL) {
  throw new Error(
    'PL_BASE_URL is not set: run the specs through personal-library-application/scripts/e2e.ps1, or set PL_BASE_URL to an isolated e2e stack explicitly.',
  )
}
if (/^https?:\/\/(localhost|127\.0\.0\.1)(:8080)?\/?$/.test(baseURL)) {
  throw new Error('PL_BASE_URL points at the real stack (port 8080): the specs write to it. Use an e2e stack.')
}
// The recreation specs restart containers through recreate.ps1 -E2e; they run only under e2e.ps1, which exports this marker.
const underE2eScript = process.env.PL_E2E_SCRIPT === '1'

export default defineConfig({
  testDir: './e2e',
  timeout: 30_000,
  // The specs share one stack and one library, so they run one after another.
  workers: 1,
  outputDir: process.env.PL_E2E_OUTPUT_DIR ?? 'test-results',
  reporter: [['list'], ['html', { open: 'never', outputFolder: process.env.PL_REPORT_DIR ?? 'playwright-report' }]],
  use: {
    baseURL,
    trace: 'retain-on-failure',
  },
  projects: [
    // Specs that need the freshly wiped e2e database ("No books yet"). They run first, before any other spec uploads a
    // book, and every other spec depends on this project; see documentation/testing/e2e.md.
    { name: 'fresh-database', testMatch: /fresh-database\/.*\.spec\.ts/ },
    { name: 'specs', testIgnore: /(fresh-database|recreation)\/|requirements-e2e\.spec\.ts/, dependencies: ['fresh-database'] },
    // The requirements end-to-end check (two phases with a recreation in between, driven by `e2e.ps1 -Scenario
    // requirements`, which sets PL_E2E_PHASE to 1 and 2 and runs only this project).
    ...(process.env.PL_E2E_SCENARIO === 'requirements'
      ? [{ name: 'requirements', testMatch: /requirements-e2e\.spec\.ts/ }]
      : []),
    // Specs that restart the stack (recreation with an empty cache); they run last, after every other spec.
    ...(underE2eScript
      ? [{ name: 'recreation', testMatch: /recreation\/.*\.spec\.ts/, dependencies: ['specs'] }]
      : []),
  ],
})
