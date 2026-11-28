import type { ReadingStatus } from '../api/client'

export const READING_STATUS_LABELS: Record<ReadingStatus, string> = {
  UNREAD: 'Unread',
  WANT_TO_READ: 'Want to read',
  READING: 'Reading',
  FINISHED: 'Finished',
  ABANDONED: 'Abandoned',
}
