import { expect, test } from '@playwright/test'

test('tests a model in settings and finds the call in the log', async ({ page }) => {
  await page.goto('/settings')

  await expect(page.getByTestId('prompt-registry')).toContainText('system/ping')
  await page.getByRole('button', { name: 'Test model anthropic' }).click()

  const result = page.getByTestId('test-result')
  await expect(result).toContainText('Answer: pong')
  await result.getByRole('link', { name: 'Open the call' }).click()

  await expect(page.getByTestId('llm-call-summary')).toContainText('system/ping')
  await expect(page.getByTestId('llm-call-summary')).toContainText('requested')
  await expect(page.getByTestId('response-text')).toContainText('pong')
  await expect(page.getByTestId('json-request')).toContainText('pong')

  await page.goto('/system/llm-calls')
  await expect(page.getByTestId('llm-call-list')).toContainText('settings.test-model')
})
