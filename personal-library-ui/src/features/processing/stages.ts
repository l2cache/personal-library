import type { ProcessingStage } from '../../api/client'
import { formatInstant } from '../../shared/format'

/** Owner-facing names of the pipeline stages; an unknown stage shows its key. */
const LABELS: Record<string, string> = {
  COVER: 'Cover',
  EXTRACT_TEXT: 'Extract text',
  PAGE_LABELS: 'Printed page numbers',
  TOC_LOCATE: 'Locate table of contents',
  TOC_PARSE: 'Read table of contents',
  SECTION_MAP: 'Chapters and sections',
  CHUNK: 'Passages',
  EMBED: 'Embeddings',
  CLASSIFY: 'Tags and categories',
  SUMMARIZE: 'Summaries',
  EXTRACT_KNOWLEDGE: 'Concepts and references',
  LINK_KNOWLEDGE: 'Link concepts and references',
  OVERLAP: 'Overlap with other books',
}

export function stageLabel(stage: string): string {
  return LABELS[stage] ?? stage
}

const STATUS_TEXT: Record<string, string> = {
  PENDING: 'Waiting',
  RUNNING: 'Running',
  AWAITING_BATCH: 'Awaiting batch',
  BATCH_INCOMPLETE: 'Needs your decision',
  DONE: 'Done',
  FAILED: 'Failed',
  SKIPPED: 'Skipped',
  BLOCKED: 'Waiting for a failed stage',
}

/** A stage that ended with a fallback result because a vendor call failed: its result is usable, a retry may improve it. */
export function isDegraded(stage: ProcessingStage): boolean {
  return stage.degradedReason != null && stage.status === 'DONE'
}

export function statusText(stage: ProcessingStage): string {
  if (isDegraded(stage)) return 'Done, degraded'
  const text = STATUS_TEXT[stage.status] ?? stage.status
  return stage.status === 'PENDING' && stage.attempts > 0 ? `${text} (retry ${stage.attempts})` : text
}

export function statusColor(stage: ProcessingStage): string {
  if (isDegraded(stage)) return 'orange'
  switch (stage.status) {
    case 'DONE':
      return 'green'
    case 'RUNNING':
    case 'AWAITING_BATCH':
      return 'blue'
    case 'FAILED':
      return 'red'
    case 'BATCH_INCOMPLETE':
      return 'orange'
    case 'SKIPPED':
    case 'BLOCKED':
      return 'gray'
    default:
      return 'yellow'
  }
}

/** How long a finished stage took, "0.4 s" or "2 min 5 s"; empty while it has not finished. */
export function duration(stage: ProcessingStage): string {
  if (!stage.startedAt || !stage.finishedAt) return ''
  const ms = new Date(stage.finishedAt).getTime() - new Date(stage.startedAt).getTime()
  if (!(ms >= 0)) return ''
  if (ms < 60_000) return `${(ms / 1000).toFixed(1)} s`
  const seconds = Math.round(ms / 1000)
  return `${Math.floor(seconds / 60)} min ${seconds % 60} s`
}

/**
 * What a stage that waits for a vendor batch tells the owner: when the batch was submitted and how far the vendor is.
 * Empty for a stage without a pending batch.
 */
export function batchText(stage: ProcessingStage): string {
  const batch = stage.batch
  if (!batch) return ''
  const when = batch.submittedAt ? `submitted ${formatInstant(batch.submittedAt)}` : 'submit not yet confirmed'
  const progress = `${batch.done} of ${batch.requests} request${batch.requests === 1 ? '' : 's'} done`
  const failed = batch.failed > 0 ? `, ${batch.failed} to be asked again` : ''
  return `Indexing pending: batch ${when} at ${batch.vendor}, ${progress}${failed}`
}
