import { screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import { EvidencePanel } from './EvidencePanel'
import { comparison, comparisonCitations } from './comparisonFixtures'
import { renderWithProviders } from './testRender'

describe('EvidencePanel', () => {
  it('lists only the citations of the author of the tab, each with a link that opens the reader', async () => {
    renderWithProviders(<EvidencePanel voices={comparison().authors} citations={comparisonCitations()} />)

    const first = within(screen.getByTestId('evidence-panel-A1')).getAllByTestId('evidence-citation')
    expect(first).toHaveLength(2)
    expect(first.every((c) => c.textContent?.includes('Builders'))).toBe(true)
    expect(within(first[1]!).getByTestId('evidence-open')).toHaveAttribute('href', '/books/b1/read?page=50&citation=c2')

    await userEvent.setup().click(screen.getByTestId('evidence-tab-A2'))
    const second = await screen.findAllByTestId('evidence-citation')
    expect(second).toHaveLength(2)
    expect(second.every((c) => c.textContent?.includes('Tests'))).toBe(true)
    expect(within(second[0]!).getByTestId('evidence-open')).toHaveAttribute('href', '/books/b2/read?page=7&citation=c3')
  })

  it("matches by book id: a citation of a book that is no author's is listed nowhere", () => {
    const stray = { ...comparisonCitations()[0]!, id: 'x', ordinal: 9, bookId: 'other', title: 'Stray' }
    renderWithProviders(<EvidencePanel voices={comparison().authors} citations={[...comparisonCitations(), stray]} />)

    expect(screen.queryByText(/Stray/)).not.toBeInTheDocument()
  })

  it('has no tab for an author without passages', () => {
    const [a, b] = comparison().authors
    renderWithProviders(<EvidencePanel voices={[a!, { ...b!, hasEvidence: false }]} citations={comparisonCitations()} />)

    expect(screen.queryByTestId('evidence-tab-A2')).not.toBeInTheDocument()
    expect(screen.getByTestId('evidence-tab-A1')).toBeInTheDocument()
  })
})
