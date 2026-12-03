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
const cafe = sampleCollection({ id: 'c-cafe', name: 'Café Society' })

/** A service double: the manual collections, and the ids of those that hold the book. */
function renderMenu(held: string[] = [], all = [java, architecture, ddd, reading]) {
  const calls: string[] = []
  const state = { held: [...held] }
  server.use(
    http.get('/api/collections', ({ request }) => {
      expect(new URL(request.url).searchParams.get('kind')).toBe('MANUAL')
      return HttpResponse.json({ items: all })
    }),
    http.get(`/api/books/${sampleBook.id}/collections`, () =>
      HttpResponse.json({
        items: all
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

  const open = async (user: ReturnType<typeof userEvent.setup>) => {
    await user.click(screen.getByRole('button', { name: `Add ${sampleBook.title} to collections` }))
    return screen.findByRole('textbox', { name: 'Filter collections' })
  }
  const names = () => screen.getAllByRole('checkbox').map((c) => c.getAttribute('aria-label') ?? (c as HTMLInputElement).labels?.[0]?.textContent)

  it('focuses the filter, narrows the list by a case- and accent-insensitive part of the name, and says when nothing matches', async () => {
    renderMenu([], [java, architecture, ddd, reading, cafe])
    const user = userEvent.setup()
    const filter = await open(user)
    await waitFor(() => expect(filter).toHaveFocus())
    await user.type(filter, 'ARCH')
    expect(names()).toEqual(['Software Architecture'])
    await user.clear(filter)
    await user.type(filter, 'cafe')
    expect(names()).toEqual(['Café Society'])
    await user.clear(filter)
    await user.type(filter, 'zzz')
    expect(screen.getByText('No collections match')).toBeInTheDocument()
    expect(screen.queryAllByRole('checkbox')).toHaveLength(0)
    expect(screen.getByLabelText('New collection')).toBeInTheDocument()
  })

  it('lists the collections that hold the book first and keeps the order when one is ticked', async () => {
    renderMenu(['c-ddd', 'c-read'])
    const user = userEvent.setup()
    await open(user)
    await waitFor(() => expect(names()).toEqual(['Domain-Driven Design', 'Recommended Reading', 'Java', 'Software Architecture']))
    await user.click(screen.getByRole('checkbox', { name: 'Java' }))
    await waitFor(() => expect(screen.getByRole('checkbox', { name: 'Java' })).toBeChecked())
    await user.click(screen.getByRole('checkbox', { name: 'Domain-Driven Design' }))
    await waitFor(() => expect(screen.getByRole('checkbox', { name: 'Domain-Driven Design' })).not.toBeChecked())
    expect(names()).toEqual(['Domain-Driven Design', 'Recommended Reading', 'Java', 'Software Architecture'])
  })

  it('clears the filter on the first Escape, closes on the second, and starts empty when opened again', async () => {
    renderMenu()
    const user = userEvent.setup()
    const filter = await open(user)
    await user.type(filter, 'java')
    expect(names()).toEqual(['Java'])
    await user.keyboard('{Escape}')
    expect(filter).toHaveValue('')
    expect(names()).toHaveLength(4)
    await user.type(filter, 'ddd')
    const button = screen.getByRole('button', { name: `Add ${sampleBook.title} to collections` })
    await user.click(button)
    await waitFor(() => expect(button).toHaveAttribute('aria-expanded', 'false'))
    const again = await open(user)
    expect(again).toHaveValue('')
    await user.keyboard('{Escape}')
    await waitFor(() => expect(button).toHaveAttribute('aria-expanded', 'false'))
  })

  it('closes on Escape while the list is loading, and returns the focus to the button', async () => {
    renderMenu()
    server.use(http.get('/api/collections', () => new Promise(() => undefined)))
    const user = userEvent.setup()
    const button = screen.getByRole('button', { name: `Add ${sampleBook.title} to collections` })
    await user.click(button)
    expect(await screen.findByText('Loading…')).toBeInTheDocument()
    await user.keyboard('{Escape}')
    await waitFor(() => expect(button).toHaveAttribute('aria-expanded', 'false'))
    expect(button).toHaveFocus()
  })

  it('closes on Escape when there are no collections', async () => {
    renderMenu([], [])
    const user = userEvent.setup()
    const button = screen.getByRole('button', { name: `Add ${sampleBook.title} to collections` })
    await user.click(button)
    expect(await screen.findByText('No collections yet.')).toBeInTheDocument()
    await user.keyboard('{Escape}')
    await waitFor(() => expect(button).toHaveAttribute('aria-expanded', 'false'))
  })

  it('keeps the dropdown open when Escape clears a filter', async () => {
    renderMenu()
    const user = userEvent.setup()
    const filter = await open(user)
    await user.type(filter, 'java')
    await user.keyboard('{Escape}')
    expect(filter).toHaveValue('')
    expect(screen.getByRole('button', { name: `Add ${sampleBook.title} to collections` })).toHaveAttribute('aria-expanded', 'true')
  })

  it('clears the filter after creating a collection, so that the new one is visible', async () => {
    const created = sampleCollection({ id: 'c-new', name: 'To read next' })
    const all = [java, architecture, ddd, reading]
    renderMenu([], all)
    server.use(
      http.post('/api/collections', () => {
        all.push(created)
        return HttpResponse.json(created, { status: 201 })
      }),
    )
    const user = userEvent.setup()
    const filter = await open(user)
    await user.type(filter, 'java')
    await user.type(screen.getByLabelText('New collection'), 'To read next')
    await user.click(screen.getByRole('button', { name: 'Create and add' }))
    await waitFor(() => expect(filter).toHaveValue(''))
    expect(await screen.findByRole('checkbox', { name: 'To read next' })).toBeChecked()
  })
})
