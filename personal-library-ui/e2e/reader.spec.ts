import { expect, test, type Page } from '@playwright/test'
import { testPdf, writeLargeTestPdf } from './testPdf'

// Every test uploads its own uniquely named book and looks only at that book.

async function upload(page: Page, file: string | { name: string; mimeType: string; buffer: Buffer }) {
  await page.goto('/')
  await page.getByRole('button', { name: 'Add book' }).click()
  await page.locator('input[type="file"]').setInputFiles(file)
  await page.getByRole('button', { name: 'Upload' }).click()
  await expect(page.getByTestId('upload-success')).toBeVisible({ timeout: 120_000 })
  await page.getByRole('button', { name: 'Close' }).click()
}

async function uploadSample(page: Page, options: Parameters<typeof testPdf>[0]) {
  const name = `reader-${Date.now()}-${Math.random().toString(36).slice(2, 8)}.pdf`
  await upload(page, { name, mimeType: 'application/pdf', buffer: testPdf(options) })
  return { name, bookId: await bookIdByName(page, name) }
}

async function bookIdByName(page: Page, name: string): Promise<string> {
  const { items } = (await (await page.request.get('/api/books?limit=200')).json()) as {
    items: { id: string; originalFilename: string }[]
  }
  const book = items.find((b) => b.originalFilename === name)
  if (!book) throw new Error(`Book ${name} not found`)
  return book.id
}

const renderedPage = (page: Page) => page.getByTestId('pdf-page')

test('opens a book at ?page=5 and shows the printed label next to the PDF page', async ({ page }) => {
  const { name, bookId } = await uploadSample(page, { pages: 8, romanPages: 3 })
  await page.goto('/')

  // The Read action of the library opens the reader on the first page.
  await page
    .getByTestId('book-card')
    .filter({ hasText: name.replace(/\.pdf$/, '') })
    .getByRole('link', { name: /^Read/ })
    .click()
  await expect(page).toHaveURL(/\/books\/[^/]+\/read\?page=1$/)
  await expect(renderedPage(page)).toHaveAttribute('data-rendered', 'true')
  await expect(page.getByTestId('page-indicator')).toHaveText('p. i · PDF 1')

  // Deep link to page 5: PDF page 5 is printed page 2 (three roman pages come first).
  await page.goto(`/books/${bookId}/read?page=5`)
  await expect(renderedPage(page)).toHaveAttribute('data-page-number', '5')
  await expect(renderedPage(page)).toHaveAttribute('data-rendered', 'true')
  await expect(page.getByTestId('page-indicator')).toHaveText('p. 2 · PDF 5')
  await expect(page.getByTestId('text-layer')).toContainText('Page 5')

  await page.getByRole('button', { name: 'Next' }).click()
  await expect(page).toHaveURL(/page=6/)
  await expect(page.getByTestId('page-indicator')).toHaveText('p. 3 · PDF 6')

  await page.getByRole('button', { name: 'Zoom in' }).click()
  await expect(page.getByTestId('zoom-level')).toHaveText('125%')
})

test('page navigation: history, invalid page, keyboard, page box', async ({ page }) => {
  const { bookId } = await uploadSample(page, { pages: 8, romanPages: 3 })

  // An invalid page is replaced by the page that is shown.
  await page.goto(`/books/${bookId}/read?page=99`)
  await expect(page).toHaveURL(/page=1$/)
  await page.goto(`/books/${bookId}/read?page=abc`)
  await expect(page).toHaveURL(/page=1$/)

  await page.goto(`/books/${bookId}/read?page=2`)
  await expect(page.getByTestId('page-indicator')).toHaveText('p. ii · PDF 2')

  // Next adds history entries: Back steps through the visited pages. The indicator is awaited before each key press:
  // it changes only after React has rendered the new page, which is when the key handler knows the current page.
  const indicator = page.getByTestId('page-indicator')
  await page.getByRole('button', { name: 'Next' }).click()
  await expect(indicator).toHaveText('p. iii · PDF 3')
  await page.keyboard.press('ArrowRight')
  await expect(indicator).toHaveText('p. 1 · PDF 4')
  await page.keyboard.press('PageUp')
  await expect(indicator).toHaveText('p. iii · PDF 3')
  await page.goBack()
  await expect(indicator).toHaveText('p. 1 · PDF 4')
  await page.goBack()
  await expect(indicator).toHaveText('p. iii · PDF 3')
  await expect(page).toHaveURL(/page=3/)

  // The page box commits on Enter, not on every key; arrow keys inside it do not turn pages.
  const box = page.getByLabel('Go to PDF page')
  await box.fill('')
  await box.pressSequentially('7')
  await expect(page).toHaveURL(/page=3/)
  await box.press('ArrowLeft')
  await expect(page).toHaveURL(/page=3/)
  await box.press('Enter')
  await expect(page).toHaveURL(/page=7/)
  await expect(page.getByTestId('page-indicator')).toHaveText('p. 4 · PDF 7')
})

