import { describe, expect, it } from 'vitest'
import { createSseParser, parseSse, type SseFrame } from './sse'

describe('parseSse', () => {
  it('reads named frames and defaults the name to message', () => {
    expect(parseSse('event: delta\ndata: {"text":"a"}\n\ndata: plain\n\n')).toEqual([
      { event: 'delta', data: '{"text":"a"}' },
      { event: 'message', data: 'plain' },
    ])
  })

  it('joins several data lines, ignores comments and drops one space after the colon', () => {
    expect(parseSse(': keep-alive\nevent: x\ndata:  two spaces\ndata: line 2\ndata\n\n')).toEqual([
      { event: 'x', data: ' two spaces\nline 2\n' },
    ])
  })

  it('accepts \\r\\n and \\r line breaks', () => {
    expect(parseSse('event: a\r\ndata: 1\r\n\r\nevent: b\rdata: 2\r\r')).toEqual([
      { event: 'a', data: '1' },
      { event: 'b', data: '2' },
    ])
  })

  it('does not report a frame the blank line did not close, nor a frame without data', () => {
    expect(parseSse('event: a\n\nevent: b\ndata: 2')).toEqual([])
  })

  it('gives the same frames however the text is cut into chunks', () => {
    const text = 'event: delta\r\ndata: {"text":"Grüße"}\r\n\r\nevent: done\ndata: {}\n\n'
    const expected = parseSse(text)
    expect(expected).toHaveLength(2)
    for (let size = 1; size < text.length; size++) {
      const frames: SseFrame[] = []
      const parser = createSseParser((f) => frames.push(f))
      for (let i = 0; i < text.length; i += size) parser.push(text.slice(i, i + size))
      parser.end()
      expect(frames).toEqual(expected)
    }
  })
})
