import { screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import type { Comparison } from '../../api/client'
import { ComparisonView } from './ComparisonView'
import { comparison, comparisonCitations } from './comparisonFixtures'
import { renderWithProviders } from './testRender'

function show(overrides: Partial<Comparison> = {}) {
  renderWithProviders(<ComparisonView comparison={comparison(overrides)} citations={comparisonCitations()} />)
}

describe('ComparisonView', () => {
  it('shows a column per author with the items of each category and the chips of their own citations', () => {
    show()

    const columns = screen.getAllByTestId('voice-column')
    expect(columns).toHaveLength(2)
    const alice = within(columns[0]!)
    expect(alice.getByText('Alice Author')).toBeInTheDocument()
    expect(alice.getByTestId('category-definitions')).toHaveTextContent('Aggregate: An aggregate is a cluster.')
    expect(alice.getByTestId('category-positions')).toHaveTextContent('The root guards invariants.')
    expect(alice.queryByTestId('category-assumptions')).not.toBeInTheDocument()
    expect(alice.getAllByTestId('citation-chip').map((c) => c.textContent)).toEqual(['1', '2'])
    expect(within(columns[1]!).getAllByTestId('citation-chip').map((c) => c.textContent)).toEqual(['3', '4'])
  })

  it('lists the confirmed disagreement with the citations of both sides and the rest as not confirmed, with the reason', async () => {
    show()

    const row = screen.getByTestId('disagreement-row')
    expect(row).toHaveTextContent('Who guards invariants')
    expect(within(row).getAllByTestId('citation-chip').map((c) => c.textContent)).toEqual(['2', '4'])
    await userEvent.setup().click(screen.getByTestId('rejected-control'))
    const rejected = await screen.findByTestId('rejected-disagreement')
    expect(rejected).toHaveAttribute('data-reason', 'OTHER_STANCE')
    expect(rejected).toHaveTextContent('agreeing (88%)')
  })

  it('shows an item that the check doubts as such', () => {
    const [alice, bob] = comparison().authors
    show({
      authors: [{ ...alice!, positions: [{ ...alice!.positions[0]!, support: 'UNSUPPORTED' }] }, bob!],
    })

    expect(screen.getByTestId('item-unsupported')).toHaveTextContent('not supported by the passage')
  })

  it("does not show the chip of a citation whose label is not the item's own", () => {
    const citations = comparisonCitations().map((c) => (c.ordinal === 1 ? { ...c, label: 'P7' } : c))
    renderWithProviders(<ComparisonView comparison={comparison()} citations={citations} />)

    const first = within(screen.getAllByTestId('voice-column')[0]!)
    expect(first.getAllByTestId('citation-chip').map((c) => c.textContent)).toEqual(['2'])
  })

  it('says that the authors do not address the same topic, and still shows what each says', () => {
    show({
      topicRelation: 'DIFFERENT_TOPICS',
      relationNote: 'One writes about DSLs, the other about tests.',
      disagreements: [],
      rejectedDisagreements: [],
    })

    expect(screen.getByTestId('comparison-banner')).toHaveTextContent('do not address the same topic')
    expect(screen.getByTestId('comparison-banner')).toHaveTextContent('One writes about DSLs')
    expect(screen.getAllByTestId('voice-column')).toHaveLength(2)
    expect(screen.getByTestId('no-disagreements')).toBeInTheDocument()
  })

  it('says that only one author addresses the question and shows the other column as empty', () => {
    const base = comparison()
    const bob = { ...base.authors[1]!, hasEvidence: false, passageCount: 0, assumptions: [], positions: [] }
    show({ outcome: 'ONE_SIDED', topicRelation: null, authors: [base.authors[0]!, bob], disagreements: [], rejectedDisagreements: [] })

    expect(screen.getByTestId('comparison-banner')).toHaveTextContent('Only Alice Author has passages')
    expect(screen.getByTestId('voice-empty')).toHaveTextContent('No relevant passage was found')
    expect(screen.queryByTestId('disagreements')).not.toBeInTheDocument()
  })

  it('says that there is nothing to compare when no author has a passage', () => {
    show({ outcome: 'NOTHING_FOUND', authors: [], topic: null, disagreements: [], rejectedDisagreements: [] })

    expect(screen.getByTestId('comparison-banner')).toHaveTextContent('nothing to compare')
    expect(screen.queryByTestId('voice-columns')).not.toBeInTheDocument()
    expect(screen.queryByTestId('evidence-panel')).not.toBeInTheDocument()
  })

  it('says that nothing could be extracted from an author whose statements were all dropped, with a link to the left-out list', async () => {
    const base = comparison()
    const silent = { ...base.authors[1]!, assumptions: [], positions: [] }
    show({
      authors: [base.authors[0]!, silent],
      droppedItems: [
        { author: 'A2', category: 'POSITION', text: 'Dropped one.', labels: ['P1'], reason: 'NO_OWN_CITATION' },
        { author: 'A2', category: 'ASSUMPTION', text: 'Dropped two.', labels: ['P1'], reason: 'NO_OWN_CITATION' },
        { author: 'A1', category: 'POSITION', text: 'Other author.', labels: ['P3'], reason: 'NO_OWN_CITATION' },
      ],
    })

    const columns = screen.getAllByTestId('voice-column')
    expect(within(columns[0]!).queryByTestId('voice-nothing-extracted')).not.toBeInTheDocument()
    const nothing = within(columns[1]!).getByTestId('voice-nothing-extracted')
    expect(nothing).toHaveTextContent('Nothing could be extracted from this author')
    expect(nothing).toHaveTextContent('2 statements left out')
    expect(within(columns[1]!).queryByTestId('voice-empty')).not.toBeInTheDocument()
    await userEvent.setup().click(within(nothing).getByTestId('show-left-out'))
    expect(await screen.findAllByTestId('dropped-item')).toHaveLength(3)
  })

  it('does not present a comparison as made when only one author has statements', () => {
    const base = comparison()
    const silent = { ...base.authors[1]!, definitions: [], assumptions: [], limitations: [], positions: [] }
    show({
      outcome: 'INCOMPLETE',
      topicRelation: null,
      authors: [base.authors[0]!, silent],
      disagreements: [],
      rejectedDisagreements: [],
    })

    expect(screen.getByTestId('comparison-banner')).toHaveAttribute('data-kind', 'incomplete')
    expect(screen.getByTestId('comparison-banner')).toHaveTextContent('Only Alice Author could be set out')
    expect(screen.queryByTestId('disagreements')).not.toBeInTheDocument()
  })

  it('says beside the disagreements that the statements were not checked when the grounding mode makes no claim check', () => {
    const base = comparison()
    show({ checks: { ...base.checks, claimCheck: 'SKIPPED' } })
    expect(screen.getByTestId('disagreements-unchecked')).toHaveTextContent('not checked against their passages')
  })

  it('names the authors left out and those without passages, and the statements that were left out', async () => {
    const base = comparison()
    show({
      coverage: { ...base.coverage, omitted: ['Eve'], omittedCount: 3, withoutEvidence: ['Zed'], withoutEvidenceCount: 1 },
      droppedItems: [{ author: 'A1', category: 'POSITION', text: 'Dropped claim.', labels: ['P3'], reason: 'NO_OWN_CITATION' }],
    })

    expect(screen.getByTestId('coverage-omitted')).toHaveTextContent('Eve; and 2 more')
    expect(screen.getByTestId('coverage-without')).toHaveTextContent('Zed')
    await userEvent.setup().click(screen.getByTestId('dropped-control'))
    expect(await screen.findByTestId('dropped-item')).toHaveTextContent('cited no passage of its own author')
  })

  it('says why a statement was left out, with what the model wrote', async () => {
    show({
      droppedItems: [
        { author: null, category: 'POSITION', text: 'Wrong author.', labels: ['P1'], reason: 'UNKNOWN_AUTHOR', detail: 'the author was given as "Zed", not one of A1, A2' },
        { author: 'A1', category: 'POSITION', text: 'Odd label.', labels: ['P9'], reason: 'NO_OWN_CITATION', detail: 'it cited P9, which is no passage of this question' },
      ],
    })

    await userEvent.setup().click(await screen.findByTestId('dropped-control'))

    const items = await screen.findAllByTestId('dropped-item')
    expect(items[0]).toHaveTextContent('named no author of this comparison (the author was given as "Zed", not one of A1, A2)')
    expect(items[1]).toHaveTextContent('(it cited P9, which is no passage of this question)')
  })
})
