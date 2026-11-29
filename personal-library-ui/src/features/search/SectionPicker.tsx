import { Alert, Badge, Group, Loader, NavLink, ScrollArea, Text } from '@mantine/core'
import type { SectionItem } from '../../api/client'
import { buildTree, kindLabel, pageText, useSections, type SectionNode } from '../contents/useSections'

/**
 * Contents and index hold no passages; a section whose place in the text is unknown has no range to search; one whose
 * range is empty holds no text of its own (a chapter is searched through its range, which includes its subsections, so
 * a parent whose own opening is empty but whose subsections hold text stays available).
 */
function unavailable(section: SectionItem): string | null {
  if (section.kind === 'CONTENTS' || section.kind === 'INDEX') return 'holds no passages'
  if (section.charStart == null) return 'not placed in the text'
  if (section.charEnd != null && section.charEnd <= section.charStart) return 'holds no text of its own'
  return null
}

/**
 * The chapters and sections of a book as a tree to pick one from: choosing a chapter takes everything below it.
 * Contents, index and sections that could not be placed in the text cannot be chosen.
 */
export function SectionPicker({
  bookId,
  value,
  onChange,
}: {
  bookId: string
  value: string | null
  onChange: (sectionId: string) => void
}) {
  const query = useSections(bookId)
  if (query.isPending) return <Loader size="xs" />
  if (query.isError) return <Alert color="red">The contents of the book could not be loaded.</Alert>
  if (query.data.sections.length === 0) {
    return (
      <Text size="sm" c="dimmed" data-testid="no-sections">
        This book has no chapters or sections yet (its contents are not read).
      </Text>
    )
  }
  return (
    <ScrollArea.Autosize mah={320} data-testid="section-picker">
      <Items nodes={buildTree(query.data.sections)} value={value} onChange={onChange} />
    </ScrollArea.Autosize>
  )
}

function Items({
  nodes,
  value,
  onChange,
}: {
  nodes: SectionNode[]
  value: string | null
  onChange: (sectionId: string) => void
}) {
  return (
    <>
      {nodes.map(({ section, children }) => {
        const blocked = unavailable(section)
        const kind = kindLabel(section)
        return (
          <NavLink
            key={section.id}
            data-testid="section-option"
            active={section.id === value}
            disabled={blocked !== null}
            onClick={blocked === null ? () => onChange(section.id) : undefined}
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
            description={blocked ?? pageText(section)}
            childrenOffset={12}
            defaultOpened
          >
            {children.length > 0 && <Items nodes={children} value={value} onChange={onChange} />}
          </NavLink>
        )
      })}
    </>
  )
}
