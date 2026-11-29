import { screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import type { MessageSnapshot } from '../../api/client'
import { report } from './fixtures'
import { ReportAlerts, ReportDetails, SearchLine } from './ReportInfo'
import { renderWithProviders } from './testRender'

function snapshot(overrides: Partial<MessageSnapshot> = {}): MessageSnapshot {
  return {
    version: 1,
    intent: 'ANSWER',
    grounding: 'STRICT_LIBRARY',
    scope: { spaceKey: 'k', resolvedAt: '2026-11-29T10:00:00Z', usable: true, books: [], bookCount: 1, excluded: [], excludedCount: 0 },
    model: { vendor: 'stub', model: 'stub', effort: null, temperature: null, effortApplied: null, temperatureApplied: null, ignored: {}, willAnswer: 'stub/stub' },
    retrieval: {},
    promptVersions: {},
    ...overrides,
  } as MessageSnapshot
}

describe('SearchLine', () => {
  it('shows what a condensed follow-up was searched for', () => {
    renderWithProviders(
      <SearchLine search={{ typed: 'and the second?', used: 'aggregates in the second book', source: 'CONDENSED' }} />,
    )

    expect(screen.getByTestId('search-query')).toHaveTextContent('Searched for: aggregates in the second book')
  })

  it('says that the question could not be condensed and was searched as typed', () => {
    renderWithProviders(
      <SearchLine search={{ typed: 'and the second?', used: 'and the second?', source: 'FALLBACK', reason: 'MODEL_FAILED' }} />,
    )

    expect(screen.getByTestId('search-query')).toHaveTextContent(
      'The question could not be condensed (MODEL_FAILED); searched as typed.',
    )
  })

  it('shows nothing for a question that was searched as typed, or when there is no search yet', () => {
    renderWithProviders(
      <>
        <SearchLine search={{ typed: 'q', used: 'q', source: 'TYPED' }} />
        <SearchLine search={null} />
      </>,
    )

    expect(screen.queryByTestId('search-query')).not.toBeInTheDocument()
  })
})

describe('ReportAlerts', () => {
  it('says that the passages were kept only to give the answer something to work with', () => {
    renderWithProviders(<ReportAlerts report={report({ weakEvidence: true })} />)

    expect(screen.getByTestId('report-weak-evidence')).toHaveTextContent(
      'The passages found were kept only to give the answer something to work with; the relevance check judged none of them to bear on the question.',
    )
  })

  it('says how many of the stored section summaries a summary read, only when it was a selection', () => {
    const { unmount } = renderWithProviders(<ReportAlerts report={report({ summaryScope: { shown: 40, total: 60 } })} />)
    expect(screen.getByTestId('report-summary-scope')).toHaveTextContent('40 of the 60 stored summaries')
    unmount()

    renderWithProviders(<ReportAlerts report={report({ summaryScope: undefined })} />)
    expect(screen.queryByTestId('report-summary-scope')).toBeNull()
  })

  it('does not say it when the passages bear on the question', () => {
    renderWithProviders(<ReportAlerts report={report({ weakEvidence: false })} />)

    expect(screen.queryByTestId('report-weak-evidence')).not.toBeInTheDocument()
  })

  it('says how many sentences a partial check left unchecked, and why', () => {
    renderWithProviders(
      <ReportAlerts
        report={report({
          support: { status: 'PARTIAL', checkedSentences: 120, flaggedFirst: 0, repaired: false, unchecked: 3, reason: '3 sentences beyond the limit of 120 were not checked', applied: 0 },
        })}
      />,
    )

    expect(screen.getByTestId('report-support-partial')).toHaveTextContent('3 sentences were not checked')
    expect(screen.getByTestId('report-support-partial')).toHaveTextContent('beyond the limit of 120')
  })

  it('gives the reason when the repair or the second check could not be made', () => {
    renderWithProviders(
      <ReportAlerts
        report={report({
          support: {
            status: 'UNAVAILABLE',
            checkedSentences: 4,
            flaggedFirst: 1,
            repaired: false,
            unchecked: 0,
            applied: 0,
            reason: 'The repair pass could not be made (MODEL_FAILED); the answer is kept as first written, with the sentences that were flagged',
          },
        })}
      />,
    )

    expect(screen.getByTestId('report-support-unavailable')).toHaveTextContent('The check could not be completed')
    expect(screen.getByTestId('report-support-unavailable')).toHaveTextContent('kept as first written')
  })
})

describe('ReportDetails', () => {
  async function open(ui: React.ReactElement) {
    renderWithProviders(ui)
    await userEvent.setup().click(screen.getByTestId('report-toggle'))
  }

  it('says in a strict answer without a check that there was nothing to check, not that the mode has none', async () => {
    await open(<ReportDetails report={report()} snapshot={snapshot()} />)

    expect(screen.getByTestId('report-support')).toHaveTextContent('not needed, there was nothing to check')
    expect(screen.getByTestId('report-support')).not.toHaveTextContent('grounding mode')
  })

  it('counts the sentences that apply the books to the problem apart from the checked ones', async () => {
    await open(
      <ReportDetails
        report={report({ support: { status: 'CHECKED', checkedSentences: 10, flaggedFirst: 2, repaired: true, unchecked: 0, applied: 3 } })}
        snapshot={snapshot()}
      />,
    )

    expect(screen.getByTestId('report-support')).toHaveTextContent('10 sentences checked, 2 flagged, repaired once')
    expect(screen.getByTestId('report-support')).toHaveTextContent('3 sentences apply the books to your problem and are not from them')
  })

  it('says in the other modes that no claim check is run', async () => {
    await open(
      <ReportDetails report={report({ support: undefined })} snapshot={snapshot({ grounding: 'LIBRARY_FIRST' })} />,
    )

    expect(screen.getByTestId('report-support')).toHaveTextContent('not run in this grounding mode')
  })

  it('counts the sentences without a stated source and shows the query a follow-up was searched with', async () => {
    await open(
      <ReportDetails
        report={report({ support: undefined, unsourced: [{ start: 0, end: 10, text: 'x' }, { start: 20, end: 30, text: 'y' }] })}
        snapshot={snapshot({ grounding: 'GENERAL', search: { typed: 'and?', used: 'the full query', source: 'CONDENSED' } })}
      />,
    )

    expect(screen.getByTestId('report-unsourced')).toHaveTextContent('2 sentences state something without naming a source')
    expect(screen.getByTestId('report-search')).toHaveTextContent('Searched for: the full query')
  })
})
