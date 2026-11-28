import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import { App } from '../../app/App'
import { llmCallsHandler, sampleCall } from '../../test/handlers'
import { server } from '../../test/server'

function renderList(path = '/system/llm-calls') {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <App />
    </MemoryRouter>,
  )
}

describe('LlmCallList', () => {
  it('lists calls with prompt version, tokens, latency and a link to the detail', async () => {
    server.use(llmCallsHandler([sampleCall]))
    renderList()

    const list = await screen.findByTestId('llm-call-list')
    const row = within(list).getAllByRole('row')[1]!
    expect(within(row).getByText('system/ping v1')).toBeInTheDocument()
    expect(within(row).getByText('anthropic / claude-haiku-5-5')).toBeInTheDocument()
    expect(within(row).getByText('58 / 4')).toBeInTheDocument()
    expect(within(row).getByText('640 ms')).toBeInTheDocument()
    expect(within(row).getByText('succeeded')).toBeInTheDocument()
    expect(within(row).getAllByRole('link')[0]).toHaveAttribute('href', `/system/llm-calls/${sampleCall.id}`)
  })

  it('marks a substituted call and shows what was requested', async () => {
    server.use(
      llmCallsHandler([
        { ...sampleCall, vendor: 'openai', model: 'gpt-5.5', substituted: true, status: 'ERROR', error: 'boom' },
      ]),
    )
    renderList()

    const list = await screen.findByTestId('llm-call-list')
    expect(within(list).getByText('substituted')).toBeInTheDocument()
    expect(within(list).getByText('requested anthropic / claude-haiku-5-5')).toBeInTheDocument()
    expect(within(list).getByText('error')).toBeInTheDocument()
  })

  it('sends the filters from the address and the debounced inputs to the service', async () => {
    const urls: URL[] = []
    server.use(llmCallsHandler([sampleCall], (url) => urls.push(url)))
    renderList('/system/llm-calls?trace=abc')
    await screen.findByTestId('llm-call-list')

    const user = userEvent.setup()
    await user.type(screen.getByLabelText('Purpose'), 'embed')
    await user.type(screen.getByLabelText('Model'), 'gpt')

    await waitFor(() => expect(urls.at(-1)?.searchParams.get('purpose')).toBe('embed'))
    expect(urls.at(-1)?.searchParams.get('model')).toBe('gpt')
    expect(urls.at(-1)?.searchParams.get('trace')).toBe('abc')
    expect(urls[0]!.searchParams.get('limit')).toBe('25')
    // typing is debounced: one request per pause, not one per key
    expect(urls.length).toBeLessThan(6)
  })

  it('exposes every filter of the service', async () => {
    server.use(llmCallsHandler([sampleCall]))
    renderList()
    await screen.findByTestId('llm-call-list')

    for (const label of ['Purpose', 'Prompt', 'Role', 'Vendor', 'Model', 'Trace', 'Book', 'Conversation', 'Status', 'From', 'To']) {
      expect(screen.getAllByLabelText(label).length).toBeGreaterThan(0)
    }
  })

  it('walks the pages with the cursor of the service and returns to the newest', async () => {
    const urls: URL[] = []
    server.use(llmCallsHandler([sampleCall], (url) => urls.push(url), 'CURSOR-2'))
    renderList()
    await screen.findByTestId('llm-call-list')
    const user = userEvent.setup()

    expect(screen.getByRole('button', { name: 'Newest' })).toBeDisabled()
    await user.click(screen.getByRole('button', { name: 'Older' }))

    await waitFor(() => expect(urls.at(-1)?.searchParams.get('cursor')).toBe('CURSOR-2'))
    await user.click(await screen.findByRole('button', { name: 'Newest' }))
    await waitFor(() => expect(urls.at(-1)?.searchParams.get('cursor')).toBeNull())
  })

  it('has no Older button enabled on the last page', async () => {
    server.use(llmCallsHandler([sampleCall]))
    renderList()

    await screen.findByTestId('llm-call-list')
    expect(screen.getByRole('button', { name: 'Older' })).toBeDisabled()
  })

  it('says so when nothing matches', async () => {
    server.use(llmCallsHandler([]))
    renderList()

    expect(await screen.findByText('No model calls match.')).toBeInTheDocument()
  })

  it('is reachable from the footer of every page', async () => {
    server.use(llmCallsHandler([]))
    renderList('/')

    const link = await screen.findByRole('link', { name: 'Model calls' })
    expect(link).toHaveAttribute('href', '/system/llm-calls')
  })
})
