import { Badge, Box, Code, List, Text, Title } from '@mantine/core'
import { Fragment, useMemo, type ReactNode } from 'react'
import type { Citation, PassageView } from '../../api/client'
import { holdBackIncomplete, markerStarts, parseAnswer, withoutApplicationTags, type Block, type Inline } from './answerMarkup'
import { CitationChip, ProvisionalChip } from './CitationChip'

/**
 * The text of an answer. Markers become chips where the service says a citation stands: in a finished answer a marker is
 * a chip only when a citation's `markerStart` is the position of that marker in the content and its label is the
 * marker's label; any other marker stays as plain text, never an error and never somebody else's source. Citations
 * stored without a position (`markerStart` below 0) are matched by the marker's number and label. While the answer is
 * written (`provisional`) a marker is matched by its label to the passages the service sent first, because the final
 * citations are not made yet, and an incomplete tag or marker at the end of the text is held back.
 * Sentences in `unsourced` (ranges of the content) state something and name no source; they are shown as such.
 */
export function AnswerBody({
  content,
  citations,
  passages = [],
  provisional = false,
  unsourced = [],
  allowApplication = false,
}: {
  content: string
  citations: Citation[]
  passages?: PassageView[]
  provisional?: boolean
  unsourced?: { start: number; end: number }[]
  /** Only an answer that applies the books to a problem (APPLY) has `<app>` spans; for any other the tags are not shown. */
  allowApplication?: boolean
}) {
  const shown = useMemo(() => {
    const text = provisional ? holdBackIncomplete(content) : content
    return provisional && !allowApplication ? withoutApplicationTags(text) : text
  }, [content, provisional, allowApplication])
  const blocks = useMemo(() => parseAnswer(shown, provisional ? [] : unsourced), [shown, unsourced, provisional])
  const starts = useMemo(() => markerStarts(shown), [shown])
  const byPlace = useMemo(
    () => new Map(citations.filter((c) => c.markerStart >= 0).map((c) => [`${c.markerStart}:${c.label}`, c])),
    [citations],
  )
  const unplaced = useMemo(
    () => new Map(citations.filter((c) => c.markerStart < 0).map((c) => [c.ordinal, c])),
    [citations],
  )
  const byLabel = useMemo(() => new Map(passages.map((p) => [p.label, p])), [passages])

  function marker(label: string, index: number): ReactNode {
    if (provisional) {
      return byLabel.has(label) ? <ProvisionalChip label={label} passage={byLabel.get(label)} /> : null
    }
    const start = starts[index - 1]?.start
    const placed = start === undefined ? undefined : byPlace.get(`${start}:${label}`)
    const legacy = unplaced.get(index)
    const citation = placed ?? (legacy?.label === label ? legacy : undefined)
    return citation ? <CitationChip citation={citation} /> : <Text span c="dimmed">{`[${label}]`}</Text>
  }

  function inline(nodes: Inline[]): ReactNode {
    return nodes.map((node, i) => {
      switch (node.t) {
        case 'text':
          return <Fragment key={i}>{node.text}</Fragment>
        case 'bold':
          return <strong key={i}>{inline(node.children)}</strong>
        case 'em':
          return <em key={i}>{inline(node.children)}</em>
        case 'code':
          return <Code key={i}>{node.text}</Code>
        case 'marker':
          return <Fragment key={i}>{marker(node.label, node.index)}</Fragment>
        case 'unsourced':
          return (
            <Box
              component="span"
              key={i}
              data-testid="unsourced-span"
              style={{ textDecoration: 'underline dotted', textUnderlineOffset: 3 }}
            >
              {inline(node.children)}
              <Badge size="xs" color="gray" variant="outline" ml={4} tt="none" style={{ verticalAlign: 'baseline' }}>
                source not stated
              </Badge>
            </Box>
          )
        case 'app':
          return (
            <Box component="span" key={i} data-testid="app-span" bg="var(--mantine-color-blue-light)" px={2}>
              <Badge size="xs" color="blue" variant="light" mr={4} tt="none" style={{ verticalAlign: 'baseline' }}>
                Applied to your problem: not from the book
              </Badge>
              {inline(node.children)}
            </Box>
          )
        case 'gk':
          return (
            <Box component="span" key={i} data-testid="gk-span" bg="var(--mantine-color-yellow-light)" px={2}>
              <Badge size="xs" color="yellow" variant="light" mr={4} tt="none" style={{ verticalAlign: 'baseline' }}>
                General knowledge
              </Badge>
              {inline(node.children)}
            </Box>
          )
      }
    })
  }

  function block(b: Block, i: number): ReactNode {
    switch (b.t) {
      case 'heading':
        return (
          <Title key={i} order={(Math.min(b.level + 2, 6) as 3 | 4 | 5 | 6)} mt="sm">
            {inline(b.children)}
          </Title>
        )
      case 'paragraph':
        return (
          <Text key={i} my="xs">
            {inline(b.children)}
          </Text>
        )
      case 'list':
        return (
          <List key={i} type={b.ordered ? 'ordered' : 'unordered'} my="xs" withPadding>
            {b.items.map((item, j) => (
              <List.Item key={j}>{inline(item)}</List.Item>
            ))}
          </List>
        )
      case 'code':
        return (
          <Code key={i} block my="xs">
            {b.text}
          </Code>
        )
    }
  }

  return <Box data-testid="answer-body">{blocks.map(block)}</Box>
}
