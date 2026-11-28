import type { CriteriaBody } from '../../api/client'
import { emptyCriteria, type Criteria } from '../library/criteria'

/** The library search criteria in the form the collections API stores. */
export function criteriaToBody(criteria: Criteria): CriteriaBody {
  return {
    text: criteria.text.trim() || null,
    authorIds: criteria.authorIds,
    tagIds: criteria.tagIds,
    categoryIds: criteria.categoryIds,
    readingStatuses: criteria.readingStatuses,
    favorite: criteria.favorite,
    languages: criteria.languages,
    yearFrom: criteria.yearFrom,
    yearTo: criteria.yearTo,
    indexingStatuses: criteria.indexingStatuses,
  }
}

/** The stored criteria of a smart collection as the editor's form; an absent component does not filter. */
export function criteriaFromBody(body: CriteriaBody | null | undefined): Criteria {
  return {
    ...emptyCriteria,
    text: body?.text ?? '',
    authorIds: body?.authorIds ?? [],
    tagIds: body?.tagIds ?? [],
    categoryIds: body?.categoryIds ?? [],
    readingStatuses: body?.readingStatuses ?? [],
    favorite: body?.favorite ?? null,
    languages: body?.languages ?? [],
    yearFrom: body?.yearFrom ?? null,
    yearTo: body?.yearTo ?? null,
    indexingStatuses: body?.indexingStatuses ?? [],
  }
}
