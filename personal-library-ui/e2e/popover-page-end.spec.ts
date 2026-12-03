import { expect, test, type Page } from '@playwright/test'
import { testPdf } from './testPdf'

// The Collections popover of the last book at the end of a long page must not make the page blink: a dropdown that
// grows the document, flips above the button, shrinks the document and flips back is a loop between the scroll position
// and the placement.

const unique = (prefix: string) => `${prefix}-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`

async function addBook(page: Page, title: string): Promise<string> {
  await page.goto('/')
  await page.getByRole('button', { name: 'Add book' }).click()
  await page.locator('input[type="file"]').setInputFiles({
    name: `${unique('popover')}.pdf`,
    mimeType: 'application/pdf',
    buffer: testPdf({ pages: 3, romanPages: 0 }),
  })
  await page.getByLabel('Title', { exact: true }).fill(title)
  const authors = page.getByLabel('Authors', { exact: true }).and(page.locator('input:not([type="hidden"])'))
  await authors.fill(unique('Writer'))
  await authors.press('Enter')
  await page.getByRole('button', { name: 'Upload' }).click()
  await expect(page.getByTestId('upload-identified')).toContainText(title)
  await page.getByRole('button', { name: 'Close' }).click()
  const card = page.getByTestId('book-card').filter({ hasText: title })
  await expect(card).toHaveCount(1)
  const href = await card.getByRole('link', { name: title, exact: true }).getAttribute('href')
  return href!.split('/').pop()!
}

test('the collections popover of the last book does not make the page blink at the end of the page', async ({ page }) => {
  const titles = [unique('Edge A'), unique('Edge B'), unique('Edge C')]
  const ids: string[] = []
  for (const title of titles) ids.push(await addBook(page, title))
  const created = await page.request.post('/api/collections', {
    data: { name: unique('Edge'), kind: 'MANUAL', description: null, criteria: null },
  })
  expect(created.ok()).toBe(true)
  const collection = (await created.json()) as { id: string; name: string }
  for (const id of ids) {
    const put = await page.request.put(`/api/collections/${collection.id}/books/${id}`, { data: { position: null } })
    expect(put.ok()).toBe(true)
  }

  // A window that is lower than the page, so that the page scrolls and the last card sits at its end.
  await page.setViewportSize({ width: 1280, height: 420 })
  await page.goto(`/collections/${collection.id}`)
  await expect(page.getByTestId('book-card')).toHaveCount(titles.length)
  const last = page.getByTestId('book-card').last()
  await last.scrollIntoViewIfNeeded()
  const heightClosed = await page.evaluate(() => document.documentElement.scrollHeight)
  await last.getByRole('button', { name: /to collections$/ }).click()
  await expect(page.getByTestId('add-to-collection')).toBeVisible()

  // Scroll down in steps and sample the document height and the dropdown position on every frame.
  const samples = await page.evaluate(async () => {
    const out: { height: number; top: number; scroll: number }[] = []
    const frame = () => new Promise<void>((resolve) => requestAnimationFrame(() => resolve()))
    for (let step = 0; step < 6; step++) {
      window.scrollBy(0, 300)
      for (let i = 0; i < 20; i++) {
        await frame()
        const dropdown = document.querySelector('[data-testid="add-to-collection"]')!.closest('.mantine-Popover-dropdown')!
        out.push({
          height: document.documentElement.scrollHeight,
          top: Math.round(dropdown.getBoundingClientRect().top),
          scroll: Math.round(window.scrollY),
        })
      }
    }
    return out
  })
  // Once the scrolling has settled (the last 20 frames) nothing moves any more, and during it the dropdown never
  // jumps between the two sides of its button.
  const settled = samples.slice(-20)
  expect(new Set(settled.map((s) => s.height)).size).toBe(1)
  expect(new Set(settled.map((s) => s.top)).size).toBe(1)
  expect(new Set(settled.map((s) => s.scroll)).size).toBe(1)
  const tops = samples.map((s) => s.top)
  // One jump is legitimate: the dropdown may flip once from below its button to above it when the button nears the
  // window's top; a loop would flip it on every other frame.
  let jumps = 0
  for (let i = 1; i < tops.length; i++) if (Math.abs(tops[i]! - tops[i - 1]!) > 40) jumps++
  expect(jumps, `dropdown jumped (viewport top) ${jumps} times: ${JSON.stringify(samples.slice(-40))}`).toBeLessThanOrEqual(1)
  // The dropdown does not lengthen the page, wherever it sits.
  expect(Math.max(...samples.map((s) => s.height))).toBe(heightClosed)
})
