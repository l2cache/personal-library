import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'
import { excerptPolicyHandler } from '../../test/handlers'
import { server } from '../../test/server'
import { ExcerptPolicyControl } from './ExcerptPolicyControl'
import { renderWithProviders } from './testRender'

describe('ExcerptPolicyControl', () => {
  it('shows the policy of the book with a sentence for each choice', async () => {
    server.use(excerptPolicyHandler('NONE'))
    renderWithProviders(<ExcerptPolicyControl bookId="b1" />)

    expect(await screen.findByRole('radio', { name: /None/ })).toBeChecked()
    expect(screen.getByRole('heading', { name: 'Excerpts in citations' })).toBeInTheDocument()
    expect(screen.getByText('A citation names the place and quotes nothing.')).toBeInTheDocument()
    expect(screen.getByText('A citation quotes at most 400 characters of it.')).toBeInTheDocument()
    expect(screen.getByText('A citation quotes the supporting text as it is in the book.')).toBeInTheDocument()
  })

  it('saves the policy the owner chooses', async () => {
    const user = userEvent.setup()
    const saved: unknown[] = []
    server.use(
      http.put('/api/books/b1/excerpt-policy', async ({ request }) => {
        const body = (await request.json()) as { policy: string }
        saved.push(body)
        return HttpResponse.json(body)
      }),
    )
    renderWithProviders(<ExcerptPolicyControl bookId="b1" />)

    await user.click(await screen.findByRole('radio', { name: /Full/ }))

    await waitFor(() => expect(saved).toEqual([{ policy: 'FULL' }]))
    await waitFor(() => expect(screen.getByRole('radio', { name: /Full/ })).toBeChecked())
  })

  it('says when the policy could not be saved', async () => {
    const user = userEvent.setup()
    server.use(http.put('/api/books/b1/excerpt-policy', () => HttpResponse.json({ code: 'X' }, { status: 500 })))
    renderWithProviders(<ExcerptPolicyControl bookId="b1" />)

    await user.click(await screen.findByRole('radio', { name: /None/ }))

    expect(await screen.findByTestId('excerpt-policy-error')).toBeInTheDocument()
  })
})
