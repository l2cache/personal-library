import { MantineProvider, Popover, Select } from '@mantine/core'
import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import { theme } from './theme'

describe('theme', () => {
  it('positions a popover dropdown fixed, so that it never lengthens the page', async () => {
    render(
      <MantineProvider theme={theme} env="test">
        <Popover opened>
          <Popover.Target>
            <button>target</button>
          </Popover.Target>
          <Popover.Dropdown>content</Popover.Dropdown>
        </Popover>
      </MantineProvider>,
    )
    expect(screen.getByText('content')).toHaveAttribute('data-fixed', 'true')
  })

  it('positions the dropdown of a Select fixed too', async () => {
    render(
      <MantineProvider theme={theme} env="test">
        <Select label="Pick" data={['One', 'Two']} />
      </MantineProvider>,
    )
    await userEvent.click(screen.getByRole('combobox', { name: 'Pick' }))
    expect(screen.getByRole('listbox').closest('.mantine-Popover-dropdown')).toHaveAttribute('data-fixed', 'true')
  })
})
