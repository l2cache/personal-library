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

interface Call {
  method: string
  path: string
  body?: unknown
}

/** A service double that keeps the tags of the book and answers every intent with the tags of the book now. */
function renderEditor(initial: BookTag[], rejected: { id: string; name: string }[] = []) {
  const state = { tags: initial, rejected }
  const calls: Call[] = []
  const prefix = `/api/books/${sampleBook.id}/tags`
  server.use(
    http.get(prefix, () => HttpResponse.json(state)),
    http.post(prefix, async ({ request }) => {
      const body = (await request.json()) as { name: string }
      calls.push({ method: 'POST', path: prefix, body })
      state.tags = [...state.tags, { ...sampleTag, id: `new-${body.name}`, name: body.name }]
      return HttpResponse.json(state)
    }),
    http.delete(`${prefix}/:tagId`, ({ params }) => {
      calls.push({
        method: 'DELETE',
        path: `${prefix}/${params.tagId as string}`,
      })
      const removed = state.tags.find((t) => t.id === params.tagId)
      state.tags = state.tags.filter((t) => t.id !== params.tagId)
      if (removed?.source === 'MODEL') state.rejected = [...state.rejected, { id: removed.id, name: removed.name }]
      return HttpResponse.json(state)
    }),
    http.post(`${prefix}/:tagId/restore`, ({ params }) => {
      calls.push({
        method: 'POST',
        path: `${prefix}/${params.tagId as string}/restore`,
      })
      const back = state.rejected.find((t) => t.id === params.tagId)
      state.rejected = state.rejected.filter((t) => t.id !== params.tagId)
      if (back) state.tags = [...state.tags, { ...modelTag, id: back.id, name: back.name }]
      return HttpResponse.json(state)
    }),
  )
  render(
    <MantineProvider>
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <TagEditor bookId={sampleBook.id} />
      </QueryClientProvider>
    </MantineProvider>,
  )
  return { calls, state }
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

  it('adds one tag by name and sends nothing about the others', async () => {
    const { calls } = renderEditor([sampleTag])
    const user = userEvent.setup()

    await user.type(await screen.findByLabelText('Add tag', { selector: 'input' }), 'patterns')
    await user.click(screen.getByRole('button', { name: 'Add' }))

    expect(await screen.findByText('patterns · you')).toBeInTheDocument()
    expect(calls).toEqual([
      {
        method: 'POST',
        path: `/api/books/${sampleBook.id}/tags`,
        body: { name: 'patterns' },
      },
    ])
    expect(screen.getByLabelText('Add tag', { selector: 'input' })).toHaveValue('')
  })

  it('removes the one tag that was clicked, a model tag with the same control as an owner tag', async () => {
    const { calls } = renderEditor([sampleTag, modelTag])
    const user = userEvent.setup()

    await screen.findAllByTestId('book-tag')
    await user.click(screen.getByRole('button', { name: 'Remove tag domain modelling' }))

    await within(screen.getByTestId('tag-editor')).findByText('architecture · you')
    expect(screen.queryByText(/domain modelling ·/)).not.toBeInTheDocument()
    expect(calls).toEqual([
      {
        method: 'DELETE',
        path: `/api/books/${sampleBook.id}/tags/${modelTag.id}`,
      },
    ])
  })

  it('lists a removed model tag and restores it on request', async () => {
    const { calls } = renderEditor([sampleTag], [{ id: modelTag.id, name: modelTag.name }])
    const user = userEvent.setup()

    const rejected = await screen.findByTestId('rejected-tags')
    expect(screen.queryByText(/domain modelling ·/)).not.toBeInTheDocument()
    await user.click(
      within(rejected).getByRole('button', {
        name: 'Restore tag domain modelling',
      }),
    )

    expect(await screen.findByText('domain modelling · model 83%')).toBeInTheDocument()
    expect(screen.queryByTestId('rejected-tags')).not.toBeInTheDocument()
    expect(calls).toEqual([
      {
        method: 'POST',
        path: `/api/books/${sampleBook.id}/tags/${modelTag.id}/restore`,
      },
    ])
  })

  it('does not undo what changed meanwhile when it works from an out-of-date list', async () => {
    const { calls, state } = renderEditor([sampleTag])
    const user = userEvent.setup()
    await screen.findByText('architecture · you')

    // the model and another session add tags after this screen loaded its list
    state.tags = [...state.tags, modelTag, { ...sampleTag, id: 'other-session', name: 'from elsewhere' }]
    await user.type(screen.getByLabelText('Add tag', { selector: 'input' }), 'patterns')
    await user.click(screen.getByRole('button', { name: 'Add' }))

    // the screen now shows the answer of the service: nothing was dropped
    expect(await screen.findByText('patterns · you')).toBeInTheDocument()
    expect(screen.getByText('domain modelling · model 83%')).toBeInTheDocument()
    expect(screen.getByText('from elsewhere · you')).toBeInTheDocument()
    expect(calls.map((c) => c.method)).toEqual(['POST'])
  })

  it('does not send a tag the book has already, ignoring case', async () => {
    const { calls } = renderEditor([sampleTag])
    const user = userEvent.setup()

    await user.type(await screen.findByLabelText('Add tag', { selector: 'input' }), 'ARCHITECTURE')
    await user.click(screen.getByRole('button', { name: 'Add' }))

    expect(calls).toEqual([])
    expect(screen.getByLabelText('Add tag', { selector: 'input' })).toHaveValue('')
  })

  it('reports a rejected tag', async () => {
    renderEditor([])
    server.use(
      http.post(`/api/books/${sampleBook.id}/tags`, () =>
        HttpResponse.json(
          {
            status: 400,
            code: 'TAG_INVALID',
            detail: 'A tag has at most 64 characters',
          },
          {
            status: 400,
            headers: { 'Content-Type': 'application/problem+json' },
          },
        ),
      ),
    )
    const user = userEvent.setup()

    await user.type(await screen.findByLabelText('Add tag', { selector: 'input' }), 'x')
    await user.click(screen.getByRole('button', { name: 'Add' }))

    expect(await screen.findByText('A tag has at most 64 characters')).toBeInTheDocument()
  })
})
