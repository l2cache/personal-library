import { defineConfig } from '@playwright/test'

export default defineConfig({
  testDir: './e2e',
  timeout: 30_000,
  reporter: [['list'], ['html', { open: 'never' }]],
  use: {
    baseURL: process.env.PL_BASE_URL ?? 'http://localhost:8080',
    trace: 'retain-on-failure',
  },
})