import { expect, test, type Page } from '@playwright/test'
import { testPdf } from './testPdf'

// Every test uploads its own uniquely named book and looks only at that book's card.

const unique = (prefix: string) => `${prefix}-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`

async function openUpload(page: Page, name: string) {
  await page.goto('/')
  await page.getByRole('button', { name: 'Add book' }).click()
  await page
    .locator('input[type="file"]')
    .setInputFiles({ name, mimeType: 'application/pdf', buffer: testPdf({ pages: 4, romanPages: 0 }) })
}

/** A Mantine tags input: type each value and press Enter. */
async function addTags(page: Page, label: string, values: string[]) {
  const box = page.getByLabel(label, { exact: true }).and(page.locator('input:not([type="hidden"])'))
  for (const value of values) {
    await box.fill(value)
    await box.press('Enter')
  }
}

const cardOf = (page: Page, text: string) => page.getByTestId('book-card').filter({ hasText: text })

test('a book uploaded with title, author and details appears in the grid with its cover', async ({ page }) => {
  const title = unique('Catalogued Book')
  // A comma belongs to the name: it is one author, not two.
  const author = `${unique('Author')}, Jr.`
  await openUpload(page, `${unique('catalog')}.pdf`)
  await page.getByLabel('Title', { exact: true }).fill(title)
  await addTags(page, 'Authors', [author])
  await page.getByLabel('Table of contents pages').fill('2-3')
  await addTags(page, 'Tags', ['e2e-tag'])
  await page.getByLabel('Indexing mode').selectOption('BATCH')
  await page.getByRole('button', { name: 'Upload' }).click()
  await expect(page.getByTestId('upload-identified')).toContainText(`“${title}” by ${author}`)
  await page.getByRole('button', { name: 'Close' }).click()

  // The card shows the cover (page 1 rendered by the service), title, author and readiness.
  const card = cardOf(page, title)
  await expect(card).toHaveCount(1)
  await expect(card.getByTestId('book-authors')).toHaveText(author)
  await expect(card.getByTestId('readiness-badge')).toHaveText('Catalogued · indexing pending')
  const cover = card.getByRole('img', { name: `Cover of ${title}` })
  await expect.poll(() => cover.evaluate((img: HTMLImageElement) => img.complete && img.naturalWidth)).toBe(200)

  // The book page shows what was given, with provenance, and keeps the indexing plan.
  await card.getByRole('link', { name: title, exact: true }).click()
  await expect(page.getByTestId('book-page-title')).toHaveText(title)
  await expect(page.getByLabel('Title *')).toHaveValue(title)
  await expect(page.getByTestId('metadata-form').getByText('Entered by you').first()).toBeVisible()
  await expect(page.getByTestId('book-indexing-plan')).toContainText('batch')
  await expect(page.getByTestId('book-indexing-plan')).toContainText('PDF pages 2-3')
  await expect(page.getByTestId('tag-editor').getByText('e2e-tag · you')).toBeVisible()
  await expect(page.getByRole('img', { name: `Cover of ${title}` })).toBeVisible()

  // Correct the title; the grid follows.
  const corrected = `${title} corrected`
  await page.getByLabel('Title *').fill(corrected)
  await page.getByRole('button', { name: 'Save changes' }).click()
  await expect(page.getByTestId('metadata-saved')).toBeVisible()
  await expect(page.getByTestId('book-page-title')).toHaveText(corrected)

  // Read opens the reader on the first page.
  await page.getByRole('link', { name: 'Read', exact: true }).click()
  await expect(page).toHaveURL(/\/books\/[^/]+\/read\?page=1$/)
  await expect(page.getByTestId('pdf-page')).toHaveAttribute('data-rendered', 'true')
  await page.goto('/')
  await expect(cardOf(page, corrected)).toHaveCount(1)
})

test('without title and author the book is identified by the model and says so', async ({ page }) => {
  const name = unique('identify')
  await openUpload(page, `${name}.pdf`)
  await page.getByRole('button', { name: 'Upload' }).click()
  // The stub model names the book after its file and gives it "Stub Author".
  await expect(page.getByTestId('upload-identified')).toContainText(`“${name}” by Stub Author`)
  await page.getByRole('button', { name: 'Close' }).click()

  const card = cardOf(page, name)
  await expect(card.getByTestId('book-authors')).toHaveText('Stub Author')
  await card.getByRole('link', { name, exact: true }).click()
  await expect(page.getByTestId('metadata-form').getByText('Identified by the model').first()).toBeVisible()

  // The identification call is in the model call log.
  const response = await page.request.get('/api/llm-calls?purpose=IDENTIFY_BOOK&limit=200')
  const calls = (await response.json()) as { items: { bookId: string | null; promptId: string | null }[] }
  const bookId = page.url().split('/books/')[1]
  expect(calls.items.some((c) => c.bookId === bookId && c.promptId === 'catalog/identify-book')).toBe(true)
})

test('table of contents pages beyond the last page are rejected with an explanation and nothing is added', async ({
  page,
}) => {
  const name = unique('badtoc')
  await openUpload(page, `${name}.pdf`)
  await page.getByLabel('Table of contents pages').fill('2-99')
  await page.getByRole('button', { name: 'Upload' }).click()
  await expect(page.getByTestId('upload-error')).toContainText('beyond the last page (4)')
  await page.getByRole('button', { name: 'Cancel' }).click()
  await expect(cardOf(page, name)).toHaveCount(0)
})
