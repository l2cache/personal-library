import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { delay, http, HttpResponse } from 'msw'
import { MemoryRouter } from 'react-router'
import { describe, expect, it, vi } from 'vitest'
import { booksHandler, sampleBook, sampleCard, uploadHandler } from '../../test/handlers'
import { server } from '../../test/server'
import { UploadDialog } from './UploadDialog'

function renderDialog(onClose = vi.fn()) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <MantineProvider>
      <QueryClientProvider client={queryClient}>
        <MemoryRouter>
          <UploadDialog opened onClose={onClose} />
        </MemoryRouter>
      </QueryClientProvider>
    </MantineProvider>,
  )
  return { onClose }
}

/** Just enough of XMLHttpRequest for the upload; the test decides when the upload phases end. */
class FakeRequest {
  upload: { onprogress?: (event: ProgressEvent) => void; onload?: () => void } = {}
  onload?: () => void
  onerror?: () => void
  onabort?: () => void
  status = 0
  responseText = ''
  aborted = false
  open() {}
  setRequestHeader() {}
  send() {}
  abort() {
    this.aborted = true
    this.onabort?.()
  }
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
    server.use(uploadHandler(sampleBook), booksHandler([sampleCard]))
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
    ['UPLOAD_MISSING_FILE', 400, 'No file was sent'],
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

  it('explains an unreachable service', async () => {
    server.use(http.post('/api/books', () => HttpResponse.error()))
    renderDialog()

    await chooseAndUpload()

    expect(await screen.findByTestId('upload-error')).toHaveTextContent('could not be reached')
  })

  it('cancels an upload in flight, closes and leaves a clean dialog', async () => {
    let aborted = false
    server.use(
      http.post('/api/books', async ({ request }) => {
        request.signal.addEventListener('abort', () => (aborted = true))
        await delay('infinite')
        return HttpResponse.json(sampleBook, { status: 201 })
      }),
    )
    const { onClose } = renderDialog()
    const user = userEvent.setup()

    await chooseAndUpload()
    const cancel = await screen.findByRole('button', { name: 'Cancel' })
    expect(cancel).toBeEnabled()
    expect(await screen.findByRole('progressbar', { name: 'Upload progress' })).toBeInTheDocument()
    await user.click(cancel)

    expect(onClose).toHaveBeenCalledOnce()
    await waitFor(() => expect(aborted).toBe(true))
    expect(screen.queryByRole('progressbar')).not.toBeInTheDocument()
    expect(screen.queryByTestId('upload-error')).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Upload' })).toBeDisabled()
  })

  it('shows an identifying phase once the bytes are sent and explains that closing keeps the book', async () => {
    // jsdom reports the end of the upload only together with the response, so the request is played by hand.
    const requests: FakeRequest[] = []
    vi.stubGlobal(
      'XMLHttpRequest',
      class extends FakeRequest {
        constructor() {
          super()
          requests.push(this)
        }
      },
    )
    const { onClose } = renderDialog()
    const user = userEvent.setup()

    await chooseAndUpload()
    expect(await screen.findByRole('progressbar', { name: 'Upload progress' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Cancel' })).toBeEnabled()
    act(() => requests[0]!.upload.onload?.())

    const identifying = await screen.findByTestId('upload-identifying')
    expect(identifying).toHaveTextContent('Identifying the book')
    expect(identifying).toHaveTextContent('already stored')
    expect(screen.queryByRole('progressbar', { name: 'Upload progress' })).not.toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Close' }))

    expect(onClose).toHaveBeenCalledOnce()
    expect(requests[0]!.aborted).toBe(false) // left to finish: the book is stored already
    vi.unstubAllGlobals()
  })

  it('aborts the request when Cancel is pressed while the bytes are still being sent', async () => {
    const requests: FakeRequest[] = []
    vi.stubGlobal(
      'XMLHttpRequest',
      class extends FakeRequest {
        constructor() {
          super()
          requests.push(this)
        }
      },
    )
    renderDialog()
    const user = userEvent.setup()

    await chooseAndUpload()
    await user.click(await screen.findByRole('button', { name: 'Cancel' }))

    expect(requests[0]!.aborted).toBe(true)
    vi.unstubAllGlobals()
  })

  it('falls back to the service message for an unknown rejection', async () => {
    server.use(uploadHandler({ status: 400, code: 'BAD_REQUEST', detail: 'Required part is missing' }))
    renderDialog()

    await chooseAndUpload()

    await waitFor(() => expect(screen.getByTestId('upload-error')).toHaveTextContent('Required part is missing'))
  })
})
