import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { useState } from 'react'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import type { ScopeDocument } from '../../api/client'
import { sampleCard, sampleCollection, booksHandler } from '../../test/handlers'
import { server } from '../../test/server'
import { resolutionFor } from './fixtures'
import { ScopePicker } from './ScopePicker'

function Harness({ initial }: { initial: ScopeDocument }) {
  const [scope, setScope] = useState(initial)
  return (
    <>
      <ScopePicker value={scope} onChange={setScope} />
      <output data-testid="scope-json">{JSON.stringify(scope)}</output>
    </>
  )
}

function renderPicker(initial: ScopeDocument = { kind: 'LIBRARY' }) {
  const asked: ScopeDocument[] = []
  server.use(
    http.post('/api/scopes/resolve', async ({ request }) => {
      const body = (await request.json()) as ScopeDocument
      asked.push(body)
      return HttpResponse.json(resolutionFor(body))
    }),
  )
  render(
    <MantineProvider env="test">
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <MemoryRouter>
          <Harness initial={initial} />
        </MemoryRouter>
      </QueryClientProvider>
    </MantineProvider>,
  )
  return asked
}

const sections = [
  section('s1', null, 'Preface', 'FRONT_MATTER', 1, 0, 100),
  section('s2', null, 'Contents', 'CONTENTS', 2, 100, 200),
  section('s3', null, 'Model-Driven Design', 'CHAPTER', 3, 200, 900),
  section('s4', 's3', 'Aggregates', 'SECTION', 4, 500, 900),
]

function section(
  id: string,
  parentId: string | null,
  title: string,
  kind: string,
  page: number,
  charStart: number,
  charEnd: number,
) {
  return {
    id,
    parentId,
    ordinal: 0,
    level: parentId ? 2 : 1,
    kind,
    kindBasis: 'DECISION',
    title,
    printedPageLabel: String(page),
    pdfPageStart: page,
    pdfPageEnd: page,
    charStart,
    charEnd,
    pageBasis: 'LABEL',
    startBasis: 'HEADING',
  }
}

