import { useQuery } from '@tanstack/react-query'
import { api, type SectionItem } from '../../api/client'
import { queryKeys } from '../../shared/queryKeys'

/**
 * The chapters and sections of a book. They are built once, when processing finishes (processing refreshes this
 * query then), so an answer is kept for half a minute. Empty until the section stage has run.
 */
export function useSections(bookId: string) {
  return useQuery({
    queryKey: queryKeys.bookSections(bookId),
    queryFn: () => api.sections(bookId),
    staleTime: 30_000,
  })
}

/** A section with its children, for rendering a tree. */
export interface SectionNode {
  section: SectionItem
  children: SectionNode[]
}

/** Builds the tree from the flat, pre-ordered list the service returns. */
export function buildTree(sections: SectionItem[]): SectionNode[] {
  const nodes = new Map<string, SectionNode>()
  const roots: SectionNode[] = []
  for (const section of sections) {
    const node: SectionNode = { section, children: [] }
    nodes.set(section.id, node)
    const parent = section.parentId ? nodes.get(section.parentId) : undefined
    ;(parent ? parent.children : roots).push(node)
  }
  return roots
}

/** The page of a section as the owner reads it: "p. 12 · PDF 14", "PDF 14", or "no page" for a gap. */
export function pageText(section: SectionItem): string {
  if (section.pdfPageStart == null) return 'page not found'
  return section.printedPageLabel
    ? `p. ${section.printedPageLabel} · PDF ${section.pdfPageStart}`
    : `PDF ${section.pdfPageStart}`
}

const KIND_LABEL: Record<string, string> = {
  PART: 'Part',
  FRONT_MATTER: 'Front matter',
  CONTENTS: 'Contents',
  APPENDIX: 'Appendix',
  BIBLIOGRAPHY: 'Bibliography',
  INDEX: 'Index',
  GLOSSARY: 'Glossary',
  BACK_MATTER: 'Back matter',
  PUBLISHER_MATTER: 'Publisher matter',
}

/** A label for the kinds that are worth showing (chapters and sections are the normal case). */
export function kindLabel(section: SectionItem): string | null {
  const label = KIND_LABEL[section.kind] ?? null
  // a section called "Index" needs no second "Index" beside it
  return label && label.toLowerCase() === section.title.trim().toLowerCase() ? null : label
}
