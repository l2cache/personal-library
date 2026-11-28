import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import { server } from '../../test/server'
import type { CategoryNode } from '../../test/handlers'
import { CategoryTree } from './CategoryTree'

const physics: CategoryNode = {
  id: '0196a000-0000-7000-8000-0000000000f2',
  parentId: '0196a000-0000-7000-8000-0000000000f1',
  name: 'Physics',
  ordinal: 0,
  bookCount: 2,
  children: [],
}
const science: CategoryNode = {
  id: '0196a000-0000-7000-8000-0000000000f1',
  parentId: null,
  name: 'Science',
  ordinal: 0,
  bookCount: 3,
  children: [physics],
}
const art: CategoryNode = {
  id: '0196a000-0000-7000-8000-0000000000f3',
  parentId: null,
  name: 'Art',
  ordinal: 1,
  bookCount: 0,
  children: [],
}

function renderTree(initial: CategoryNode[]) {
  let tree = initial
  const requests: { method: string; url: string; body?: unknown }[] = []
  server.use(
    http.get('/api/categories', () => HttpResponse.json({ items: tree })),
    http.post('/api/categories', async ({ request }) => {
      const body = (await request.json()) as {
        name: string
        parentId: string | null
      }
      requests.push({ method: 'POST', url: '/api/categories', body })
      const created: CategoryNode = {
        id: `new-${body.name}`,
        parentId: body.parentId,
        name: body.name,
        ordinal: 9,
        bookCount: 0,
        children: [],
      }
      tree = body.parentId
        ? tree.map((t) => (t.id === body.parentId ? { ...t, children: [...t.children, created] } : t))
        : [...tree, created]
      return HttpResponse.json(created, { status: 201 })
    }),
    http.delete('/api/categories/:id', ({ params }) => {
      requests.push({
        method: 'DELETE',
        url: `/api/categories/${params.id as string}`,
      })
      tree = tree.filter((t) => t.id !== params.id)
      return new HttpResponse(null, { status: 204 })
    }),
    http.patch('/api/categories/:id', async ({ request, params }) => {
      const body = (await request.json()) as { name: string }
      requests.push({
        method: 'PATCH',
        url: `/api/categories/${params.id as string}`,
        body,
      })
      tree = tree.map((t) => (t.id === params.id ? { ...t, name: body.name } : t))
      return HttpResponse.json(tree.find((t) => t.id === params.id))
    }),
    http.post('/api/categories/:id/shift', async ({ request, params }) => {
      const body = (await request.json()) as { direction: string }
      requests.push({
        method: 'POST',
        url: `/api/categories/${params.id as string}/shift`,
        body,
      })
      return HttpResponse.json(art)
    }),
    http.put('/api/categories/:id/parent', async ({ request, params }) => {
      const body = (await request.json()) as { parentId: string | null }
      requests.push({
        method: 'PUT',
        url: `/api/categories/${params.id as string}/parent`,
        body,
      })
      return HttpResponse.json(art)
    }),
  )
  render(
    <MantineProvider>
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <MemoryRouter>
          <CategoryTree />
        </MemoryRouter>
      </QueryClientProvider>
    </MantineProvider>,
  )
  return requests
}

