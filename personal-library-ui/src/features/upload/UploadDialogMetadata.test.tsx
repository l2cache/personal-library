import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'
import { sampleBook } from '../../test/handlers'
import { server } from '../../test/server'
import { UploadDialog } from './UploadDialog'

function renderDialog() {
  render(
    <MantineProvider>
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <UploadDialog opened onClose={vi.fn()} />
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

/** The text fields of a multipart body (file parts are skipped); a name may repeat. */
async function textFields(request: Request): Promise<Map<string, string[]>> {
  const fields = new Map<string, string[]>()
  const body = await request.text()
  for (const match of body.matchAll(/Content-Disposition: form-data; name="([^"]+)"\r\n\r\n([\s\S]*?)\r\n--/g)) {
    fields.set(match[1]!, [...(fields.get(match[1]!) ?? []), match[2]!])
  }
  return fields
}

async function choose(user: ReturnType<typeof userEvent.setup>) {
  const input = document.querySelector('input[type="file"]') as HTMLInputElement
  await user.upload(input, new File(['%PDF-1.4'], 'ddd.pdf', { type: 'application/pdf' }))
}

describe('UploadDialog metadata', () => {
  it('sends title, authors, table of contents pages, tags and indexing mode as form fields', async () => {
    let form: Map<string, string[]> | undefined
    server.use(
      http.post('/api/books', async ({ request }) => {
        form = await textFields(request)
        return HttpResponse.json(sampleBook, { status: 201 })
      }),
    )
    renderDialog()
    const user = userEvent.setup()

    await choose(user)
    await user.type(screen.getByLabelText('Title'), 'Domain-Driven Design')
    await user.type(tagsInput('Authors'), 'Eric Evans{Enter}')
    await user.type(screen.getByLabelText('Table of contents pages'), '5-8, 12')
    await user.type(tagsInput('Tags'), 'architecture{Enter}design{Enter}')
    await user.selectOptions(screen.getByLabelText('Indexing mode'), 'BATCH')
    await user.click(screen.getByRole('button', { name: 'Upload' }))

    expect(await screen.findByTestId('upload-success')).toBeInTheDocument()
    expect(form?.get('title')?.[0]).toBe('Domain-Driven Design')
    expect(form?.get('authors')).toEqual(['Eric Evans'])
    expect(form?.get('tocPages')?.[0]).toBe('5-8, 12')
    expect(form?.get('tags')).toEqual(['architecture', 'design'])
    expect(form?.get('indexingMode')?.[0]).toBe('BATCH')
  })

  it('sends only the file and the default mode when nothing else is filled in', async () => {
    let form: Map<string, string[]> | undefined
    server.use(
      http.post('/api/books', async ({ request }) => {
        form = await textFields(request)
        return HttpResponse.json(sampleBook, { status: 201 })
      }),
    )
    renderDialog()
    const user = userEvent.setup()

    await choose(user)
    await user.click(screen.getByRole('button', { name: 'Upload' }))

    await screen.findByTestId('upload-success')
    expect([...form!.keys()]).toEqual(['indexingMode']) // the file part is not a text field
    expect(form?.get('indexingMode')?.[0]).toBe('SYNC')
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
    await user.type(screen.getByLabelText('Table of contents pages'), '2-9')
    await user.click(screen.getByRole('button', { name: 'Upload' }))

    expect(await screen.findByTestId('upload-error')).toHaveTextContent(
      'The details you entered are not valid. TOC pages: page 9 is beyond the last page (3)',
    )
  })
})