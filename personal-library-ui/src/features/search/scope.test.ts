import { describe, expect, it } from 'vitest'
import { scopeFromParams } from './scope'

describe('scopeFromParams', () => {
  it('reads a book, a section of a book, a collection and a list of books', () => {
    expect(scopeFromParams(new URLSearchParams('book=b1'))).toEqual({ kind: 'BOOK', bookId: 'b1' })
    expect(scopeFromParams(new URLSearchParams('book=b1&section=s3'))).toEqual({
      kind: 'SECTION',
      bookId: 'b1',
      sectionId: 's3',
    })
    expect(scopeFromParams(new URLSearchParams('collection=c1'))).toEqual({ kind: 'COLLECTION', collectionId: 'c1' })
    expect(scopeFromParams(new URLSearchParams('books=a&books=b'))).toEqual({ kind: 'SELECTED_BOOKS', bookIds: ['a', 'b'] })
  })

  it('has no scope without a parameter that names one', () => {
    expect(scopeFromParams(new URLSearchParams(''))).toBeNull()
    expect(scopeFromParams(new URLSearchParams('section=s3'))).toBeNull()
  })
})
