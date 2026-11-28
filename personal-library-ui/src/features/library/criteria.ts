import type { IndexingStatus, ReadingStatus } from '../../api/client'

/**
 * What the library search asks for (the service's `CatalogCriteria`). It lives in the address bar as the query
 * parameters of `GET /api/books`, so a search can be bookmarked and shared; `criteriaParams` and
 * `criteriaFromParams` convert both ways. Within one kind a book matches any of the values, except tags (all).
 */
export interface Criteria {
  text: string
  authorIds: string[]
  tagIds: string[]
  categoryIds: string[]
  readingStatuses: ReadingStatus[]
  /** `true` only favourites, `false` only the others, `null` both. */
  favorite: boolean | null
  languages: string[]
  yearFrom: number | null
  yearTo: number | null
  indexingStatuses: IndexingStatus[]
}

export const emptyCriteria: Criteria = {
  text: '',
  authorIds: [],
  tagIds: [],
  categoryIds: [],
  readingStatuses: [],
  favorite: null,
  languages: [],
  yearFrom: null,
  yearTo: null,
  indexingStatuses: [],
}

const LIST_PARAMS = [
  ['authorIds', 'author'],
  ['tagIds', 'tag'],
  ['categoryIds', 'category'],
  ['readingStatuses', 'readingStatus'],
  ['languages', 'language'],
  ['indexingStatuses', 'indexingStatus'],
] as const

export function criteriaParams(criteria: Criteria): URLSearchParams {
  const params = new URLSearchParams()
  if (criteria.text.trim()) params.set('q', criteria.text.trim())
  for (const [field, name] of LIST_PARAMS) {
    for (const value of criteria[field]) params.append(name, value)
  }
  if (criteria.favorite !== null) params.set('favorite', String(criteria.favorite))
  if (criteria.yearFrom !== null) params.set('yearFrom', String(criteria.yearFrom))
  if (criteria.yearTo !== null) params.set('yearTo', String(criteria.yearTo))
  return params
}

export function criteriaFromParams(params: URLSearchParams): Criteria {
  const criteria: Criteria = { ...emptyCriteria, text: params.get('q') ?? '' }
  for (const [field, name] of LIST_PARAMS) {
    ;(criteria[field] as string[]) = params.getAll(name)
  }
  const favorite = params.get('favorite')
  criteria.favorite = favorite === 'true' ? true : favorite === 'false' ? false : null
  const number = (name: string) => {
    const value = Number(params.get(name))
    return params.get(name) && Number.isInteger(value) ? value : null
  }
  criteria.yearFrom = number('yearFrom')
  criteria.yearTo = number('yearTo')
  return criteria
}

/** How many filters (everything except the search text) are set; shown on the Filters button. */
export function filterCount(criteria: Criteria): number {
  const lists = LIST_PARAMS.filter(([field]) => criteria[field].length > 0).length
  return lists + (criteria.favorite !== null ? 1 : 0) + (criteria.yearFrom !== null || criteria.yearTo !== null ? 1 : 0)
}

export function isEmptyCriteria(criteria: Criteria): boolean {
  return criteria.text.trim() === '' && filterCount(criteria) === 0
}

export const INDEXING_STATUS_LABELS: Record<IndexingStatus, string> = {
  PENDING: 'Processing queued',
  RUNNING: 'Processing',
  AWAITING_BATCH: 'Waiting for model batch',
  BATCH_INCOMPLETE: 'Batch indexing needs a decision',
  READY: 'Text extracted',
  FAILED: 'Processing failed',
  NO_TEXT_LAYER: 'No text layer',
}
