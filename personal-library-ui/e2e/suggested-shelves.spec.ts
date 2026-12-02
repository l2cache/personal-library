import { expect, test, type Page } from '@playwright/test'
import { testPdf } from './testPdf'

// The stub models propose the shelf "Computing / Software engineering" for every book whose profile names none of the
// owner's categories. The spec renames the shelf to a unique one before accepting, so the shared stack keeps proposing
// the original shelf to the books other specs add.

const unique = (prefix: string) => `${prefix}${Date.now()}${Math.random().toString(36).slice(2, 6)}`

const field = (page: Page, label: string) =>
  page.getByLabel(label, { exact: true }).and(page.locator('input:not([type="hidden"])'))

async function addBook(page: Page, title: string, author: string) {
  await page.goto('/')
  await page.getByRole('button', { name: 'Add book' }).click()
  await page.locator('input[type="file"]').setInputFiles({
    name: `${unique('shelf')}.pdf`,
    mimeType: 'application/pdf',
    buffer: testPdf({ pages: 4, romanPages: 0, runningText: true }),
  })
  await page.getByLabel('Title', { exact: true }).fill(title)
  const authors = field(page, 'Authors')
  await authors.fill(author)
  await authors.press('Enter')
  await page.getByRole('button', { name: 'Upload' }).click()
  await expect(page.getByTestId('upload-identified')).toContainText(title)
  await page.getByRole('button', { name: 'Close' }).click()
}

async function openBook(page: Page, title: string) {
  await page.goto('/')
  await page.getByTestId('book-card').filter({ hasText: title }).getByRole('link', { name: title, exact: true }).click()
  await expect(page.getByTestId('book-page-title')).toHaveText(title)
}

test('the owner accepts a suggested shelf, renamed, for all its books at once', async ({ page }) => {
  test.setTimeout(150_000)
  // The stub proposes the same shelf, "Computing / Software engineering", for every book, and a path that exists as a
  // category is not suggested. classify.spec.ts (which runs before this file) accepts that shelf on one book's page, so
  // the subcategory exists by now. This spec removes it through the API, the only way to get a fresh suggestion from
  // the stub, and then renames the shelf on accept so the stack is left without it again.
  const tree = (await (await page.request.get('/api/categories')).json()) as {
    items: { id: string; name: string; children: { id: string; name: string }[] }[]
  }
  for (const top of tree.items.filter((t) => t.name === 'Computing')) {
    for (const sub of top.children.filter((c) => c.name === 'Software engineering')) {
      expect((await page.request.delete(`/api/categories/${sub.id}`)).ok()).toBe(true)
    }
  }
  const titles = [`${unique('Shelfa')} Primer`, `${unique('Shelfb')} Primer`]
  for (const title of titles) {
    await addBook(page, title, unique('Shelver'))
  }
  for (const title of titles) {
    await openBook(page, title)
    await expect(page.getByTestId('category-suggestions')).toBeVisible({ timeout: 60_000 })
  }

  await page.goto('/categories')
  await page.getByTestId('suggested-categories-link').click()
  await expect(page.getByRole('heading', { name: 'Suggested categories' })).toBeVisible()
  const shelf = page.getByTestId('suggested-shelf').filter({ hasText: 'Computing / Software engineering' })
  await expect(shelf).toBeVisible()
  await expect(shelf.getByTestId('shelf-count')).toContainText('books')

  const parent = unique('Topic')
  const name = unique('Sub')
  await shelf.getByRole('button', { name: /^Rename shelf / }).click()
  await shelf.getByLabel('Category', { exact: true }).fill(parent)
  await shelf.getByLabel('Subcategory', { exact: true }).fill(name)
  await shelf.getByRole('button', { name: /under the new name/ }).click()
  await expect(page.getByTestId('suggested-shelf').filter({ hasText: 'Computing / Software engineering' })).toHaveCount(0)

  for (const title of titles) {
    await openBook(page, title)
    const category = page.getByTestId('book-category').filter({ hasText: name })
    await expect(category).toBeVisible()
    await expect(category).toHaveAttribute('data-source', 'USER')
    await expect(page.getByTestId('category-suggestions')).toHaveCount(0)
  }
})