describe('CategoryTree', () => {
  it('shows categories with their subcategories and book counts, each linking to its browse page', async () => {
    renderTree([science, art])

    const rows = await screen.findAllByTestId('category-row')
    expect(rows.map((r) => r.getAttribute('data-name'))).toEqual(['Science', 'Physics', 'Art'])
    expect(screen.getByRole('link', { name: 'Physics' })).toHaveAttribute('href', `/categories/${physics.id}`)
    expect(screen.getByLabelText('3 books in Science')).toBeInTheDocument()
    expect(screen.getByLabelText('2 books in Physics')).toBeInTheDocument()
  })

  it('creates a category and a subcategory', async () => {
    const requests = renderTree([science])
    const user = userEvent.setup()

    await user.type(await screen.findByLabelText('New category'), 'History')
    await user.click(screen.getByRole('button', { name: 'Add category' }))
    expect(await screen.findByRole('link', { name: 'History' })).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: 'Add subcategory to Science' }))
    await user.type(screen.getByLabelText('Subcategory of Science'), 'Chemistry')
    await user.click(screen.getByRole('button', { name: 'Save' }))
    expect(await screen.findByRole('link', { name: 'Chemistry' })).toBeInTheDocument()

    expect(requests.map((r) => r.body)).toEqual([
      { name: 'History', parentId: null },
      { name: 'Chemistry', parentId: science.id },
    ])
  })

  it('offers no subcategory under a subcategory', async () => {
    renderTree([science])
    await screen.findByRole('link', { name: 'Physics' })

    expect(screen.queryByRole('button', { name: 'Add subcategory to Physics' })).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Add subcategory to Science' })).toBeInTheDocument()
    // a category with subcategories cannot be moved under another one
    expect(screen.queryByLabelText('Move Science')).not.toBeInTheDocument()
    expect(screen.getByLabelText('Move Physics')).toBeInTheDocument()
  })

  it('renames a category', async () => {
    const requests = renderTree([art])
    const user = userEvent.setup()

    await user.click(await screen.findByRole('button', { name: 'Rename Art' }))
    const input = screen.getByLabelText('Name')
    await user.clear(input)
    await user.type(input, 'Arts')
    await user.click(screen.getByRole('button', { name: 'Save' }))

    expect(await screen.findByRole('link', { name: 'Arts' })).toBeInTheDocument()
    expect(requests).toEqual([
      {
        method: 'PATCH',
        url: `/api/categories/${art.id}`,
        body: { name: 'Arts' },
      },
    ])
  })

  it('asks before deleting and keeps the category when cancelled', async () => {
    const requests = renderTree([science, art])
    const user = userEvent.setup()

    await user.click(await screen.findByRole('button', { name: 'Delete Science' }))
    expect(screen.getByText(/with its subcategories/)).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Cancel' }))
    expect(requests).toEqual([])

    await user.click(screen.getByRole('button', { name: 'Delete Art' }))
    await user.click(screen.getByRole('button', { name: 'Confirm delete Art' }))
    await within(screen.getByTestId('category-tree')).findByRole('link', {
      name: 'Science',
    })
    expect(requests).toEqual([{ method: 'DELETE', url: `/api/categories/${art.id}` }])
    expect(screen.queryByRole('link', { name: 'Art' })).not.toBeInTheDocument()
  })

  it('moves a subcategory to the top level', async () => {
    const requests = renderTree([science, art])
    const user = userEvent.setup()

    await user.selectOptions(await screen.findByLabelText('Move Physics'), 'top')

    expect(requests).toEqual([
      {
        method: 'PUT',
        url: `/api/categories/${physics.id}/parent`,
        body: { parentId: null },
      },
    ])
  })

  it('moves a category up and down among its siblings, not past the first or last place', async () => {
    const requests = renderTree([science, art])
    const user = userEvent.setup()

    await screen.findByRole('link', { name: 'Science' })
    expect(screen.getByRole('button', { name: 'Move Science up' })).toBeDisabled()
    expect(screen.getByRole('button', { name: 'Move Art down' })).toBeDisabled()
    // a subcategory is alone under its category
    expect(screen.getByRole('button', { name: 'Move Physics up' })).toBeDisabled()
    expect(screen.getByRole('button', { name: 'Move Physics down' })).toBeDisabled()

    await user.click(screen.getByRole('button', { name: 'Move Art up' }))
    await user.click(screen.getByRole('button', { name: 'Move Science down' }))

    expect(requests).toEqual([
      {
        method: 'POST',
        url: `/api/categories/${art.id}/shift`,
        body: { direction: 'UP' },
      },
      {
        method: 'POST',
        url: `/api/categories/${science.id}/shift`,
        body: { direction: 'DOWN' },
      },
    ])
  })

  it('shows the reason when the service refuses a change', async () => {
    renderTree([science])
    server.use(
      http.post('/api/categories', () =>
        HttpResponse.json(
          {
            status: 409,
            code: 'CATEGORY_EXISTS',
            detail: "'Science' exists already at this level",
          },
          {
            status: 409,
            headers: { 'Content-Type': 'application/problem+json' },
          },
        ),
      ),
    )
    const user = userEvent.setup()

    await user.type(await screen.findByLabelText('New category'), 'Science')
    await user.click(screen.getByRole('button', { name: 'Add category' }))

    expect(await screen.findByTestId('category-error')).toHaveTextContent('exists already')
  })
})