/** Measures the text layer against the rendered page: sizes, and the span against the glyphs drawn on the canvas. */
async function measure(page: Page) {
  return page.evaluate(() => {
    const canvas = document.querySelector<HTMLCanvasElement>('[data-testid="pdf-page"] canvas')!
    const layer = document.querySelector<HTMLElement>('[data-testid="text-layer"]')!
    const span = [...layer.querySelectorAll('span')].find((s) => s.textContent?.startsWith('Page'))!
    const canvasBox = canvas.getBoundingClientRect()
    const layerBox = layer.getBoundingClientRect()
    const spanBox = span.getBoundingClientRect()

    const { data } = canvas.getContext('2d')!.getImageData(0, 0, canvas.width, canvas.height)
    let minX = canvas.width
    let minY = canvas.height
    let maxX = -1
    let maxY = -1
    for (let y = 0; y < canvas.height; y++) {
      for (let x = 0; x < canvas.width; x++) {
        const i = (y * canvas.width + x) * 4
        if (data[i + 3]! > 128 && data[i]! + data[i + 1]! + data[i + 2]! < 384) {
          minX = Math.min(minX, x)
          maxX = Math.max(maxX, x)
          minY = Math.min(minY, y)
          maxY = Math.max(maxY, y)
        }
      }
    }
    const kx = canvasBox.width / canvas.width
    const ky = canvasBox.height / canvas.height
    const rect = (l: number, t: number, w: number, h: number) => ({ left: l, top: t, width: w, height: h })
    return {
      canvas: rect(canvasBox.left, canvasBox.top, canvasBox.width, canvasBox.height),
      layer: rect(layerBox.left, layerBox.top, layerBox.width, layerBox.height),
      span: rect(spanBox.left, spanBox.top, spanBox.width, spanBox.height),
      fontSize: parseFloat(getComputedStyle(span).fontSize),
      ink: maxX < 0 ? null : rect(canvasBox.left + minX * kx, canvasBox.top + minY * ky, (maxX - minX + 1) * kx, (maxY - minY + 1) * ky),
    }
  })
}

