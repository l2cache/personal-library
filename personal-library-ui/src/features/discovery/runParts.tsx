import { Badge } from '@mantine/core'
import type { Citation, DiscoveryRun } from '../../api/client'
import { CitationChip } from '../conversations/CitationChip'

/** The chips of the citations with these ordinals; an ordinal without a citation draws nothing. */
export function Chips({ run, ordinals }: { run: DiscoveryRun; ordinals: number[] }) {
  const found = ordinals.map((o) => run.citations.find((c: Citation) => c.ordinal === o)).filter((c): c is Citation => !!c)
  return (
    <>
      {found.map((citation) => (
        <CitationChip key={citation.id} citation={citation} />
      ))}
    </>
  )
}

const SUPPORT_TEXT = 'not supported by the passage'
const UNCHECKED_TEXT = 'not checked'

/** The mark of a statement the passages contradict (red) or that could not be checked against them (neutral). */
export function SupportBadge({ support, testId }: { support: string | undefined | null; testId?: string }) {
  if (support === 'UNSUPPORTED') {
    return (
      <Badge ml="xs" color="red" variant="light" data-testid={testId}>
        {SUPPORT_TEXT}
      </Badge>
    )
  }
  if (support === 'UNCHECKED') {
    return (
      <Badge ml="xs" color="gray" variant="outline" title="The check against the passages could not be made" data-testid={testId ? `${testId}-unchecked` : undefined}>
        {UNCHECKED_TEXT}
      </Badge>
    )
  }
  return null
}

