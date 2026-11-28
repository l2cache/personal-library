import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'
import { booksHandler, sampleBook, uploadHandler } from '../../test/handlers'
import { server } from '../../test/server'
import { UploadDialog } from './UploadDialog'

function renderDialog(onClose = vi.fn()) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <MantineProvider>
      <QueryClientProvider client={queryClient}>
        <UploadDialog opened onClose={onClose} />
      </QueryClientProvider>
    </MantineProvider>,
  )
  return { onClose }
}

async function chooseAndUpload(name = 'book.pdf') {
  const user = userEvent.setup()
  const input = document.querySelector('input[type="file"]') as HTMLInputElement
  await user.upload(input, new File(['%PDF-1.4'], name, { type: 'application/pdf' }))
  await user.click(screen.getByRole('button', { name: 'Upload' }))
}

describe('UploadDialog', () => {
  it('keeps Upload disabled until a file is chosen', () => {
    renderDialog()
    expect(screen.getByRole('button', { name: 'Upload' })).toBeDisabled()
  })

  it('uploads the file and reports success', async () => {
    server.use(uploadHandler(sampleBook), booksHandler([sampleBook]))
    renderDialog()

    await chooseAndUpload()

    expect(await screen.findByTestId('upload-success')).toHaveTextContent('Domain-Driven Design.pdf (560 pages)')
  })

  it.each([
    ['UPLOAD_NOT_PDF', 415, 'This file is not a PDF'],
    ['UPLOAD_TOO_LARGE', 413, 'larger than 200 MiB'],
    ['UPLOAD_TOO_MANY_PAGES', 422, 'more than 2,000 pages'],
    ['UPLOAD_ENCRYPTED', 422, 'protected by a password'],
    ['UPLOAD_DUPLICATE', 409, 'already in your library'],
  ])('shows a readable message for %s', async (code, status, message) => {
    server.use(uploadHandler({ status, code, detail: 'technical detail' }))
    renderDialog()

    await chooseAndUpload()

    const alert = await screen.findByTestId('upload-error')
    expect(alert).toHaveTextContent(message)
    expect(alert).not.toHaveTextContent('technical detail')
    expect(screen.getByRole('button', { name: 'Upload' })).toBeEnabled()
  })

  it('reads an HTML 413 from the proxy as the size limit', async () => {
    server.use(http.post('/api/books', () => new HttpResponse('<html>413</html>', { status: 413 })))
    renderDialog()

    await chooseAndUpload()

    expect(await screen.findByTestId('upload-error')).toHaveTextContent('larger than 200 MiB')
  })

  it('falls back to the service message for an unknown rejection', async () => {
    server.use(uploadHandler({ status: 400, code: 'BAD_REQUEST', detail: 'Required part is missing' }))
    renderDialog()

    await chooseAndUpload()

    await waitFor(() => expect(screen.getByTestId('upload-error')).toHaveTextContent('Required part is missing'))
  })
})
