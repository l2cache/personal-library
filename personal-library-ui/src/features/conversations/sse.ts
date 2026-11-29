/** One server-sent event as the stream delivers it: its name (`message` when the frame names none) and its data. */
export interface SseFrame {
  event: string
  data: string
}

/**
 * An incremental parser of a `text/event-stream` body. Chunks may end anywhere (inside a line, between the `\r` and the
 * `\n` of a line break, inside a multi-byte character that the decoder already assembled); a frame is reported once its
 * terminating blank line has been read. Lines starting with `:` are comments, a field without a colon has an empty
 * value, one space after the colon is dropped and several `data` lines are joined by `\n` (the EventSource rules,
 * without `id` and `retry`, which the service does not use).
 */
export function createSseParser(onFrame: (frame: SseFrame) => void) {
  let buffer = ''
  let event = ''
  let data: string[] = []
  let hasData = false

  function dispatch() {
    if (hasData) onFrame({ event: event || 'message', data: data.join('\n') })
    event = ''
    data = []
    hasData = false
  }

  function line(text: string) {
    if (text === '') return dispatch()
    if (text.startsWith(':')) return
    const colon = text.indexOf(':')
    const field = colon < 0 ? text : text.slice(0, colon)
    let value = colon < 0 ? '' : text.slice(colon + 1)
    if (value.startsWith(' ')) value = value.slice(1)
    if (field === 'event') event = value
    else if (field === 'data') {
      data.push(value)
      hasData = true
    }
  }

  function drain(final: boolean) {
    let start = 0
    for (let i = 0; i < buffer.length; i++) {
      const c = buffer[i]
      if (c !== '\n' && c !== '\r') continue
      if (c === '\r' && i === buffer.length - 1 && !final) break // may be the first half of \r\n
      line(buffer.slice(start, i))
      if (c === '\r' && buffer[i + 1] === '\n') i++
      start = i + 1
    }
    buffer = buffer.slice(start)
  }

  return {
    push(chunk: string) {
      buffer += chunk
      drain(false)
    },
    /** The stream ended: a last line without a line break is read; a frame that was not closed by a blank line is dropped. */
    end() {
      drain(true)
      if (buffer !== '') line(buffer)
      buffer = ''
      event = ''
      data = []
      hasData = false
    },
  }
}

/** All frames of a complete stream text. */
export function parseSse(text: string): SseFrame[] {
  const frames: SseFrame[] = []
  const parser = createSseParser((frame) => frames.push(frame))
  parser.push(text)
  parser.end()
  return frames
}
