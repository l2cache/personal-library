import { defineConfig } from '@playwright/test'

export default defineConfig({
  testDir: './e2e',
  timeout: 30_000,
  // The specs share one stack and one library, so they run one after another.
  workers: 1,
  reporter: [['list'], ['html', { open: 'never' }]],
  use: {
    baseURL: process.env.PL_BASE_URL ?? 'http://localhost:8080',
    trace: 'retain-on-failure',
  },
  projects: [
    // Specs that need the freshly wiped e2e database ("No books yet"). They run first, before any other spec uploads a
    // book, and every other spec depends on this project; see documentation/testing/e2e.md.
    { name: 'fresh-database', testMatch: /fresh-database\/.*\.spec\.ts/ },
    { name: 'specs', testIgnore: /(fresh-database|recreation)\//, dependencies: ['fresh-database'] },
    // Specs that restart the stack (recreation with an empty cache); they run last, after every other spec.
    { name: 'recreation', testMatch: /recreation\/.*\.spec\.ts/, dependencies: ['specs'] },
  ],
})
