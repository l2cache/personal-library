const UNITS = ['B', 'KB', 'MB', 'GB', 'TB']

/** Binary size with one decimal above bytes: 1536 -> "1.5 KB". */
export function formatBytes(bytes: number): string {
  let value = bytes
  let unit = 0
  while (value >= 1024 && unit < UNITS.length - 1) {
    value /= 1024
    unit++
  }
  return unit === 0 ? `${value} B` : `${value.toFixed(1)} ${UNITS[unit]}`
}


/** Milliseconds as "640 ms" or "1.5 s". */
export function formatDuration(ms: number): string {
  return ms < 1000 ? `${ms} ms` : `${(ms / 1000).toFixed(1)} s`
}

/** An ISO instant in the reader's locale and time zone. */
export function formatInstant(iso: string): string {
  return new Date(iso).toLocaleString()
}
