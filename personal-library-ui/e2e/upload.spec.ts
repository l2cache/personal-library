import { createHash, randomUUID } from 'node:crypto'
import { readFile } from 'node:fs/promises'
import { expect, test } from '@playwright/test'

/** A minimal one-page PDF; the random title makes every run's content (and hash) unique. */
function samplePdf(): Buffer {
  const objects = [
    '<< /Type /Catalog /Pages 2 0 R >>',
    '<< /Type /Pages /Count 1 /Kids [3 0 R] >>',
    '<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] >>',
    `<< /Title (${randomUUID()}) >>`,
  ]
  let body = '%PDF-1.4\n'
  const offsets: number[] = []
  objects.forEach((object, index) => {
    offsets.push(body.length)
    body += `${index + 1} 0 obj\n${object}\nendobj\n`
  })
  const xref = body.length
  body += `xref\n0 ${objects.length + 1}\n0000000000 65535 f \n`
  for (const offset of offsets) body += `${String(offset).padStart(10, '0')} 00000 n \n`
  body += `trailer\n<< /Size ${objects.length + 1} /Root 1 0 R /Info 4 0 R >>\nstartxref\n${xref}\n%%EOF\n`
  return Buffer.from(body, 'ascii')
}

test('uploads a PDF, lists it and downloads identical bytes', async ({ page }) => {
  const pdf = samplePdf()
  const name = `e2e-${Date.now()}.pdf`

  await page.goto('/')
  await page.getByRole('button', { name: 'Add book' }).click()
  await page.locator('input[type="file"]').setInputFiles({ name, mimeType: 'application/pdf', buffer: pdf })
  await page.getByRole('button', { name: 'Upload' }).click()
  await expect(page.getByTestId('upload-success')).toContainText(name)
  await page.getByRole('button', { name: 'Close' }).click()

  // The stub model identifies the book by its file name, so the card is titled after it.
  const card = page.getByTestId('book-card').filter({ hasText: name.replace(/\.pdf$/, '') })
  await expect(card).toHaveCount(1)

  const downloadPromise = page.waitForEvent('download')
  await card.getByRole('link', { name: /^Download/ }).click()
  const download = await downloadPromise
  const downloaded = await readFile(await download.path())
  expect(createHash('sha256').update(downloaded).digest('hex')).toBe(createHash('sha256').update(pdf).digest('hex'))

  // The same PDF again is a duplicate.
  await page.getByRole('button', { name: 'Add book' }).click()
  await page.locator('input[type="file"]').setInputFiles({ name: 'again.pdf', mimeType: 'application/pdf', buffer: pdf })
  await page.getByRole('button', { name: 'Upload' }).click()
  await expect(page.getByTestId('upload-error')).toContainText('already in your library')
})
