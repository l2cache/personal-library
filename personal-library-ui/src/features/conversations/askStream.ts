import { ApiProblem, problemFrom, type AskBody, type RegenerateBody } from '../../api/client'
import { createSseParser, type SseFrame } from './sse'

/**
 * Asks a question and reads the answer stream. The service refuses a bad request with an ordinary problem+json
 * response before any event (thrown as `ApiProblem`); otherwise every frame of the stream goes to `onFrame` as it
 * arrives. Aborting `signal` stops reading and closes the connection, which cancels the answer on the service; the
 * promise then rejects with the abort error. A network failure is an `ApiProblem` with code `NETWORK_ERROR`.
 */
export function askStream(
  conversationId: string,
  body: AskBody,
  onFrame: (frame: SseFrame) => void,
  signal?: AbortSignal,
): Promise<void> {
  return postStream(`/api/conversations/${conversationId}/messages`, body, onFrame, signal)
}

/** Makes another answer to the question of an answer (`POST /api/messages/{id}/regenerate`); the stream is the same. */
export function regenerateStream(
  answerId: string,
  body: RegenerateBody,
  onFrame: (frame: SseFrame) => void,
  signal?: AbortSignal,
): Promise<void> {
  return postStream(`/api/messages/${answerId}/regenerate`, body, onFrame, signal)
}

async function postStream(
  url: string,
  body: AskBody | RegenerateBody,
  onFrame: (frame: SseFrame) => void,
  signal?: AbortSignal,
): Promise<void> {
  let response: Response
  try {
    response = await fetch(url, {
      method: 'POST',
      headers: {
        Accept: 'text/event-stream',
        'Content-Type': 'application/json',
      },
      body: JSON.stringify(body),
      signal,
    })
  } catch (error) {
    if (signal?.aborted) throw error
    throw new ApiProblem(0, 'NETWORK_ERROR', 'The service could not be reached')
  }
  if (!response.ok) throw problemFrom(response.status, await response.text())
  if (!response.body) return
  const parser = createSseParser(onFrame)
  const reader = response.body.getReader()
  const decoder = new TextDecoder()
  try {
    for (;;) {
      const { done, value } = await reader.read()
      if (done) break
      parser.push(decoder.decode(value, { stream: true }))
    }
    parser.push(decoder.decode())
    parser.end()
  } catch (error) {
    if (signal?.aborted) throw error
    throw new ApiProblem(0, 'STREAM_INTERRUPTED', 'The connection broke while the answer was written')
  } finally {
    reader.releaseLock()
  }
}
