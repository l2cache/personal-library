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

test('tests the classification decisions in settings and reads the typed answers in the call log', async ({ page }) => {
  await page.goto('/settings')

  await expect(page.getByTestId('classification-status')).toContainText('Decision files request typesafe / jev-1.14.0')
  await expect(page.getByTestId('prompt-registry')).toContainText('system/ping-decision')
  await page.getByRole('button', { name: 'Test decisions typesafe' }).click()

  const result = page.getByTestId('test-result')
  await expect(result).toContainText('billing:')
  await expect(result).toContainText('requested typesafe / jev-1.14.0')
  await result.getByRole('link', { name: 'Open the call' }).click()

  await expect(page.getByTestId('llm-call-summary')).toContainText('classification / decision')
  await expect(page.getByTestId('llm-call-summary')).toContainText('system/ping-decision')
  const answers = page.getByTestId('decision-answers')
  await expect(answers.getByTestId('decision-models')).toContainText('requested typesafe / jev-1.14.0')
  await expect(answers.getByTestId('decision-answer-billing')).toContainText('probability of yes')
  await expect(answers.getByTestId('decision-answer-tone')).toContainText('confidence')
  await expect(answers.getByTestId('decision-answer-urgency')).toContainText('score')
  await expect(answers.getByText(/accepted/).first()).toBeVisible()
})
