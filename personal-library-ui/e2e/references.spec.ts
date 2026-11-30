import { expect, test } from '@playwright/test'
import { uploadIndexedBook, unique } from './books'
import { tocAtBackBook } from './tocPdf'

// The stub models of the e2e stack read a work wherever a book says: see "Title" by Author Name.
// A book that names another book of the library gets that book linked, and the other book lists it as citing it.

interface Reference {
  title: string
  resolution: string
  resolvedBook?: { id: string }
  mentions: { readerPath: string }[]
}

test('a book names another book of the library: the References tab links it, opens the reader at the words, and the cited book lists it', async ({
  page,
}) => {
  const named = unique('Cited Primer')
  const citingTitle = unique('Citing Handbook')
  const author = 'Ada Quill'

  const citedId = await uploadIndexedBook(page, named, tocAtBackBook().pdf, author)
  const citingId = await uploadIndexedBook(
    page,
    citingTitle,
    tocAtBackBook(`see "${named}" by ${author}.`).pdf,
    'Bea Marlow',
  )

  // The knowledge stages follow the upload; the book is ready for discovery when they are done.
  await expect
    .poll(
      async () => {
        const detail = (await (await page.request.get(`/api/books/${citingId}`)).json()) as {
          discoveryReadyAt?: string | null
        }
        return Boolean(detail.discoveryReadyAt)
      },
      { timeout: 120_000 },
    )
    .toBe(true)
  await expect
    .poll(
      async () => {
        const body = (await (await page.request.get(`/api/books/${citingId}/references`)).json()) as {
          references: Reference[]
        }
        return body.references.find((r) => r.resolvedBook?.id === citedId)?.resolution
      },
      { timeout: 120_000 },
    )
    .toBe('RESOLVED')

  await page.goto(`/books/${citingId}`)
  await expect(page.getByTestId('discovery-badge')).toHaveText('Ready for discovery')
  const entry = page.getByTestId('reference').filter({ hasText: named })
  await expect(entry.getByTestId('reference-owned')).toHaveText('In your library')
  await expect(entry.getByTestId('reference-book')).toHaveAttribute('href', `/books/${citedId}`)

  // Where the author names the work, the reader opens at those words.
  await entry.getByTestId('reference-mention').first().click()
  await expect(page).toHaveURL(new RegExp(`/books/${citingId}/read[?]page=[0-9]+`))

  // The cited book lists the citing one.
  await page.goto(`/books/${citedId}`)
  await page.getByTestId('cited-by-tab').click()
  const citing = page.getByTestId('cited-by-entry').filter({ hasText: citingTitle })
  await expect(citing).toBeVisible()
  await expect(citing.getByTestId('cited-by-book')).toHaveAttribute('href', `/books/${citingId}`)
})
