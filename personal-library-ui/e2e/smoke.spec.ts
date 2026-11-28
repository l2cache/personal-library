import { expect, test } from '@playwright/test'

test('opens into the library and shows system information', async ({ page }) => {
  await page.goto('/')

  // Other specs (which run before this one alphabetically) leave books in the shared library.
  await expect(page.getByRole('heading', { name: 'Library', exact: true })).toBeVisible()
  await expect(page.getByTestId('system-info')).toContainText('pgvector')
  await expect(page.getByTestId('system-info')).toContainText('model profile stub')
})