test('text layer is sized and placed over the glyphs at every zoom and for a rotated page', async ({ page }) => {
  // Page 2 is /Rotate 90. The 300 x 450 pt pages are 400 x 600 px at 100 % (actual size, 96 dpi).
  const { bookId } = await uploadSample(page, { pages: 2, romanPages: 0, rotatedPages: [2] })

  for (const zoom of [1, 1.25]) {
    for (const pdfPage of [1, 2]) {
      await page.goto(`/books/${bookId}/read?page=${pdfPage}`)
      if (zoom === 1.25) await page.getByRole('button', { name: 'Zoom in' }).click()
      await expect(page.getByTestId('zoom-level')).toHaveText(`${zoom * 100}%`)
      await expect(renderedPage(page)).toHaveAttribute('data-rendered', 'true')
      await expect(page.getByTestId('text-layer')).toContainText(`Page ${pdfPage}`)

      const scale = zoom * (96 / 72)
      const rotated = pdfPage === 2
      const width = (rotated ? 450 : 300) * scale
      const height = (rotated ? 300 : 450) * scale
      const m = await measure(page)
      const at = `page ${pdfPage} at ${zoom * 100}%`

      expect(m.canvas.width, at).toBeCloseTo(width, 0)
      expect(m.canvas.height, at).toBeCloseTo(height, 0)
      for (const side of ['left', 'top', 'width', 'height'] as const) {
        expect(Math.abs(m.layer[side] - m.canvas[side]), `${at}: layer ${side}`).toBeLessThanOrEqual(1.5)
      }
      // The text is 24 pt.
      expect(Math.abs(m.fontSize - 24 * scale), `${at}: font size`).toBeLessThanOrEqual(1)

      // The invisible span sits over the ink: its box contains the glyph box (a few px of side bearing) and their
      // centres agree within a third of the font size. A rotated page runs the text vertically.
      expect(m.ink, `${at}: ink`).not.toBeNull()
      const ink = m.ink!
      expect(rotated ? m.span.height > m.span.width : m.span.width > m.span.height, `${at}: orientation`).toBe(true)
      const slack = 5
      expect(m.span.left, `${at}: left`).toBeLessThanOrEqual(ink.left + slack)
      expect(m.span.left + m.span.width, `${at}: right`).toBeGreaterThanOrEqual(ink.left + ink.width - slack)
      expect(m.span.top, `${at}: top`).toBeLessThanOrEqual(ink.top + slack)
      expect(m.span.top + m.span.height, `${at}: bottom`).toBeGreaterThanOrEqual(ink.top + ink.height - slack)
      const tolerance = m.fontSize / 3
      expect(Math.abs(m.span.left + m.span.width / 2 - (ink.left + ink.width / 2)), `${at}: centre x`).toBeLessThan(tolerance)
      expect(Math.abs(m.span.top + m.span.height / 2 - (ink.top + ink.height / 2)), `${at}: centre y`).toBeLessThan(tolerance)
    }
  }
})

test('serves the pdf.js support files with usable types', async ({ page }) => {
  const workers: (string | undefined)[] = []
  page.on('response', (response) => {
    if (/^\/assets\/.+\.mjs$/.test(new URL(response.url()).pathname)) workers.push(response.headers()['content-type'])
  })
  const { bookId } = await uploadSample(page, { pages: 1, romanPages: 0 })
  await page.goto(`/books/${bookId}/read?page=1`)
  await expect(renderedPage(page)).toHaveAttribute('data-rendered', 'true')
  await expect(page.getByTestId('text-layer')).toContainText('Page 1')

  const wasm = await page.request.get('/pdfjs/wasm/qcms_bg.wasm')
  expect(wasm.status()).toBe(200)
  expect(wasm.headers()['content-type']).toBe('application/wasm')
  expect((await page.request.get('/pdfjs/wasm/openjpeg.wasm')).headers()['content-type']).toBe('application/wasm')
  expect((await page.request.get('/pdfjs/cmaps/Adobe-Japan1-UCS2.bcmap')).status()).toBe(200)
  expect((await page.request.get('/pdfjs/standard_fonts/LiberationSans-Regular.ttf')).status()).toBe(200)
  // The module worker came as JavaScript (the nginx rule for .mjs), and /api/ is untouched by that rule.
  expect(workers.length).toBeGreaterThan(0)
  expect(workers.every((type) => type?.includes('javascript'))).toBe(true)
  expect((await page.request.get('/api/system/info')).headers()['content-type']).toContain('application/json')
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
  cdp.on('Network.requestWillBeSent', (event) => {
    if (new URL(event.request.url, 'http://x').pathname === `/api/books/${bookId}/file`) {
      requests.set(event.requestId, {
        range: event.request.headers['Range'] ?? event.request.headers['range'],
        received: 0,
      })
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
  await expect(renderedPage(page)).toHaveAttribute('data-rendered', 'true', { timeout: 60_000 })
  await expect(page.getByTestId('text-layer')).toContainText('Page 1')
  await page.waitForTimeout(1500) // any background fetching would show up now

  const observed = [...requests.values()]
  const received = observed.reduce((sum, r) => sum + r.received, 0)
  console.log(`large book of ${large.size} bytes: ${received} bytes received`, JSON.stringify(observed))
  expect(observed.some((r) => r.status === 206 && r.range?.startsWith('bytes='))).toBe(true)
  // The first page needs the start and the end of the file (xref), a few hundred KiB at most.
  expect(received).toBeLessThan(large.size * 0.02)
})
