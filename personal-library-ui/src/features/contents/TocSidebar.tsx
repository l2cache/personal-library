import { Badge, Group, NavLink, ScrollArea, Text } from '@mantine/core'
import type { SectionItem } from '../../api/client'
import { buildTree, kindLabel, pageText, type SectionNode } from './useSections'

/**
 * The contents of a book as a tree, from its sections: a click opens the first page of the section. A section whose
 * page could not be found is shown but cannot be opened.
 */
export function TocSidebar({
  sections,
  onNavigate,
}: {
  sections: SectionItem[]
  onNavigate: (pdfPage: number) => void
}) {
  return (
    <ScrollArea h="100%" data-testid="toc">
      <TocItems nodes={buildTree(sections)} onNavigate={onNavigate} />
    </ScrollArea>
  )
}

function TocItems({ nodes, onNavigate }: { nodes: SectionNode[]; onNavigate: (pdfPage: number) => void }) {
  return (
    <>
      {nodes.map(({ section, children }) => {
        const page = section.pdfPageStart ?? null
        const kind = kindLabel(section)
        return (
          <NavLink
            key={section.id}
            data-testid="toc-entry"
            label={
              <Group gap={6} wrap="nowrap" justify="space-between">
                <Text size="sm" lineClamp={2}>
                  {section.title}
                </Text>
                {kind && (
                  <Badge size="xs" variant="light" color="gray">
                    {kind}
                  </Badge>
                )}
              </Group>
            }
            description={pageText(section)}
            disabled={page === null}
            onClick={page === null ? undefined : () => onNavigate(page)}
            childrenOffset={12}
            defaultOpened
          >
            {children.length > 0 && <TocItems nodes={children} onNavigate={onNavigate} />}
          </NavLink>
        )
      })}
    </>
  )
}
