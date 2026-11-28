import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter } from 'react-router'
import { describe, expect, it, vi } from 'vitest'
import type { UploadMetadata } from '../../api/client'
import { sampleBook } from '../../test/handlers'
import { server } from '../../test/server'
import { UploadDialog } from './UploadDialog'

// Typing into the dialog is slow when several test runs share the CPU; a test that ran out of time must not go on
// typing into the next test's dialog, so the limit is generous and long values are pasted rather than typed.
vi.setConfig({ testTimeout: 30_000 })

function renderDialog() {
  render(
    <MantineProvider>
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <MemoryRouter>
          <UploadDialog opened onClose={vi.fn()} />
        </MemoryRouter>
      </QueryClientProvider>
    </MantineProvider>,
  )
}

/** The text box of a Mantine TagsInput (the label also points at a hidden input that carries the value). */
function tagsInput(label: string): HTMLElement {
  const box = screen.getAllByLabelText(label).find((el) => el.getAttribute('type') !== 'hidden')
  if (!box) throw new Error('No tags input labelled ' + label)
  return box
}

interface Part {
  filename: string | undefined
  body: string
}

/** The parts of a multipart body by name. */
async function partsOf(request: Request): Promise<Map<string, Part>> {
  const boundary = request.headers.get('content-type')?.match(/boundary=([^;]+)/)?.[1]
  if (!boundary) throw new Error('Not a multipart request')
  const parts = new Map<string, Part>()
  for (const raw of (await request.text()).split('--' + boundary).slice(1)) {
    if (raw.startsWith('--')) break
    const separator = raw.indexOf('\r\n\r\n')
    const head = raw.slice(0, separator)
    const name = head.match(/name="([^"]+)"/)?.[1]
    if (name) {
      parts.set(name, {
        filename: head.match(/filename="([^"]*)"/)?.[1],
        body: raw.slice(separator + 4).replace(/\r\n$/, ''),
      })
    }
  }
  return parts
}

async function metadataOf(request: Request): Promise<{ names: string[]; metadata: UploadMetadata | undefined }> {
  const parts = await partsOf(request)
  const metadata = parts.get('metadata')
  return { names: [...parts.keys()], metadata: metadata ? (JSON.parse(metadata.body) as UploadMetadata) : undefined }
}

async function choose(user: ReturnType<typeof userEvent.setup>) {
  const input = document.querySelector('input[type="file"]') as HTMLInputElement
  await user.upload(input, new File(['%PDF-1.4'], 'ddd.pdf', { type: 'application/pdf' }))
}

/** Puts text into a field at once, as a paste would. */
async function paste(user: ReturnType<typeof userEvent.setup>, field: HTMLElement, text: string) {
  await user.click(field)
  await user.paste(text)
}

