import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'
import { processingHandler, sampleBook, sampleProcessing, type ProcessingState } from '../../test/handlers'
import { server } from '../../test/server'
import { ProcessingPanel } from './ProcessingPanel'

function renderPanel() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <MantineProvider>
      <QueryClientProvider client={client}>
        <ProcessingPanel bookId={sampleBook.id} />
      </QueryClientProvider>
    </MantineProvider>,
  )
}

const running: ProcessingState = {
  ...sampleProcessing,
  indexingStatus: 'RUNNING',
  stages: sampleProcessing.stages.map((s) =>
    s.stage === 'EXTRACT_TEXT'
      ? { ...s, status: 'RUNNING', finishedAt: null, summary: null }
      : s.stage === 'PAGE_LABELS' || s.stage === 'TOC_LOCATE'
        ? { ...s, status: 'PENDING', startedAt: null, finishedAt: null, summary: null }
        : s,
  ),
}

describe('ProcessingPanel', () => {
  it('lists the stages with status, findings and duration', async () => {
    server.use(processingHandler())
    renderPanel()

    const extract = await screen.findByTestId('stage-EXTRACT_TEXT')
    expect(within(extract).getByText('Extract text')).toBeInTheDocument()
    expect(within(extract).getByTestId('stage-status')).toHaveTextContent('Done')
    expect(within(extract).getByTestId('stage-detail')).toHaveTextContent('560 pages, 1,203,455 characters')
    expect(within(extract).getByText('5.0 s')).toBeInTheDocument()
    expect(screen.getByTestId('processing-progress')).toHaveTextContent('4 of 4 stages finished')
  })

  it('shows running and waiting stages', async () => {
    server.use(processingHandler(running))
    renderPanel()

    expect(await screen.findByTestId('processing-progress')).toHaveTextContent('1 of 4 stages finished')
    expect(within(screen.getByTestId('stage-EXTRACT_TEXT')).getByTestId('stage-status')).toHaveTextContent('Running')
    expect(within(screen.getByTestId('stage-PAGE_LABELS')).getByTestId('stage-status')).toHaveTextContent('Waiting')
  })

  it('polls while processing and stops once the book is ready', async () => {
    let calls = 0
    server.use(
      http.get('/api/books/:id/processing', () => {
        calls += 1
        return HttpResponse.json(calls === 1 ? running : sampleProcessing)
      }),
    )
    renderPanel()

    expect(await screen.findByTestId('processing-progress')).toHaveTextContent('1 of 4 stages finished')
    await waitFor(() => expect(screen.getByTestId('processing-progress')).toHaveTextContent('4 of 4 stages finished'), {
      timeout: 5000,
    })
    const settledCalls = calls
    await new Promise((resolve) => setTimeout(resolve, 2500))
    expect(calls).toBe(settledCalls)
  })

  it('polls slowly while a model batch is awaited instead of every two seconds', async () => {
    let calls = 0
    server.use(
      http.get('/api/books/:id/processing', () => {
        calls += 1
        return HttpResponse.json({ ...running, indexingStatus: 'AWAITING_BATCH' })
      }),
    )
    renderPanel()

    expect(await screen.findByTestId('processing-progress')).toBeInTheDocument()
    await new Promise((resolve) => setTimeout(resolve, 4500))
    expect(calls).toBe(1)
  })

  it('shows the stages behind a failed one as waiting for it', async () => {
    const failed: ProcessingState = {
      ...sampleProcessing,
      indexingStatus: 'FAILED',
      stages: sampleProcessing.stages.map((s) =>
        s.stage === 'EXTRACT_TEXT'
          ? { ...s, status: 'FAILED', error: 'IOException: broken PDF' }
          : s.stage === 'PAGE_LABELS'
            ? { ...s, status: 'BLOCKED', summary: null }
            : s,
      ),
    }
    server.use(processingHandler(failed))
    renderPanel()

    const labels = await screen.findByTestId('stage-PAGE_LABELS')
    expect(within(labels).getByTestId('stage-status')).toHaveTextContent('Waiting for a failed stage')
  })

  it('offers a retry for failed stages and shows the error', async () => {
    const failed: ProcessingState = {
      ...sampleProcessing,
      indexingStatus: 'FAILED',
      stages: sampleProcessing.stages.map((s) =>
        s.stage === 'EXTRACT_TEXT' ? { ...s, status: 'FAILED', attempts: 3, error: 'IOException: broken PDF' } : s,
      ),
    }
    let retried = false
    server.use(
      processingHandler(failed),
      http.post('/api/books/:id/processing/retry', () => {
        retried = true
        return HttpResponse.json(running)
      }),
    )
    renderPanel()
    const user = userEvent.setup()

    expect(await screen.findByText('IOException: broken PDF')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Retry failed stages' }))

    await waitFor(() => expect(retried).toBe(true))
    await waitFor(() => expect(screen.queryByRole('button', { name: 'Retry failed stages' })).not.toBeInTheDocument())
  })

  it('shows a degraded stage with its reason and offers a retry', async () => {
    const degraded: ProcessingState = {
      ...sampleProcessing,
      indexingStatus: 'READY',
      stages: sampleProcessing.stages.map((s) =>
        s.stage === 'TOC_LOCATE' ? { ...s, degradedReason: 'the contents-page decision failed (MODEL_VENDOR_UNAVAILABLE)' } : s,
      ),
    }
    let retried = false
    server.use(
      processingHandler(degraded),
      http.post('/api/books/:id/processing/retry', () => {
        retried = true
        return HttpResponse.json(sampleProcessing)
      }),
    )
    renderPanel()
    const user = userEvent.setup()

    const row = await screen.findByTestId('stage-TOC_LOCATE')
    expect(within(row).getByTestId('stage-status')).toHaveTextContent('Done, degraded')
    expect(within(row).getByTestId('stage-degraded')).toHaveTextContent('MODEL_VENDOR_UNAVAILABLE')
    expect(screen.getByTestId('processing-progress')).toHaveTextContent('4 of 4 stages finished')
    await user.click(screen.getByRole('button', { name: 'Retry degraded stages' }))

    await waitFor(() => expect(retried).toBe(true))
    await waitFor(() => expect(screen.queryByRole('button', { name: 'Retry degraded stages' })).not.toBeInTheDocument())
  })

  it('explains a PDF without a text layer', async () => {
    server.use(processingHandler({ ...sampleProcessing, indexingStatus: 'NO_TEXT_LAYER' }))
    renderPanel()

    expect(await screen.findByTestId('no-text-layer')).toHaveTextContent('no text layer')
  })
})
