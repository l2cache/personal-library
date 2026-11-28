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

function renderEditor(initial: Criteria = emptyCriteria) {
  const seen: Criteria[] = []
  server.use(
    http.get('/api/tags', () =>
      HttpResponse.json({
        items: [
          { id: 'tag-ddd', name: 'ddd', description: null, origin: 'USER', bookCount: 2 },
          { id: 'tag-arch', name: 'architecture', description: null, origin: 'USER', bookCount: 1 },
        ],
      }),
    ),
    http.get('/api/categories', () =>
      HttpResponse.json({
        items: [
          {
            id: 'cat-sci',
            parentId: null,
            name: 'Science',
            ordinal: 0,
            bookCount: 1,
            children: [{ id: 'cat-phys', parentId: 'cat-sci', name: 'Physics', ordinal: 0, bookCount: 1, children: [] }],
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
  return seen
}

describe('CriteriaEditor', () => {
  it('chooses tags and categories from what the library has', async () => {
    const seen = renderEditor()
    const user = userEvent.setup()

    await user.click(await screen.findByLabelText('Tags', { selector: 'input' }))
    await user.click(await screen.findByRole('option', { name: 'ddd', hidden: true }))
    await user.click(screen.getByLabelText('Categories', { selector: 'input' }))
    await user.click(await screen.findByRole('option', { name: 'Science / Physics', hidden: true }))

    expect(seen.at(-1)).toMatchObject({ tagIds: ['tag-ddd'], categoryIds: ['cat-phys'] })
  })

  it('sets reading status, favorites, languages and years', async () => {
    const seen = renderEditor()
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
    const seen = renderEditor({ ...emptyCriteria, text: 'design', favorite: false, tagIds: ['tag-ddd'] })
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
