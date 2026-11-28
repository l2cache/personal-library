import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'
import { sampleBook, sampleTag, type BookTag } from '../../test/handlers'
import { server } from '../../test/server'
import { TagEditor } from './TagEditor'

const modelTag: BookTag = {
  id: '0196a000-0000-7000-8000-0000000000b2',
  name: 'domain modelling',
  source: 'MODEL',
  confidence: 0.83,
}

function renderEditor(tags: BookTag[], onPut?: (names: string[]) => void) {
  let current = tags
  server.use(
    http.get(`/api/books/${sampleBook.id}/tags`, () => HttpResponse.json({ tags: current })),
    http.put(`/api/books/${sampleBook.id}/tags`, async ({ request }) => {
      const { names } = (await request.json()) as { names: string[] }
      onPut?.(names)
      current = names.map((name) => current.find((t) => t.name === name) ?? { ...sampleTag, id: name, name })
      return HttpResponse.json({ tags: current })
    }),
  )
  render(
    <MantineProvider>
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <TagEditor bookId={sampleBook.id} />
      </QueryClientProvider>
    </MantineProvider>,
  )
}

describe('TagEditor', () => {
  it('shows who attached each tag: the owner, or the model with its confidence', async () => {
    renderEditor([sampleTag, modelTag])

    const tags = await screen.findAllByTestId('book-tag')
    expect(tags).toHaveLength(2)
    expect(tags[0]).toHaveTextContent('architecture · you')
    expect(tags[0]).toHaveAttribute('data-source', 'USER')
    expect(tags[1]).toHaveTextContent('domain modelling · model 83%')
    expect(tags[1]).toHaveAttribute('data-source', 'MODEL')
  })

  it('adds a tag and keeps the others', async () => {
    const sent: string[][] = []
    renderEditor([sampleTag], (names) => sent.push(names))
    const user = userEvent.setup()

    await user.type(await screen.findByLabelText('Add tag', { selector: 'input' }), 'patterns')
    await user.click(screen.getByRole('button', { name: 'Add' }))

    expect(await screen.findByText('patterns · you')).toBeInTheDocument()
    expect(sent).toEqual([['architecture', 'patterns']])
    expect(screen.getByLabelText('Add tag', { selector: 'input' })).toHaveValue('')
  })

  it('removes a model tag with the same control as an owner tag', async () => {
    const sent: string[][] = []
    renderEditor([sampleTag, modelTag], (names) => sent.push(names))
    const user = userEvent.setup()

    await screen.findAllByTestId('book-tag')
    await user.click(screen.getByRole('button', { name: 'Remove tag domain modelling' }))

    await within(screen.getByTestId('tag-editor')).findByText('architecture · you')
    expect(screen.queryByText(/domain modelling/)).not.toBeInTheDocument()
    expect(sent).toEqual([['architecture']])
  })

  it('does not send a tag the book has already, ignoring case', async () => {
    const sent: string[][] = []
    renderEditor([sampleTag], (names) => sent.push(names))
    const user = userEvent.setup()

    await user.type(await screen.findByLabelText('Add tag', { selector: 'input' }), 'ARCHITECTURE')
    await user.click(screen.getByRole('button', { name: 'Add' }))

    expect(sent).toEqual([])
    expect(screen.getByLabelText('Add tag', { selector: 'input' })).toHaveValue('')
  })

  it('reports a rejected tag', async () => {
    renderEditor([])
    server.use(
      http.put(`/api/books/${sampleBook.id}/tags`, () =>
        HttpResponse.json(
          { status: 400, code: 'TAG_INVALID', detail: 'A tag has at most 64 characters' },
          { status: 400, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    )
    const user = userEvent.setup()

    await user.type(await screen.findByLabelText('Add tag', { selector: 'input' }), 'x')
    await user.click(screen.getByRole('button', { name: 'Add' }))

    expect(await screen.findByText('A tag has at most 64 characters')).toBeInTheDocument()
  })
})
