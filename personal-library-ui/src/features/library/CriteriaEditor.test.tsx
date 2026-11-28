import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { useState } from 'react'
import { describe, expect, it } from 'vitest'
import { server } from '../../test/server'
import { CriteriaEditor } from './CriteriaEditor'
import { criteriaFromParams, criteriaParams, emptyCriteria, filterCount, type Criteria } from './criteria'

interface Named {
  id: string
  name: string
}

/** Serves a list the way the service does: filtered by `q`, paged by `cursor` (two per page), or by `id`. */
function listHandler(path: string, all: Named[], requests: URL[], label: 'name' | 'displayName') {
  return http.get(path, ({ request }) => {
    const url = new URL(request.url)
    requests.push(url)
    const shape = (n: Named) =>
      label === 'name'
        ? {
            id: n.id,
            name: n.name,
            description: null,
            origin: 'USER',
            bookCount: 1,
          }
        : { id: n.id, displayName: n.name, sortName: n.name, bookCount: 1 }
    const ids = url.searchParams.getAll('id')
    if (ids.length > 0) {
      return HttpResponse.json({
        items: all.filter((n) => ids.includes(n.id)).map(shape),
        nextCursor: null,
      })
    }
    const q = (url.searchParams.get('q') ?? '').toLowerCase()
    const matching = all.filter((n) => n.name.toLowerCase().includes(q))
    const from = Number(url.searchParams.get('cursor') ?? 0)
    const next = from + 2 < matching.length ? String(from + 2) : null
    return HttpResponse.json({
      items: matching.slice(from, from + 2).map(shape),
      nextCursor: next,
    })
  })
}

const allTags: Named[] = [
  { id: 'tag-ddd', name: 'ddd' },
  { id: 'tag-arch', name: 'architecture' },
  { id: 'tag-far', name: 'zeta tag far down the list' },
]
const allAuthors: Named[] = [
  { id: 'a-evans', name: 'Eric Evans' },
  { id: 'a-fowler', name: 'Martin Fowler' },
  { id: 'a-zed', name: 'Zed Last' },
]

function renderEditor(initial: Criteria = emptyCriteria) {
  const seen: Criteria[] = []
  const tagRequests: URL[] = []
  const authorRequests: URL[] = []
  server.use(
    listHandler('/api/tags', allTags, tagRequests, 'name'),
    listHandler('/api/authors', allAuthors, authorRequests, 'displayName'),
    http.get('/api/categories', () =>
      HttpResponse.json({
        items: [
          {
            id: 'cat-sci',
            parentId: null,
            name: 'Science',
            ordinal: 0,
            bookCount: 1,
            children: [
              {
                id: 'cat-phys',
                parentId: 'cat-sci',
                name: 'Physics',
                ordinal: 0,
                bookCount: 1,
                children: [],
              },
            ],
          },
        ],
      }),
    ),
  )
  function Harness() {
    const [value, setValue] = useState(initial)
    return (
      <CriteriaEditor
        value={value}
        onChange={(next) => {
          seen.push(next)
          setValue(next)
        }}
      />
    )
  }
  render(
    <MantineProvider>
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <Harness />
      </QueryClientProvider>
    </MantineProvider>,
  )
  return { seen, tagRequests, authorRequests }
}