describe('UploadDialog metadata', () => {
  it('sends title, authors, table of contents pages, tags and indexing mode as the JSON part metadata', async () => {
    let sent: Awaited<ReturnType<typeof metadataOf>> | undefined
    server.use(
      http.post('/api/books', async ({ request }) => {
        sent = await metadataOf(request)
        return HttpResponse.json(sampleBook, { status: 201 })
      }),
    )
    renderDialog()
    const user = userEvent.setup()

    await choose(user)
    await paste(user, screen.getByLabelText('Title'), 'Domain-Driven Design')
    await paste(user, tagsInput('Authors'), 'Eric Evans')
    await user.keyboard('{Enter}')
    await paste(user, screen.getByLabelText('Table of contents pages'), '5-8, 12')
    await paste(user, tagsInput('Tags'), 'architecture')
    await user.keyboard('{Enter}')
    await paste(user, tagsInput('Tags'), 'design')
    await user.keyboard('{Enter}')
    await user.selectOptions(screen.getByLabelText('Indexing mode'), 'BATCH')
    await user.click(screen.getByRole('button', { name: 'Upload' }))

    expect(await screen.findByTestId('upload-success')).toBeInTheDocument()
    expect(sent?.names).toEqual(['file', 'metadata'])
    expect(sent?.metadata).toEqual({
      title: 'Domain-Driven Design',
      authors: ['Eric Evans'],
      tocPages: '5-8, 12',
      tags: ['architecture', 'design'],
      indexingMode: 'BATCH',
    })
  })

  it('keeps a name with a comma as one author and one tag', async () => {
    let sent: Awaited<ReturnType<typeof metadataOf>> | undefined
    server.use(
      http.post('/api/books', async ({ request }) => {
        sent = await metadataOf(request)
        return HttpResponse.json(sampleBook, { status: 201 })
      }),
    )
    renderDialog()
    const user = userEvent.setup()

    await choose(user)
    await user.type(tagsInput('Authors'), 'Knuth, Donald{Enter}')
    await user.type(tagsInput('Tags'), 'Algorithms, Analysis{Enter}')
    await user.click(screen.getByRole('button', { name: 'Upload' }))

    await screen.findByTestId('upload-success')
    expect(sent?.metadata?.authors).toEqual(['Knuth, Donald'])
    expect(sent?.metadata?.tags).toEqual(['Algorithms, Analysis'])
  })

  it('sends the file and only the default mode when nothing else is filled in', async () => {
    let sent: Awaited<ReturnType<typeof metadataOf>> | undefined
    server.use(
      http.post('/api/books', async ({ request }) => {
        sent = await metadataOf(request)
        return HttpResponse.json(sampleBook, { status: 201 })
      }),
    )
    renderDialog()
    const user = userEvent.setup()

    await choose(user)
    await user.click(screen.getByRole('button', { name: 'Upload' }))

    await screen.findByTestId('upload-success')
    expect(sent?.metadata).toEqual({ indexingMode: 'SYNC' })
  })

  it('shows what the library identified after the upload', async () => {
    server.use(http.post('/api/books', () => HttpResponse.json(sampleBook, { status: 201 })))
    renderDialog()
    const user = userEvent.setup()

    await choose(user)
    await user.click(screen.getByRole('button', { name: 'Upload' }))

    expect(await screen.findByTestId('upload-identified')).toHaveTextContent(
      'Catalogued as “Domain-Driven Design” by Eric Evans.',
    )
    expect(screen.queryByTestId('upload-fallback')).not.toBeInTheDocument()
  })

  it('says so when the book was added but could not be identified', async () => {
    server.use(
      http.post('/api/books', () =>
        HttpResponse.json(
          { ...sampleBook, identificationState: 'FALLBACK', identificationFailure: 'MODEL_VENDOR_UNAVAILABLE: down' },
          { status: 201 },
        ),
      ),
    )
    renderDialog()
    const user = userEvent.setup()

    await choose(user)
    await user.click(screen.getByRole('button', { name: 'Upload' }))

    expect(await screen.findByTestId('upload-success')).toBeInTheDocument()
    expect(screen.getByTestId('upload-fallback')).toHaveTextContent('could not be identified')
    expect(screen.getByRole('link', { name: 'Open the book' })).toHaveAttribute('href', `/books/${sampleBook.id}`)
  })

  it('shows the service detail when the details are rejected', async () => {
    server.use(
      http.post('/api/books', () =>
        HttpResponse.json(
          { status: 400, code: 'UPLOAD_INVALID_METADATA', detail: 'TOC pages: page 9 is beyond the last page (3)' },
          { status: 400, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    )
    renderDialog()
    const user = userEvent.setup()

    await choose(user)
    await paste(user, screen.getByLabelText('Table of contents pages'), '2-9')
    await user.click(screen.getByRole('button', { name: 'Upload' }))

    expect(await screen.findByTestId('upload-error')).toHaveTextContent(
      'The details you entered are not valid. TOC pages: page 9 is beyond the last page (3)',
    )
  })
})
