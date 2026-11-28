import { expect, test, type Page } from '@playwright/test'
import { testPdf } from './testPdf'

// Every test creates its own uniquely named books, tag and collections and looks only at those.

const unique = (prefix: string) => `${prefix}-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`

const cardOf = (page: Page, text: string) => page.getByTestId('book-card').filter({ hasText: text })

const field = (page: Page, label: string) =>
  page.getByLabel(label, { exact: true }).and(page.locator('input:not([type="hidden"])'))

/** Uploads a book with a title and an author (so the model is not asked) and returns its id. */
async function addBook(page: Page, title: string, author: string): Promise<string> {
  await page.goto('/')
  await page.getByRole('button', { name: 'Add book' }).click()
  await page.locator('input[type="file"]').setInputFiles({
    name: `${unique('collections')}.pdf`,
    mimeType: 'application/pdf',
    buffer: testPdf({ pages: 3, romanPages: 0 }),
  })
  await page.getByLabel('Title', { exact: true }).fill(title)
  const authors = field(page, 'Authors')
  await authors.fill(author)
  await authors.press('Enter')
  await page.getByRole('button', { name: 'Upload' }).click()
  await expect(page.getByTestId('upload-identified')).toContainText(title)
  await page.getByRole('button', { name: 'Close' }).click()
  await expect(cardOf(page, title)).toHaveCount(1)
  const href = await cardOf(page, title).getByRole('link', { name: title, exact: true }).getAttribute('href')
  return href!.split('/').pop()!
}

async function tagBook(page: Page, bookId: string, name: string): Promise<string> {
  const response = await page.request.post(`/api/books/${bookId}/tags`, { data: { name } })
  expect(response.ok()).toBe(true)
  const body = (await response.json()) as { tags: { id: string; name: string }[] }
  return body.tags.find((t) => t.name === name)!.id
}

test('the same book goes into several collections from its cover and its page', async ({ page }) => {
  const title = unique('Collected Book')
  const names = [unique('Java'), unique('Architecture'), unique('DDD'), unique('Reading')]
  const bookId = await addBook(page, title, unique('Collector'))

  // From the cover: create the first collection in the menu, tick another that exists.
  await cardOf(page, title).getByRole('button', { name: `Add ${title} to collections` }).click()
  await page.getByRole('textbox', { name: 'New collection' }).fill(names[0]!)
  await page.getByRole('button', { name: 'Create and add' }).click()
  await expect(page.getByRole('checkbox', { name: names[0]! })).toBeChecked()
  await page.getByRole('textbox', { name: 'New collection' }).fill(names[1]!)
  await page.getByRole('button', { name: 'Create and add' }).click()
  await expect(page.getByRole('checkbox', { name: names[1]! })).toBeChecked()
  await page.keyboard.press('Escape')

  // From the book page: two more.
  await page.goto(`/books/${bookId}`)
  await page.getByRole('button', { name: `Add ${title} to collections` }).click()
  for (const name of names.slice(2)) {
    await page.getByRole('textbox', { name: 'New collection' }).fill(name)
    await page.getByRole('button', { name: 'Create and add' }).click()
    await expect(page.getByRole('checkbox', { name })).toBeChecked()
  }
  await page.keyboard.press('Escape')
  for (const name of names) {
    await expect(page.getByTestId('book-collections').getByRole('link', { name, exact: true })).toBeVisible()
  }

  // Every collection lists the book; the sidebar links them.
  for (const name of names) {
    await page.getByTestId('collections-sidebar').getByRole('link', { name }).click()
    await expect(page.getByTestId('collection-title')).toHaveText(name)
    await expect(cardOf(page, title)).toHaveCount(1)
  }

  // Taking it out of one leaves the other three.
  await page.getByTestId('collections-sidebar').getByRole('link', { name: names[0]! }).click()
  await page.getByRole('button', { name: `Remove ${title} from ${names[0]!}` }).click()
  await expect(page.getByRole('heading', { name: 'No books in this collection' })).toBeVisible()
  await page.goto(`/books/${bookId}`)
  await expect(page.getByTestId('book-collections').getByRole('link', { name: names[0]!, exact: true })).toHaveCount(0)
  await expect(page.getByTestId('book-collections').getByRole('link', { name: names[3]!, exact: true })).toBeVisible()
})

test('a smart collection saved from a search follows the books that match it', async ({ page }) => {
  const tag = unique('smart')
  const name = unique('Smart')
  const first = unique('Smart First')
  const second = unique('Smart Second')
  const firstId = await addBook(page, first, unique('Writer'))
  await tagBook(page, firstId, tag)
  const tagId = await page.request
    .get(`/api/tags?q=${encodeURIComponent(tag)}`)
    .then((r) => r.json() as Promise<{ items: { id: string; name: string }[] }>)
    .then((r) => r.items.find((t) => t.name === tag)!.id)

  // Search by the tag, save the search as a smart collection.
  await page.goto(`/?tag=${tagId}`)
  await expect(cardOf(page, first)).toHaveCount(1)
  await page.getByRole('button', { name: 'Save as smart collection' }).click()
  await page.getByLabel('Collection name').fill(name)
  await page.getByRole('button', { name: 'Save collection' }).click()
  await expect(page.getByTestId('collection-title')).toHaveText(name)
  await expect(page.getByText('Smart collection', { exact: true })).toBeVisible()
  await expect(cardOf(page, first)).toHaveCount(1)

  // A new matching book appears without touching the collection.
  const secondId = await addBook(page, second, unique('Writer'))
  await tagBook(page, secondId, tag)
  await page.getByTestId('collections-sidebar').getByRole('link', { name }).click()
  await expect(cardOf(page, second)).toHaveCount(1)
  await expect(cardOf(page, first)).toHaveCount(1)
  await expect(page.getByTestId('collection-count')).toHaveText('2 books')

  // Untagging removes a book from it.
  const untag = await page.request.delete(`/api/books/${firstId}/tags/${tagId}`)
  expect(untag.ok()).toBe(true)
  await page.reload()
  await expect(cardOf(page, first)).toHaveCount(0)
  await expect(cardOf(page, second)).toHaveCount(1)

  // Deleting the tag is shown, not hidden: the collection says part of its criteria is gone.
  const deleted = await page.request.delete(`/api/tags/${tagId}`)
  expect(deleted.ok()).toBe(true)
  await page.reload()
  await expect(page.getByTestId('collection-dangling')).toContainText('1 tag')
  // Dropping the only criterion would make the collection hold every book: the service refuses and says so.
  await page.getByRole('button', { name: 'Remove from criteria' }).click()
  await expect(page.getByTestId('collection-dangling')).toContainText('at least one criterion')
})
