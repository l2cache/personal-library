import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MantineProvider } from '@mantine/core'
import { describe, expect, it, vi } from 'vitest'
import { BranchSwitcher } from './BranchSwitcher'

function show(index: number, count: number, onSelect = vi.fn(), disabled = false) {
  render(
    <MantineProvider env="test">
      <BranchSwitcher index={index} count={count} onSelect={onSelect} disabled={disabled} label="answers" />
    </MantineProvider>,
  )
  return onSelect
}

describe('BranchSwitcher', () => {
  it('shows nothing for a message that has no other version', () => {
    show(0, 1)
    expect(screen.queryByTestId('branch-switcher')).not.toBeInTheDocument()
  })

  it('shows the position, 1-based, and steps to the previous and the next version', async () => {
    const user = userEvent.setup()
    const onSelect = show(1, 3)

    expect(screen.getByTestId('branch-position')).toHaveTextContent('2 / 3')
    await user.click(screen.getByTestId('branch-prev'))
    await user.click(screen.getByTestId('branch-next'))
    expect(onSelect.mock.calls).toEqual([[0], [2]])
  })

  it('cannot step past either end', () => {
    show(0, 2)
    expect(screen.getByTestId('branch-prev')).toBeDisabled()
    expect(screen.getByTestId('branch-next')).toBeEnabled()
  })

  it('is disabled as a whole while an answer is written', () => {
    show(1, 3, vi.fn(), true)
    expect(screen.getByTestId('branch-prev')).toBeDisabled()
    expect(screen.getByTestId('branch-next')).toBeDisabled()
  })
})
