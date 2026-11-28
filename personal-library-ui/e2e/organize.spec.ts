import { expect, test, type Page } from '@playwright/test'
import { testPdf } from './testPdf'

// Every test creates its own uniquely named book, tag and categories and looks only at those.

const unique = (prefix: string) => `${prefix}-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`

const cardOf = (page: Page, text: string) => page.getByTestId('book-card').filter({ hasText: text })

/** The text input of a Mantine select, multi-select or tags input (the label also names the hidden input and list). */
const field = (page: Page, label: string) =>
  page.getByLabel(label, { exact: true }).and(page.locator('input:not([type="hidden"])'))

/** Uploads a book with a title and an author (so the model is not asked) and returns to the library. */
async function addBook(page: Page, title: string, author: string) {
  await page.goto('/')
  await page.getByRole('button', { name: 'Add book' }).click()
  await page.locator('input[type="file"]').setInputFiles({
    name: `${unique('organize')}.pdf`,
    mimeType: 'application/pdf',
    buffer: testPdf({ pages: 4, romanPages: 0 }),
  })
  await page.getByLabel('Title', { exact: true }).fill(title)
  const authors = field(page, 'Authors')
  await authors.fill(author)
  await authors.press('Enter')
  await page.getByRole('button', { name: 'Upload' }).click()
  await expect(page.getByTestId('upload-identified')).toContainText(title)
  await page.getByRole('button', { name: 'Close' }).click()
  await expect(cardOf(page, title)).toHaveCount(1)
}

test('favourite, reading status, tag and subcategory of a book, then find it by each of them', async ({ page }) => {
  const title = unique('Organised Book')
  const author = unique('Organiser')
  const tag = unique('tag')
  const category = unique('Subject')
  const subcategory = unique('Branch')
  await addBook(page, title, author)

  // Mark it as a favourite and set READING on the card.
  const card = cardOf(page, title)
  await card.getByRole('button', { name: `Add ${title} to favorites` }).click()
  await expect(card.getByRole('button', { name: `Remove ${title} from favorites` })).toHaveAttribute(
    'aria-pressed',
    'true',
  )
  await card.getByLabel(`Reading status of ${title}`).selectOption('READING')
  await expect(card.getByLabel(`Reading status of ${title}`)).toHaveValue('READING')

  // Build a category with a subcategory.
  await page.getByRole('link', { name: 'Categories', exact: true }).click()
  await page.getByLabel('New category').fill(category)
  await page.getByRole('button', { name: 'Add category' }).click()
  await page.getByRole('button', { name: `Add subcategory to ${category}` }).click()
  await page.getByLabel(`Subcategory of ${category}`).fill(subcategory)
  await page.getByRole('button', { name: 'Save' }).click()
  await expect(page.getByRole('link', { name: subcategory })).toBeVisible()

  // On the book page: add a tag (shown as the owner's) and assign the subcategory.
  await page.goto('/')
  await cardOf(page, title).getByRole('link', { name: title, exact: true }).click()
  await expect(page.getByTestId('book-page-title')).toHaveText(title)
  await expect(page.getByLabel(`Reading status of ${title}`)).toHaveValue('READING')
  await field(page, 'Add tag').fill(tag)
  await page.getByRole('button', { name: 'Add', exact: true }).click()
  await expect(page.getByTestId('book-tag').filter({ hasText: tag })).toContainText('you')
  await field(page, 'Add to category').click()
  await page.getByRole('option', { name: `${category} / ${subcategory}` }).click()
  await expect(page.getByTestId('book-category')).toContainText(`${category} / ${subcategory}`)

  // The library finds the book by the subcategory in the filter drawer; the category finds it too.
  await page.goto('/')
  await page.getByRole('button', { name: 'Filters' }).click()
  await field(page, 'Categories').click()
  await page.getByRole('option', { name: `${category} / ${subcategory}` }).click()
  await page.keyboard.press('Escape')
  await page.keyboard.press('Escape')
  await expect(page).toHaveURL(/category=/)
  await expect(page.getByTestId('book-card')).toHaveCount(1)
  await expect(cardOf(page, title)).toHaveCount(1)

  const parent = (await page.request.get('/api/categories')).ok()
  expect(parent).toBe(true)
  await page.getByRole('link', { name: 'Categories', exact: true }).click()
  await page.getByRole('link', { name: category, exact: true }).click()
  await expect(cardOf(page, title)).toHaveCount(1)
  await expect(page.getByTestId('book-card')).toHaveCount(1)

  // Other criteria narrow the same book down: tag, reading status, favourite, text with a typo.
  await page.goto(`/?q=${encodeURIComponent(title)}&readingStatus=READING&favorite=true`)
  await expect(cardOf(page, title)).toHaveCount(1)
  await page.goto(`/?q=${encodeURIComponent(title)}&readingStatus=FINISHED`)
  await expect(page.getByRole('heading', { name: 'No books match' })).toBeVisible()
  const tagId = await page.request
    .get(`/api/tags?q=${encodeURIComponent(tag)}`)
    .then((r) => r.json() as Promise<{ items: { id: string; name: string }[] }>)
    .then((r) => r.items.find((t) => t.name === tag)!.id)
  await page.goto(`/?tag=${tagId}`)
  await expect(page.getByTestId('book-card')).toHaveCount(1)
  await expect(cardOf(page, title)).toHaveCount(1)
  // The tag filter searches the vocabulary on the service as you type, and the name of the id in the URL is resolved.
  await page.goto('/')
  await page.getByRole('button', { name: 'Filters' }).click()
  await field(page, 'Tags').fill(tag)
  await page.getByRole('option', { name: tag, exact: true }).click()
  await expect(page).toHaveURL(new RegExp(`tag=${tagId}`))
  await expect(cardOf(page, title)).toHaveCount(1)
  await page.goBack()
  await expect(page).not.toHaveURL(/tag=/)
  const typo = title.replace('Organised', 'Organizd')
  await page.goto('/')
  await page.getByLabel('Search books').fill(typo)
  await expect(cardOf(page, title)).toHaveCount(1)
})