describe('CriteriaEditor', () => {
  it('chooses tags and categories from what the library has', async () => {
    const { seen } = renderEditor()
    const user = userEvent.setup()

    await user.click(await screen.findByLabelText('Tags', { selector: 'input' }))
    await user.click(await screen.findByRole('option', { name: 'ddd', hidden: true }))
    await user.click(screen.getByLabelText('Categories', { selector: 'input' }))
    await user.click(
      await screen.findByRole('option', {
        name: 'Science / Physics',
        hidden: true,
      }),
    )

    expect(seen.at(-1)).toMatchObject({
      tagIds: ['tag-ddd'],
      categoryIds: ['cat-phys'],
    })
  })

  it('searches the whole tag vocabulary on the service as you type, not a preloaded list', async () => {
    const { seen, tagRequests } = renderEditor()
    const user = userEvent.setup()

    await user.type(await screen.findByLabelText('Tags', { selector: 'input' }), 'far down')
    await user.click(
      await screen.findByRole('option', {
        name: 'zeta tag far down the list',
        hidden: true,
      }),
    )

    expect(tagRequests.some((u) => u.searchParams.get('q') === 'far down')).toBe(true)
    expect(seen.at(-1)).toMatchObject({ tagIds: ['tag-far'] })
  })

  it('loads more tags and more authors page by page', async () => {
    const { seen } = renderEditor()
    const user = userEvent.setup()

    await user.click(await screen.findByLabelText('Tags', { selector: 'input' }))
    expect(await screen.findByRole('option', { name: 'architecture', hidden: true })).toBeInTheDocument()
    expect(
      screen.queryByRole('option', {
        name: 'zeta tag far down the list',
        hidden: true,
      }),
    ).not.toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'More tags' }))
    await user.click(
      await screen.findByRole('option', {
        name: 'zeta tag far down the list',
        hidden: true,
      }),
    )

    await user.click(screen.getByLabelText('Authors', { selector: 'input' }))
    expect(await screen.findByRole('option', { name: 'Eric Evans', hidden: true })).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'More authors' }))
    await user.click(await screen.findByRole('option', { name: 'Zed Last', hidden: true }))

    expect(seen.at(-1)).toMatchObject({
      tagIds: ['tag-far'],
      authorIds: ['a-zed'],
    })
  })

  it('shows the names of tags and authors chosen earlier, also those beyond the first page', async () => {
    renderEditor({
      ...emptyCriteria,
      tagIds: ['tag-far'],
      authorIds: ['a-zed', 'gone-author'],
    })

    expect((await screen.findAllByText('zeta tag far down the list')).length).toBeGreaterThan(0)
    expect((await screen.findAllByText('Zed Last')).length).toBeGreaterThan(0)
    // an id that no longer exists can still be seen and removed
    expect((await screen.findAllByText('Deleted or unknown')).length).toBeGreaterThan(0)
  })

  it('sets reading status, favorites, languages and years', async () => {
    const { seen } = renderEditor()
    const user = userEvent.setup()

    await user.click(screen.getByLabelText('Reading status', { selector: 'input' }))
    await user.click(await screen.findByRole('option', { name: 'Reading', hidden: true }))
    await user.selectOptions(screen.getByLabelText('Favorites'), 'true')
    await user.type(screen.getByLabelText('Languages', { selector: 'input' }), 'pt{Enter}')
    await user.type(screen.getByLabelText('Published from'), '1990')
    await user.type(screen.getByLabelText('Published until'), '2010')

    expect(seen.at(-1)).toMatchObject({
      readingStatuses: ['READING'],
      favorite: true,
      languages: ['pt'],
      yearFrom: 1990,
      yearTo: 2010,
    })
  })

  it('clears the filters but keeps the search text', async () => {
    const { seen } = renderEditor({
      ...emptyCriteria,
      text: 'design',
      favorite: false,
      tagIds: ['tag-ddd'],
    })
    const user = userEvent.setup()

    await user.click(screen.getByRole('button', { name: 'Clear filters' }))

    expect(seen.at(-1)).toEqual({ ...emptyCriteria, text: 'design' })
  })
})

describe('criteria in the address bar', () => {
  it('round-trips through the query parameters of the catalog search', () => {
    const criteria: Criteria = {
      ...emptyCriteria,
      text: 'domain driven',
      tagIds: ['a', 'b'],
      categoryIds: ['c'],
      authorIds: ['d'],
      readingStatuses: ['READING', 'FINISHED'],
      favorite: false,
      languages: ['en'],
      yearFrom: 1999,
      yearTo: 2004,
      indexingStatuses: ['PENDING'],
    }
    const params = criteriaParams(criteria)

    expect(params.toString()).toBe(
      'q=domain+driven&author=d&tag=a&tag=b&category=c&readingStatus=READING&readingStatus=FINISHED' +
        '&language=en&indexingStatus=PENDING&favorite=false&yearFrom=1999&yearTo=2004',
    )
    expect(criteriaFromParams(params)).toEqual(criteria)
    expect(filterCount(criteria)).toBe(8)
    expect(criteriaParams(emptyCriteria).toString()).toBe('')
  })
})
