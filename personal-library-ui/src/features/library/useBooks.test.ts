import { describe, expect, it } from 'vitest'
import { BATCH_REFRESH_MS, booksRefetchInterval } from './useBooks'

const book = (indexingStatus: string) => ({ indexingStatus })

describe('booksRefetchInterval', () => {
  it('polls quickly while a listed book is processed', () => {
    expect(booksRefetchInterval([book('READY'), book('RUNNING')])).toBe(3000)
    expect(booksRefetchInterval([book('PENDING')])).toBe(3000)
  })

  it('polls slowly while a listed book waits for a vendor batch', () => {
    expect(booksRefetchInterval([book('READY'), book('AWAITING_BATCH')])).toBe(BATCH_REFRESH_MS)
  })

  it('does not poll for books that are settled or wait for the owner', () => {
    expect(booksRefetchInterval([book('READY'), book('FAILED'), book('BATCH_INCOMPLETE'), book('NO_TEXT_LAYER')])).toBe(
      false,
    )
    expect(booksRefetchInterval([])).toBe(false)
  })
})
