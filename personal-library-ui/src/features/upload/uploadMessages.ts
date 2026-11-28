import { ApiProblem } from '../../api/client'

const MESSAGES: Record<string, string> = {
  UPLOAD_NOT_PDF: 'This file is not a PDF, or it cannot be read. Only PDF files can be added.',
  UPLOAD_TOO_LARGE: 'This file is larger than 200 MiB, the limit for a book.',
  UPLOAD_TOO_MANY_PAGES: 'This PDF has more than 2,000 pages, the limit for a book.',
  UPLOAD_ENCRYPTED: 'This PDF is protected by a password. Remove the password and try again.',
  UPLOAD_DUPLICATE: 'This PDF is already in your library.',
  UPLOAD_MISSING_FILE: 'No file was sent. Choose a PDF and try again.',
  UPLOAD_INVALID_METADATA: 'The details you entered are not valid.',
  NETWORK_ERROR: 'The service could not be reached. Check that it is running and try again.',
}

/** Readable text for a failed upload; unknown failures fall back to the service message. */
export function uploadErrorMessage(error: unknown): string {
  if (error instanceof ApiProblem) {
    if (error.code === 'UPLOAD_INVALID_METADATA') {
      return `${MESSAGES.UPLOAD_INVALID_METADATA} ${error.message}`
    }
    return MESSAGES[error.code] ?? error.message
  }
  return 'The upload failed for an unknown reason.'
}
