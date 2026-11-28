import { Anchor, Box, Code, Group, Stack, Text, Title } from '@mantine/core'
import { useMemo, useState } from 'react'

const LINE_HEIGHT = 18
const VIEWPORT_LINES = 24
const BUFFER_LINES = 10
/** Below this many characters the text is shown whole and open; above it, collapsed and windowed. */
const SMALL = 1500

/** Renders only the lines in view of a long text, so a multi-megabyte payload does not create thousands of nodes. */
export function VirtualText({ text, testId }: { text: string; testId?: string }) {
  const lines = useMemo(() => text.split('\n'), [text])
  const [scrollTop, setScrollTop] = useState(0)
  const first = Math.max(0, Math.floor(scrollTop / LINE_HEIGHT) - BUFFER_LINES)
  const last = Math.min(lines.length, first + VIEWPORT_LINES + 2 * BUFFER_LINES)
  return (
    <Box
      data-testid={testId}
      style={{ height: VIEWPORT_LINES * LINE_HEIGHT, overflow: 'auto', border: '1px solid var(--mantine-color-default-border)' }}
      onScroll={(event) => setScrollTop(event.currentTarget.scrollTop)}
    >
      <Box style={{ height: lines.length * LINE_HEIGHT, position: 'relative' }}>
        <Code
          block
          style={{ position: 'absolute', top: first * LINE_HEIGHT, left: 0, right: 0, lineHeight: `${LINE_HEIGHT}px`, padding: 0 }}
        >
          {lines.slice(first, last).join('\n')}
        </Code>
      </Box>
    </Box>
  )
}

/**
 * A titled block of text that may be very large: small texts are shown as they are, large ones start collapsed and,
 * once opened, are rendered through a windowed viewer (a handful of DOM nodes whatever the size).
 */
export function LargeText({ title, text: content, testId }: { title: string; text: string; testId?: string }) {
  const [open, setOpen] = useState(false)
  const small = content.length <= SMALL
  return (
    <Stack gap={4}>
      <Group gap="xs">
        <Title order={4}>{title}</Title>
        {!small && (
          <>
            <Text size="xs" c="dimmed">
              {content.length.toLocaleString()} characters, {content.split('\n').length.toLocaleString()} lines
            </Text>
            <Anchor component="button" type="button" size="sm" onClick={() => setOpen((v) => !v)}>
              {open ? 'Collapse' : 'Expand'}
            </Anchor>
          </>
        )}
      </Group>
      {small && (
        <Code block data-testid={testId}>
          {content}
        </Code>
      )}
      {!small && open && <VirtualText text={content} testId={testId} />}
    </Stack>
  )
}
