import { expect, test } from '@playwright/test'
import { unique, uploadIndexedBook } from './books'

// The stub profile has two embedding spaces: stub/stub (1,024 dimensions) and stub/stub-wide (1,536). The spec leaves
// the stack on the first one and with no role switch, as other specs expect.

test('switches the embedding space with backfill and back again', async ({ page }) => {
  await page.goto('/settings')

  await expect(page.getByTestId('space-status-stub/stub')).toHaveText('active')
  await expect(page.getByTestId('spaces-cost-note')).toContainText('vendor bills')

  await page.getByTestId('activate-stub/stub-wide').click()
  // the library has few books: the switch may be over before the first poll, so wait for the end state
  await expect(page.getByTestId('space-status-stub/stub-wide')).toHaveText('active', { timeout: 90_000 })
  await expect(page.getByTestId('space-status-stub/stub')).toHaveText('inactive')

  await page.getByTestId('activate-stub/stub').click()
  await expect(page.getByTestId('space-status-stub/stub')).toHaveText('active', { timeout: 90_000 })
  await expect(page.getByTestId('space-status-stub/stub-wide')).toHaveText('inactive')
})

test('switches classification to OpenAI and back and sees the requested and the answering vendor', async ({ page }) => {
  await page.goto('/settings')
  const select = page.getByTestId('role-select-classification')
  const effect = page.getByTestId('role-effect-classification')

  await expect(page.getByTestId('role-classification')).toContainText('typesafe / jev-1.14.0')
  await select.selectOption('openai/gpt-6-luna')
  await expect(select).toHaveValue('openai/gpt-6-luna')
  // the stub profile answers every call itself; the request is what the switch changes
  await expect(page.getByTestId('role-classification')).toContainText('openai / gpt-6-luna')
  await expect(effect).not.toContainText('typesafe')
  await expect(page.getByTestId('classification-status')).toContainText('role switch')

  await select.selectOption('')
  await expect(select).toHaveValue('')
  await expect(page.getByTestId('role-classification')).toContainText('typesafe / jev-1.14.0')
  await expect(page.getByTestId('classification-status')).not.toContainText('role switch')
})

test('deletes the vectors of an inactive space and fills it again on the next switch', async ({ page }) => {
  await uploadIndexedBook(page, unique('Delete space book'))
  await page.goto('/settings')
  await page.getByTestId('activate-stub/stub-wide').click()
  await expect(page.getByTestId('space-status-stub/stub-wide')).toHaveText('active', { timeout: 90_000 })
  await expect(page.getByTestId('delete-stub/stub-wide')).toHaveCount(0)

  await page.getByTestId('delete-stub/stub').click()
  await expect(page.getByTestId('delete-counts')).toContainText('chunk vectors')
  await expect(page.getByRole('dialog')).toContainText("embedding the whole library again, at the vendor's cost")
  await page.getByTestId('confirm-delete').click()
  await expect(page.getByTestId('delete-result')).toContainText('Deleted stub/stub')
  await expect(page.getByTestId('delete-stub/stub')).toHaveCount(0)

  await page.getByTestId('activate-stub/stub').click()
  await expect(page.getByTestId('space-status-stub/stub')).toHaveText('active', { timeout: 90_000 })
  await expect(page.getByTestId('space-status-stub/stub-wide')).toHaveText('inactive')
})
