import { describe, expect, it } from 'vitest'
import { isBookListKey, queryKeys } from './queryKeys'

describe('queryKeys', () => {
  it('recognises the library list and no other book data', () => {
    expect(isBookListKey(queryKeys.books)).toBe(true)
    expect(isBookListKey(queryKeys.bookLists)).toBe(true)
    expect(isBookListKey(queryKeys.bookList('q=x'))).toBe(true)
    expect(isBookListKey(['books', 'list', { tag: 'x' }])).toBe(true)
    expect(isBookListKey(queryKeys.book('b1'))).toBe(false)
    expect(isBookListKey(queryKeys.bookProcessing('b1'))).toBe(false)
    expect(isBookListKey(queryKeys.bookPages('b1'))).toBe(false)
    expect(isBookListKey(['authors'])).toBe(false)
  })

  it('nests the per-book keys under the book key', () => {
    expect(queryKeys.bookProcessing('b1').slice(0, 2)).toEqual(queryKeys.book('b1'))
    expect(queryKeys.bookPages('b1').slice(0, 2)).toEqual(queryKeys.book('b1'))
  })
})
