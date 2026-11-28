import { NavLink, ScrollArea, Text } from '@mantine/core'
import { useEffect, useState } from 'react'
import type { PDFDocumentProxy } from './pdfTypes'

type OutlineNode = Awaited<ReturnType<PDFDocumentProxy['getOutline']>>[number]

/** The PDF's own outline (bookmarks) as a tree; an entry opens the page its destination points to. */
export function OutlineSidebar({ pdf, onNavigate }: { pdf: PDFDocumentProxy; onNavigate: (pdfPage: number) => void }) {
  const [outline, setOutline] = useState<OutlineNode[] | null | undefined>(undefined)
  const [problem, setProblem] = useState<string>()

  useEffect(() => {
    let cancelled = false
    pdf
      .getOutline()
      .then((result) => !cancelled && setOutline(result))
      .catch(() => !cancelled && setOutline(null))
    return () => {
      cancelled = true
    }
  }, [pdf])

  async function open(node: OutlineNode) {
    try {
      const page = await destinationPage(pdf, node.dest)
      if (page === null) {
        setProblem(`"${node.title}" does not point to a page.`)
      } else {
        setProblem(undefined)
        onNavigate(page)
      }
    } catch {
      setProblem(`"${node.title}" points to a page that does not exist.`)
    }
  }

  if (!outline || outline.length === 0) {
    return (
      <Text size="sm" c="dimmed" p="sm" data-testid="outline-empty">
        This PDF has no outline.
      </Text>
    )
  }
  return (
    <>
      {problem && (
        <Text size="xs" c="red" p="xs" role="alert" data-testid="outline-problem">
          {problem}
        </Text>
      )}
      <ScrollArea h="100%" data-testid="outline">
        <OutlineItems nodes={outline} open={open} />
      </ScrollArea>
    </>
  )
}

function OutlineItems({ nodes, open }: { nodes: OutlineNode[]; open: (node: OutlineNode) => void }) {
  return (
    <>
      {nodes.map((node, index) => (
        <NavLink key={`${index}-${node.title}`} label={node.title} onClick={() => open(node)} childrenOffset={12}>
          {node.items.length > 0 && <OutlineItems nodes={node.items} open={open} />}
        </NavLink>
      ))}
    </>
  )
}

/**
 * Resolves an outline destination (named, or an explicit array whose first element refers to a page) to a 1-based
 * page, or null when it has none. Rejects when pdf.js cannot resolve the page reference.
 */
export async function destinationPage(pdf: PDFDocumentProxy, dest: unknown): Promise<number | null> {
  const explicit = typeof dest === 'string' ? await pdf.getDestination(dest) : dest
  if (!Array.isArray(explicit) || explicit.length === 0) return null
  const target = explicit[0] as unknown
  if (typeof target === 'number') return target + 1
  if (target && typeof target === 'object') {
    return (await pdf.getPageIndex(target as Parameters<PDFDocumentProxy['getPageIndex']>[0])) + 1
  }
  return null
}