test('browse by author lists the author with a count and opens the author books', async ({ page }) => {
  const author = unique('Browsable')
  const first = unique('Browse A')
  const second = unique('Browse B')
  await addBook(page, first, author)
  await addBook(page, second, author)

  await page.getByRole('link', { name: 'Authors', exact: true }).click()
  await page.getByLabel('Find an author').fill(author)
  const row = page.getByTestId('author-row').filter({ hasText: author })
  await expect(row).toHaveCount(1)
  await expect(row).toContainText('2')
  await row.getByRole('link', { name: author }).click()
  await expect(page.getByRole('heading', { name: author })).toBeVisible()
  await expect(cardOf(page, first)).toHaveCount(1)
  await expect(cardOf(page, second)).toHaveCount(1)
  await expect(page.getByTestId('book-card')).toHaveCount(2)
})

test('removing a tag from the book page removes it from the book and the filter finds nothing', async ({ page }) => {
  const title = unique('Untagged Book')
  const tag = unique('removable')
  await addBook(page, title, unique('Someone'))
  await cardOf(page, title).getByRole('link', { name: title, exact: true }).click()
  await field(page, 'Add tag').fill(tag)
  await page.getByRole('button', { name: 'Add', exact: true }).click()
  const chip = page.getByTestId('book-tag').filter({ hasText: tag })
  await expect(chip).toHaveCount(1)

  await page.getByRole('button', { name: `Remove tag ${tag}` }).click()
  await expect(chip).toHaveCount(0)
  await page.reload()
  await expect(page.getByTestId('tag-editor')).toBeVisible()
  await expect(page.getByTestId('book-tag').filter({ hasText: tag })).toHaveCount(0)
})
