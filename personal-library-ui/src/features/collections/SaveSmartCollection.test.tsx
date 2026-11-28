import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter, Route, Routes } from 'react-router'
import { describe, expect, it } from 'vitest'
import { sampleCollection } from '../../test/handlers'
import { server } from '../../test/server'
import { emptyCriteria, type Criteria } from '../library/criteria'
import { SaveSmartCollection } from './SaveSmartCollection'

function renderSave(criteria: Criteria) {
  render(
    <MantineProvider env="test">
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <MemoryRouter>
          <Routes>
            <Route path="/" element={<SaveSmartCollection criteria={criteria} />} />
            <Route path="/collections/:id" element={<p>collection page</p>} />
          </Routes>
        </MemoryRouter>
      </QueryClientProvider>
    </MantineProvider>,
  )
}

describe('SaveSmartCollection', () => {
  it('is not offered while nothing filters', () => {
    renderSave(emptyCriteria)
    expect(screen.queryByRole('button', { name: 'Save as smart collection' })).not.toBeInTheDocument()
  })

  it('saves the current criteria (not the books) under a name and opens the collection', async () => {
    const bodies: unknown[] = []
    server.use(
      http.post('/api/collections', async ({ request }) => {
        bodies.push(await request.json())
        return HttpResponse.json(
          sampleCollection({
            id: 'c-smart',
            name: 'Unread DDD',
            kind: 'SMART',
          }),
          { status: 201 },
        )
      }),
    )
    renderSave({
      ...emptyCriteria,
      text: 'domain',
      tagIds: ['t1'],
      readingStatuses: ['UNREAD'],
      yearFrom: 2000,
    })
    const user = userEvent.setup()
    await user.click(screen.getByRole('button', { name: 'Save as smart collection' }))
    await user.type(screen.getByLabelText('Collection name'), 'Unread DDD')
    await user.click(screen.getByRole('button', { name: 'Save collection' }))

    expect(await screen.findByText('collection page')).toBeInTheDocument()
    expect(bodies).toHaveLength(1)
    expect(bodies[0]).toMatchObject({
      name: 'Unread DDD',
      kind: 'SMART',
      criteria: {
        text: 'domain',
        tagIds: ['t1'],
        readingStatuses: ['UNREAD'],
        yearFrom: 2000,
        favorite: null,
      },
    })
    expect(JSON.stringify(bodies[0])).not.toContain('bookIds')
  })

  it('keeps the dialog open and shows the refusal when the name is taken', async () => {
    server.use(
      http.post('/api/collections', () =>
        HttpResponse.json(
          {
            status: 409,
            code: 'COLLECTION_EXISTS',
            detail: "A collection named 'Taken' exists already",
          },
          { status: 409 },
        ),
      ),
    )
    renderSave({ ...emptyCriteria, text: 'x' })
    const user = userEvent.setup()
    await user.click(screen.getByRole('button', { name: 'Save as smart collection' }))
    await user.type(screen.getByLabelText('Collection name'), 'Taken')
    await user.click(screen.getByRole('button', { name: 'Save collection' }))

    await waitFor(() => expect(screen.getByText(/exists already/)).toBeInTheDocument())
    expect(screen.queryByText('collection page')).not.toBeInTheDocument()
  })
})
