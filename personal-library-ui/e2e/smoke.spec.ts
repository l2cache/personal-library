import { expect, test } from '@playwright/test'

test('opens into the library and shows system information', async ({ page }) => {
  await page.goto('/')

  await expect(page.getByRole('heading', { name: 'No books yet' })).toBeVisible()
  await expect(page.getByTestId('system-info')).toContainText('pgvector')
  await expect(page.getByTestId('system-info')).toContainText('model profile stub')
})