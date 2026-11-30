import { render, screen } from '@testing-library/react'
import { MantineProvider } from '@mantine/core'
import { describe, expect, it } from 'vitest'
import { ReadinessBadge } from './ReadinessBadge'

function show(props: Partial<Parameters<typeof ReadinessBadge>[0]>) {
  render(
    <MantineProvider>
      <ReadinessBadge catalogReadyAt="2026-01-01T00:00:00Z" indexingStatus="READY" {...props} />
    </MantineProvider>,
  )
}

describe('ReadinessBadge', () => {
  it('says that the book is ready for questions, and in which embedding space, once it is embedded', () => {
    show({ questions: { space: 'voyage/voyage-4', readyAt: '2026-01-02T10:00:00Z' }, detail: true })
    expect(screen.getByTestId('readiness-badge')).toHaveTextContent('Ready for questions')
    expect(screen.getByTestId('readiness-detail')).toHaveTextContent('voyage/voyage-4')
  })

  it('does not call a book ready when processing finished but nothing is embedded', () => {
    show({ questions: null })
    expect(screen.getByTestId('readiness-badge')).toHaveTextContent('indexed, not ready for questions')
    expect(screen.queryByTestId('readiness-detail')).toBeNull()
  })

  it('keeps showing the stage while processing runs, even when an older embedding exists', () => {
    show({ indexingStatus: 'RUNNING', questions: { space: 'voyage/voyage-4', readyAt: '2026-01-02T10:00:00Z' } })
    expect(screen.getByTestId('readiness-badge')).toHaveTextContent('Catalogued · processing')
  })

  it('shows when the batch was submitted and how far it is while one is awaited', () => {
    show({
      indexingStatus: 'AWAITING_BATCH',
      batch: { submittedAt: '2026-11-28T12:04:00Z', done: 2, requests: 5 },
    })
    expect(screen.getByTestId('readiness-badge')).toHaveTextContent('indexing pending (batch)')
    expect(screen.getByTestId('batch-hint')).toHaveTextContent('Batch submitted')
    expect(screen.getByTestId('batch-hint')).toHaveTextContent('2 of 5 requests done')
  })

  it('shows a distinct badge when batch indexing waits for the owner', () => {
    show({ indexingStatus: 'BATCH_INCOMPLETE' })
    expect(screen.getByTestId('readiness-badge')).toHaveTextContent('batch indexing needs your decision')
    expect(screen.queryByTestId('batch-hint')).toBeNull()
  })

  it('says that there is nothing to index for a book without any passage', () => {
    show({ questions: { space: 'voyage/voyage-4', readyAt: '2026-01-02T10:00:00Z', empty: true }, detail: true })
    expect(screen.getByTestId('readiness-badge')).toHaveTextContent('nothing to index')
    expect(screen.queryByTestId('readiness-detail')).toBeNull()
  })

  it('says that the book is ready for discovery only when it is ready for questions as well', () => {
    show({ questions: { space: 'voyage/voyage-4', readyAt: '2026-01-02T10:00:00Z' }, discoveryReadyAt: '2026-01-02T11:00:00Z', detail: true })
    expect(screen.getByTestId('discovery-badge')).toHaveTextContent('Ready for discovery')
    expect(screen.getByTestId('readiness-detail')).toHaveTextContent('discovery ready')
  })

  it('says a book is ready for discovery in part when some of its parts could not be read', () => {
    show({
      questions: { space: 'voyage/voyage-4', readyAt: '2026-01-02T10:00:00Z' },
      discoveryReadyAt: '2026-01-02T11:00:00Z',
      discoveryGaps: 2,
      detail: true,
    })
    expect(screen.getByTestId('discovery-badge')).toHaveTextContent('Ready for discovery · partly read')
    expect(screen.getByTestId('discovery-badge')).toHaveAttribute('data-partial', 'true')
    expect(screen.getByTestId('readiness-detail')).toHaveTextContent('2 parts could not be read')
  })

  it('says partly read for parts left unread over the limit, apart from parts that failed', () => {
    show({
      questions: { space: 'voyage/voyage-4', readyAt: '2026-01-02T10:00:00Z' },
      discoveryReadyAt: '2026-01-02T11:00:00Z',
      discoveryGaps: 0,
      discoverySkipped: 10,
      discoveryParts: 50,
      detail: true,
    })
    expect(screen.getByTestId('discovery-badge')).toHaveTextContent('Ready for discovery · partly read')
    expect(screen.getByTestId('readiness-detail')).toHaveTextContent(
      'partly read: 10 of 50 parts not read (limit of 40 parts)',
    )
    expect(screen.getByTestId('readiness-detail')).not.toHaveTextContent('could not be read')
  })

  it('says discovery is pending for a book that is ready for questions and not yet ready for discovery', () => {
    show({ questions: { space: 'voyage/voyage-4', readyAt: '2026-01-02T10:00:00Z' }, discoveryReadyAt: null })
    expect(screen.getByTestId('discovery-pending')).toHaveTextContent('Discovery pending')
    expect(screen.queryByTestId('discovery-badge')).toBeNull()
  })

  it('shows no discovery badge while the discovery computation is missing or the book is not ready', () => {
    show({ questions: { space: 'voyage/voyage-4', readyAt: '2026-01-02T10:00:00Z' }, discoveryReadyAt: null })
    expect(screen.queryByTestId('discovery-badge')).toBeNull()
    show({ indexingStatus: 'RUNNING', discoveryReadyAt: '2026-01-02T11:00:00Z' })
    expect(screen.queryByTestId('discovery-badge')).toBeNull()
  })

  it('shows plain processing before the book is catalogued', () => {
    show({ catalogReadyAt: null })
    expect(screen.getByTestId('readiness-badge')).toHaveTextContent('Processing')
  })
})
