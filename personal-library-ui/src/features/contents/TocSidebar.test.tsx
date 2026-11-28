import { MantineProvider } from '@mantine/core'
import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'
import type { SectionItem } from '../../api/client'
import { TocSidebar } from './TocSidebar'
import { buildTree, pageText } from './useSections'

function section(over: Partial<SectionItem> & Pick<SectionItem, 'id' | 'title' | 'ordinal'>): SectionItem {
  return {
    parentId: null,
    level: 1,
    kind: 'CHAPTER',
    kindBasis: 'DECISION',
    printedPageLabel: null,
    pdfPageStart: null,
    pdfPageEnd: null,
    charStart: null,
    charEnd: null,
    pageBasis: 'LABEL',
    startBasis: 'HEADING',
    ...over,
  }
}

const sections: SectionItem[] = [
  section({ id: 'a', ordinal: 0, title: 'Preface', kind: 'FRONT_MATTER', printedPageLabel: 'iii', pdfPageStart: 5 }),
  section({ id: 'b', ordinal: 1, title: 'Chapter 3 Memory', printedPageLabel: '12', pdfPageStart: 14 }),
  section({ id: 'c', ordinal: 2, title: '3.1 Short term', parentId: 'b', level: 2, kind: 'SECTION', pdfPageStart: 16 }),
  section({ id: 'd', ordinal: 3, title: 'Lost chapter', pageBasis: 'UNRESOLVED' }),
]

function renderSidebar(onNavigate = vi.fn()) {
  render(
    <MantineProvider>
      <TocSidebar sections={sections} onNavigate={onNavigate} />
    </MantineProvider>,
  )
  return onNavigate
}

describe('TocSidebar', () => {
  it('shows the sections as a tree with printed and PDF pages and opens the first page of a click', async () => {
    const onNavigate = renderSidebar()

    expect(screen.getAllByTestId('toc-entry')).toHaveLength(4)
    expect(screen.getByText('p. iii · PDF 5')).toBeInTheDocument()
    expect(screen.getByText('p. 12 · PDF 14')).toBeInTheDocument()
    expect(screen.getByText('Front matter')).toBeInTheDocument()

    await userEvent.click(screen.getByText('Chapter 3 Memory'))
    expect(onNavigate).toHaveBeenLastCalledWith(14)
    await userEvent.click(screen.getByText('3.1 Short term'))
    expect(onNavigate).toHaveBeenLastCalledWith(16)
  })

  it('shows a section without a page but does not open it', async () => {
    const onNavigate = renderSidebar()

    expect(screen.getByText('page not found')).toBeInTheDocument()
    await userEvent.click(screen.getByText('Lost chapter'))
    expect(onNavigate).not.toHaveBeenCalled()
  })

  it('builds the tree from the flat list and words the page', () => {
    const tree = buildTree(sections)

    expect(tree.map((n) => n.section.title)).toEqual(['Preface', 'Chapter 3 Memory', 'Lost chapter'])
    expect(tree[1]?.children.map((n) => n.section.title)).toEqual(['3.1 Short term'])
    expect(pageText(sections[2]!)).toBe('PDF 16')
  })
})
