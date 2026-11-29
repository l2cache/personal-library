import { ApiProblem } from '../../api/client'

/**
 * What to tell the owner when a request of the conversation pages failed: what was being done and why it did not work,
 * in words (a refused request names its reason, a service that cannot be reached says so).
 */
export function problemText(doing: string, error: unknown): string {
  if (error instanceof ApiProblem && error.status > 0) {
    if (error.code === 'ANSWER_IN_PROGRESS') {
      return `${doing}: the conversation is still answering. Try again when the answer is complete.`
    }
    if (error.status === 404) {
      return `${doing}: it is no longer there (the conversation or the message was deleted). Reload the page.`
    }
    return `${doing}: ${error.code}: ${error.message}`
  }
  return `${doing}: the service could not be reached.`
}
