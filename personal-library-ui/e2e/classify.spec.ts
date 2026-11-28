import { expect, test, type Page } from '@playwright/test'
import { testPdf } from './testPdf'

// The stub models of the e2e stack propose up to three words of the title as tags, and choose the owner's category
// whose name is in the book's profile. Every test uses its own unique word, so it looks only at its own books.

const unique = (prefix: string) => `${prefix}${Date.now()}${Math.random().toString(36).slice(2, 6)}`

const field = (page: Page, label: string) =>
  page.getByLabel(label, { exact: true }).and(page.locator('input:not([type="hidden"])'))

async function addBook(page: Page, title: string, author: string) {
  await page.goto('/')
  await page.getByRole('button', { name: 'Add book' }).click()
  await page.locator('input[type="file"]').setInputFiles({
    name: `${unique('classify')}.pdf`,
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

test('the model tags and categorises a book, the owner keeps one tag, removes another, and a re-run respects both', async ({
  page,
}) => {
  const word = unique('Hopzzy')
  const category = word
  const title = `${word} Field Guide`
  const author = unique('Classifier')

  await page.goto('/categories')
  await page.getByLabel('New category').fill(category)
  await page.getByRole('button', { name: 'Add category' }).click()
  await expect(page.getByRole('link', { name: category, exact: true })).toBeVisible()

  await addBook(page, title, author)
  await openBook(page, title)

  // The classification runs after the upload; the tags and the category arrive without a reload.
  const stage = page.getByTestId('stage-CLASSIFY')
  await expect(stage.getByTestId('stage-status')).toHaveText('Done', { timeout: 60_000 })
  await expect(stage).toContainText('Tags and categories')
  await expect(stage.getByTestId('stage-enrichment')).toHaveText('does not hold up questions')

  const model = page.getByTestId('book-tag').filter({ hasText: word })
  await expect(model).toHaveAttribute('data-source', 'MODEL')
  await expect(model).toContainText('model')
  await expect(page.getByTestId('book-category')).toContainText(category)
  await expect(page.getByTestId('book-category')).toHaveAttribute('data-source', 'MODEL')

  // Provenance: the tag links to the call that decided it, and the call is in the log.
  const why = page.getByRole('link', { name: `Why tag ${word.charAt(0).toUpperCase()}${word.slice(1).toLowerCase()}` })
  await expect(why).toBeVisible()
  await why.click()
  await expect(page).toHaveURL(/\/system\/llm-calls\//)
  await page.goBack()

  // What the model did is explained on the page.
  await page.getByTestId('classification-details').locator('summary').click()
  await expect(page.getByTestId('classification-proposal').first()).toBeVisible()

  // Keeping a model tag makes it the owner's.
  await page.getByRole('button', { name: /^Keep tag / }).first().click()
  await expect(page.getByTestId('book-tag').filter({ hasText: 'you' }).first()).toHaveAttribute('data-source', 'USER')

  // Removing another one is remembered: the re-run does not add it again.
  const remaining = page.getByTestId('book-tag').and(page.locator('[data-source="MODEL"]'))
  const removedName = ((await remaining.first().textContent()) ?? '').split(' · ')[0]!.trim()
  await page.getByRole('button', { name: `Remove tag ${removedName}` }).click()
  await expect(page.getByTestId('rejected-tags')).toContainText(removedName)

  await page.getByTestId('reclassify').click()
  await expect(page.getByTestId('reclassify-queued')).toBeVisible()
  await expect(page.getByTestId('stage-CLASSIFY').getByTestId('stage-status')).toHaveText('Done', { timeout: 60_000 })
  await page.reload()
  await expect(page.getByTestId('rejected-tags')).toContainText(removedName)
  await expect(page.getByTestId('book-tag').filter({ hasText: `${removedName} ·` })).toHaveCount(0)
  await expect(page.getByTestId('book-tag').and(page.locator('[data-source="USER"]'))).not.toHaveCount(0)
})

test('a book that fits none of the categories gets a suggestion the owner accepts', async ({ page }) => {
  const word = unique('Quillz')
  const title = `${word} Primer`
  await addBook(page, title, unique('Suggester'))
  await openBook(page, title)

  // The stub proposes the shelf "Computing / Software engineering"; none of the owner's categories is in the profile.
  const suggestions = page.getByTestId('category-suggestions')
  await expect(suggestions).toBeVisible({ timeout: 60_000 })
  await expect(suggestions.getByTestId('category-suggestion-path').first()).toContainText('model')
  await suggestions.getByRole('button', { name: /^Accept category / }).first().click()

  await expect(page.getByTestId('book-category').first()).toBeVisible()
  await expect(page.getByTestId('book-category').first()).toHaveAttribute('data-source', 'USER')
  await expect(page.getByTestId('category-suggestions')).toHaveCount(0)
})