describe('ScopePicker', () => {
  it('offers the five kinds and tells what the entire library means before asking', async () => {
    renderPicker()

    for (const label of ['Entire library', 'Collection', 'Selected books', 'One book', 'Chapter or section']) {
      expect(screen.getByRole('radio', { name: label })).toBeInTheDocument()
    }
    const summary = await screen.findByTestId('scope-summary')
    expect(summary).toHaveTextContent('This question will consult:')
    expect(within(screen.getByTestId('scope-books')).getByText('Domain-Driven Design')).toBeInTheDocument()
  })

  it('reports the books that are left out and why', async () => {
    const scope: ScopeDocument = { kind: 'SELECTED_BOOKS', bookIds: ['b1', 'b3'] }
    server.use(
      http.post('/api/scopes/resolve', () =>
        HttpResponse.json(
          resolutionFor(scope, {
            excluded: [
              { bookId: 'b3', title: 'Scanned Book', reason: 'NO_TEXT_LAYER', detail: 'The PDF has no text layer.' },
            ],
            excludedCount: 1,
          }),
        ),
      ),
      booksHandler([sampleCard]),
    )
    render(
      <MantineProvider env="test">
        <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
          <MemoryRouter>
            <Harness initial={scope} />
          </MemoryRouter>
        </QueryClientProvider>
      </MantineProvider>,
    )

    const excluded = await screen.findByTestId('scope-excluded')
    expect(excluded).toHaveTextContent('Not consulted (1)')
    expect(excluded).toHaveTextContent('Scanned Book — no text layer')
  })

  it('shows why a scope cannot be used instead of a list of nothing', async () => {
    server.use(
      http.get('/api/collections', () =>
        HttpResponse.json({
          items: [sampleCollection({ id: 'c1', name: 'Old', kind: 'SMART', state: 'NEEDS_ATTENTION' })],
        }),
      ),
    )
    server.use(
      http.post('/api/scopes/resolve', async ({ request }) =>
        HttpResponse.json(
          resolutionFor((await request.json()) as ScopeDocument, {
            usable: false,
            books: [],
            bookCount: 0,
            problem: { code: 'COLLECTION_NEEDS_ATTENTION', message: 'The collection "Old" needs repair.' },
          }),
        ),
      ),
    )
    render(
      <MantineProvider env="test">
        <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
          <MemoryRouter>
            <Harness initial={{ kind: 'COLLECTION', collectionId: 'c1' }} />
          </MemoryRouter>
        </QueryClientProvider>
      </MantineProvider>,
    )

    expect(await screen.findByTestId('scope-problem')).toHaveTextContent('The collection "Old" needs repair.')
    expect(screen.queryByTestId('scope-summary')).not.toBeInTheDocument()
  })

  it('chooses a collection and asks the service what it holds now', async () => {
    const user = userEvent.setup()
    server.use(
      http.get('/api/collections', () =>
        HttpResponse.json({ items: [sampleCollection({ id: 'c1', name: 'Java', bookCount: 2 })] }),
      ),
    )
    const asked = renderPicker()

    await user.click(screen.getByRole('radio', { name: 'Collection' }))
    expect(screen.getByTestId('scope-incomplete')).toBeInTheDocument()
    await user.click(await screen.findByTestId('collection-select'))
    await user.click(await screen.findByRole('option', { name: 'Java (2)' }))

    await waitFor(() => expect(screen.getByTestId('scope-json')).toHaveTextContent('"collectionId":"c1"'))
    await waitFor(() => expect(asked.at(-1)).toEqual({ kind: 'COLLECTION', collectionId: 'c1' }))
  })

  it('picks books by title', async () => {
    const user = userEvent.setup()
    server.use(booksHandler([sampleCard]))
    renderPicker()

    await user.click(screen.getByRole('radio', { name: 'Selected books' }))
    await user.click(await screen.findByTestId('book-multi-select'))
    await user.click(await screen.findByRole('option', { name: /Domain-Driven Design/ }))

    await waitFor(() =>
      expect(screen.getByTestId('scope-json')).toHaveTextContent(JSON.stringify({ kind: 'SELECTED_BOOKS', bookIds: [sampleCard.id] })),
    )
  })

  it('picks a chapter from the contents of a book; contents and the index cannot be chosen', async () => {
    const user = userEvent.setup()
    server.use(
      booksHandler([sampleCard]),
      http.get(`/api/books/${sampleCard.id}/sections`, () => HttpResponse.json({ source: 'TOC', sections })),
    )
    const asked = renderPicker({ kind: 'SECTION' })

    await user.click(await screen.findByTestId('book-select'))
    await user.click(await screen.findByRole('option', { name: /Domain-Driven Design/ }))

    const options = await screen.findAllByTestId('section-option')
    expect(options.map((o) => o.textContent)).toEqual([
      expect.stringContaining('Preface'),
      expect.stringContaining('Contents'),
      expect.stringContaining('Model-Driven Design'),
      expect.stringContaining('Aggregates'),
    ])
    expect(options[1]).toBeDefined()
    expect(options[1]!).toHaveAttribute('data-disabled', 'true')

    await user.click(within(options[2]!).getByText('Model-Driven Design'))

    await waitFor(() =>
      expect(asked.at(-1)).toEqual({ kind: 'SECTION', bookId: sampleCard.id, sectionId: 's3' }),
    )
    expect(options[2]!).toHaveAttribute('data-active', 'true')
  })

  it('disables a section that holds no text of its own and keeps a parent usable whose subsections hold text', async () => {
    const user = userEvent.setup()
    const tree = [
      section('e1', null, 'Copyright and Credits', 'FRONT_MATTER', 1, 1730, 1730),
      section('e2', null, 'Part One', 'PART', 2, 1730, 1730 + 400),
      section('e3', 'e2', 'Chapter A', 'CHAPTER', 3, 1730, 2130),
    ]
    server.use(
      booksHandler([sampleCard]),
      http.get(`/api/books/${sampleCard.id}/sections`, () => HttpResponse.json({ source: 'TOC', sections: tree })),
    )
    renderPicker({ kind: 'SECTION' })

    await user.click(await screen.findByTestId('book-select'))
    await user.click(await screen.findByRole('option', { name: /Domain-Driven Design/ }))

    const options = await screen.findAllByTestId('section-option')
    expect(options[0]!).toHaveAttribute('data-disabled', 'true')
    expect(options[0]!).toHaveTextContent('holds no text of its own')
    expect(options[1]!).not.toHaveAttribute('data-disabled', 'true')
  })

  it('keeps the chosen book when the kind changes to one that needs a book', async () => {
    const user = userEvent.setup()
    renderPicker({ kind: 'BOOK', bookId: 'b1' })

    await user.click(screen.getByRole('radio', { name: 'Chapter or section' }))

    expect(screen.getByTestId('scope-json')).toHaveTextContent('{"kind":"SECTION","bookId":"b1"}')
  })
})

describe('ScopePicker without a value of its own', () => {
  it('starts at the initial scope, keeps the choice itself and reports every change', async () => {
    const changes: ScopeDocument[] = []
    server.use(
      booksHandler([sampleCard]),
      http.post('/api/scopes/resolve', async ({ request }) =>
        HttpResponse.json(resolutionFor((await request.json()) as ScopeDocument)),
      ),
    )
    render(
      <MantineProvider env="test">
        <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
          <MemoryRouter>
            <ScopePicker initialScope={{ kind: 'SELECTED_BOOKS', bookIds: [sampleCard.id] }} onChange={(s) => changes.push(s)} />
          </MemoryRouter>
        </QueryClientProvider>
      </MantineProvider>,
    )
    const user = userEvent.setup()

    expect(screen.getByRole('radio', { name: 'Selected books' })).toBeChecked()
    expect(await screen.findByTestId('scope-summary')).toBeInTheDocument()

    await user.click(screen.getByRole('radio', { name: 'Entire library' }))

    expect(screen.getByRole('radio', { name: 'Entire library' })).toBeChecked()
    expect(changes).toEqual([{ kind: 'LIBRARY' }])
  })
})
