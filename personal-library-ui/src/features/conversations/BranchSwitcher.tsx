import { ActionIcon, Group, Text } from '@mantine/core'

/**
 * "‹ 2 / 3 ›" on a message that has other versions: other questions asked after the same answer, or other answers to the
 * same question. Shows nothing when the message is the only one. `onSelect` gets the position (0-based) to show.
 */
export function BranchSwitcher({
  index,
  count,
  onSelect,
  disabled = false,
  label,
}: {
  index: number
  count: number
  onSelect: (index: number) => void
  disabled?: boolean
  /** What the versions are, for assistive technology: "answers" or "questions". */
  label: string
}) {
  if (count < 2) return null
  return (
    <Group gap={2} wrap="nowrap" data-testid="branch-switcher" role="group" aria-label={`Other ${label}`}>
      <ActionIcon
        variant="subtle"
        size="sm"
        aria-label={`Previous of the ${label}`}
        disabled={disabled || index <= 0}
        onClick={() => onSelect(index - 1)}
        data-testid="branch-prev"
      >
        ‹
      </ActionIcon>
      <Text size="xs" c="dimmed" data-testid="branch-position" aria-live="polite">
        {index + 1} / {count}
      </Text>
      <ActionIcon
        variant="subtle"
        size="sm"
        aria-label={`Next of the ${label}`}
        disabled={disabled || index >= count - 1}
        onClick={() => onSelect(index + 1)}
        data-testid="branch-next"
      >
        ›
      </ActionIcon>
    </Group>
  )
}
