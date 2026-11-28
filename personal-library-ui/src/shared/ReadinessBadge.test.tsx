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

  it('says that there is nothing to index for a book without any passage', () => {
    show({ questions: { space: 'voyage/voyage-4', readyAt: '2026-01-02T10:00:00Z', empty: true }, detail: true })
    expect(screen.getByTestId('readiness-badge')).toHaveTextContent('nothing to index')
    expect(screen.queryByTestId('readiness-detail')).toBeNull()
  })

  it('shows plain processing before the book is catalogued', () => {
    show({ catalogReadyAt: null })
    expect(screen.getByTestId('readiness-badge')).toHaveTextContent('Processing')
  })
})
