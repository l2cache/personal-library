import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import { sampleBook, sampleCollection } from '../../test/handlers'
import { server } from '../../test/server'
import { AddToCollectionMenu } from './AddToCollectionMenu'

const java = sampleCollection({ id: 'c-java', name: 'Java' })
const architecture = sampleCollection({
  id: 'c-arch',
  name: 'Software Architecture',
})
const ddd = sampleCollection({ id: 'c-ddd', name: 'Domain-Driven Design' })
const reading = sampleCollection({ id: 'c-read', name: 'Recommended Reading' })

/** A service double: the manual collections, and the ids of those that hold the book. */
function renderMenu(held: string[] = []) {
  const calls: string[] = []
  const state = { held: [...held] }
  server.use(
    http.get('/api/collections', ({ request }) => {
      expect(new URL(request.url).searchParams.get('kind')).toBe('MANUAL')
      return HttpResponse.json({ items: [java, architecture, ddd, reading] })
    }),
    http.get(`/api/books/${sampleBook.id}/collections`, () =>
      HttpResponse.json({
        items: [java, architecture, ddd, reading]
          .filter((c) => state.held.includes(c.id))
          .map(({ id, name }) => ({ id, name })),
      }),
    ),
    http.put(`/api/collections/:id/books/${sampleBook.id}`, ({ params }) => {
      calls.push(`PUT ${params.id as string}`)
      state.held.push(params.id as string)
      return HttpResponse.json(java)
    }),
    http.delete(`/api/collections/:id/books/${sampleBook.id}`, ({ params }) => {
      calls.push(`DELETE ${params.id as string}`)
      state.held = state.held.filter((id) => id !== params.id)
      return HttpResponse.json(java)
    }),
  )
  render(
    <MantineProvider env="test">
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <MemoryRouter>
          <AddToCollectionMenu bookId={sampleBook.id} title={sampleBook.title} />
        </MemoryRouter>
      </QueryClientProvider>
    </MantineProvider>,
  )
  return { calls }
}

describe('AddToCollectionMenu', () => {
  it('shows which collections hold the book and puts it into several, one call each', async () => {
    const { calls } = renderMenu(['c-java'])
    const user = userEvent.setup()
    await user.click(
      screen.getByRole('button', {
        name: `Add ${sampleBook.title} to collections`,
      }),
    )

    expect(await screen.findByRole('checkbox', { name: 'Java' })).toBeChecked()
    expect(screen.getByRole('checkbox', { name: 'Software Architecture' })).not.toBeChecked()

    await user.click(screen.getByRole('checkbox', { name: 'Software Architecture' }))
    await waitFor(() => expect(screen.getByRole('checkbox', { name: 'Software Architecture' })).toBeChecked())
    await user.click(screen.getByRole('checkbox', { name: 'Domain-Driven Design' }))
    await waitFor(() => expect(screen.getByRole('checkbox', { name: 'Domain-Driven Design' })).toBeChecked())
    await user.click(screen.getByRole('checkbox', { name: 'Recommended Reading' }))
    await waitFor(() => expect(screen.getByRole('checkbox', { name: 'Recommended Reading' })).toBeChecked())

    expect(calls).toEqual(['PUT c-arch', 'PUT c-ddd', 'PUT c-read'])
    expect(screen.getByRole('checkbox', { name: 'Java' })).toBeChecked()
  })

  it('takes the book out of a collection when it is unticked, leaving the others', async () => {
    const { calls } = renderMenu(['c-java', 'c-arch'])
    const user = userEvent.setup()
    await user.click(
      screen.getByRole('button', {
        name: `Add ${sampleBook.title} to collections`,
      }),
    )
    await user.click(await screen.findByRole('checkbox', { name: 'Java' }))

    await waitFor(() => expect(screen.getByRole('checkbox', { name: 'Java' })).not.toBeChecked())
    expect(calls).toEqual(['DELETE c-java'])
    expect(screen.getByRole('checkbox', { name: 'Software Architecture' })).toBeChecked()
  })

  it('creates a collection from the menu and puts the book in it', async () => {
    const created = sampleCollection({ id: 'c-new', name: 'To read next' })
    const bodies: unknown[] = []
    server.use(
      http.post('/api/collections', async ({ request }) => {
        bodies.push(await request.json())
        return HttpResponse.json(created, { status: 201 })
      }),
    )
    const { calls } = renderMenu()
    const user = userEvent.setup()
    await user.click(
      screen.getByRole('button', {
        name: `Add ${sampleBook.title} to collections`,
      }),
    )
    await user.type(await screen.findByLabelText('New collection'), 'To read next')
    await user.click(screen.getByRole('button', { name: 'Create and add' }))

    await waitFor(() => expect(calls).toEqual(['PUT c-new']))
    expect(bodies[0]).toMatchObject({ name: 'To read next', kind: 'MANUAL' })
  })

  it('shows the service refusal', async () => {
    renderMenu()
    server.use(
      http.post('/api/collections', () =>
        HttpResponse.json(
          {
            status: 409,
            code: 'COLLECTION_EXISTS',
            detail: "A collection named 'Java' exists already",
          },
          { status: 409 },
        ),
      ),
    )
    const user = userEvent.setup()
    await user.click(
      screen.getByRole('button', {
        name: `Add ${sampleBook.title} to collections`,
      }),
    )
    await user.type(await screen.findByLabelText('New collection'), 'Java')
    await user.click(screen.getByRole('button', { name: 'Create and add' }))
    expect(await screen.findByTestId('collection-error')).toHaveTextContent('exists already')
  })
})
