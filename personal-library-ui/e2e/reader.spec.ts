import { expect, test, type Page } from '@playwright/test'
import { testPdf, writeLargeTestPdf } from './testPdf'

async function upload(page: Page, file: string | { name: string; mimeType: string; buffer: Buffer }) {
  await page.goto('/')
  await page.getByRole('button', { name: 'Add book' }).click()
  await page.locator('input[type="file"]').setInputFiles(file)
  await page.getByRole('button', { name: 'Upload' }).click()
  await expect(page.getByTestId('upload-success')).toBeVisible({ timeout: 120_000 })
  await page.getByRole('button', { name: 'Close' }).click()
}

async function bookIdByName(page: Page, name: string): Promise<string> {
  const books = (await (await page.request.get('/api/books')).json()) as { id: string; originalFilename: string }[]
  const book = books.find((b) => b.originalFilename === name)
  if (!book) throw new Error(`Book ${name} not found`)
  return book.id
}

test('opens a book at ?page=5 and shows the printed label next to the PDF page', async ({ page }) => {
  const name = `reader-${Date.now()}.pdf`
  await upload(page, { name, mimeType: 'application/pdf', buffer: testPdf({ pages: 8, romanPages: 3 }) })

  // The Read action of the library opens the reader on the first page.
  await page.getByTestId('book-list').getByRole('row', { name: new RegExp(name) }).getByRole('link', { name: /Read/ }).click()
  await expect(page).toHaveURL(/\/books\/[^/]+\/read/)
  await expect(page.getByTestId('pdf-page')).toHaveAttribute('data-rendered', 'true')
  await expect(page.getByTestId('page-indicator')).toHaveText('p. i · PDF 1')

  // Deep link to page 5: PDF page 5 is printed page 2 (three roman pages come first).
  const bookId = await bookIdByName(page, name)
  await page.goto(`/books/${bookId}/read?page=5`)
  const pdfPage = page.getByTestId('pdf-page')
  await expect(pdfPage).toHaveAttribute('data-page-number', '5')
  await expect(pdfPage).toHaveAttribute('data-rendered', 'true')
  await expect(page.getByTestId('page-indicator')).toHaveText('p. 2 · PDF 5')
  await expect(page.getByTestId('text-layer')).toContainText('Page 5')

  await page.getByRole('button', { name: 'Next' }).click()
  await expect(page).toHaveURL(/page=6/)
  await expect(page.getByTestId('page-indicator')).toHaveText('p. 3 · PDF 6')
  await expect(pdfPage).toHaveAttribute('data-rendered', 'true')

  await page.getByRole('button', { name: 'Zoom in' }).click()
  await expect(page.getByTestId('zoom-level')).toHaveText('125%')
})

test('renders the first page of a large book through 206 Range responses without fetching the whole file', async ({
  page,
}) => {
  test.setTimeout(240_000)
  const size = 150 * 1024 * 1024
  const large = await writeLargeTestPdf({ pages: 4, romanPages: 0, paddingBytes: size })
  const name = large.path.split(/[\\/]/).pop()!
  await upload(page, large.path)
  const bookId = await bookIdByName(page, name)

  // Observe the network the way DevTools does: status and Range per request, and the bytes that really arrived
  // (a request pdf.js starts without Range and cancels once it knows the server supports ranges may announce the
  // whole file in Content-Length but only a few chunks are ever received).
  const cdp = await page.context().newCDPSession(page)
  await cdp.send('Network.enable')
  const requests = new Map<string, { status?: number; range?: string; received: number }>()
  const fileRequests = new Set<string>()
  cdp.on('Network.requestWillBeSent', (event) => {
    if (new URL(event.request.url, 'http://x').pathname === `/api/books/${bookId}/file`) {
      fileRequests.add(event.requestId)
      requests.set(event.requestId, { range: event.request.headers['Range'] ?? event.request.headers['range'], received: 0 })
    }
  })
  cdp.on('Network.responseReceived', (event) => {
    const entry = requests.get(event.requestId)
    if (entry) entry.status = event.response.status
  })
  cdp.on('Network.dataReceived', (event) => {
    const entry = requests.get(event.requestId)
    if (entry) entry.received += event.dataLength
  })

  await page.goto(`/books/${bookId}/read?page=1`)
  await expect(page.getByTestId('pdf-page')).toHaveAttribute('data-rendered', 'true', { timeout: 60_000 })
  await expect(page.getByTestId('text-layer')).toContainText('Page 1')
  await page.waitForTimeout(1500) // any background fetching would show up now

  const observed = [...requests.values()]
  const received = observed.reduce((sum, r) => sum + r.received, 0)
  console.log(`large book of ${large.size} bytes: ${received} bytes received`, JSON.stringify(observed))
  expect(observed.some((r) => r.status === 206 && r.range?.startsWith('bytes='))).toBe(true)
  // The first page needs the start and the end of the file (xref), a few hundred KiB at most.
  expect(received).toBeLessThan(large.size * 0.02)
})
