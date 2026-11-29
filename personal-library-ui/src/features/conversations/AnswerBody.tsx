import { Badge, Box, Code, List, Text, Title } from '@mantine/core'
import { Fragment, useMemo, type ReactNode } from 'react'
import type { Citation, PassageView } from '../../api/client'
import { parseAnswer, type Block, type Inline } from './answerMarkup'
import { CitationChip, ProvisionalChip } from './CitationChip'

/**
 * The text of an answer. Markers become chips: in a finished answer the n-th marker is citation ordinal n (a marker
 * without a citation stays as plain text, never an error); while the answer is written (`provisional`) a marker is
 * matched by its label to the passages the service sent first, because the final numbering is not known yet.
 */
export function AnswerBody({
  content,
  citations,
  passages = [],
  provisional = false,
}: {
  content: string
  citations: Citation[]
  passages?: PassageView[]
  provisional?: boolean
}) {
  const blocks = useMemo(() => parseAnswer(content), [content])
  const byOrdinal = useMemo(() => new Map(citations.map((c) => [c.ordinal, c])), [citations])
  const byLabel = useMemo(() => new Map(passages.map((p) => [p.label, p])), [passages])

  function marker(label: string, index: number): ReactNode {
    if (provisional) {
      return byLabel.has(label) ? <ProvisionalChip label={label} passage={byLabel.get(label)} /> : null
    }
    const citation = byOrdinal.get(index)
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
