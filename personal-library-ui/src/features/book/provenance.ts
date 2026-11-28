import type { FieldSource } from '../../api/client'

const LABELS: Record<FieldSource, string> = {
  USER: 'Entered by you',
  MODEL: 'Identified by the model',
  PDF_METADATA: 'From the PDF properties',
  FILENAME: 'From the file name',
}

/** Where a field value came from, as shown under its input; empty when the field has no value. */
export function provenanceLabel(source: FieldSource | undefined): string {
  return source ? LABELS[source] : ''
}
